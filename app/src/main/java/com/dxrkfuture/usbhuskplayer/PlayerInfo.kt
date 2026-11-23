package com.dxrkfuture.usbhuskplayer

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.dxrkfuture.usbhuskplayer.Utils.AppDatabase
import com.dxrkfuture.usbhuskplayer.Utils.AudioFile
import com.dxrkfuture.usbhuskplayer.Utils.AudioMetadataEntity
import com.dxrkfuture.usbhuskplayer.Utils.GlobalUtils
import com.dxrkfuture.usbhuskplayer.ui.theme.SignalBitPerfectGreen
import com.dxrkfuture.usbhuskplayer.ui.theme.SignalDspBlue
import com.dxrkfuture.usbhuskplayer.ui.theme.SignalResampleAmber
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.util.Locale

internal fun formatSampleRate(rate: Int): String = when {
    rate <= 0 -> "—"
    rate < 1000 -> "$rate Гц"
    rate % 1000 == 0 -> "${rate / 1000} кГц"
    else -> String.format(Locale.US, "%.3f", rate / 1000.0)
        .trimEnd('0').trimEnd('.') + " кГц"
}

internal fun formatChannels(ch: Int): String = when {
    ch <= 0 -> "—"
    ch == 1 -> "1 (Моно)"
    ch == 2 -> "2 (Стерео)"
    else -> "$ch кан."
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun AudioSpecLine(
    track: AudioFile,
    metadata: AudioMetadataEntity?,
    isPlaying: Boolean,
    onOpenPath: () -> Unit,
    modifier: Modifier = Modifier
) {
    var showDac by rememberSaveable { mutableStateOf(false) }
    val haptics = LocalHapticFeedback.current

    val trackText = run {
        val sr = metadata?.sampleRate?.takeIf { it > 0 }
            ?: track.metadata["sampleRate"]?.toIntOrNull() ?: 0
        val bits = metadata?.bitsPerSample?.takeIf { it > 0 }
            ?: track.metadata["bitsPerSample"]?.toIntOrNull() ?: 0
        val ch = metadata?.channels?.takeIf { it > 0 } ?: 0
        val codec = (metadata?.codec?.takeIf { it.isNotBlank() }
            ?: metadata?.format?.takeIf { it.isNotBlank() }
            ?: track.extension.takeIf { it.isNotBlank() })
            ?.lowercase()
        listOfNotNull(
            sr.takeIf { it > 0 }?.let(::formatSampleRate),
            bits.takeIf { it > 0 }?.let { "$it бит" },
            ch.takeIf { it > 0 && it != 2 }?.let { "${it}ch" },
            codec
        ).joinToString(" ").ifEmpty { "—" }
    }

    val pipe by produceState<Map<String, Any>?>(null, track.path, isPlaying) {
        delay(350)
        value = withContext(Dispatchers.IO) { GlobalUtils.getPipelineInfo() }
    }
    val isSystemAudio = ((pipe?.get("dacName") as? String) ?: "")
        .contains("Android Audio", ignoreCase = true)
    val dacText = run {
        val sr = (pipe?.get("dacSampleRate") as? Number)?.toInt() ?: 0
        val bits = (pipe?.get("dacBitDepth") as? Number)?.toInt() ?: 0
        val ch = (pipe?.get("dacChannels") as? Number)?.toInt() ?: 0
        val fmt = (pipe?.get("dacFormat") as? String)?.takeIf { it.isNotBlank() }
        listOfNotNull(
            sr.takeIf { it > 0 }?.let(::formatSampleRate),
            bits.takeIf { it > 0 }?.let { "$it бит" },
            ch.takeIf { it > 0 && it != 2 }?.let { "${it}ch" },
            fmt
        ).joinToString(" ").ifEmpty { "—" }
    }

    val shape = RoundedCornerShape(50)
    Box(
        modifier = modifier
            .clip(shape)
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .combinedClickable(
                onClick = { showDac = !showDac },
                onLongClick = {
                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                    onOpenPath()
                }
            )
    ) {
        AnimatedContent(
            targetState = showDac,
            transitionSpec = { fadeIn(tween(150)) togetherWith fadeOut(tween(150)) },
            label = "specLine"
        ) { dac ->
            Row(
                Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center
            ) {
                Icon(
                    when {
                        !dac -> Icons.Default.MusicNote
                        isSystemAudio -> Icons.Default.Speaker
                        else -> Icons.Default.Usb
                    },
                    contentDescription = if (dac) (if (isSystemAudio) "Динамик / BT" else "ЦАП") else "Трек",
                    modifier = Modifier.size(16.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    if (dac) dacText else trackText,
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

// ─── Signal Path (Roon / Poweramp style timeline) ─────────────────────────────

@Composable
internal fun SignalPathDialog(
    track: AudioFile?,
    metadata: AudioMetadataEntity?,
    deviceId: String,
    isPlaying: Boolean,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val dspState by com.dxrkfuture.usbhuskplayer.Utils.DspManager.state.collectAsState()

    var deviceLabel by remember { mutableStateOf(deviceId.ifBlank { "—" }) }
    var bufferSize by remember { mutableStateOf("1000") }
    var pipe by remember { mutableStateOf<Map<String, Any>?>(null) }

    LaunchedEffect(track?.path, isPlaying, dspState) {
        withContext(Dispatchers.IO) {
            val settings = AppDatabase.getDatabase(context).appSettingsDao().getSettings()
            deviceLabel = settings?.deviceId?.ifBlank { null } ?: deviceId.ifBlank { "—" }
            bufferSize = settings?.bufferSize?.toString() ?: "1000"
            pipe = GlobalUtils.getPipelineInfo()
        }
    }

    val meta = metadata
    val fileSr = meta?.sampleRate ?: track?.metadata?.get("sampleRate")?.toIntOrNull() ?: 0
    val fileBits = meta?.bitsPerSample ?: track?.metadata?.get("bitsPerSample")?.toIntOrNull() ?: 0
    val fileCh = meta?.channels?.takeIf { it > 0 } ?: 2
    val fileFmt = meta?.format ?: track?.extension?.ifBlank { null } ?: "—"
    val codecLabel = meta?.codec?.takeIf { it.isNotBlank() }?.uppercase()
        ?: track?.extension?.uppercase()?.ifBlank { null }
        ?: "PCM"

    val dacSr = (pipe?.get("dacSampleRate") as? Number)?.toInt() ?: 0
    val dacBits = (pipe?.get("dacBitDepth") as? Number)?.toInt() ?: 0
    val dacCh = (pipe?.get("dacChannels") as? Number)?.toInt()?.takeIf { it > 0 } ?: 2
    val dacFmt = pipe?.get("dacFormat") as? String ?: "—"
    val dacName = pipe?.get("dacName") as? String ?: "—"
    val swr = ((pipe?.get("swrActive") as? Number)?.toInt() ?: 0) == 1
    val s24 = ((pipe?.get("s24Pack") as? Number)?.toInt() ?: 0) == 1
    val availRates = pipe?.get("availableFormats") as? String

    val liveFileSr = (pipe?.get("fileSampleRate") as? Number)?.toInt()?.takeIf { it > 0 } ?: fileSr
    val liveFileBits = (pipe?.get("fileBitDepth") as? Number)?.toInt()?.takeIf { it > 0 } ?: fileBits
    val liveFileCh = (pipe?.get("fileChannels") as? Number)?.toInt()?.takeIf { it > 0 } ?: fileCh
    val liveFileFmt = (pipe?.get("fileFormat") as? String)?.ifBlank { null } ?: fileFmt

    // Читаем состояние DSP из nativeGetPipelineInfo() с фолбэком на DspManager
    val volumePct = (pipe?.get("volumePercent") as? Number)?.toInt()
        ?: GlobalUtils.getFilterVolume()
    val preampDb = ((pipe?.get("preampDbX10") as? Number)?.toInt()
        ?: (dspState.settings.preampDb * 10).toInt()) / 10f

    val eqEnabled = if (pipe?.containsKey("eqEnabled") == true) {
        ((pipe?.get("eqEnabled") as? Number)?.toInt() ?: 0) == 1
    } else dspState.settings.eqEnabled
    val eqProfileName = (pipe?.get("eqProfileName") as? String)?.ifBlank { null }
        ?: dspState.activeProfile?.name
        ?: "Эквалайзер"
    val eqBandCount = (pipe?.get("eqBandCount") as? Number)?.toInt()
        ?: dspState.activeBands.size

    val monoEnabled = if (pipe?.containsKey("monoEnabled") == true) {
        ((pipe?.get("monoEnabled") as? Number)?.toInt() ?: 0) == 1
    } else dspState.settings.monoMode

    val balancePct = (pipe?.get("balancePct") as? Number)?.toInt()
        ?: (dspState.settings.balance * 100).toInt()

    val stereoWidthPct = (pipe?.get("stereoWidthPct") as? Number)?.toInt()
        ?: (dspState.settings.stereoWidth * 100).toInt()

    val crossfeedEnabled = if (pipe?.containsKey("crossfeedEnabled") == true) {
        ((pipe?.get("crossfeedEnabled") as? Number)?.toInt() ?: 0) == 1
    } else dspState.settings.crossfeedEnabled
    val crossfeedPct = (pipe?.get("crossfeedPct") as? Number)?.toInt()
        ?: (dspState.settings.crossfeedLevel * 100).toInt()

    val reverbEnabled = if (pipe?.containsKey("reverbEnabled") == true) {
        ((pipe?.get("reverbEnabled") as? Number)?.toInt() ?: 0) == 1
    } else dspState.settings.reverbEnabled
    val reverbWetPct = (pipe?.get("reverbWetPct") as? Number)?.toInt()
        ?: (dspState.settings.reverbWet * 100).toInt()

    val limiterEnabled = if (pipe?.containsKey("limiterEnabled") == true) {
        ((pipe?.get("limiterEnabled") as? Number)?.toInt() ?: 0) == 1
    } else dspState.settings.limiterEnabled
    val limiterThresholdDb = ((pipe?.get("limiterThresholdDbX10") as? Number)?.toInt()
        ?: (dspState.settings.limiterThresholdDb * 10).toInt()) / 10f

    val dspBypass = if (pipe?.containsKey("dspBypass") == true) {
        ((pipe?.get("dspBypass") as? Number)?.toInt() ?: 1) == 1
    } else {
        !dspState.isAnyProcessingActive && volumePct == 100
    }

    val isSystemAudio = dacName.contains("Android Audio", ignoreCase = true) ||
            deviceLabel == GlobalUtils.SYSTEM_AUDIO_DEVICE_ID
    val rateChanged = swr && liveFileSr > 0 && dacSr > 0 && liveFileSr != dacSr
    val isBitPerfect = !isSystemAudio &&
            !rateChanged && dspBypass && !(swr && liveFileBits != dacBits && dacBits > 0)

    val swrSummary = remember(swr, s24, liveFileSr, dacSr, liveFileBits, dacBits, liveFileFmt, dacFmt) {
        if (!swr && !s24) {
            "Выключен · Bit-Perfect обход"
        } else {
            val parts = mutableListOf<String>()
            if (rateChanged) {
                parts.add("Частота: ${formatSampleRate(liveFileSr)} → ${formatSampleRate(dacSr)}")
            }
            val outWireFmt = if (s24) "S24_3LE" else dacFmt
            if (liveFileFmt.isNotBlank() && outWireFmt.isNotBlank() && !liveFileFmt.equals(outWireFmt, true)) {
                parts.add("Формат: $liveFileFmt → $outWireFmt")
            } else if (s24) {
                parts.add("Упаковка: S32 → S24_3LE")
            }
            parts.joinToString("\n").ifEmpty { "Конвертация формата (без потери данных)" }
        }
    }

    val dspLines = buildList {
        if (volumePct != 100) add("Громкость: $volumePct%")
        if (kotlin.math.abs(preampDb) > 0.05f) {
            add(String.format(Locale.US, "Предусиление: %+.1f дБ", preampDb))
        }
        if (eqEnabled) {
            add("EQ: $eqProfileName ($eqBandCount полос)")
        }
        if (crossfeedEnabled) add("Crossfeed: $crossfeedPct%")
        if (monoEnabled) {
            add("Режим: Моно")
        } else if (stereoWidthPct != 100) {
            add("Стереопанорама: $stereoWidthPct%")
        }
        if (balancePct != 0) {
            add("Баланс: ${if (balancePct > 0) "R+$balancePct" else "L$balancePct"}%")
        }
        if (reverbEnabled) add("Реверберация: $reverbWetPct%")
        if (limiterEnabled) {
            add(String.format(Locale.US, "Лимитер: порог %.1f дБ", limiterThresholdDb))
        }
    }

    val statusColor = when {
        !isPlaying && track == null -> MaterialTheme.colorScheme.onSurfaceVariant
        isSystemAudio               -> SignalDspBlue
        isBitPerfect && !swr        -> SignalBitPerfectGreen
        rateChanged                 -> SignalResampleAmber
        !dspBypass                  -> SignalDspBlue
        else                        -> SignalBitPerfectGreen
    }
    val statusTitle = when {
        track == null        -> "Нет активного трека"
        isSystemAudio        -> "Обычный режим (Android Audio)"
        isBitPerfect && !swr -> "Bit-Perfect"
        isBitPerfect         -> "Без потерь (упаковка)"
        rateChanged          -> "Ресемплинг активен"
        else                 -> "Обработка DSP"
    }

    InfoSheetDialog(
        title = "Путь обработки",
        icon = Icons.Default.Tune,
        onDismiss = onDismiss
    ) {
        // Overall signal quality badge
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = statusColor.copy(alpha = 0.14f),
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(10.dp)
                        .clip(CircleShape)
                        .background(statusColor)
                )
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        statusTitle,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = statusColor
                    )
                    Text(
                        when {
                            !isPlaying    -> "Ожидание воспроизведения"
                            isSystemAudio -> "Системный микшер (Динамики / Bluetooth)"
                            else          -> "Активный USB-поток (USB Husk Audio Core)"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        Spacer(Modifier.height(4.dp))

        // Timeline Node 1: Source
        SignalPathNode(
            dotColor = SignalBitPerfectGreen,
            title = "Источник · $codecLabel",
            subtitle = "${formatSampleRate(liveFileSr)} · ${if (liveFileBits > 0) "$liveFileBits бит" else "—"} · ${formatChannels(liveFileCh)}",
            detail = "${track?.path?.substringAfterLast('/') ?: "—"} ($liveFileFmt)",
            isLast = false
        )

        // Timeline Node 2: Resampler / Format converter
        SignalPathNode(
            dotColor = when {
                !swr && !s24 -> SignalBitPerfectGreen
                rateChanged  -> SignalResampleAmber
                else         -> SignalDspBlue
            },
            title = "Ресемплер (SWR)",
            subtitle = swrSummary,
            isLast = false
        )

        // Timeline Node 3: DSP / Filter Volume / AutoEQ / Effects / Limiter
        SignalPathNode(
            dotColor = if (dspLines.isEmpty()) SignalBitPerfectGreen else SignalDspBlue,
            title = "Обработка (DSP)",
            subtitle = if (dspLines.isEmpty()) {
                "Выключено · Unity Gain (100%)"
            } else {
                dspLines.joinToString("\n")
            },
            isLast = false
        )

        // Timeline Node 4: Вывод (USB ЦАП или Android Audio)
        val dacWire = if (s24) "S24_3LE (3 байта/сэмпл)" else dacFmt.ifBlank { "—" }
        val dacTitle = when {
            isSystemAudio -> "Системный вывод · ${dacName.takeIf { it.isNotBlank() && it != "—" } ?: "Android Audio"}"
            dacName.isNotBlank() && dacName != "—" -> "USB Вывод · $dacName"
            else -> "USB Вывод · $deviceLabel"
        }
        SignalPathNode(
            dotColor = statusColor,
            title = dacTitle,
            subtitle = "${formatSampleRate(dacSr)} · ${if (dacBits > 0) "$dacBits бит" else "—"} · ${formatChannels(dacCh)}",
            detail = buildString {
                if (isSystemAudio) {
                    append("Динамики / Bluetooth · Микшер Android (без Bit-Perfect) · Буфер: $bufferSize мс")
                } else {
                    append("Шина: $dacWire · Буфер: $bufferSize мс")
                    if (!availRates.isNullOrBlank()) {
                        append("\nПоддерживаемые частоты: $availRates")
                    }
                }
            },
            isLast = true
        )
    }
}

@Composable
private fun SignalPathNode(
    dotColor: Color,
    title: String,
    subtitle: String,
    detail: String? = null,
    isLast: Boolean
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(IntrinsicSize.Min)
    ) {
        // Timeline rail + glowing dot
        Column(
            modifier = Modifier.width(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Spacer(Modifier.height(3.dp))
            Box(
                modifier = Modifier
                    .size(16.dp)
                    .clip(CircleShape)
                    .background(dotColor.copy(alpha = 0.22f)),
                contentAlignment = Alignment.Center
            ) {
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(dotColor)
                )
            }
            if (!isLast) {
                Box(
                    modifier = Modifier
                        .width(2.dp)
                        .weight(1f)
                        .padding(vertical = 3.dp)
                        .background(MaterialTheme.colorScheme.outlineVariant)
                )
            }
        }

        Spacer(Modifier.width(10.dp))

        Column(
            modifier = Modifier
                .weight(1f)
                .padding(bottom = if (isLast) 4.dp else 14.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(
                title,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (!detail.isNullOrBlank()) {
                Text(
                    detail,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.78f)
                )
            }
        }
    }
}

@Composable
internal fun InfoSheetDialog(
    title: String,
    icon: ImageVector,
    onDismiss: () -> Unit,
    content: @Composable ColumnScope.() -> Unit
) {
    val config = LocalConfiguration.current
    val isLandscape = config.screenWidthDp > config.screenHeightDp

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Card(
            modifier = Modifier
                .fillMaxWidth(if (isLandscape) 0.58f else 0.92f)
                .fillMaxHeight(if (isLandscape) 0.85f else 0.72f)
                .padding(8.dp),
            shape = RoundedCornerShape(20.dp),
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surfaceContainerHigh
            ),
            elevation = CardDefaults.cardElevation(6.dp)
        ) {
            Column(Modifier.fillMaxSize()) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        icon,
                        null,
                        Modifier.size(20.dp),
                        tint = MaterialTheme.colorScheme.primary
                    )
                    Spacer(Modifier.width(10.dp))
                    Text(
                        title,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.weight(1f)
                    )
                    IconButton(onClick = onDismiss, modifier = Modifier.size(36.dp)) {
                        Icon(Icons.Default.Close, "Закрыть")
                    }
                }
                HorizontalDivider(
                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f)
                )
                Column(
                    Modifier
                        .weight(1f)
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    content = content
                )
            }
        }
    }
}

@Composable
internal fun SpecRow(label: String, value: String) {
    Column(
        Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        Text(
            label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            value,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Medium,
            maxLines = 4,
            overflow = TextOverflow.Ellipsis
        )
    }
}