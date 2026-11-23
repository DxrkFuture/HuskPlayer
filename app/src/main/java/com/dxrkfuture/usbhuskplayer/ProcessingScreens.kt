package com.dxrkfuture.usbhuskplayer

import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dxrkfuture.usbhuskplayer.Utils.*
import com.dxrkfuture.usbhuskplayer.ui.theme.SignalBitPerfectGreen
import com.dxrkfuture.usbhuskplayer.ui.theme.SignalDspBlue
import com.dxrkfuture.usbhuskplayer.ui.theme.SignalResampleAmber
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ProcessingScreen(
    onNavigateAutoEq: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val bottomPadding = LocalBottomContentPadding.current

    val activeRoute by DspChainManager.activeRoute.collectAsState()
    val selectedRoute by DspChainManager.selectedRoute.collectAsState()
    val chainState by DspChainManager.chainState.collectAsState()
    val presets by DspChainManager.presets.collectAsState()

    var eqProfiles by remember { mutableStateOf<List<EqProfileEntity>>(emptyList()) }
    var expandedNodeId by remember { mutableStateOf<Long?>(null) }
    var showAddSheet by remember { mutableStateOf(false) }
    var showPresetsSheet by remember { mutableStateOf(false) }
    var showSavePresetDialog by remember { mutableStateOf(false) }

    // Обновляем список EQ-профилей и переприменяем цепочку при входе/возврате с AutoEqScreen
    LaunchedEffect(Unit) {
        DspChainManager.initialize(context)
        eqProfiles = withContext(Dispatchers.IO) {
            AppDatabase.getDatabase(context).eqProfileDao().getAll()
        }
        DspChainManager.reapplyActiveRoute(context)
    }

    val isBitPerfect = !chainState.masterEnabled || chainState.nodes.none { it.enabled }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
    ) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                start = 16.dp,
                top = 10.dp,
                end = 16.dp,
                bottom = bottomPadding + 78.dp
            ),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            // ── 1. Профили устройств ─────────────────────────────────────────
            item {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    SectionHeader("Профиль устройства")
                    LazyRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        items(AudioRouteType.entries) { route ->
                            val isSelected = route == selectedRoute
                            val isLive = route == activeRoute
                            FilterChip(
                                selected = isSelected,
                                onClick = {
                                    scope.launch {
                                        expandedNodeId = null
                                        DspChainManager.selectRouteForEditing(context, route)
                                    }
                                },
                                label = { Text(route.label) },
                                leadingIcon = {
                                    Icon(
                                        imageVector = when (route) {
                                            AudioRouteType.USB_DAC -> Icons.Default.Usb
                                            AudioRouteType.SPEAKER -> Icons.Default.Speaker
                                            AudioRouteType.BLUETOOTH -> Icons.Default.Bluetooth
                                            AudioRouteType.WIRED -> Icons.Default.Headphones
                                        },
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp)
                                    )
                                },
                                trailingIcon = if (isLive) {
                                    {
                                        Box(
                                            Modifier
                                                .size(8.dp)
                                                .clip(CircleShape)
                                                .background(SignalBitPerfectGreen)
                                        )
                                    }
                                } else null
                            )
                        }
                    }
                }
            }

            // ── 2. Статус-плашка + Мастер-тумблер + AutoEQ ───────────────────
            item {
                val accent = if (isBitPerfect) SignalBitPerfectGreen else SignalDspBlue
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = accent.copy(alpha = 0.12f),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(
                                modifier = Modifier
                                    .size(10.dp)
                                    .clip(CircleShape)
                                    .background(accent)
                            )
                            Spacer(Modifier.width(10.dp))
                            Column(Modifier.weight(1f)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        text = if (isBitPerfect) "Bit-Perfect Bypass"
                                        else "DSP Цепочка активна",
                                        style = MaterialTheme.typography.titleMedium,
                                        fontWeight = FontWeight.SemiBold,
                                        color = accent
                                    )
                                    if (selectedRoute == activeRoute) {
                                        Spacer(Modifier.width(8.dp))
                                        Surface(
                                            shape = RoundedCornerShape(6.dp),
                                            color = SignalBitPerfectGreen.copy(alpha = 0.18f)
                                        ) {
                                            Text(
                                                "СЕЙЧАС",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = SignalBitPerfectGreen,
                                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp)
                                            )
                                        }
                                    }
                                }
                                Text(
                                    text = if (isBitPerfect) {
                                        "${selectedRoute.label} · Без вмешательства в сигнал"
                                    } else {
                                        "${selectedRoute.label} · Активно модулей: ${chainState.nodes.count { it.enabled }} из ${chainState.nodes.size}"
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Switch(
                                checked = chainState.masterEnabled,
                                onCheckedChange = { enabled ->
                                    scope.launch { DspChainManager.setMasterEnabled(context, enabled) }
                                }
                            )
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            FilledTonalButton(
                                onClick = onNavigateAutoEq,
                                modifier = Modifier.weight(1f),
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                shape = RoundedCornerShape(10.dp)
                            ) {
                                Icon(Icons.Default.Headphones, null, Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("База AutoEQ", maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            if (chainState.nodes.isNotEmpty()) {
                                OutlinedButton(
                                    onClick = {
                                        scope.launch {
                                            DspChainManager.updateCurrentChain(context) {
                                                it.copy(activePresetId = -1L, nodes = emptyList())
                                            }
                                            Toast.makeText(context, "Цепочка очищена (Bit-Perfect)", Toast.LENGTH_SHORT).show()
                                        }
                                    },
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                    shape = RoundedCornerShape(10.dp)
                                ) {
                                    Icon(Icons.Default.CleaningServices, null, Modifier.size(16.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text("Очистить")
                                }
                            }
                        }
                    }
                }
            }

            // ── 3. Пресеты (выбор / сохранение / менеджер) ───────────────────
            item {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        SectionHeader("Пресеты", Modifier.weight(1f))
                        TextButton(
                            onClick = { showSavePresetDialog = true },
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)
                        ) {
                            Icon(Icons.Default.Save, null, Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Сохранить")
                        }
                        TextButton(
                            onClick = { showPresetsSheet = true },
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)
                        ) {
                            Icon(Icons.Default.Bookmarks, null, Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Все (${presets.size})")
                        }
                    }

                    val orderedPresets = remember(presets, selectedRoute) {
                        presets.sortedWith(
                            compareByDescending<DspChainPresetEntity> { it.targetRouteKey == selectedRoute.key }
                                .thenByDescending { it.targetRouteKey.isEmpty() }
                                .thenByDescending { it.updatedAt }
                        )
                    }

                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(orderedPresets, key = { it.id }) { preset ->
                            val isApplied = chainState.activePresetId == preset.id
                            val isRecommended = preset.targetRouteKey == selectedRoute.key
                            FilterChip(
                                selected = isApplied,
                                onClick = {
                                    scope.launch {
                                        DspChainManager.applyPresetToSelectedRoute(context, preset)
                                        Toast.makeText(
                                            context,
                                            "Загружен пресет «${preset.name}»",
                                            Toast.LENGTH_SHORT
                                        ).show()
                                    }
                                },
                                label = {
                                    Text(
                                        preset.name,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                },
                                leadingIcon = when {
                                    isApplied -> {
                                        { Icon(Icons.Default.Check, null, Modifier.size(16.dp)) }
                                    }
                                    isRecommended -> {
                                        {
                                            Icon(
                                                Icons.Default.Star,
                                                null,
                                                Modifier.size(15.dp),
                                                tint = SignalResampleAmber
                                            )
                                        }
                                    }
                                    else -> null
                                }
                            )
                        }
                    }
                }
            }

            // ── 4. Заголовок цепочки ─────────────────────────────────────────
            item {
                SectionHeader("Цепочка обработки (сверху вниз)")
            }

            // ── 5. Модули цепочки ────────────────────────────────────────────
            if (chainState.nodes.isEmpty()) {
                item {
                    Card(
                        shape = RoundedCornerShape(16.dp),
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.surfaceContainerLow
                        ),
                        elevation = CardDefaults.cardElevation(0.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 20.dp, vertical = 28.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                Icons.Default.GraphicEq,
                                null,
                                Modifier.size(40.dp),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.35f)
                            )
                            Text(
                                "Нет активных эффектов",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Medium
                            )
                            Text(
                                "Выбери готовый пресет выше или собери свою цепочку кнопкой «+ Добавить эффект»",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            } else {
                itemsIndexed(chainState.nodes, key = { _, n -> n.id }) { index, node ->
                    Column(Modifier.fillMaxWidth()) {
                        DspNodeCard(
                            node = node,
                            index = index,
                            total = chainState.nodes.size,
                            expanded = expandedNodeId == node.id,
                            eqProfiles = eqProfiles,
                            onToggleExpand = {
                                expandedNodeId = if (expandedNodeId == node.id) null else node.id
                            },
                            onOpenAutoEq = onNavigateAutoEq,
                            onUpdateLive = { updated ->
                                scope.launch {
                                    DspChainManager.updateNode(context, updated, persistToDb = false)
                                }
                            },
                            onCommitChange = {
                                scope.launch { DspChainManager.persistCurrentChain(context) }
                            },
                            onUpdateImmediate = { updated ->
                                scope.launch {
                                    DspChainManager.updateNode(context, updated, persistToDb = true)
                                }
                            },
                            onMoveUp = {
                                scope.launch { DspChainManager.moveNode(context, index, -1) }
                            },
                            onMoveDown = {
                                scope.launch { DspChainManager.moveNode(context, index, +1) }
                            },
                            onDelete = {
                                scope.launch { DspChainManager.removeNode(context, node.id) }
                            }
                        )
                        if (index < chainState.nodes.lastIndex) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 2.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    Icons.Default.ArrowDownward,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp),
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f)
                                )
                            }
                        }
                    }
                }
            }
        }

        // FAB «+ Добавить эффект»
        ExtendedFloatingActionButton(
            onClick = { showAddSheet = true },
            icon = { Icon(Icons.Default.Add, null) },
            text = { Text("Добавить эффект") },
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(end = 16.dp, bottom = bottomPadding + 8.dp)
        )
    }

    // ── BottomSheet: Каталог эффектов ────────────────────────────────────────
    if (showAddSheet) {
        ModalBottomSheet(
            onDismissRequest = { showAddSheet = false },
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh
        ) {
            EffectCatalogSheet(
                onSelectType = { type ->
                    showAddSheet = false
                    scope.launch {
                        DspChainManager.addNode(context, type)
                        expandedNodeId = DspChainManager.chainState.value.nodes.lastOrNull()?.id
                    }
                }
            )
        }
    }

    // ── BottomSheet: Менеджер пресетов ───────────────────────────────────────
    if (showPresetsSheet) {
        ModalBottomSheet(
            onDismissRequest = { showPresetsSheet = false },
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh
        ) {
            PresetsManagerSheet(
                presets = presets,
                activePresetId = chainState.activePresetId,
                onApply = { preset ->
                    showPresetsSheet = false
                    scope.launch {
                        DspChainManager.applyPresetToSelectedRoute(context, preset)
                        Toast.makeText(context, "Загружен «${preset.name}»", Toast.LENGTH_SHORT).show()
                    }
                },
                onCreateNew = {
                    showPresetsSheet = false
                    showSavePresetDialog = true
                },
                onOverwriteWithCurrent = { preset ->
                    scope.launch {
                        DspChainManager.updatePreset(context, preset, overwriteWithCurrentChain = true)
                        Toast.makeText(context, "Цепочка сохранена в «${preset.name}»", Toast.LENGTH_SHORT).show()
                    }
                },
                onEditMeta = { updated ->
                    scope.launch {
                        DspChainManager.updatePreset(context, updated, overwriteWithCurrentChain = false)
                        Toast.makeText(context, "Пресет обновлён", Toast.LENGTH_SHORT).show()
                    }
                },
                onDelete = { preset ->
                    scope.launch {
                        DspChainManager.deletePreset(context, preset.id)
                        Toast.makeText(context, "Удалён «${preset.name}»", Toast.LENGTH_SHORT).show()
                    }
                },
                onRestoreDefaults = {
                    scope.launch {
                        DspChainManager.restoreDefaultPresets(context)
                        Toast.makeText(context, "Дефолтные пресеты восстановлены", Toast.LENGTH_SHORT).show()
                    }
                }
            )
        }
    }

    // ── Диалог создания нового пресета ───────────────────────────────────────
    if (showSavePresetDialog) {
        SavePresetDialog(
            defaultRoute = selectedRoute,
            onDismiss = { showSavePresetDialog = false },
            onSave = { name, desc, bindToRoute ->
                showSavePresetDialog = false
                scope.launch {
                    DspChainManager.saveCurrentAsNewPreset(context, name, desc, bindToRoute)
                    Toast.makeText(context, "Пресет «$name» создан", Toast.LENGTH_SHORT).show()
                }
            }
        )
    }
}

@Composable
private fun SectionHeader(text: String, modifier: Modifier = Modifier) {
    Text(
        text.uppercase(),
        style = MaterialTheme.typography.labelMedium,
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.primary,
        letterSpacing = 0.8.sp,
        modifier = modifier.padding(horizontal = 4.dp, vertical = 2.dp)
    )
}

// ─── Карточка одного модуля в цепочке ────────────────────────────────────────

@Composable
private fun DspNodeCard(
    node: DspNodeDto,
    index: Int,
    total: Int,
    expanded: Boolean,
    eqProfiles: List<EqProfileEntity>,
    onToggleExpand: () -> Unit,
    onOpenAutoEq: () -> Unit,
    onUpdateLive: (DspNodeDto) -> Unit,
    onCommitChange: () -> Unit,
    onUpdateImmediate: (DspNodeDto) -> Unit,
    onMoveUp: () -> Unit,
    onMoveDown: () -> Unit,
    onDelete: () -> Unit
) {
    val accent = nodeAccentColor(node.type)
    Card(
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(
            containerColor = if (node.enabled) MaterialTheme.colorScheme.surfaceContainerLow
            else MaterialTheme.colorScheme.surfaceContainerLow.copy(alpha = 0.55f)
        ),
        elevation = CardDefaults.cardElevation(0.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onToggleExpand)
                    .padding(start = 12.dp, end = 6.dp, top = 10.dp, bottom = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .width(4.dp)
                        .height(34.dp)
                        .clip(RoundedCornerShape(4.dp))
                        .background(if (node.enabled) accent else accent.copy(alpha = 0.25f))
                )
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        nodeTitle(node.type),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        nodeSummary(node),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                IconButton(
                    onClick = onMoveUp,
                    enabled = index > 0,
                    modifier = Modifier.size(30.dp)
                ) {
                    Icon(Icons.Default.KeyboardArrowUp, "Вверх", Modifier.size(18.dp))
                }
                IconButton(
                    onClick = onMoveDown,
                    enabled = index < total - 1,
                    modifier = Modifier.size(30.dp)
                ) {
                    Icon(Icons.Default.KeyboardArrowDown, "Вниз", Modifier.size(18.dp))
                }
                Switch(
                    checked = node.enabled,
                    onCheckedChange = { onUpdateImmediate(node.copy(enabled = it)) },
                    modifier = Modifier.padding(horizontal = 4.dp)
                )
                IconButton(onClick = onDelete, modifier = Modifier.size(30.dp)) {
                    Icon(
                        Icons.Default.Close,
                        "Удалить",
                        Modifier.size(18.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            AnimatedVisibility(visible = expanded) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 16.dp, end = 16.dp, bottom = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                    when (node.type) {
                        DspNodeTypeId.PREAMP -> {
                            RackSlider(
                                title = "Усиление",
                                valueText = String.format(Locale.US, "%+.1f дБ", node.p0),
                                value = node.p0,
                                range = -18f..18f,
                                onChange = { onUpdateLive(node.copy(p0 = it)) },
                                onFinish = onCommitChange
                            )
                        }
                        DspNodeTypeId.PARAMETRIC_EQ -> {
                            EqProfilePicker(
                                profiles = eqProfiles,
                                selectedId = node.eqProfileId,
                                onSelect = { prof ->
                                    onUpdateImmediate(node.copy(eqProfileId = prof.id, label = prof.name))
                                },
                                onOpenAutoEq = onOpenAutoEq
                            )
                        }
                        DspNodeTypeId.SUBSONIC_HPF -> {
                            RackSlider(
                                title = "Частота среза",
                                valueText = "${node.p0.roundToInt()} Гц",
                                value = node.p0,
                                range = 40f..200f,
                                onChange = { onUpdateLive(node.copy(p0 = it)) },
                                onFinish = onCommitChange
                            )
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text("Крутизна:", style = MaterialTheme.typography.bodySmall)
                                FilterChip(
                                    selected = node.p1 < 0.5f,
                                    onClick = { onUpdateImmediate(node.copy(p1 = 0f)) },
                                    label = { Text("12 дБ/окт") }
                                )
                                FilterChip(
                                    selected = node.p1 >= 0.5f,
                                    onClick = { onUpdateImmediate(node.copy(p1 = 1f)) },
                                    label = { Text("24 дБ/окт") }
                                )
                            }
                        }
                        DspNodeTypeId.HARMONIC_BASS -> {
                            RackSlider(
                                title = "Глубина гармоник",
                                valueText = "${(node.p0 * 100).roundToInt()}%",
                                value = node.p0,
                                range = 0f..1f,
                                onChange = { onUpdateLive(node.copy(p0 = it)) },
                                onFinish = onCommitChange
                            )
                            RackSlider(
                                title = "Частота баса",
                                valueText = "${node.p1.roundToInt()} Гц",
                                value = node.p1.coerceIn(65f, 170f),
                                range = 65f..170f,
                                onChange = { onUpdateLive(node.copy(p1 = it)) },
                                onFinish = onCommitChange
                            )
                            RackSlider(
                                title = "Насыщенность (3-я гарм.)",
                                valueText = "${(node.p2 * 100).roundToInt()}%",
                                value = node.p2,
                                range = 0f..1f,
                                onChange = { onUpdateLive(node.copy(p2 = it)) },
                                onFinish = onCommitChange
                            )
                        }
                        DspNodeTypeId.SPEAKER_CLARITY -> {
                            RackSlider(
                                title = "Убрать «коробочность» (~950 Гц)",
                                valueText = "${(node.p0 * 100).roundToInt()}%",
                                value = node.p0,
                                range = 0f..1f,
                                onChange = { onUpdateLive(node.copy(p0 = it)) },
                                onFinish = onCommitChange
                            )
                            RackSlider(
                                title = "Воздух (ВЧ >7.5 кГц)",
                                valueText = "${(node.p1 * 100).roundToInt()}%",
                                value = node.p1,
                                range = 0f..1f,
                                onChange = { onUpdateLive(node.copy(p1 = it)) },
                                onFinish = onCommitChange
                            )
                        }
                        DspNodeTypeId.STEREO_STAGE -> {
                            RackSlider(
                                title = "Ширина сцены",
                                valueText = "${(node.p0 * 100).roundToInt()}%",
                                value = node.p0,
                                range = 0f..2f,
                                onChange = { onUpdateLive(node.copy(p0 = it)) },
                                onFinish = onCommitChange
                            )
                            RackSlider(
                                title = "Моно ниже частоты",
                                valueText = if (node.p1 < 20f) "Выкл" else "${node.p1.roundToInt()} Гц",
                                value = node.p1,
                                range = 0f..400f,
                                onChange = { onUpdateLive(node.copy(p1 = it)) },
                                onFinish = onCommitChange
                            )
                            val balPct = (node.p2 * 100).roundToInt()
                            RackSlider(
                                title = "Баланс L / R",
                                valueText = when {
                                    balPct == 0 -> "Центр"
                                    balPct > 0  -> "R +$balPct%"
                                    else        -> "L +${-balPct}%"
                                },
                                value = node.p2,
                                range = -1f..1f,
                                onChange = { b ->
                                    val snapped = if (kotlin.math.abs(b) < 0.04f) 0f else b
                                    onUpdateLive(node.copy(p2 = snapped))
                                },
                                onFinish = onCommitChange
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text("Полный Моно-режим", style = MaterialTheme.typography.bodySmall)
                                Switch(
                                    checked = node.p3 >= 0.5f,
                                    onCheckedChange = { onUpdateImmediate(node.copy(p3 = if (it) 1f else 0f)) }
                                )
                            }
                        }
                        DspNodeTypeId.CROSSFEED -> {
                            RackSlider(
                                title = "Интенсивность Crossfeed",
                                valueText = "${(node.p0 * 100).roundToInt()}%",
                                value = node.p0,
                                range = 0f..1f,
                                onChange = { onUpdateLive(node.copy(p0 = it)) },
                                onFinish = onCommitChange
                            )
                        }
                        DspNodeTypeId.REVERB -> {
                            RackSlider(
                                title = "Размер помещения",
                                valueText = "${(node.p0 * 100).roundToInt()}%",
                                value = node.p0,
                                range = 0f..1f,
                                onChange = { onUpdateLive(node.copy(p0 = it)) },
                                onFinish = onCommitChange
                            )
                            RackSlider(
                                title = "Затухание ВЧ (Damping)",
                                valueText = "${(node.p1 * 100).roundToInt()}%",
                                value = node.p1,
                                range = 0f..1f,
                                onChange = { onUpdateLive(node.copy(p1 = it)) },
                                onFinish = onCommitChange
                            )
                            RackSlider(
                                title = "Подмес (Wet)",
                                valueText = "${(node.p2 * 100).roundToInt()}%",
                                value = node.p2,
                                range = 0f..1f,
                                onChange = { onUpdateLive(node.copy(p2 = it)) },
                                onFinish = onCommitChange
                            )
                        }
                        DspNodeTypeId.TUBE_WARMTH -> {
                            RackSlider(
                                title = "Насыщение (Drive)",
                                valueText = "${(node.p0 * 100).roundToInt()}%",
                                value = node.p0,
                                range = 0f..1f,
                                onChange = { onUpdateLive(node.copy(p0 = it)) },
                                onFinish = onCommitChange
                            )
                            RackSlider(
                                title = "Подмес (Mix)",
                                valueText = "${(node.p1 * 100).roundToInt()}%",
                                value = node.p1,
                                range = 0f..1f,
                                onChange = { onUpdateLive(node.copy(p1 = it)) },
                                onFinish = onCommitChange
                            )
                        }
                        DspNodeTypeId.LIMITER -> {
                            RackSlider(
                                title = "Порог (Threshold)",
                                valueText = String.format(Locale.US, "%.1f дБ", node.p0),
                                value = node.p0,
                                range = -18f..0f,
                                onChange = { onUpdateLive(node.copy(p0 = it)) },
                                onFinish = onCommitChange
                            )
                            RackSlider(
                                title = "Восстановление (Release)",
                                valueText = "${node.p1.coerceIn(10f, 500f).roundToInt()} мс",
                                value = node.p1.coerceIn(10f, 500f),
                                range = 10f..500f,
                                onChange = { onUpdateLive(node.copy(p1 = it)) },
                                onFinish = onCommitChange
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text("Мягкий клиппер (Soft-knee)", style = MaterialTheme.typography.bodySmall)
                                Switch(
                                    checked = node.p2 >= 0.5f,
                                    onCheckedChange = { onUpdateImmediate(node.copy(p2 = if (it) 1f else 0f)) }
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
private fun RackSlider(
    title: String,
    valueText: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    onChange: (Float) -> Unit,
    onFinish: () -> Unit
) {
    Column {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(title, style = MaterialTheme.typography.bodySmall)
            Text(
                valueText,
                style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                color = MaterialTheme.colorScheme.primary
            )
        }
        Slider(
            value = value.coerceIn(range.start, range.endInclusive),
            onValueChange = onChange,
            onValueChangeFinished = onFinish,
            valueRange = range
        )
    }
}

@Composable
private fun EqProfilePicker(
    profiles: List<EqProfileEntity>,
    selectedId: Long,
    onSelect: (EqProfileEntity) -> Unit,
    onOpenAutoEq: () -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (profiles.isEmpty()) {
            Text(
                "Нет сохранённых профилей EQ. Создай или загрузи наушники в AutoEQ.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        } else {
            Text("Выбери профиль EQ / AutoEQ:", style = MaterialTheme.typography.labelMedium)
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(profiles, key = { it.id }) { prof ->
                    FilterChip(
                        selected = prof.id == selectedId,
                        onClick = { onSelect(prof) },
                        label = { Text(prof.name) }
                    )
                }
            }
        }
        OutlinedButton(
            onClick = onOpenAutoEq,
            shape = RoundedCornerShape(10.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Icon(Icons.Default.Headphones, null, Modifier.size(16.dp))
            Spacer(Modifier.width(6.dp))
            Text("Открыть AutoEQ и редактор полос")
        }
    }
}

// ─── Каталог эффектов (+ Добавить эффект) ────────────────────────────────────

private data class CatalogItem(val category: String, val type: Int, val title: String, val desc: String)

@Composable
private fun EffectCatalogSheet(onSelectType: (Int) -> Unit) {
    val grouped = remember {
        listOf(
            CatalogItem("Динамики и бас", DspNodeTypeId.HARMONIC_BASS, "Гармоники баса", "Психоакустический бас (2-я/3-я гармоники для динамиков)"),
            CatalogItem("Динамики и бас", DspNodeTypeId.SUBSONIC_HPF, "Срез инфраниза (HPF)", "Обрезает невоспроизводимый низ и разгружает усилитель"),
            CatalogItem("Динамики и бас", DspNodeTypeId.SPEAKER_CLARITY, "Чёткость динамиков", "Убирает коробочность ~950 Гц и добавляет воздух ВЧ"),
            CatalogItem("Тон и окрас", DspNodeTypeId.PARAMETRIC_EQ, "Параметрический EQ / AutoEQ", "Подключает любой сохранённый профиль эквалайзера"),
            CatalogItem("Тон и окрас", DspNodeTypeId.PREAMP, "Предусиление (Preamp)", "Точная регулировка уровня -18…+18 дБ"),
            CatalogItem("Тон и окрас", DspNodeTypeId.TUBE_WARMTH, "Ламповый окрас", "Мягкое чётное насыщение и аналоговая теплота"),
            CatalogItem("Пространство", DspNodeTypeId.STEREO_STAGE, "Стереосцена и баланс", "Split-Band ширина сцены, моно-бас, баланс L/R"),
            CatalogItem("Пространство", DspNodeTypeId.CROSSFEED, "Crossfeed", "Естественная локализация сцены для наушников"),
            CatalogItem("Пространство", DspNodeTypeId.REVERB, "Реверберация", "Объём помещения / концертного зала (Freeverb)"),
            CatalogItem("Динамика", DspNodeTypeId.LIMITER, "Лимитер / Soft-Clipper", "Защита от клиппинга и мягкое выравнивание пиков")
        ).groupBy { it.category }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .padding(bottom = 24.dp)
    ) {
        Text(
            "Добавить модуль в цепочку",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(bottom = 12.dp)
        )
        LazyColumn(
            modifier = Modifier.heightIn(max = 460.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            grouped.forEach { (category, itemsList) ->
                item {
                    SectionHeader(category, Modifier.padding(top = 6.dp))
                }
                items(itemsList) { item ->
                    Surface(
                        onClick = { onSelectType(item.type) },
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(14.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(10.dp)
                                    .clip(CircleShape)
                                    .background(nodeAccentColor(item.type))
                            )
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text(item.title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
                                Text(
                                    item.desc,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Icon(Icons.Default.Add, null, tint = MaterialTheme.colorScheme.primary)
                        }
                    }
                }
            }
        }
    }
}

// ─── Менеджер пресетов ───────────────────────────────────────────────────────

@Composable
private fun PresetsManagerSheet(
    presets: List<DspChainPresetEntity>,
    activePresetId: Long,
    onApply: (DspChainPresetEntity) -> Unit,
    onCreateNew: () -> Unit,
    onOverwriteWithCurrent: (DspChainPresetEntity) -> Unit,
    onEditMeta: (DspChainPresetEntity) -> Unit,
    onDelete: (DspChainPresetEntity) -> Unit,
    onRestoreDefaults: () -> Unit
) {
    var editingPreset by remember { mutableStateOf<DspChainPresetEntity?>(null) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .padding(bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                "Пресеты цепочек",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f)
            )
            TextButton(onClick = onRestoreDefaults) {
                Icon(Icons.Default.Refresh, null, Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text("Дефолтные")
            }
            FilledTonalButton(onClick = onCreateNew) {
                Icon(Icons.Default.Add, null, Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text("Новый")
            }
        }

        LazyColumn(
            modifier = Modifier.heightIn(max = 430.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            items(presets, key = { it.id }) { preset ->
                val nodesCount = remember(preset.nodesJson) {
                    DspChainManager.jsonToNodes(preset.nodesJson).size
                }
                val routeBadge = AudioRouteType.entries
                    .firstOrNull { it.key == preset.targetRouteKey }?.label ?: "Универсальный"
                val isApplied = preset.id == activePresetId

                Surface(
                    onClick = { onApply(preset) },
                    shape = RoundedCornerShape(12.dp),
                    color = if (isApplied) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.35f)
                    else MaterialTheme.colorScheme.surfaceContainerLow,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(Modifier.weight(1f)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    preset.name,
                                    style = MaterialTheme.typography.bodyLarge,
                                    fontWeight = FontWeight.Medium,
                                    color = if (isApplied) MaterialTheme.colorScheme.primary
                                    else MaterialTheme.colorScheme.onSurface
                                )
                                Spacer(Modifier.width(6.dp))
                                Surface(
                                    shape = RoundedCornerShape(5.dp),
                                    color = MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)
                                ) {
                                    Text(
                                        routeBadge,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp)
                                    )
                                }
                            }
                            if (preset.description.isNotBlank()) {
                                Text(
                                    preset.description,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Text(
                                "Модулей: $nodesCount${if (preset.isBuiltIn) " · Встроенный" else ""}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f)
                            )
                        }

                        IconButton(
                            onClick = { onOverwriteWithCurrent(preset) },
                            modifier = Modifier.size(34.dp)
                        ) {
                            Icon(Icons.Default.Save, "Обновить пресет текущей цепочкой", Modifier.size(18.dp))
                        }
                        IconButton(
                            onClick = { editingPreset = preset },
                            modifier = Modifier.size(34.dp)
                        ) {
                            Icon(Icons.Default.Edit, "Изменить", Modifier.size(18.dp))
                        }
                        IconButton(
                            onClick = { onDelete(preset) },
                            modifier = Modifier.size(34.dp)
                        ) {
                            Icon(
                                Icons.Default.Delete,
                                "Удалить",
                                Modifier.size(18.dp),
                                tint = MaterialTheme.colorScheme.error
                            )
                        }
                    }
                }
            }
        }
    }

    editingPreset?.let { target ->
        EditPresetMetaDialog(
            preset = target,
            onDismiss = { editingPreset = null },
            onSave = { updated ->
                editingPreset = null
                onEditMeta(updated)
            }
        )
    }
}

@Composable
private fun SavePresetDialog(
    defaultRoute: AudioRouteType,
    onDismiss: () -> Unit,
    onSave: (name: String, desc: String, bindToRoute: Boolean) -> Unit
) {
    var name by remember { mutableStateOf("") }
    var desc by remember { mutableStateOf("") }
    var bindToRoute by remember { mutableStateOf(true) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Сохранить цепочку как пресет") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Название пресета") },
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = desc,
                    onValueChange = { desc = it },
                    label = { Text("Описание (необязательно)") },
                    maxLines = 2,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth()
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.clickable { bindToRoute = !bindToRoute }
                ) {
                    Checkbox(checked = bindToRoute, onCheckedChange = { bindToRoute = it })
                    Text("Рекомендовать для «${defaultRoute.label}»", style = MaterialTheme.typography.bodySmall)
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = name.isNotBlank(),
                onClick = { onSave(name.trim(), desc.trim(), bindToRoute) }
            ) { Text("Сохранить") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Отмена") }
        }
    )
}

@Composable
private fun EditPresetMetaDialog(
    preset: DspChainPresetEntity,
    onDismiss: () -> Unit,
    onSave: (DspChainPresetEntity) -> Unit
) {
    var name by remember { mutableStateOf(preset.name) }
    var desc by remember { mutableStateOf(preset.description) }
    var routeKey by remember { mutableStateOf(preset.targetRouteKey) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Изменить пресет") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Название") },
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = desc,
                    onValueChange = { desc = it },
                    label = { Text("Описание") },
                    maxLines = 2,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth()
                )
                Text("Устройство:", style = MaterialTheme.typography.labelMedium)
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    item {
                        FilterChip(
                            selected = routeKey.isEmpty(),
                            onClick = { routeKey = "" },
                            label = { Text("Любое") }
                        )
                    }
                    items(AudioRouteType.entries) { rt ->
                        FilterChip(
                            selected = routeKey == rt.key,
                            onClick = { routeKey = rt.key },
                            label = { Text(rt.label) }
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = name.isNotBlank(),
                onClick = {
                    onSave(preset.copy(name = name.trim(), description = desc.trim(), targetRouteKey = routeKey))
                }
            ) { Text("Сохранить") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Отмена") }
        }
    )
}

// ─── Вспомогательные подписи и цвета ─────────────────────────────────────────

private fun nodeTitle(type: Int): String = when (type) {
    DspNodeTypeId.PREAMP          -> "Предусиление (Preamp)"
    DspNodeTypeId.PARAMETRIC_EQ   -> "Параметрический EQ"
    DspNodeTypeId.SUBSONIC_HPF    -> "Срез инфраниза (HPF)"
    DspNodeTypeId.HARMONIC_BASS   -> "Гармоники баса"
    DspNodeTypeId.SPEAKER_CLARITY -> "Чёткость динамиков"
    DspNodeTypeId.STEREO_STAGE    -> "Стереосцена"
    DspNodeTypeId.CROSSFEED       -> "Crossfeed"
    DspNodeTypeId.REVERB          -> "Реверберация"
    DspNodeTypeId.TUBE_WARMTH     -> "Ламповый окрас"
    DspNodeTypeId.LIMITER         -> "Лимитер"
    else                          -> "Эффект"
}

private fun nodeSummary(n: DspNodeDto): String = when (n.type) {
    DspNodeTypeId.PREAMP          -> String.format(Locale.US, "%+.1f дБ", n.p0)
    DspNodeTypeId.PARAMETRIC_EQ   -> n.label.ifBlank { "Профиль не выбран" }
    DspNodeTypeId.SUBSONIC_HPF    -> "${n.p0.roundToInt()} Гц · ${if (n.p1 >= 0.5f) "24" else "12"} дБ/окт"
    DspNodeTypeId.HARMONIC_BASS   -> "Глубина ${(n.p0 * 100).roundToInt()}% · <${n.p1.roundToInt()} Гц"
    DspNodeTypeId.SPEAKER_CLARITY -> "Середина ${(n.p0 * 100).roundToInt()}% · Воздух ${(n.p1 * 100).roundToInt()}%"
    DspNodeTypeId.STEREO_STAGE    -> if (n.p3 >= 0.5f) "Моно" else "Ширина ${(n.p0 * 100).roundToInt()}%" +
            if (n.p1 >= 20f) " · Моно <${n.p1.roundToInt()} Гц" else ""
    DspNodeTypeId.CROSSFEED       -> "Уровень ${(n.p0 * 100).roundToInt()}%"
    DspNodeTypeId.REVERB          -> "Зал ${(n.p0 * 100).roundToInt()}% · Wet ${(n.p2 * 100).roundToInt()}%"
    DspNodeTypeId.TUBE_WARMTH     -> "Drive ${(n.p0 * 100).roundToInt()}% · Mix ${(n.p1 * 100).roundToInt()}%"
    DspNodeTypeId.LIMITER         -> String.format(Locale.US, "%.1f дБ · %s", n.p0, if (n.p2 >= 0.5f) "Soft-knee" else "Hard")
    else                          -> ""
}

private fun nodeAccentColor(type: Int): Color = when (type) {
    DspNodeTypeId.HARMONIC_BASS,
    DspNodeTypeId.SUBSONIC_HPF,
    DspNodeTypeId.SPEAKER_CLARITY -> SignalResampleAmber
    DspNodeTypeId.PARAMETRIC_EQ,
    DspNodeTypeId.PREAMP          -> SignalDspBlue
    DspNodeTypeId.LIMITER         -> Color(0xFFEF5350)
    DspNodeTypeId.TUBE_WARMTH     -> Color(0xFFFF7043)
    else                          -> Color(0xFFAB47BC)
}