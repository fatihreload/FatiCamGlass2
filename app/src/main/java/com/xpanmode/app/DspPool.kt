package com.xpanmode.app

import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.ThreadFactory
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.min
import kotlin.math.pow

/**
 * Nhóm luồng DSP cố định riêng cho chế độ Normal (LUNA.4I × GCam HDR+):
 * - Tách biệt hoàn toàn khỏi `ForkJoinPool.commonPool()` để không tranh chấp với Live Art, UI hay chụp liên tiếp.
 * - Hỗ trợ `parallelWorkers` truyền chỉ số `workerId` (0 until nWorkers) giúp tái sử dụng bộ đệm cục bộ (zero-allocation).
 * - Cung cấp bảng tra sẵn `SRGB_TO_LIN_256` và `LIN_TO_SRGB_4096` khởi tạo đúng 1 lần duy nhất.
 */
internal object DspPool {
    val maxWorkers: Int = Runtime.getRuntime().availableProcessors().coerceIn(2, 8)

    private val tidCounter = AtomicInteger(1)

    val executor: ExecutorService = Executors.newFixedThreadPool(maxWorkers, ThreadFactory { r ->
        Thread(r, "luna-dsp-${tidCounter.getAndIncrement()}").apply {
            isDaemon = true
            priority = Thread.NORM_PRIORITY
        }
    })

    /** Bảng chuyển sRGB 8-bit [0..255] sang tuyến tính [0f..1f]. */
    val SRGB_TO_LIN_256: FloatArray = FloatArray(256) { i ->
        val v = i / 255f
        if (v <= 0.04045f) v / 12.92f else ((v + 0.055f) / 1.055f).toDouble().pow(2.4).toFloat()
    }

    /** Bảng chuyển tuyến tính [0f..1f] (lượng tử 4096 mức) sang sRGB 8-bit [0f..255f]. */
    val LIN_TO_SRGB_4096: FloatArray = FloatArray(4096) { i ->
        val v = i / 4095f
        255f * (if (v <= 0.0031308f) 12.92f * v else 1.055f * v.toDouble().pow(1.0 / 2.4).toFloat() - 0.055f)
    }

    /**
     * Chạy `workers` tác vụ song song trên `DspPool` (luồng gọi cùng tham gia tác vụ cuối để giảm trễ wake-up).
     * Ném lại ngoại lệ đầu tiên nếu có worker lỗi.
     */
    inline fun parallelWorkers(workers: Int, crossinline body: (workerId: Int) -> Unit) {
        val n = workers.coerceIn(1, maxWorkers)
        if (n <= 1) {
            body(0)
            return
        }
        val err = AtomicReference<Throwable?>(null)
        val latch = CountDownLatch(n - 1)
        for (w in 0 until n - 1) {
            val wid = w
            executor.execute {
                try {
                    body(wid)
                } catch (t: Throwable) {
                    err.compareAndSet(null, t)
                } finally {
                    latch.countDown()
                }
            }
        }
        try {
            body(n - 1)
        } catch (t: Throwable) {
            err.compareAndSet(null, t)
        }
        var interrupted = false
        while (true) {
            try {
                latch.await()
                break
            } catch (_: InterruptedException) {
                interrupted = true
            }
        }
        if (interrupted) Thread.currentThread().interrupt()
        err.get()?.let { throw it }
    }

    /**
     * Chia đoạn `[0, count)` đều cho các worker trên `DspPool` (không cấp phát thêm đối tượng trung gian).
     */
    inline fun parallelRange(count: Int, maxThreads: Int = maxWorkers, crossinline body: (from: Int, to: Int, workerId: Int) -> Unit) {
        if (count <= 0) return
        val n = min(count, maxThreads.coerceIn(1, maxWorkers))
        if (n <= 1) {
            body(0, count, 0)
            return
        }
        val chunk = (count + n - 1) / n
        parallelWorkers(n) { wid ->
            val from = wid * chunk
            val to = min(count, from + chunk)
            if (from < to) body(from, to, wid)
        }
    }
}
