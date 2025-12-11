// TODO
/*

// AudioEffectsUtils.kt
// Класс для работы с аудио эффектами и эквалайзером

import kotlin.math.*

// Комплексное число
data class Complex(val real: Double, val imag: Double) {
    operator fun plus(other: Complex) = Complex(real + other.real, imag + other.imag)
    operator fun minus(other: Complex) = Complex(real - other.real, imag - other.imag)
    operator fun times(other: Complex) = Complex(
        real * other.real - imag * other.imag,
        real * other.imag + imag * other.real
    )
    operator fun times(scalar: Double) = Complex(real * scalar, imag * scalar)

    fun magnitude() = sqrt(real * real + imag * imag)
    fun phase() = atan2(imag, real)

    override fun toString() = when {
        imag >= 0 -> String.format("%.3f + %.3fi", real, imag)
        else -> String.format("%.3f - %.3fi", real, abs(imag))
    }
}

// Данные о настройках эквалайзера
data class EqualizerSettings(
    val bands: IntArray,
    val gainsDb: DoubleArray,
    val presetName: String = "Custom"
) {
    fun copy() = EqualizerSettings(bands.copyOf(), gainsDb.copyOf(), presetName)

    override fun toString(): String {
        val bandsStr = bands.zip(gainsDb).joinToString(", ") { (band, gain) ->
            "Band$band: ${String.format("%+.1f", gain)}dB"
        }
        return "EqualizerSettings(preset='$presetName', $bandsStr)"
    }
}

// Результат обработки аудио
data class AudioProcessingResult(
    val originalSignal: Array<Complex>,
    val processedSignal: Array<Complex>,
    val settings: EqualizerSettings,
    val originalSpectrum: Array<Complex>,
    val processedSpectrum: Array<Complex>
) {
    fun getOriginalAmplitudes() = originalSignal.map { it.real }.toDoubleArray()
    fun getProcessedAmplitudes() = processedSignal.map { it.real }.toDoubleArray()
    fun getAmplitudeChange() = getProcessedAmplitudes().maxOrNull()?.let { processed ->
        getOriginalAmplitudes().maxOrNull()?.let { original ->
            if (original != 0.0) (processed / original - 1) * 100 else 0.0
        }
    } ?: 0.0
}

// Основной класс для аудио эффектов
class AudioEffectsUtils {

    companion object {
        // Быстрое преобразование Фурье
        fun fft(x: Array<Complex>): Array<Complex> {
            val n = x.size
            if (n <= 1) return x

            val even = Array(n / 2) { x[it * 2] }
            val odd = Array(n / 2) { x[it * 2 + 1] }

            val evenFft = fft(even)
            val oddFft = fft(odd)

            val result = Array(n) { Complex(0.0, 0.0) }

            for (k in 0 until n / 2) {
                val t = Complex(cos(-2.0 * PI * k / n), sin(-2.0 * PI * k / n)) * oddFft[k]
                result[k] = evenFft[k] + t
                result[k + n / 2] = evenFft[k] - t
            }

            return result
        }

        // Обратное быстрое преобразование Фурье
        fun ifft(x: Array<Complex>): Array<Complex> {
            val n = x.size
            val conjugated = Array(n) { Complex(x[it].real, -x[it].imag) }
            val result = fft(conjugated)
            return Array(n) { Complex(result[it].real / n, -result[it].imag / n) }
        }

        // Генерация тестового сигнала
        fun generateTestSignal(n: Int, frequencies: DoubleArray = doubleArrayOf(1.0, 2.5, 4.0, 6.0, 7.5)): Array<Complex> {
            return Array(n) { i ->
                val t = i / 16.0
                var amplitude = 0.0

                frequencies.forEachIndexed { index, freq ->
                    val amp = 1.0 / (index + 1) // Уменьшающиеся амплитуды
                    amplitude += amp * sin(2 * PI * freq * t)
                }

                Complex(amplitude, 0.0)
            }
        }

        // Предустановленные настройки эквалайзера
        object Presets {
            fun rock() = EqualizerSettings(
                intArrayOf(0, 1, 2, 3, 4, 5, 6, 7),
                doubleArrayOf(6.0, 3.0, -2.0, -1.0, 4.0, 5.0, 3.0, 2.0),
                "Rock"
            )

            fun jazz() = EqualizerSettings(
                intArrayOf(0, 1, 2, 3, 4, 5, 6, 7),
                doubleArrayOf(2.0, 4.0, 3.0, 4.0, 1.0, -1.0, -2.0, -3.0),
                "Jazz"
            )

            fun electronic() = EqualizerSettings(
                intArrayOf(0, 1, 2, 3, 4, 5, 6, 7),
                doubleArrayOf(8.0, 5.0, -3.0, -2.0, 6.0, 7.0, 8.0, 6.0),
                "Electronic"
            )

            fun vocal() = EqualizerSettings(
                intArrayOf(0, 1, 2, 3, 4, 5, 6, 7),
                doubleArrayOf(-2.0, -1.0, 5.0, 6.0, 4.0, 2.0, -1.0, -2.0),
                "Vocal"
            )

            fun bass() = EqualizerSettings(
                intArrayOf(0, 1, 2, 3, 4, 5, 6, 7),
                doubleArrayOf(10.0, 6.0, 3.0, 0.0, -2.0, -3.0, -3.0, -3.0),
                "Bass Boost"
            )

            fun treble() = EqualizerSettings(
                intArrayOf(0, 1, 2, 3, 4, 5, 6, 7),
                doubleArrayOf(-3.0, -3.0, -2.0, 0.0, 3.0, 6.0, 8.0, 10.0),
                "Treble Boost"
            )

            fun flat() = EqualizerSettings(
                intArrayOf(0, 1, 2, 3, 4, 5, 6, 7),
                doubleArrayOf(0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0),
                "Flat"
            )
        }
    }

    private val totalBands = 8

    // Применить настройки эквалайзера к сигналу
    fun applyEqualizer(signal: Array<Complex>, settings: EqualizerSettings): AudioProcessingResult {
        val originalSpectrum = fft(signal)
        val processedSpectrum = originalSpectrum.copyOf()
        val n = signal.size

        // Применяем усиление к каждой полосе частот
        for (i in 0 until n / 2) {
            val band = (i * totalBands / (n / 2)).coerceIn(0, totalBands - 1)
            val bandIndex = settings.bands.indexOf(band)

            if (bandIndex != -1) {
                val gain = 10.0.pow(settings.gainsDb[bandIndex] / 20.0)
                processedSpectrum[i] = processedSpectrum[i] * gain

                // Симметричная обработка для отрицательных частот
                if (i > 0) {
                    processedSpectrum[n - i] = processedSpectrum[n - i] * gain
                }
            }
        }

        val processedSignal = ifft(processedSpectrum)

        return AudioProcessingResult(
            signal,
            processedSignal,
            settings,
            originalSpectrum,
            processedSpectrum
        )
    }

    // Применить пресет
    fun applyPreset(signal: Array<Complex>, presetName: String): AudioProcessingResult {
        val settings = when (presetName.lowercase()) {
            "rock" -> Presets.rock()
            "jazz" -> Presets.jazz()
            "electronic", "electro" -> Presets.electronic()
            "vocal" -> Presets.vocal()
            "bass" -> Presets.bass()
            "treble" -> Presets.treble()
            "flat" -> Presets.flat()
            else -> throw IllegalArgumentException("Unknown preset: $presetName")
        }

        return applyEqualizer(signal, settings)
    }

    // Создать кастомные настройки
    fun createCustomSettings(bands: IntArray, gainsDb: DoubleArray, name: String = "Custom"): EqualizerSettings {
        require(bands.size == gainsDb.size) { "Bands and gains arrays must have the same size" }
        require(bands.all { it in 0 until totalBands }) { "Band indices must be in range 0-${totalBands-1}" }

        return EqualizerSettings(bands, gainsDb, name)
    }

    // Модифицировать существующие настройки
    fun modifySettings(settings: EqualizerSettings, bandIndex: Int, newGainDb: Double): EqualizerSettings {
        require(bandIndex in settings.bands) { "Band $bandIndex not found in settings" }

        val newGains = settings.gainsDb.copyOf()
        val arrayIndex = settings.bands.indexOf(bandIndex)
        newGains[arrayIndex] = newGainDb

        return EqualizerSettings(settings.bands, newGains, settings.presetName + " (Modified)")
    }

    // Утилиты для анализа и вывода
    fun printSpectrum(name: String, spectrum: Array<Complex>) {
        println("\n$name:")
        val n = spectrum.size
        for (i in 0 until minOf(n/2, 8)) {
            val magnitude = spectrum[i].magnitude()
            val freqHz = i * 2.0
            println("%.0f Гц: Магнитуда = %.3f".format(freqHz, magnitude))
        }
    }

    fun printSettings(settings: EqualizerSettings) {
        println("\n=== ${settings.presetName} ===")
        settings.bands.zip(settings.gainsDb).forEach { (band, gain) ->
            val freqRange = "${band * 2}kHz-${(band + 1) * 2}kHz"
            val bar = "█".repeat((10.0.pow(gain / 20.0) * 10).toInt().coerceIn(0, 30))
            println("Полоса $band (%8s): %+5.1f дБ |%s".format(freqRange, gain, bar))
        }
    }

    fun printResult(result: AudioProcessingResult) {
        println("\n--- РЕЗУЛЬТАТ ОБРАБОТКИ ---")
        println("Пресет: ${result.settings.presetName}")
        println("Изменение амплитуды: %+.1f%%".format(result.getAmplitudeChange()))
        printSettings(result.settings)
        printSpectrum("Спектр после обработки", result.processedSpectrum)
    }

    fun visualizeSignal(name: String, signal: DoubleArray) {
        println("\n$name:")
        val width = 60
        val height = 15

        val min = signal.minOrNull() ?: -1.0
        val max = signal.maxOrNull() ?: 1.0
        val range = if (max != min) max - min else 1.0

        for (row in 0 until height) {
            val level = max - (row * range / (height - 1))
            print("%6.2f |".format(level))

            for (i in signal.indices) {
                val value = signal[i]
                val scaledIndex = (i * width / signal.size.toDouble()).toInt()

                if (scaledIndex < width) {
                    when {
                        abs(value - level) < range / (height * 2) -> print("*")
                        row == height / 2 -> print("-")
                        else -> print(" ")
                    }
                }
            }
            println()
        }

        print("       +")
        repeat(width) { print("-") }
        println()
    }
}

// Примеры использования
fun main() {
    println("🎵 === AUDIO EFFECTS UTILS - ДЕМОНСТРАЦИЯ === 🎵")

    val audioUtils = AudioEffectsUtils()
    val testSignal = AudioEffectsUtils.generateTestSignal(32)

    println("\n--- ИСХОДНЫЙ СИГНАЛ ---")
    audioUtils.visualizeSignal("Тестовый сигнал", testSignal.map { it.real }.toDoubleArray())
    audioUtils.printSpectrum("Исходный спектр", AudioEffectsUtils.fft(testSignal))

    // 1. Использование готовых пресетов
    println("\n" + "=".repeat(60))
    println("1. ГОТОВЫЕ ПРЕСЕТЫ")
    println("=".repeat(60))

    val presets = listOf("rock", "jazz", "electronic", "vocal", "bass", "treble", "flat")
    val results = mutableMapOf<String, AudioProcessingResult>()

    presets.forEach { preset ->
        try {
            val result = audioUtils.applyPreset(testSignal, preset)
            results[preset] = result
            audioUtils.printResult(result)
            audioUtils.visualizeSignal("Сигнал ($preset)", result.getProcessedAmplitudes())
        } catch (e: Exception) {
            println("Ошибка при применении пресета $preset: ${e.message}")
        }
    }

    // 2. Создание кастомных настроек
    println("\n" + "=".repeat(60))
    println("2. КАСТОМНЫЕ НАСТРОЙКИ")
    println("=".repeat(60))

    // Создаем настройки "V-образной" кривой (басы и высокие усилены, средние ослаблены)
    val vShapeSettings = audioUtils.createCustomSettings(
        intArrayOf(0, 1, 2, 3, 4, 5, 6, 7),
        doubleArrayOf(8.0, 4.0, -2.0, -4.0, -4.0, -2.0, 4.0, 8.0),
        "V-Shape"
    )

    val vShapeResult = audioUtils.applyEqualizer(testSignal, vShapeSettings)
    audioUtils.printResult(vShapeResult)
    audioUtils.visualizeSignal("V-Shape", vShapeResult.getProcessedAmplitudes())

    // 3. Модификация существующих настроек
    println("\n" + "=".repeat(60))
    println("3. МОДИФИКАЦИЯ НАСТРОЕК")
    println("=".repeat(60))

    // Берем джазовый пресет и усиливаем басы
    val jazzSettings = AudioEffectsUtils.Presets.jazz()
    val modifiedJazz = audioUtils.modifySettings(jazzSettings, 0, 8.0) // Усиливаем басы до 8 дБ
    val modifiedResult = audioUtils.applyEqualizer(testSignal, modifiedJazz)

    println("Исходные настройки:")
    audioUtils.printSettings(jazzSettings)

    println("\nМодифицированные настройки:")
    audioUtils.printResult(modifiedResult)
    audioUtils.visualizeSignal("Модифицированный джаз", modifiedResult.getProcessedAmplitudes())

    // 4. Сравнение пресетов
    println("\n" + "=".repeat(60))
    println("4. СРАВНЕНИЕ ПРЕСЕТОВ")
    println("=".repeat(60))

    println("Изменения амплитуды по сравнению с исходным сигналом:")
    results.forEach { (preset, result) ->
        println("%-12s: %+6.1f%%".format(preset.capitalize(), result.getAmplitudeChange()))
    }

    // 5. Демонстрация различных частотных диапазонов
    println("\n" + "=".repeat(60))
    println("5. ЧАСТОТНЫЕ ДИАПАЗОНЫ")
    println("=".repeat(60))

    // Создаем настройки только для одной полосы за раз
    val frequencyTests = listOf(
        "Только басы" to intArrayOf(0),
        "Только средние" to intArrayOf(3, 4),
        "Только высокие" to intArrayOf(6, 7)
    )

    frequencyTests.forEach { (name, bands) ->
        val allBands = IntArray(8) { it }
        val gains = DoubleArray(8) { if (it in bands) 10.0 else -20.0 } // Усиливаем нужные, сильно ослабляем остальные

        val settings = audioUtils.createCustomSettings(allBands, gains, name)
        val result = audioUtils.applyEqualizer(testSignal, settings)

        audioUtils.printResult(result)
        audioUtils.visualizeSignal(name, result.getProcessedAmplitudes())
    }

    // 6. Интерактивные примеры (можно изменять)
    println("\n" + "=".repeat(60))
    println("6. ИНТЕРАКТИВНЫЕ ПРИМЕРЫ - ИЗМЕНИТЕ ЭТИ ЗНАЧЕНИЯ!")
    println("=".repeat(60))

    // === ИЗМЕНИТЕ ЭТИ ПАРАМЕТРЫ ===
    val customBands = intArrayOf(0, 1, 2, 3, 4, 5, 6, 7)
    val customGains = doubleArrayOf(
        5.0,   // Полоса 0 (басы) - ИЗМЕНИТЕ ЭТО ЗНАЧЕНИЕ
        2.0,   // Полоса 1 - ИЗМЕНИТЕ ЭТО ЗНАЧЕНИЕ
        -1.0,  // Полоса 2 - ИЗМЕНИТЕ ЭТО ЗНАЧЕНИЕ
        0.0,   // Полоса 3 - ИЗМЕНИТЕ ЭТО ЗНАЧЕНИЕ
        0.0,   // Полоса 4 - ИЗМЕНИТЕ ЭТО ЗНАЧЕНИЕ
        -1.0,  // Полоса 5 - ИЗМЕНИТЕ ЭТО ЗНАЧЕНИЕ
        2.0,   // Полоса 6 - ИЗМЕНИТЕ ЭТО ЗНАЧЕНИЕ
        5.0    // Полоса 7 (высокие) - ИЗМЕНИТЕ ЭТО ЗНАЧЕНИЕ
    )
    // ===============================

    val myCustomSettings = audioUtils.createCustomSettings(customBands, customGains, "Мои настройки")
    val myResult = audioUtils.applyEqualizer(testSignal, myCustomSettings)

    println("💡 Измените значения в массиве customGains выше для экспериментов!")
    println("📊 Положительные значения = усиление, отрицательные = ослабление")

    audioUtils.printResult(myResult)
    audioUtils.visualizeSignal("Мои настройки", myResult.getProcessedAmplitudes())

    println("\n✅ Демонстрация завершена!")
    println("🔧 Измените параметры в разделе 6 для экспериментов с эквалайзером")
}

 */