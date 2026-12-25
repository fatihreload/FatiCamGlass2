package com.xpanmode.app

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.SessionConfiguration
import android.media.MediaRecorder
import android.net.Uri
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.opengl.GLUtils
import android.opengl.Matrix
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.provider.MediaStore
import android.util.Range
import android.util.Size
import android.view.Gravity
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.widget.FrameLayout
import android.widget.Toast
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.concurrent.Executor

/**
 * Mode video: kamera -> OpenGL (warna filter/LUT) -> pratinjau dan perekam.
 * Lapisan pratinjau di dalam layar foto (tombol foto tetap dipakai).
 */
@SuppressLint("ViewConstructor", "MissingPermission")
class VideoScreen(
    private val act: Activity,
    private var cameraId: String,
    private var physicalId: String?,
    private var zoom: Float,
    private var filter: XpanFilter,
    private val onState: (Boolean, String) -> Unit,
    private val onQuality: (String) -> Unit,
    private val onExit: () -> Unit
) : FrameLayout(act), TextureView.SurfaceTextureListener {

    private val dn = resources.displayMetrics.density
    private val sp = act.getSharedPreferences("video", Context.MODE_PRIVATE)
    private var uhd = sp.getBoolean("uhd", false)

    private val thread = HandlerThread("video-gl").apply { start() }
    private val gl = Handler(thread.looper)

    private val texture = TextureView(act)
    // hanya disentuh di thread gl
    private var egl: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var eglCtx: EGLContext = EGL14.EGL_NO_CONTEXT
    private var eglCfg: EGLConfig? = null
    private var previewEgl: EGLSurface = EGL14.EGL_NO_SURFACE
    private var encoderEgl: EGLSurface = EGL14.EGL_NO_SURFACE
    private var program = 0
    private var camTex = 0
    private var lutTex = 0
    private var input: SurfaceTexture? = null
    private var inputSurface: Surface? = null
    private var previewSurface: Surface? = null
    private var device: CameraDevice? = null
    private var session: CameraCaptureSession? = null
    private var recorder: MediaRecorder? = null
    private var file: ParcelFileDescriptor? = null
    private var uri: Uri? = null
    private var closed = false

    @Volatile var recording = false
        private set
    private var builder: CaptureRequest.Builder? = null
    private var startedAt = 0L
    @Volatile private var rotation = 90

    private val tick = object : Runnable {
        override fun run() {
            if (!recording) return
            val s = (SystemClock.elapsedRealtime() - startedAt) / 1000
            onState(true, String.format(java.util.Locale.US, "● %02d:%02d", s / 60, s % 60))
            postDelayed(this, 500)
        }
    }

    init {
        setBackgroundColor(Color.BLACK)
        texture.surfaceTextureListener = this
        addView(texture, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT, Gravity.CENTER))
        post { onQuality(if (uhd) "4K" else "1080p") }
    }

    fun switchQuality() {
        if (recording) return
        uhd = !uhd
        sp.edit().putBoolean("uhd", uhd).apply()
        onQuality(if (uhd) "4K" else "1080p")
        gl.post { closeCamera(); openCamera() }
    }

    fun setLens(camera: String, physical: String?, ratio: Float) {
        if (recording) { toast("Hentikan rekaman dulu untuk ganti lensa"); return }
        gl.post {
            closeCamera()
            cameraId = camera
            physicalId = physical
            zoom = ratio
            openCamera()
        }
    }

    fun setZoom(ratio: Float) {
        gl.post {
            zoom = ratio
            val b = builder ?: return@post
            applyZoom(b)
            try { session?.setRepeatingRequest(b.build(), null, gl) } catch (_: Throwable) {}
        }
    }

    fun setFilter(f: XpanFilter) {
        gl.post {
            filter = f
            if (egl != EGL14.EGL_NO_DISPLAY) uploadLut()
        }
    }

    private var chars: CameraCharacteristics? = null

    private fun applyZoom(b: CaptureRequest.Builder) {
        if (Build.VERSION.SDK_INT >= 30) {
            chars?.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE)?.let {
                b.set(CaptureRequest.CONTROL_ZOOM_RATIO, zoom.coerceIn(it.lower, it.upper))
            }
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w <= 0 || h <= 0) return
        // X2D: seluruh frame 16:9 muat di dalam kotak; XPAN: penuhi layar
        val tw = if (Body.x2d) minOf(w, h * 16 / 9) else maxOf(w, h * 16 / 9)
        post { texture.layoutParams = LayoutParams(tw, tw * 9 / 16, Gravity.CENTER) }
    }

    private fun toast(msg: String) = post { Toast.makeText(act, msg, Toast.LENGTH_SHORT).show() }

    private var lastToggle = 0L

    fun toggle() {
        if (SystemClock.elapsedRealtime() - lastToggle < 900) return
        lastToggle = SystemClock.elapsedRealtime()
        gl.post { if (recording) stopRecording() else startRecording() }
    }

    fun exit() {
        if (closed) return
        closed = true
        gl.post {
            stopRecording()
            closeCamera()
            releaseGl()
            thread.quitSafely()
            act.runOnUiThread { onExit() }
        }
    }

    // ---------------- TextureView ----------------

    override fun onSurfaceTextureAvailable(st: SurfaceTexture, width: Int, height: Int) {
        st.setDefaultBufferSize(1920, 1080)
        val surface = Surface(st)
        gl.post {
            try {
                previewSurface = surface
                initGl(surface)
                // beri waktu mesin foto melepas kamera
                gl.postDelayed({ if (!closed) openCamera() }, 350)
            } catch (e: Exception) {
                toast("Gagal menyiapkan video: ${e.message}")
            }
        }
    }

    override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, width: Int, height: Int) {
        st.setDefaultBufferSize(1920, 1080)
    }

    override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean = true
    override fun onSurfaceTextureUpdated(st: SurfaceTexture) {
        rotation = (display?.rotation ?: Surface.ROTATION_90) * 90
    }

    // ---------------- kamera ----------------

    private fun size(chars: CameraCharacteristics): Size {
        val map = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
        val all = map?.getOutputSizes(SurfaceTexture::class.java) ?: emptyArray()
        val wide = all.filter { it.width * 9 == it.height * 16 && it.width <= 3840 }
        var chosen = Size(1920, 1080)
        if (uhd) {
            val best = wide.maxByOrNull { it.width }
            if (best != null && best.width > 1920) chosen = best
            if (chosen.width < 3840) {
                val top = all.maxByOrNull { it.width.toLong() * it.height }
                toast("4K tidak dibuka HP untuk lensa ini (maks. ${top?.width}×${top?.height})")
            }
        }
        val label = if (chosen.width >= 3840) "4K" else "${chosen.height}p"
        post { onQuality(label) }
        return chosen
    }

    private var videoSize = Size(1920, 1080)

    private fun openCamera() {
        val st = input ?: return
        try {
            val mgr = act.getSystemService(Context.CAMERA_SERVICE) as CameraManager
            val chars = mgr.getCameraCharacteristics(physicalId ?: cameraId)
            this.chars = chars
            videoSize = size(chars)
            st.setDefaultBufferSize(videoSize.width, videoSize.height)
            mgr.openCamera(cameraId, object : CameraDevice.StateCallback() {
                override fun onOpened(d: CameraDevice) {
                    if (closed) { d.close(); return }
                    device = d
                    startSession(d, chars)
                }
                override fun onDisconnected(d: CameraDevice) { d.close() }
                override fun onError(d: CameraDevice, error: Int) { d.close(); toast("Kamera gagal dibuka ($error)") }
            }, gl)
        } catch (e: Exception) {
            toast("Kamera gagal dibuka: ${e.message}")
        }
    }

    private fun startSession(d: CameraDevice, chars: CameraCharacteristics) {
        val surface = inputSurface ?: return
        try {
            val out = OutputConfiguration(surface)
            physicalId?.let { out.setPhysicalCameraId(it) }
            val cb = object : CameraCaptureSession.StateCallback() {
                override fun onConfigured(s: CameraCaptureSession) {
                    if (closed || device !== d) return
                    session = s
                    try {
                        val b = d.createCaptureRequest(CameraDevice.TEMPLATE_RECORD)
                        b.addTarget(surface)
                        b.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO)
                        val fps = chars.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)
                        if (fps?.contains(Range(30, 30)) == true) b.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, Range(30, 30))
                        val stab = chars.get(CameraCharacteristics.CONTROL_AVAILABLE_VIDEO_STABILIZATION_MODES)
                        if (stab?.contains(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_ON) == true) {
                            b.set(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE, CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_ON)
                        }
                        applyZoom(b)
                        builder = b
                        s.setRepeatingRequest(b.build(), null, gl)
                    } catch (e: Exception) {
                        toast("Pratinjau video gagal: ${e.message}")
                    }
                }
                override fun onConfigureFailed(s: CameraCaptureSession) { toast("Sesi video tidak didukung lensa ini") }
            }
            d.createCaptureSession(SessionConfiguration(SessionConfiguration.SESSION_REGULAR, listOf(out), Executor { gl.post(it) }, cb))
        } catch (e: Exception) {
            toast("Sesi video gagal: ${e.message}")
        }
    }

    private fun closeCamera() {
        try { session?.close() } catch (_: Throwable) {}
        try { device?.close() } catch (_: Throwable) {}
        session = null
        device = null
        builder = null
    }

    // ---------------- rekaman ----------------

    /** Skala (x, y) dan geser (x, y) pada koordinat GL; FULL = tanpa potong. */
    @Volatile private var recordCrop = FULL

    /** Ukuran video = hanya bagian di dalam kotak pratinjau; sekaligus mengisi recordCrop. */
    private fun recordSize(): Size {
        recordCrop = FULL
        val box = Body.vfPx ?: return videoSize
        val tw = maxOf(width, height * 16 / 9).toFloat()
        val th = tw * 9f / 16f
        if (tw <= 0f) return videoSize
        val aspect = if (Body.x2d169) 16f / 9f else box.width() / box.height()
        val fw = (box.width() / tw).coerceAtMost(1f)
        // kelipatan 16 agar diterima encoder H.264
        val outW = (videoSize.width * fw).toInt() / 16 * 16
        val outH = (outW / aspect).toInt() / 16 * 16
        val cw = outW.toFloat() / videoSize.width
        val ch = (outH.toFloat() / videoSize.height).coerceAtMost(1f)
        val l = (box.centerX() - (width - tw) / 2f) / tw - cw / 2f
        val t = (box.centerY() - (height - th) / 2f) / th - ch / 2f
        recordCrop = floatArrayOf(1f / cw, 1f / ch, -(2f * l + cw - 1f) / cw, -(1f - 2f * t - ch) / ch)
        return Size(outW, outH)
    }

    private fun startRecording() {
        if (session == null || recorder != null) return
        try {
            val values = ContentValues().apply {
                put(MediaStore.Video.Media.DISPLAY_NAME, "FatiCam2_${System.currentTimeMillis()}.mp4")
                put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/FatiCam2")
                put(MediaStore.Video.Media.IS_PENDING, 1)
            }
            val u = act.contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values) ?: error("penyimpanan")
            uri = u
            val fd = act.contentResolver.openFileDescriptor(u, "rw") ?: error("berkas")
            file = fd
            val mic = act.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
            val big = videoSize.width > 1920   // bitrate mengikuti resolusi sensor
            @Suppress("DEPRECATION")
            val r = if (Build.VERSION.SDK_INT >= 31) MediaRecorder(act) else MediaRecorder()
            recorder = r
            if (mic) r.setAudioSource(MediaRecorder.AudioSource.CAMCORDER)
            r.setVideoSource(MediaRecorder.VideoSource.SURFACE)
            r.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            r.setOutputFile(fd.fileDescriptor)
            r.setVideoEncoder(MediaRecorder.VideoEncoder.H264)
            val out = recordSize()
            r.setVideoSize(out.width, out.height)
            r.setVideoFrameRate(30)
            r.setVideoEncodingBitRate(if (big) 45_000_000 else 16_000_000)
            if (mic) {
                r.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                r.setAudioSamplingRate(48000)
                r.setAudioEncodingBitRate(192_000)
            }
            r.prepare()
            encoderEgl = window(r.surface)
            r.start()
            recording = true
            post {
                startedAt = SystemClock.elapsedRealtime()
                tick.run()
            }
        } catch (e: Exception) {
            recording = false
            release(delete = true)
            toast("Gagal merekam: ${e.message}")
        }
    }

    private fun stopRecording() {
        if (!recording) return
        recording = false
        var ok = true
        try { recorder?.stop() } catch (_: Throwable) { ok = false }
        release(delete = !ok)
        toast(if (ok) "Video tersimpan di Movies/FatiCam2" else "Rekaman terlalu pendek")
        post { onState(false, "00:00") }
    }

    private fun release(delete: Boolean) {
        if (encoderEgl != EGL14.EGL_NO_SURFACE) {
            EGL14.eglMakeCurrent(egl, previewEgl, previewEgl, eglCtx)
            EGL14.eglDestroySurface(egl, encoderEgl)
            encoderEgl = EGL14.EGL_NO_SURFACE
        }
        try { recorder?.release() } catch (_: Throwable) {}
        recorder = null
        try { file?.close() } catch (_: Throwable) {}
        file = null
        uri?.let {
            if (delete) act.contentResolver.delete(it, null, null)
            else act.contentResolver.update(it, ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }, null, null)
        }
        uri = null
    }

    // ---------------- OpenGL ----------------

    private fun window(surface: Surface): EGLSurface {
        val s = EGL14.eglCreateWindowSurface(egl, eglCfg, surface, intArrayOf(EGL14.EGL_NONE), 0)
        check(s != null && s != EGL14.EGL_NO_SURFACE) { "EGL surface" }
        return s
    }

    private fun initGl(surface: Surface) {
        egl = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        val ver = IntArray(2)
        check(EGL14.eglInitialize(egl, ver, 0, ver, 1)) { "EGL" }
        val attrs = intArrayOf(
            EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8,
            EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
            0x3142 /* EGL_RECORDABLE_ANDROID */, 1,
            EGL14.EGL_NONE
        )
        val configs = arrayOfNulls<EGLConfig>(1)
        val count = IntArray(1)
        check(EGL14.eglChooseConfig(egl, attrs, 0, configs, 0, 1, count, 0) && count[0] > 0) { "EGL config" }
        eglCfg = configs[0]
        eglCtx = EGL14.eglCreateContext(egl, eglCfg, EGL14.EGL_NO_CONTEXT, intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0)
        previewEgl = window(surface)
        EGL14.eglMakeCurrent(egl, previewEgl, previewEgl, eglCtx)

        program = GLES20.glCreateProgram()
        GLES20.glAttachShader(program, shader(GLES20.GL_VERTEX_SHADER, VERTEX))
        GLES20.glAttachShader(program, shader(GLES20.GL_FRAGMENT_SHADER, FRAGMENT))
        GLES20.glLinkProgram(program)
        val linked = IntArray(1)
        GLES20.glGetProgramiv(program, GLES20.GL_LINK_STATUS, linked, 0)
        check(linked[0] != 0) { "shader" }

        val ids = IntArray(2)
        GLES20.glGenTextures(2, ids, 0)
        camTex = ids[0]
        lutTex = ids[1]
        params(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, camTex)
        params(GLES20.GL_TEXTURE_2D, lutTex)

        uploadLut()

        val st = SurfaceTexture(camTex)
        st.setOnFrameAvailableListener({ draw() }, gl)
        input = st
        inputSurface = Surface(st)
    }

    private fun uploadLut() {
        // LUT: jalankan filter foto pada gambar identitas, jadi warnanya sama dengan hasil foto
        val n = 32
        val px = IntArray(n * n * n)
        for (g in 0 until n) for (b in 0 until n) for (r in 0 until n) {
            px[g * n * n + b * n + r] = Color.rgb(r * 255 / (n - 1), g * 255 / (n - 1), b * 255 / (n - 1))
        }
        try { filter.processor()(px, 0, px.size) } catch (_: Throwable) { toast("Filter tidak bisa dipakai untuk video") }
        for (i in px.indices) px[i] = px[i] or 0xFF000000.toInt()
        val bmp = Bitmap.createBitmap(px, n * n, n, Bitmap.Config.ARGB_8888)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, lutTex)
        GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bmp, 0)
        bmp.recycle()
    }

    private fun params(target: Int, id: Int) {
        GLES20.glBindTexture(target, id)
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
    }

    private fun shader(type: Int, src: String): Int {
        val s = GLES20.glCreateShader(type)
        GLES20.glShaderSource(s, src)
        GLES20.glCompileShader(s)
        return s
    }

    private fun buffer(vararg v: Float): FloatBuffer =
        ByteBuffer.allocateDirect(v.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().apply { put(v); position(0) }

    private val quad = buffer(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f)
    private val uv = buffer(0f, 0f, 1f, 0f, 0f, 1f, 1f, 1f)
    private val texMatrix = FloatArray(16)
    private val rotMatrix = FloatArray(16)

    private fun draw() {
        val st = input ?: return
        if (egl == EGL14.EGL_NO_DISPLAY) return
        EGL14.eglMakeCurrent(egl, previewEgl, previewEgl, eglCtx)
        st.updateTexImage()
        st.getTransformMatrix(texMatrix)
        Matrix.setRotateM(rotMatrix, 0, rotation.toFloat(), 0f, 0f, 1f)
        render(previewEgl, FULL)
        if (recording && encoderEgl != EGL14.EGL_NO_SURFACE) {
            EGL14.eglMakeCurrent(egl, encoderEgl, encoderEgl, eglCtx)
            EGLExt.eglPresentationTimeANDROID(egl, encoderEgl, System.nanoTime())
            render(encoderEgl, recordCrop)
        }
    }

    private fun render(target: EGLSurface, crop: FloatArray) {
        val dim = IntArray(2)
        EGL14.eglQuerySurface(egl, target, EGL14.EGL_WIDTH, dim, 0)
        EGL14.eglQuerySurface(egl, target, EGL14.EGL_HEIGHT, dim, 1)
        GLES20.glViewport(0, 0, dim[0], dim[1])
        GLES20.glUseProgram(program)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, camTex)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE1)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, lutTex)
        GLES20.glUniform1i(GLES20.glGetUniformLocation(program, "cam"), 0)
        GLES20.glUniform1i(GLES20.glGetUniformLocation(program, "lut"), 1)
        GLES20.glUniformMatrix4fv(GLES20.glGetUniformLocation(program, "texM"), 1, false, texMatrix, 0)
        GLES20.glUniformMatrix4fv(GLES20.glGetUniformLocation(program, "rotM"), 1, false, rotMatrix, 0)
        GLES20.glUniform4fv(GLES20.glGetUniformLocation(program, "crop"), 1, crop, 0)
        val pos = GLES20.glGetAttribLocation(program, "pos")
        val tc = GLES20.glGetAttribLocation(program, "tc")
        GLES20.glEnableVertexAttribArray(pos)
        GLES20.glVertexAttribPointer(pos, 2, GLES20.GL_FLOAT, false, 0, quad)
        GLES20.glEnableVertexAttribArray(tc)
        GLES20.glVertexAttribPointer(tc, 2, GLES20.GL_FLOAT, false, 0, uv)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        EGL14.eglSwapBuffers(egl, target)
    }

    private fun releaseGl() {
        input?.setOnFrameAvailableListener(null)
        inputSurface?.release()
        input?.release()
        input = null
        if (egl != EGL14.EGL_NO_DISPLAY) {
            EGL14.eglMakeCurrent(egl, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
            if (previewEgl != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(egl, previewEgl)
            EGL14.eglDestroyContext(egl, eglCtx)
            EGL14.eglTerminate(egl)
            egl = EGL14.EGL_NO_DISPLAY
        }
        previewSurface?.release()
    }

    private companion object {
        val FULL = floatArrayOf(1f, 1f, 0f, 0f)
        const val VERTEX = """
            attribute vec4 pos;
            attribute vec4 tc;
            uniform mat4 texM;
            uniform mat4 rotM;
            uniform vec4 crop;
            varying vec2 v;
            void main() {
                vec4 p = rotM * pos;
                gl_Position = vec4(p.xy * crop.xy + crop.zw, p.zw);
                v = (texM * tc).xy;
            }
        """
        const val FRAGMENT = """
            #extension GL_OES_EGL_image_external : require
            precision mediump float;
            uniform samplerExternalOES cam;
            uniform sampler2D lut;
            varying vec2 v;
            void main() {
                vec3 c = clamp(texture2D(cam, v).rgb, 0.0, 1.0);
                float b = c.b * 31.0;
                float b0 = floor(b);
                float b1 = min(b0 + 1.0, 31.0);
                float x = c.r * 31.0 + 0.5;
                float y = (c.g * 31.0 + 0.5) / 32.0;
                vec3 lo = texture2D(lut, vec2((b0 * 32.0 + x) / 1024.0, y)).rgb;
                vec3 hi = texture2D(lut, vec2((b1 * 32.0 + x) / 1024.0, y)).rgb;
                gl_FragColor = vec4(mix(lo, hi, b - b0), 1.0);
            }
        """
    }
}
