package com.dxrkfuture.alsaplayer.Utils

data class ResampleSettings(
    val sampleRateMap: Map<String, String> = mapOf(
        "Менее 44.1 кГц" to "44.1 кГц",
        "44.1 кГц" to "Оригинал",
        "48 кГц" to "Оригинал",
        "88.2 кГц" to "Оригинал",
        "96 кГц" to "Оригинал",
        "176.4 кГц" to "Оригинал",
        "192 кГц" to "Оригинал",
        "352.8 кГц" to "Оригинал",
        "384 кГц" to "Оригинал"
    ),
    val bitDepthMap: Map<String, String> = mapOf(
        "16 бит" to "Оригинал",
        "24 бит" to "Оригинал",
        "32 бит" to "Оригинал"
    ),
    val formatMap: Map<String, String> = mapOf(
        "S16_LE" to "Оригинал",
        "S24_LE" to "S24_3LE",
        "S24_3LE" to "Оригинал",
        "S32_LE" to "Оригинал"
    )
)