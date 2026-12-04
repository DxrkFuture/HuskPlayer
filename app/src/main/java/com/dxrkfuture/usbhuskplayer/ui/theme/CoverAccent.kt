package com.dxrkfuture.usbhuskplayer.ui.theme

import android.graphics.Bitmap
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.core.graphics.ColorUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class CoverPalette(
    val accent: Color = HuskWarmGold,
    val primaryBg: Color = Color(0xFF241D15),
    val secondaryBg: Color = Color(0xFF13151C)
)

val LocalDynamicAccent = compositionLocalOf { HuskWarmGold }

/**
 * Extracts a soft, eye-friendly accent color (HSL saturation <= 0.45, lightness <= 0.65)
 * and two deep ambient background colors from album artwork.
 */
suspend fun extractCoverPalette(bitmap: Bitmap?): CoverPalette = withContext(Dispatchers.Default) {
    if (bitmap == null) return@withContext CoverPalette()
    try {
        val w = 32
        val h = 32
        val scaled = Bitmap.createScaledBitmap(bitmap, w, h, true)
        val pixels = IntArray(w * h)
        scaled.getPixels(pixels, 0, w, 0, 0, w, h)
        if (scaled != bitmap) scaled.recycle()

        val hsv = FloatArray(3)
        val bucketWeights = FloatArray(12)
        val bucketR = FloatArray(12)
        val bucketG = FloatArray(12)
        val bucketB = FloatArray(12)
        var totalColorful = 0

        for (px in pixels) {
            val r = android.graphics.Color.red(px)
            val g = android.graphics.Color.green(px)
            val b = android.graphics.Color.blue(px)
            android.graphics.Color.RGBToHSV(r, g, b, hsv)
            val sat = hsv[1]
            val valB = hsv[2]
            if (valB < 0.12f || sat < 0.14f) continue

            val bucket = ((hsv[0] / 30f).toInt()).coerceIn(0, 11)
            val weight = sat * sat * (0.35f + 0.65f * valB)
            bucketWeights[bucket] += weight
            bucketR[bucket] += r * weight
            bucketG[bucket] += g * weight
            bucketB[bucket] += b * weight
            totalColorful++
        }

        if (totalColorful == 0) return@withContext CoverPalette()

        val rankedBuckets = (0 until 12)
            .filter { bucketWeights[it] > 0f }
            .sortedByDescending { bucketWeights[it] }

        if (rankedBuckets.isEmpty()) return@withContext CoverPalette()

        fun bucketColorHsl(
            idx: Int,
            satRange: ClosedFloatingPointRange<Float>,
            lightRange: ClosedFloatingPointRange<Float>
        ): Color {
            val wt = bucketWeights[idx]
            val avgR = (bucketR[idx] / wt).toInt().coerceIn(0, 255)
            val avgG = (bucketG[idx] / wt).toInt().coerceIn(0, 255)
            val avgB = (bucketB[idx] / wt).toInt().coerceIn(0, 255)
            val hsl = FloatArray(3)
            ColorUtils.RGBToHSL(avgR, avgG, avgB, hsl)
            hsl[1] = hsl[1].coerceIn(satRange.start, satRange.endInclusive)
            hsl[2] = hsl[2].coerceIn(lightRange.start, lightRange.endInclusive)
            return Color(ColorUtils.HSLToColor(hsl))
        }

        val topIdx = rankedBuckets[0]
        val secIdx = rankedBuckets.drop(1).firstOrNull { candidate ->
            val diff = kotlin.math.abs(candidate - topIdx)
            val circular = minOf(diff, 12 - diff)
            circular >= 2
        } ?: rankedBuckets.getOrElse(1) { topIdx }

        // Strictly capped: saturation <= 0.45f, lightness <= 0.65f
        val accent = bucketColorHsl(topIdx, 0.22f..0.45f, 0.48f..0.65f)
        val primaryBg = bucketColorHsl(topIdx, 0.24f..0.45f, 0.22f..0.38f)
        val secondaryBg = bucketColorHsl(secIdx, 0.20f..0.42f, 0.14f..0.26f)

        CoverPalette(
            accent = accent,
            primaryBg = primaryBg,
            secondaryBg = secondaryBg
        )
    } catch (_: Exception) {
        CoverPalette()
    }
}
