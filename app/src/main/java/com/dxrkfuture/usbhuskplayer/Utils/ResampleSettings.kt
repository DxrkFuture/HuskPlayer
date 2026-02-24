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
            return ResampleSettings(
                sampleRateMap = mapOf(
                    context.getString(R.string.samplerate_low_441) to 0, // Исправлено: должно быть 0, а не 44100
                    context.getString(R.string.samplerate_441) to 0,
                    context.getString(R.string.samplerate_48) to 0,
                    context.getString(R.string.samplerate_882) to 0,
                    context.getString(R.string.samplerate_96) to 0,
                    context.getString(R.string.samplerate_1764) to 0,
                    context.getString(R.string.samplerate_192) to 0,
                    context.getString(R.string.samplerate_3528) to 0,
                    context.getString(R.string.samplerate_384) to 0
                ),
                bitDepthMap = mapOf(
                    context.getString(R.string.bitdepth_16) to 0,
                    context.getString(R.string.bitdepth_24) to 0,
                    context.getString(R.string.bitdepth_32) to 0
                ),
                formatMap = mapOf(
                    "S16_LE" to context.getString(R.string.samplerate_original),
                    "S24_LE" to "S24_3LE",
                    "S24_3LE" to context.getString(R.string.samplerate_original),
                    "S32_LE" to context.getString(R.string.samplerate_original)
                )
            )
        }
    }
}

object SampleRateConverter {
    // Статические методы, которые принимают контекст
    fun stringToValue(context: Context, str: String): Int {
        return when (str) {
            context.getString(R.string.original) -> 0
            context.getString(R.string.samplerate_original) -> 0
            context.getString(R.string.samplerate_441) -> 44100
            context.getString(R.string.samplerate_48) -> 48000
            context.getString(R.string.samplerate_882) -> 88200
            context.getString(R.string.samplerate_96) -> 96000
            context.getString(R.string.samplerate_1764) -> 176400
            context.getString(R.string.samplerate_192) -> 192000
            context.getString(R.string.samplerate_3528) -> 352800
            context.getString(R.string.samplerate_384) -> 384000
            else -> {
                // Если пришла строка вида "44.1 кГц" вместо ресурса, попробуем преобразовать
                when {
                    str.contains("44.1") -> 44100
                    str.contains("48") -> 48000
                    str.contains("88.2") -> 88200
                    str.contains("96") -> 96000
                    str.contains("176.4") -> 176400
                    str.contains("192") -> 192000
                    str.contains("352.8") -> 352800
                    str.contains("384") -> 384000
                    else -> 0
                }
            }
        }
    }

    fun valueToString(context: Context, value: Int): String {
        return when (value) {
            0 -> context.getString(R.string.original)
            44100 -> context.getString(R.string.samplerate_441)
            48000 -> context.getString(R.string.samplerate_48)
            88200 -> context.getString(R.string.samplerate_882)
            96000 -> context.getString(R.string.samplerate_96)
            176400 -> context.getString(R.string.samplerate_1764)
            192000 -> context.getString(R.string.samplerate_192)
            352800 -> context.getString(R.string.samplerate_3528)
            384000 -> context.getString(R.string.samplerate_384)
            else -> context.getString(R.string.original)
        }
    }
}

object BitDepthConverter {
    fun stringToValue(context: Context, str: String): Int {
        return when (str) {
            context.getString(R.string.original) -> 0
            context.getString(R.string.bitdepth_original) -> 0
            context.getString(R.string.bitdepth_16) -> 16
            context.getString(R.string.bitdepth_24) -> 24
            context.getString(R.string.bitdepth_32) -> 32
            else -> {
                when {
                    str.contains("16") -> 16
                    str.contains("24") -> 24
                    str.contains("32") -> 32
                    else -> 0
                }
            }
        }
    }

    fun valueToString(context: Context, value: Int): String {
        return when (value) {
            0 -> context.getString(R.string.original)
            16 -> context.getString(R.string.bitdepth_16)
            24 -> context.getString(R.string.bitdepth_24)
            32 -> context.getString(R.string.bitdepth_32)
            else -> context.getString(R.string.original)
        }
    }
}