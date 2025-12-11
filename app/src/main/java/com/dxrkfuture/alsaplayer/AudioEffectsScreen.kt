// TODO
/*

Готово! Создал полноценный класс `AudioEffectsUtils.kt` для работы с аудио эффектами. 🎵

## 🎛️ Основные возможности класса:

### **1. Структуры данных:**
- `Complex` - комплексные числа для БПФ
- `EqualizerSettings` - настройки эквалайзера
- `AudioProcessingResult` - результат обработки

### **2. Готовые пресеты:**
```kotlin
AudioEffectsUtils.Presets.rock()        // 🎸 Рок
AudioEffectsUtils.Presets.jazz()        // 🎷 Джаз
AudioEffectsUtils.Presets.electronic()  // 🔊 Электроника
AudioEffectsUtils.Presets.vocal()       // 🎤 Вокал
AudioEffectsUtils.Presets.bass()        // 🔊 Усиление басов
AudioEffectsUtils.Presets.treble()      // ✨ Усиление высоких
```

### **3. Методы класса:**

```kotlin
// Применить пресет
val result = audioUtils.applyPreset(signal, "rock")

// Создать кастомные настройки
val settings = audioUtils.createCustomSettings(
    intArrayOf(0, 1, 2, 3, 4, 5, 6, 7),
    doubleArrayOf(6.0, 3.0, -2.0, -1.0, 4.0, 5.0, 3.0, 2.0),
    "Мой пресет"
)

// Модифицировать существующие настройки
val modified = audioUtils.modifySettings(settings, bandIndex = 0, newGainDb = 10.0)

// Применить настройки
val result = audioUtils.applyEqualizer(signal, settings)
```

### **4. Визуализация и анализ:**
```kotlin
audioUtils.printResult(result)           // Полная информация
audioUtils.printSettings(settings)      // Настройки эквалайзера
audioUtils.printSpectrum(name, spectrum) // Спектральный анализ
audioUtils.visualizeSignal(name, signal) // ASCII визуализация
```

## 🔧 Как использовать:

### **Быстрый старт:**
```kotlin
val audioUtils = AudioEffectsUtils()
val signal = AudioEffectsUtils.generateTestSignal(32)
val result = audioUtils.applyPreset(signal, "rock")
audioUtils.printResult(result)
```

### **Кастомизация (измените эти значения!):**
```kotlin
val customGains = doubleArrayOf(
    5.0,   // Басы - ИЗМЕНИТЕ!
    2.0,   // Низкие средние - ИЗМЕНИТЕ!
    -1.0,  // Средние - ИЗМЕНИТЕ!
    0.0,   // Высокие средние - ИЗМЕНИТЕ!
    // ... и т.д.
)
```

## 📊 Что показывает демонстрация:

1. **Готовые пресеты** - все 7 встроенных настроек
2. **Кастомные настройки** - создание V-образной кривой
3. **Модификация** - изменение джазового пресета
4. **Сравнение** - изменения амплитуды по пресетам
5. **Частотные диапазоны** - изолированное воздействие на басы/средние/высокие
6. **Интерактивные примеры** - место для ваших экспериментов!

 */