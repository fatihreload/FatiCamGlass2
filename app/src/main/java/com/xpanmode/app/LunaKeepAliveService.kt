package com.xpanmode.app

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import org.json.JSONObject
import java.io.File

/**
 * Cấu hình đồng bộ liên tiến trình (`com.xpanmode.app` ↔ `:luna_fr`) qua tệp JSON nguyên tử,
 * tránh hoàn toàn lỗi cache cũ của `SharedPreferences` giữa nhiều tiến trình Android.
 */
data class LunaOverlayConfig(
    val enabled: Boolean = false,
    val autoZoom: Boolean = true,
    val smartGrip: Boolean = true,
    val keepAlive: Boolean = true,
    val shutterStyle: Int = 1,
    val shutterDot: Boolean = true,
    val offsetDp: Int = 0,
    val btnX: Float = -1f,
    val btnY: Float = -1f,
    val lang: Int = 0,
    val sound: Boolean = true,
    val respectSilent: Boolean = true,
    val geminiApiKey: String = ""
)

object LunaOverlayConfigStore {
    const val ACTION_CONFIG_UPDATED = "com.xpanmode.app.ACTION_LUNA_FR_CONFIG_UPDATED"
    private const val FILE_NAME = "luna_fr_on_device.json"
    private val ioLock = Any()

    private fun cfgFile(ctx: Context): File = File(ctx.applicationContext.filesDir, FILE_NAME)

    fun load(ctx: Context): LunaOverlayConfig = synchronized(ioLock) {
        val f = cfgFile(ctx)
        if (f.exists()) {
            try {
                val j = JSONObject(f.readText(Charsets.UTF_8))
                return LunaOverlayConfig(
                    enabled = j.optBoolean("enabled", false),
                    autoZoom = j.optBoolean("autoZoom", true),
                    smartGrip = j.optBoolean("smartGrip", true),
                    keepAlive = j.optBoolean("keepAlive", true),
                    shutterStyle = j.optInt("shutterStyle", 1).coerceIn(0, 5),
                    shutterDot = j.optBoolean("shutterDot", true),
                    offsetDp = j.optInt("offsetDp", 0).coerceIn(-48, 48),
                    btnX = j.optDouble("btnX", -1.0).toFloat(),
                    btnY = j.optDouble("btnY", -1.0).toFloat(),
                    lang = j.optInt("lang", 0),
                    sound = j.optBoolean("sound", true),
                    respectSilent = j.optBoolean("respectSilent", true),
                    geminiApiKey = j.optString("geminiApiKey", "")
                )
            } catch (_: Throwable) {}
        }
        val p = Prefs(ctx.applicationContext)
        return LunaOverlayConfig(
            enabled = p.lunaFrSystemOverlay,
            autoZoom = p.lunaOverlayAutoZoom,
            smartGrip = p.lunaOverlaySmartGrip,
            keepAlive = p.lunaKeepAccessibilityAlive,
            shutterStyle = p.lunaOverlayShutterStyle,
            shutterDot = p.lunaOverlayShutterDot,
            offsetDp = p.lunaOverlayOffsetDp,
            btnX = p.lunaOverlayBtnX,
            btnY = p.lunaOverlayBtnY,
            lang = p.lang,
            sound = p.sound,
            respectSilent = p.respectSilent,
            geminiApiKey = p.geminiApiKey
        )
    }

    private fun writeAtomic(ctx: Context, cfg: LunaOverlayConfig) = synchronized(ioLock) {
        try {
            val j = JSONObject().apply {
                put("enabled", cfg.enabled)
                put("autoZoom", cfg.autoZoom)
                put("smartGrip", cfg.smartGrip)
                put("keepAlive", cfg.keepAlive)
                put("shutterStyle", cfg.shutterStyle)
                put("shutterDot", cfg.shutterDot)
                put("offsetDp", cfg.offsetDp)
                put("btnX", cfg.btnX.toDouble())
                put("btnY", cfg.btnY.toDouble())
                put("lang", cfg.lang)
                put("sound", cfg.sound)
                put("respectSilent", cfg.respectSilent)
                put("geminiApiKey", cfg.geminiApiKey)
            }
            val dst = cfgFile(ctx)
            val tmp = File(dst.parentFile, "$FILE_NAME.tmp")
            tmp.writeText(j.toString(), Charsets.UTF_8)
            if (!tmp.renameTo(dst)) {
                dst.writeText(j.toString(), Charsets.UTF_8)
                try { tmp.delete() } catch (_: Throwable) {}
            }
        } catch (_: Throwable) {}
    }

    /**
     * Đồng bộ cấu hình từ `Prefs` (tiến trình chính) sang tệp chia sẻ cho `:luna_fr`,
     * đồng thời bật/tắt dịch vụ giữ Trợ năng và gửi tín hiệu cập nhật tức thì.
     */
    fun syncFromPrefs(ctx: Context, pushBtnPos: Boolean = false) {
        val appCtx = ctx.applicationContext
        val p = Prefs(appCtx)
        val existing = if (!pushBtnPos && cfgFile(appCtx).exists()) load(appCtx) else null
        val cfg = LunaOverlayConfig(
            enabled = p.lunaFrSystemOverlay,
            autoZoom = p.lunaOverlayAutoZoom,
            smartGrip = p.lunaOverlaySmartGrip,
            keepAlive = p.lunaKeepAccessibilityAlive,
            shutterStyle = p.lunaOverlayShutterStyle,
            shutterDot = p.lunaOverlayShutterDot,
            offsetDp = p.lunaOverlayOffsetDp,
            btnX = if (pushBtnPos || existing == null) p.lunaOverlayBtnX else existing.btnX,
            btnY = if (pushBtnPos || existing == null) p.lunaOverlayBtnY else existing.btnY,
            lang = p.lang,
            sound = p.sound,
            respectSilent = p.respectSilent,
            geminiApiKey = p.geminiApiKey
        )
        writeAtomic(appCtx, cfg)
        notifyServiceProcess(appCtx, cfg)
    }

    /** Lưu vị trí nút nổi khi người dùng kéo thả bên trong tiến trình `:luna_fr`. */
    fun saveButtonPosition(ctx: Context, btnX: Float, btnY: Float) {
        val appCtx = ctx.applicationContext
        val cur = load(appCtx)
        writeAtomic(appCtx, cur.copy(btnX = btnX, btnY = btnY))
    }

    fun notifyServiceProcess(ctx: Context, cfg: LunaOverlayConfig = load(ctx)) {
        val appCtx = ctx.applicationContext
        try {
            val bc = Intent(ACTION_CONFIG_UPDATED).setPackage(appCtx.packageName)
            appCtx.sendBroadcast(bc)
        } catch (_: Throwable) {}
        LunaKeepAliveService.sync(appCtx, cfg)
    }
}

/**
 * Dịch vụ nền im lặng (`ForegroundService` loại `specialUse`) chạy trong **cùng tiến trình riêng `:luna_fr`**
 * với `LunaCameraAccessibilityService`:
 * - Nâng mức ưu tiên tiến trình `:luna_fr` lên mức Foreground (`oom_score_adj ≈ 200`), tách hoàn toàn khỏi tiến trình
 *   giao diện chính `MainActivity`, nên khi người dùng xóa đa nhiệm `FatiCam2` trên Xiaomi / HyperOS,
 *   tiến trình `:luna_fr` và dịch vụ Trợ năng không bị hệ thống tắt theo.
 * - `START_STICKY` + `stopWithTask="false"` + tự khởi động lại nhẹ trong `onTaskRemoved()` và sau khi khởi động lại máy (`LunaBootReceiver`).
 */
class LunaKeepAliveService : Service() {

    companion object {
        private const val CHANNEL_ID = "luna_fr_on_device_guard"
        private const val NOTIF_ID = 14081
        const val ACTION_START = "com.xpanmode.app.ACTION_LUNA_KEEP_ALIVE_START"

        fun sync(ctx: Context, cfg: LunaOverlayConfig = LunaOverlayConfigStore.load(ctx)) {
            val appCtx = ctx.applicationContext
            val svcIntent = Intent(appCtx, LunaKeepAliveService::class.java).setAction(ACTION_START)
            if (cfg.enabled && cfg.keepAlive) {
                try {
                    appCtx.startForegroundService(svcIntent)
                } catch (_: Throwable) {}
            } else {
                try {
                    appCtx.stopService(svcIntent)
                } catch (_: Throwable) {}
            }
        }
    }

    private var foregroundStarted = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureForeground()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        ensureForeground()
        val cfg = LunaOverlayConfigStore.load(this)
        I18n.init(cfg.lang)
        LunaCameraAccessibilityService.instance?.onConfigUpdated()
        if (!cfg.enabled || !cfg.keepAlive) {
            stopForegroundCompat()
            stopSelf()
            return START_NOT_STICKY
        }
        return START_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        val cfg = LunaOverlayConfigStore.load(this)
        if (cfg.enabled && cfg.keepAlive) {
            scheduleGentleRestart()
        }
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        stopForegroundCompat()
        super.onDestroy()
    }

    private fun scheduleGentleRestart() {
        try {
            val am = getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
            val i = Intent(this, LunaKeepAliveService::class.java).setAction(ACTION_START)
            val piFlags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            val pi = PendingIntent.getForegroundService(this, NOTIF_ID, i, piFlags)
            am.set(AlarmManager.ELAPSED_REALTIME, SystemClock.elapsedRealtime() + 1200L, pi)
        } catch (_: Throwable) {}
    }

    private fun ensureForeground() {
        if (foregroundStarted) return
        try {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val ch = NotificationChannel(
                CHANNEL_ID,
                "Luna.FR on device",
                NotificationManager.IMPORTANCE_MIN
            ).apply {
                description = tr("Giữ dịch vụ Trợ năng Luna.FR on device hoạt động ổn định trên máy ảnh mặc định.")
                setShowBadge(false)
                setSound(null, null)
                enableVibration(false)
                enableLights(false)
                lockscreenVisibility = Notification.VISIBILITY_SECRET
            }
            nm.createNotificationChannel(ch)

            val openIntent = Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            val pi = PendingIntent.getActivity(
                this, 0, openIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            val notif = Notification.Builder(this, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_stat_luna)
                .setContentTitle("Luna.FR on device")
                .setContentText(tr("Đang giữ Trợ năng hoạt động cho máy ảnh mặc định"))
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setCategory(Notification.CATEGORY_SERVICE)
                .setContentIntent(pi)
                .build()

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            } else {
                startForeground(NOTIF_ID, notif)
            }
            foregroundStarted = true
        } catch (_: Throwable) {}
    }

    private fun stopForegroundCompat() {
        if (!foregroundStarted) return
        foregroundStarted = false
        try {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } catch (_: Throwable) {}
    }
}

/**
 * Tự động đánh thức tiến trình `:luna_fr` sau khi khởi động lại máy (khi bật Tự khởi chạy / Autostart)
 * hoặc sau khi cập nhật phiên bản mới của FatiCam2
 */
class LunaBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action == Intent.ACTION_BOOT_COMPLETED ||
            action == Intent.ACTION_MY_PACKAGE_REPLACED ||
            action == "android.intent.action.QUICKBOOT_POWERON" ||
            action == "com.htc.intent.action.QUICKBOOT_POWERON"
        ) {
            val cfg = LunaOverlayConfigStore.load(context)
            if (cfg.enabled && cfg.keepAlive) {
                LunaKeepAliveService.sync(context, cfg)
            }
        }
    }
}
