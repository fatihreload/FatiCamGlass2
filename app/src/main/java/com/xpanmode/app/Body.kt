package com.xpanmode.app

/**
 * Thân máy đang mô phỏng: XPAN (khổ panorama 65:24) hoặc X2D II (khổ 4:3).
 * Cắt ảnh, khung ngắm, bố cục giao diện đều đọc từ đây để hai chế độ dùng chung toàn bộ chức năng chụp.
 */
object Body {
    @Volatile @JvmStatic var x2d = false
    /** Chế độ khung điện ảnh 16:9 trên X2D II (hai mép trên/dưới đen, không đổi vị trí icon). */
    @Volatile @JvmStatic var x2d169 = false

    /** Tỉ lệ rộng / cao của khung chụp khi cầm ngang. */
    @JvmStatic val ratio: Float get() = if (x2d) (if (x2d169) 16f / 9f else 4f / 3f) else 65f / 24f

    /** Kotak pratinjau sebagai pecahan (0..1) dari gambar layar penuh; null = seluruh gambar disimpan. */
    @Volatile @JvmStatic var vfCrop: android.graphics.RectF? = null
    /** Kotak pratinjau dalam piksel layar (untuk video). */
    @Volatile @JvmStatic var vfPx: android.graphics.RectF? = null
    /** true bila buffer JPEG terbalik 180° terhadap layar. */
    @Volatile @JvmStatic var vfFlip = false

    /**
     * Mengubah area potong (kiri, atas, lebar, tinggi pada buffer sensor) menjadi hanya bagian
     * yang terlihat di dalam kotak pratinjau. Hasil: [kiri, atas, lebar, tinggi].
     */
    @JvmStatic fun toViewfinder(left: Float, top: Float, w: Float, h: Float): FloatArray {
        val f = vfCrop ?: return floatArrayOf(left, top, w, h)
        val x = if (vfFlip) 1f - f.right else f.left
        val y = if (vfFlip) 1f - f.bottom else f.top
        return floatArrayOf(left + x * w, top + y * h, f.width() * w, f.height() * h)
    }

    /** Tên hiện trên nút menu. */
    @JvmStatic val name: String get() = if (x2d) "X2D II" else "XPAN"

    /** Tỉ lệ ghi trên chữ khắc, ghi chú. */
    @JvmStatic val ratioText: String get() = if (x2d) (if (x2d169) "16:9" else "4:3") else "65:24"
}
