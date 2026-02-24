package com.dxrkfuture.usbhuskplayer.Utils

import java.io.File

// Расширения для File
fun File.nameWithoutExtension(): String {
    val name = this.name
    val lastDot = name.lastIndexOf('.')
    return if (lastDot > 0) name.substring(0, lastDot) else name
}

// Вспомогательная функция для создания корректных путей
fun sanitizeFilePath(path: String): String {
    return path.replace("//", "/")
}