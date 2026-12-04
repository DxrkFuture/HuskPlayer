package com.dxrkfuture.usbhuskplayer.Utils

import android.content.Context
import com.dxrkfuture.usbhuskplayer.R

data class ResampleSettings(
    val sampleRateMap: Map<String, Int>,
    val bitDepthMap: Map<String, Int>,
    val formatMap: Map<String, String>
) {
    companion object {
        fun getDefault(context: Context): ResampleSettings {
            val ctx = AppLanguageManager.localizedContext(context)
            return ResampleSettings(
                sampleRateMap = mapOf(
                    ctx.getString(R.string.resample_low_441) to 0,
                    ctx.getString(R.string.resample_441) to 0,
                    ctx.getString(R.string.resample_48) to 0,
                    ctx.getString(R.string.resample_882) to 0,
                    ctx.getString(R.string.resample_96) to 0,
                    ctx.getString(R.string.resample_1764) to 0,
                    ctx.getString(R.string.resample_192) to 0,
                    ctx.getString(R.string.resample_3528) to 0,
                    ctx.getString(R.string.resample_384) to 0
                ),
                bitDepthMap = mapOf(
                    ctx.getString(R.string.bitdepth_16) to 0,
                    ctx.getString(R.string.bitdepth_24) to 0,
                    ctx.getString(R.string.bitdepth_32) to 0
                ),
                formatMap = mapOf(
                    "S16_LE" to ctx.getString(R.string.resample_original),
                    "S24_LE" to "S24_3LE",
                    "S24_3LE" to ctx.getString(R.string.resample_original),
                    "S32_LE" to ctx.getString(R.string.resample_original)
                )
            )
        }

        fun localizeSampleRateKey(context: Context, key: String): String = when {
            key.contains("44.1") && (key.contains("Менее", ignoreCase = true) || key.contains("Less", ignoreCase = true)) ->
                context.getString(R.string.resample_low_441)
            key.contains("44.1") -> context.getString(R.string.resample_441)
            key.contains("48") -> context.getString(R.string.resample_48)
            key.contains("88.2") -> context.getString(R.string.resample_882)
            key.contains("96") -> context.getString(R.string.resample_96)
            key.contains("176.4") -> context.getString(R.string.resample_1764)
            key.contains("192") -> context.getString(R.string.resample_192)
            key.contains("352.8") -> context.getString(R.string.resample_3528)
            key.contains("384") -> context.getString(R.string.resample_384)
            else -> key
        }

        fun localizeBitDepthKey(context: Context, key: String): String = when {
            key.contains("16") -> context.getString(R.string.bitdepth_16)
            key.contains("24") -> context.getString(R.string.bitdepth_24)
            key.contains("32") -> context.getString(R.string.bitdepth_32)
            else -> key
        }

        fun isOriginalValue(value: String): Boolean =
            value == "0" ||
                value.equals("Original", ignoreCase = true) ||
                value.equals("Оригинал", ignoreCase = true)
    }
}
