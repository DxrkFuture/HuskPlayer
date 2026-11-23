package com.dxrkfuture.usbhuskplayer

import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.dxrkfuture.usbhuskplayer.Utils.AutoEqEntryEntity
import com.dxrkfuture.usbhuskplayer.Utils.AutoEqRepository
import com.dxrkfuture.usbhuskplayer.Utils.DspManager
import com.dxrkfuture.usbhuskplayer.Utils.DspUiState
import com.dxrkfuture.usbhuskplayer.Utils.EqBandDto
import com.dxrkfuture.usbhuskplayer.Utils.FreqPointDto
import com.dxrkfuture.usbhuskplayer.ui.theme.SignalDspBlue
import com.dxrkfuture.usbhuskplayer.ui.theme.SignalResampleAmber
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min

private enum class AutoEqTargetMode { HARMAN_TARGET, OTHER_HEADPHONES }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AutoEqScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val dspState by DspManager.state.collectAsState()
    val bottomPadding = LocalBottomContentPadding.current

    val eqEnabled = dspState.settings.eqEnabled
    val bands = dspState.activeBands
    val preampDb = dspState.settings.preampDb
    val profiles = dspState.profiles
    val activeProfile = dspState.activeProfile

    var targetMode by remember { mutableStateOf(AutoEqTargetMode.OTHER_HEADPHONES) }
    var myHeadphone by remember { mutableStateOf<AutoEqEntryEntity?>(null) }
    var targetHeadphone by remember { mutableStateOf<AutoEqEntryEntity?>(null) }

    var originalCurve by remember { mutableStateOf<List<FreqPointDto>>(emptyList()) }
    var targetCurve by remember { mutableStateOf<List<FreqPointDto>>(emptyList()) }

    var isLoadingIndex by remember { mutableStateOf(false) }
    var isComputing by remember { mutableStateOf(false) }
    var indexCount by remember { mutableIntStateOf(0) }
    var errorText by remember { mutableStateOf<String?>(null) }

    var pickerForTarget by remember { mutableStateOf<Boolean?>(null) } // false = мои, true = целевые
    var showProfilesMenu by remember { mutableStateOf(false) }
    var showSaveDialog by remember { mutableStateOf(false) }
    var showImportTextDialog by remember { mutableStateOf(false) }

    // Восстанавливаем графики из сохранённого профиля при открытии (работает и офлайн)
    LaunchedEffect(activeProfile?.id) {
        if (activeProfile != null) {
            val orig = DspManager.curveFromJson(activeProfile.originalCurveJson)
            val targ = DspManager.curveFromJson(activeProfile.targetCurveJson)
            if (orig.isNotEmpty()) originalCurve = orig
            if (targ.isNotEmpty()) targetCurve = targ
        }
    }

    // Подгружаем индекс AutoEQ при первом заходе
    LaunchedEffect(Unit) {
        try {
            isLoadingIndex = true
            indexCount = AutoEqRepository.ensureIndexLoaded(context, forceRefresh = false)
        } catch (e: Exception) {
            errorText = "Не удалось загрузить базу AutoEQ: ${e.message}"
        } finally {
            isLoadingIndex = false
        }
    }

    // Пересчёт будущей АЧХ на лету (оригинал + текущие биквад-фильтры)
    val predictedCurve = remember(originalCurve, bands) {
        if (originalCurve.isNotEmpty()) {
            originalCurve.map { pt ->
                val eqDb = AutoEqRepository.computeCascadeMagnitudeDb(bands, pt.freq, 48000.0)
                FreqPointDto(pt.freq, pt.db + eqDb)
            }
        } else {
            val sampleFreqs = AutoEqRepository.resampleCurveLog(
                listOf(FreqPointDto(20f, 0f), FreqPointDto(20000f, 0f)), 90
            )
            sampleFreqs.map { pt ->
                val eqDb = AutoEqRepository.computeCascadeMagnitudeDb(bands, pt.freq, 48000.0)
                FreqPointDto(pt.freq, eqDb)
            }
        }
    }

    fun runAutoEqMatch() {
        val mine = myHeadphone
        if (mine == null) {
            errorText = "Сначала выберите ваши наушники"
            return
        }
        if (targetMode == AutoEqTargetMode.OTHER_HEADPHONES && targetHeadphone == null) {
            errorText = "Выберите целевые наушники или переключитесь на цель AutoEQ"
            return
        }

        scope.launch {
            isComputing = true
            errorText = null
            try {
                val res = withContext(Dispatchers.Default) {
                    val mineData = AutoEqRepository.fetchMeasurement(context, mine)
                    if (targetMode == AutoEqTargetMode.HARMAN_TARGET) {
                        AutoEqRepository.computeToAutoEqTarget(mineData)
                    } else {
                        val targData = AutoEqRepository.fetchMeasurement(context, targetHeadphone!!)
                        AutoEqRepository.computeHeadphoneToHeadphone(mineData, targData)
                    }
                }
                originalCurve = res.originalCurve
                targetCurve = res.targetCurve

                val autoName = if (targetMode == AutoEqTargetMode.HARMAN_TARGET) {
                    "${mine.name} (AutoEQ)"
                } else {
                    "${mine.name} → ${targetHeadphone!!.name}"
                }

                DspManager.applyBandsLive(
                    context = context,
                    bands = res.bands,
                    preampDb = res.preampDb,
                    profileName = autoName,
                    enableEq = true
                )
                Toast.makeText(context, "АЧХ применена: $autoName", Toast.LENGTH_SHORT).show()
            } catch (e: Exception) {
                errorText = "Ошибка загрузки пресета: ${e.message}"
            } finally {
                isComputing = false
            }
        }
    }

    Scaffold(
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            TopAppBar(
                windowInsets = WindowInsets(0, 0, 0, 0),
                title = { Text("AutoEQ и Эквалайзер") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, "Назад")
                    }
                },
                actions = {
                    IconButton(onClick = { showSaveDialog = true }) {
                        Icon(Icons.Default.Save, "Сохранить профиль")
                    }
                    Switch(
                        checked = eqEnabled,
                        onCheckedChange = { en ->
                            DspManager.updateSettings(context) { it.copy(eqEnabled = en) }
                        },
                        modifier = Modifier.padding(end = 8.dp)
                    )
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background
                )
            )
        },
        containerColor = MaterialTheme.colorScheme.background
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = 16.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Spacer(Modifier.height(2.dp))

            // ── Панель сохранённых профилей ──
            Card(
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainerLow
                ),
                elevation = CardDefaults.cardElevation(0.dp)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { showProfilesMenu = true }
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        Icons.Default.Bookmarks,
                        null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(20.dp)
                    )
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            "Активный профиль",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            activeProfile?.name ?: "Ручная настройка (не сохранён)",
                            style = MaterialTheme.typography.bodyLarge,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Text(
                        "${profiles.size}",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Icon(Icons.Default.ArrowDropDown, null)

                    DropdownMenu(
                        expanded = showProfilesMenu,
                        onDismissRequest = { showProfilesMenu = false },
                        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh
                    ) {
                        if (profiles.isEmpty()) {
                            DropdownMenuItem(
                                text = { Text("Нет сохранённых профилей") },
                                onClick = { showProfilesMenu = false }
                            )
                        } else {
                            profiles.forEach { prof ->
                                DropdownMenuItem(
                                    text = {
                                        Text(
                                            prof.name,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    },
                                    leadingIcon = if (prof.id == activeProfile?.id) {
                                        {
                                            Icon(
                                                Icons.Default.Check,
                                                null,
                                                tint = MaterialTheme.colorScheme.primary
                                            )
                                        }
                                    } else null,
                                    trailingIcon = {
                                        IconButton(
                                            onClick = {
                                                scope.launch {
                                                    DspManager.deleteProfile(context, prof.id)
                                                }
                                            },
                                            modifier = Modifier.size(28.dp)
                                        ) {
                                            Icon(
                                                Icons.Default.Delete,
                                                "Удалить",
                                                modifier = Modifier.size(16.dp),
                                                tint = MaterialTheme.colorScheme.error
                                            )
                                        }
                                    },
                                    onClick = {
                                        showProfilesMenu = false
                                        scope.launch {
                                            DspManager.selectProfile(context, prof)
                                        }
                                    }
                                )
                            }
                        }
                    }
                }
            }

            // ── График двух АЧХ ──
            FrequencyResponseCard(
                originalCurve = originalCurve,
                targetCurve = targetCurve,
                predictedCurve = predictedCurve,
                preampDb = preampDb
            )

            // ── Блок AutoEQ (сервер jaakkopasanen/AutoEq) ──
            Card(
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainerLow
                ),
                elevation = CardDefaults.cardElevation(0.dp)
            ) {
                Column(
                    Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            "Подбор AutoEQ",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.weight(1f)
                        )
                        if (isLoadingIndex) {
                            CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                        } else {
                            Text(
                                if (indexCount > 0) "База: $indexCount мод." else "Офлайн",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            IconButton(
                                onClick = {
                                    scope.launch {
                                        isLoadingIndex = true
                                        errorText = null
                                        try {
                                            indexCount = AutoEqRepository.ensureIndexLoaded(
                                                context,
                                                forceRefresh = true
                                            )
                                            Toast.makeText(
                                                context,
                                                "База обновлена: $indexCount моделей",
                                                Toast.LENGTH_SHORT
                                            ).show()
                                        } catch (e: Exception) {
                                            errorText = "Ошибка обновления: ${e.message}"
                                        } finally {
                                            isLoadingIndex = false
                                        }
                                    }
                                },
                                modifier = Modifier.size(30.dp)
                            ) {
                                Icon(Icons.Default.Refresh, "Обновить базу", Modifier.size(18.dp))
                            }
                        }
                    }

                    // Переключатель режима AutoEQ
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        FilterChip(
                            selected = targetMode == AutoEqTargetMode.OTHER_HEADPHONES,
                            onClick = { targetMode = AutoEqTargetMode.OTHER_HEADPHONES },
                            label = { Text("Наушники B") },
                            leadingIcon = if (targetMode == AutoEqTargetMode.OTHER_HEADPHONES) {
                                { Icon(Icons.Default.Check, null, Modifier.size(16.dp)) }
                            } else null
                        )
                        FilterChip(
                            selected = targetMode == AutoEqTargetMode.HARMAN_TARGET,
                            onClick = { targetMode = AutoEqTargetMode.HARMAN_TARGET },
                            label = { Text("Цель AutoEQ") },
                            leadingIcon = if (targetMode == AutoEqTargetMode.HARMAN_TARGET) {
                                { Icon(Icons.Default.Check, null, Modifier.size(16.dp)) }
                            } else null
                        )
                    }

                    // Выбор моих наушников
                    HeadphoneSelectorField(
                        label = "Мои наушники (A)",
                        selected = myHeadphone,
                        placeholder = "Нажмите для поиска модели...",
                        onClick = { pickerForTarget = false }
                    )

                    // Выбор желаемых наушников (если режим OTHER_HEADPHONES)
                    if (targetMode == AutoEqTargetMode.OTHER_HEADPHONES) {
                        HeadphoneSelectorField(
                            label = "Хочу услышать как (B)",
                            selected = targetHeadphone,
                            placeholder = "Выберите целевые наушники...",
                            onClick = { pickerForTarget = true }
                        )
                    }

                    errorText?.let { err ->
                        Text(
                            err,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error
                        )
                    }

                    Button(
                        onClick = { runAutoEqMatch() },
                        enabled = !isComputing && myHeadphone != null,
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        if (isComputing) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp,
                                color = MaterialTheme.colorScheme.onPrimary
                            )
                            Spacer(Modifier.width(8.dp))
                            Text("Загрузка и расчёт АЧХ...")
                        } else {
                            Icon(Icons.Default.AutoAwesome, null, Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text("Подобрать и применить")
                        }
                    }
                }
            }

            // ── Горизонтальный эквалайзер (слева направо с вертикальными фейдерами) ──
            Card(
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainerLow
                ),
                elevation = CardDefaults.cardElevation(0.dp)
            ) {
                Column(
                    Modifier.padding(vertical = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            "Полосы (${bands.size})",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(onClick = { showImportTextDialog = true }) {
                            Text("Импорт .txt")
                        }
                        TextButton(onClick = {
                            originalCurve = emptyList()
                            targetCurve = emptyList()
                            DspManager.applyBandsLive(
                                context = context,
                                bands = DspUiState.default10Bands(),
                                preampDb = 0f,
                                profileName = "Сброшенный",
                                enableEq = eqEnabled
                            )
                        }) {
                            Text("В ноль")
                        }
                    }

                    LazyRow(
                        contentPadding = PaddingValues(horizontal = 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        itemsIndexed(
                            items = bands,
                            key = { idx, b -> "${idx}_${b.frequency}" }
                        ) { index, band ->
                            EqBandColumn(
                                band = band,
                                onGainChange = { newGain ->
                                    val updated = bands.toMutableList()
                                    updated[index] = band.copy(gainDb = newGain)
                                    DspManager.applyBandsLive(
                                        context = context,
                                        bands = updated,
                                        enableEq = true
                                    )
                                },
                                onResetBand = {
                                    val updated = bands.toMutableList()
                                    updated[index] = band.copy(gainDb = 0f)
                                    DspManager.applyBandsLive(
                                        context = context,
                                        bands = updated,
                                        enableEq = true
                                    )
                                }
                            )
                        }
                    }

                    Text(
                        "Тяни полосу вверх/вниз · Листай влево/вправо · Двойной тап — сброс",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 16.dp)
                    )
                }
            }

            Spacer(Modifier.height(bottomPadding))
        }
    }

    // Диалог поиска наушников из базы AutoEQ
    pickerForTarget?.let { isTarget ->
        HeadphonePickerDialog(
            title = if (isTarget) "Целевые наушники (B)" else "Мои наушники (A)",
            onDismiss = { pickerForTarget = null },
            onSelect = { entry ->
                if (isTarget) targetHeadphone = entry else myHeadphone = entry
                pickerForTarget = null
            }
        )
    }

    // Диалог сохранения профиля
    if (showSaveDialog) {
        SaveEqProfileDialog(
            defaultName = activeProfile?.name ?: buildString {
                val a = myHeadphone?.name
                val b = targetHeadphone?.name
                when {
                    a != null && targetMode == AutoEqTargetMode.OTHER_HEADPHONES && b != null ->
                        append("$a → $b")
                    a != null -> append("$a (AutoEQ)")
                    else -> append("Мой профиль")
                }
            },
            onDismiss = { showSaveDialog = false },
            onSave = { name, overwrite ->
                showSaveDialog = false
                scope.launch {
                    DspManager.saveProfile(
                        context = context,
                        name = name,
                        bands = bands,
                        preampDb = preampDb,
                        sourceHeadphone = myHeadphone?.name ?: activeProfile?.sourceHeadphone,
                        targetHeadphone = if (targetMode == AutoEqTargetMode.OTHER_HEADPHONES) {
                            targetHeadphone?.name ?: activeProfile?.targetHeadphone
                        } else "AutoEQ Target",
                        originalCurve = originalCurve,
                        targetCurve = targetCurve,
                        overwriteId = if (overwrite) activeProfile?.id else null
                    )
                    Toast.makeText(context, "Профиль «$name» сохранён", Toast.LENGTH_SHORT).show()
                }
            },
            canOverwrite = activeProfile != null
        )
    }

    // Диалог импорта ParametricEQ.txt вручную (для офлайна)
    if (showImportTextDialog) {
        ImportParametricEqDialog(
            onDismiss = { showImportTextDialog = false },
            onImport = { rawText ->
                val (impPreamp, impBands) = AutoEqRepository.parseParametricEq(rawText)
                if (impBands.isEmpty()) {
                    Toast.makeText(
                        context,
                        "Не найдено фильтров формата AutoEQ",
                        Toast.LENGTH_SHORT
                    ).show()
                } else {
                    originalCurve = emptyList()
                    targetCurve = emptyList()
                    DspManager.applyBandsLive(
                        context = context,
                        bands = impBands,
                        preampDb = impPreamp,
                        profileName = "Импорт AutoEQ",
                        enableEq = true
                    )
                    showImportTextDialog = false
                    Toast.makeText(
                        context,
                        "Загружено полос: ${impBands.size}",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
        )
    }
}

// ─── Вертикальная полоса эквалайзера (для LazyRow слева направо) ──────────────

@Composable
private fun EqBandColumn(
    band: EqBandDto,
    onGainChange: (Float) -> Unit,
    onResetBand: () -> Unit
) {
    val freqLabel = if (band.frequency >= 1000f) {
        val k = band.frequency / 1000f
        if (k % 1f == 0f) "${k.toInt()}k" else String.format(Locale.US, "%.1fk", k)
    } else {
        "${band.frequency.toInt()}"
    }
    val typeTag = when (band.type) {
        1    -> "LSC"
        2    -> "HSC"
        else -> "PK"
    }
    val isModified = abs(band.gainDb) > 0.05f

    Column(
        modifier = Modifier
            .width(56.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(
                if (isModified) MaterialTheme.colorScheme.surfaceContainerHigh
                else Color.Transparent
            )
            .padding(vertical = 8.dp, horizontal = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            text = String.format(Locale.US, "%+.1f", band.gainDb),
            style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
            fontWeight = if (isModified) FontWeight.Bold else FontWeight.Normal,
            color = if (isModified) MaterialTheme.colorScheme.primary
            else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier
                .clip(RoundedCornerShape(6.dp))
                .clickable { onResetBand() }
                .padding(horizontal = 4.dp, vertical = 2.dp)
        )

        Spacer(Modifier.height(6.dp))

        VerticalEqFader(
            value = band.gainDb,
            minVal = -12f,
            maxVal = 12f,
            onValueChange = onGainChange,
            onDoubleTapReset = onResetBand,
            modifier = Modifier
                .width(42.dp)
                .height(176.dp)
        )

        Spacer(Modifier.height(6.dp))

        Text(
            text = freqLabel,
            style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurface
        )
        Text(
            text = "$typeTag ${String.format(Locale.US, "%.1f", band.q)}",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1
        )
    }
}

@Composable
private fun VerticalEqFader(
    value: Float,
    minVal: Float,
    maxVal: Float,
    onValueChange: (Float) -> Unit,
    onDoubleTapReset: () -> Unit,
    modifier: Modifier = Modifier
) {
    val currentValue by rememberUpdatedState(value)
    val currentOnChange by rememberUpdatedState(onValueChange)
    val currentOnReset by rememberUpdatedState(onDoubleTapReset)

    val trackBg = MaterialTheme.colorScheme.surfaceContainerHighest
    val zeroTickColor = MaterialTheme.colorScheme.outline
    val activeColor = MaterialTheme.colorScheme.primary
    val thumbBorder = MaterialTheme.colorScheme.surface

    var internalValue by remember { mutableFloatStateOf(value) }
    var isDragging by remember { mutableStateOf(false) }
    val displayValue = if (isDragging) internalValue else value

    Canvas(
        modifier = modifier
            .pointerInput(Unit) {
                detectTapGestures(
                    onDoubleTap = { currentOnReset() }
                )
            }
            .pointerInput(Unit) {
                detectVerticalDragGestures(
                    onDragStart = {
                        isDragging = true
                        internalValue = currentValue
                    },
                    onDragEnd = { isDragging = false },
                    onDragCancel = { isDragging = false },
                    onVerticalDrag = { change, dragAmount ->
                        change.consume()
                        val padPx = 12.dp.toPx()
                        val usableH = (size.height - 2f * padPx).coerceAtLeast(1f)
                        val deltaVal = -(dragAmount / usableH) * (maxVal - minVal)
                        val next = (internalValue + deltaVal).coerceIn(minVal, maxVal)
                        internalValue = next
                        val snapped = if (abs(next) < 0.2f) 0f else ((next * 10f).toInt() / 10f)
                        currentOnChange(snapped)
                    }
                )
            }
    ) {
        val cx = size.width / 2f
        val pad = 12.dp.toPx()
        val topY = pad
        val botY = size.height - pad
        val span = (botY - topY).coerceAtLeast(1f)
        val zeroY = topY + span * (maxVal / (maxVal - minVal))

        val norm = ((displayValue - minVal) / (maxVal - minVal)).coerceIn(0f, 1f)
        val thumbY = botY - norm * span

        // Центральная риска 0 дБ
        drawLine(
            color = zeroTickColor,
            start = Offset(cx - 12.dp.toPx(), zeroY),
            end = Offset(cx + 12.dp.toPx(), zeroY),
            strokeWidth = 1.5.dp.toPx(),
            cap = StrokeCap.Round
        )

        // Фон дорожки
        drawLine(
            color = trackBg,
            start = Offset(cx, topY),
            end = Offset(cx, botY),
            strokeWidth = 5.dp.toPx(),
            cap = StrokeCap.Round
        )

        // Активная полоса от 0 дБ к ползунку
        drawLine(
            color = activeColor.copy(alpha = 0.75f),
            start = Offset(cx, zeroY),
            end = Offset(cx, thumbY),
            strokeWidth = 5.dp.toPx(),
            cap = StrokeCap.Round
        )

        // Ползунок
        drawCircle(
            color = thumbBorder,
            radius = 10.dp.toPx(),
            center = Offset(cx, thumbY)
        )
        drawCircle(
            color = activeColor,
            radius = 8.dp.toPx(),
            center = Offset(cx, thumbY)
        )
    }
}

@Composable
private fun ImportParametricEqDialog(
    onDismiss: () -> Unit,
    onImport: (String) -> Unit
) {
    val context = LocalContext.current
    var text by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Импорт ParametricEQ.txt") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "Вставьте содержимое файла ParametricEQ.txt (формат AutoEQ / EqualizerAPO):",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    placeholder = { Text("Preamp: -5.2 dB\nFilter 1: ON PK Fc 105 Hz Gain 4.0 dB Q 0.7") },
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 120.dp, max = 220.dp),
                    shape = RoundedCornerShape(12.dp)
                )
                TextButton(
                    onClick = {
                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        val clip = cm.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString()
                        if (!clip.isNullOrBlank()) {
                            text = clip
                        } else {
                            Toast.makeText(context, "Буфер обмена пуст", Toast.LENGTH_SHORT).show()
                        }
                    }
                ) {
                    Text("Вставить из буфера обмена")
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onImport(text) },
                enabled = text.isNotBlank()
            ) {
                Text("Применить")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Отмена") }
        }
    )
}

// ─── График двух АЧХ (20 Гц – 20 кГц, логарифмическая ось X) ─────────────────

@Composable
private fun FrequencyResponseCard(
    originalCurve: List<FreqPointDto>,
    targetCurve: List<FreqPointDto>,
    predictedCurve: List<FreqPointDto>,
    preampDb: Float
) {
    val allPoints = originalCurve + targetCurve + predictedCurve
    val minDbRaw = allPoints.minOfOrNull { it.db } ?: -12f
    val maxDbRaw = allPoints.maxOfOrNull { it.db } ?: 12f
    val minDb = min(-12f, kotlin.math.floor((minDbRaw - 2f) / 3f) * 3f)
    val maxDb = max(12f, kotlin.math.ceil((maxDbRaw + 2f) / 3f) * 3f)

    val gridColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)
    val zeroLineColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f)
    val origColor = SignalResampleAmber
    val targetRefColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f)
    val futureColor = SignalDspBlue

    Card(
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow
        ),
        elevation = CardDefaults.cardElevation(0.dp)
    ) {
        Column(Modifier.padding(14.dp)) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    "Амплитудно-частотная характеристика",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f)
                )
                Text(
                    String.format(Locale.US, "Preamp %+.1f дБ", preampDb),
                    style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            Spacer(Modifier.height(10.dp))

            Row(
                Modifier
                    .fillMaxWidth()
                    .height(190.dp)
            ) {
                // Ось Y (дБ)
                Column(
                    modifier = Modifier
                        .fillMaxHeight()
                        .padding(end = 6.dp),
                    verticalArrangement = Arrangement.SpaceBetween,
                    horizontalAlignment = Alignment.End
                ) {
                    Text(
                        "${maxDb.toInt()} дБ",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        "0",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        "${minDb.toInt()} дБ",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                Canvas(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .clip(RoundedCornerShape(10.dp))
                        .background(MaterialTheme.colorScheme.surfaceContainer)
                ) {
                    val w = size.width
                    val h = size.height
                    val logMin = ln(20f)
                    val logMax = ln(20000f)
                    val dbSpan = max(1f, maxDb - minDb)

                    fun xForFreq(f: Float): Float {
                        val clamped = f.coerceIn(20f, 20000f)
                        return w * ((ln(clamped) - logMin) / (logMax - logMin))
                    }

                    fun yForDb(db: Float): Float {
                        val norm = (db - minDb) / dbSpan
                        return h - (norm.coerceIn(0f, 1f) * h)
                    }

                    val freqLines = floatArrayOf(20f, 50f, 100f, 200f, 500f, 1000f, 2000f, 5000f, 10000f, 20000f)
                    for (f in freqLines) {
                        val x = xForFreq(f)
                        drawLine(gridColor, Offset(x, 0f), Offset(x, h), strokeWidth = 1f)
                    }

                    val yZero = yForDb(0f)
                    drawLine(zeroLineColor, Offset(0f, yZero), Offset(w, yZero), strokeWidth = 1.5f)
                    for (dbStep in listOf(-12f, -6f, 6f, 12f)) {
                        if (dbStep > minDb && dbStep < maxDb) {
                            val y = yForDb(dbStep)
                            drawLine(gridColor, Offset(0f, y), Offset(w, y), strokeWidth = 1f)
                        }
                    }

                    fun buildPath(pts: List<FreqPointDto>): Path {
                        val path = Path()
                        pts.forEachIndexed { idx, p ->
                            val x = xForFreq(p.freq)
                            val y = yForDb(p.db)
                            if (idx == 0) path.moveTo(x, y) else path.lineTo(x, y)
                        }
                        return path
                    }

                    // 1. Целевая эталонная кривая (тонкий пунктир)
                    if (targetCurve.size >= 2) {
                        drawPath(
                            path = buildPath(targetCurve),
                            color = targetRefColor,
                            style = Stroke(
                                width = 2f,
                                pathEffect = PathEffect.dashPathEffect(floatArrayOf(6f, 6f), 0f)
                            )
                        )
                    }

                    // 2. Оригинальная АЧХ наушников пользователя
                    if (originalCurve.size >= 2) {
                        drawPath(
                            path = buildPath(originalCurve),
                            color = origColor,
                            style = Stroke(
                                width = 3.2f,
                                cap = StrokeCap.Round,
                                pathEffect = PathEffect.dashPathEffect(floatArrayOf(12f, 8f), 0f)
                            )
                        )
                    }

                    // 3. Будущая АЧХ (после обработки EQ) + мягкая заливка
                    if (predictedCurve.size >= 2) {
                        val p = buildPath(predictedCurve)
                        val fillPath = Path().apply {
                            addPath(p)
                            lineTo(xForFreq(predictedCurve.last().freq), yZero)
                            lineTo(xForFreq(predictedCurve.first().freq), yZero)
                            close()
                        }
                        drawPath(
                            path = fillPath,
                            brush = Brush.verticalGradient(
                                listOf(
                                    futureColor.copy(alpha = 0.28f),
                                    futureColor.copy(alpha = 0.02f)
                                )
                            )
                        )
                        drawPath(
                            path = p,
                            color = futureColor,
                            style = Stroke(width = 4.2f, cap = StrokeCap.Round)
                        )
                    }
                }
            }

            // Подписи частот
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 34.dp, top = 4.dp),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                listOf("20", "100", "500", "1k", "5k", "20k").forEach { lbl ->
                    Text(
                        lbl,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            Spacer(Modifier.height(10.dp))

            // Легенда
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (originalCurve.isNotEmpty()) {
                    LegendDot(color = origColor, text = "Оригинал (ваши)")
                }
                LegendDot(
                    color = futureColor,
                    text = if (originalCurve.isNotEmpty()) "После EQ (будущая)" else "Кривая EQ"
                )
                if (targetCurve.isNotEmpty()) {
                    LegendDot(color = targetRefColor, text = "Цель")
                }
            }
        }
    }
}

@Composable
private fun LegendDot(color: Color, text: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier
                .size(10.dp)
                .clip(RoundedCornerShape(3.dp))
                .background(color)
        )
        Spacer(Modifier.width(6.dp))
        Text(
            text,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun HeadphoneSelectorField(
    label: String,
    selected: AutoEqEntryEntity?,
    placeholder: String,
    onClick: () -> Unit
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                Icons.Default.Headphones,
                null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(20.dp)
            )
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    label,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    text = selected?.let { "${it.name} (${it.source})" } ?: placeholder,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = if (selected != null) FontWeight.Medium else FontWeight.Normal,
                    color = if (selected != null) MaterialTheme.colorScheme.onSurface
                    else MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Icon(
                Icons.Default.Search,
                null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(18.dp)
            )
        }
    }
}

@Composable
private fun HeadphonePickerDialog(
    title: String,
    onDismiss: () -> Unit,
    onSelect: (AutoEqEntryEntity) -> Unit
) {
    val context = LocalContext.current
    var query by remember { mutableStateOf("") }
    var results by remember { mutableStateOf<List<AutoEqEntryEntity>>(emptyList()) }

    LaunchedEffect(query) {
        delay(120)
        results = AutoEqRepository.searchHeadphones(context, query)
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Card(
            modifier = Modifier
                .fillMaxWidth(0.92f)
                .fillMaxHeight(0.78f),
            shape = RoundedCornerShape(20.dp),
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surfaceContainerHigh
            )
        ) {
            Column(Modifier.fillMaxSize().padding(16.dp)) {
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        title,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.weight(1f)
                    )
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Default.Close, "Закрыть")
                    }
                }

                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = { Text("Поиск (напр. HD 600, AirPods, Moondrop)") },
                    leadingIcon = { Icon(Icons.Default.Search, null) },
                    trailingIcon = {
                        if (query.isNotEmpty()) {
                            IconButton(onClick = { query = "" }) {
                                Icon(Icons.Default.Clear, "Очистить")
                            }
                        }
                    },
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth()
                )

                Spacer(Modifier.height(10.dp))

                LazyColumn(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    items(results, key = { it.path }) { item ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .clickable { onSelect(item) }
                                .padding(horizontal = 10.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(
                                    item.name,
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.Medium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    "${item.source} · ${item.formFactor}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SaveEqProfileDialog(
    defaultName: String,
    canOverwrite: Boolean,
    onDismiss: () -> Unit,
    onSave: (name: String, overwrite: Boolean) -> Unit
) {
    var name by remember { mutableStateOf(defaultName) }
    var overwrite by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Сохранить профиль EQ") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Название профиля") },
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth()
                )
                if (canOverwrite) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { overwrite = !overwrite }
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Checkbox(checked = overwrite, onCheckedChange = { overwrite = it })
                        Spacer(Modifier.width(6.dp))
                        Text("Перезаписать текущий профиль")
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onSave(name, overwrite) },
                enabled = name.isNotBlank()
            ) {
                Text("Сохранить")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Отмена") }
        }
    )
}