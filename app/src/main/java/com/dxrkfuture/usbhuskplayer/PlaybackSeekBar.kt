package com.dxrkfuture.usbhuskplayer

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.dxrkfuture.usbhuskplayer.Utils.AppContext.context
import com.dxrkfuture.usbhuskplayer.Utils.AppDatabase
import com.dxrkfuture.usbhuskplayer.Utils.GlobalUtils
import com.dxrkfuture.usbhuskplayer.Utils.PlayerController
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun PlaybackSeekBar(
    modifier: Modifier = Modifier,
    showTimeLabels: Boolean = true,
) {
    val isPlaying by PlayerController.isPlaying.collectAsState()
    val currentTrack by PlayerController.currentTrack.collectAsState()

    var durationMs by remember { mutableLongStateOf(0L) }
    var playbackPositionMs by remember { mutableLongStateOf(0L) }
    var dragFraction by remember { mutableFloatStateOf(0f) }

    val interactionSource = remember { MutableInteractionSource() }
    val isDragging by interactionSource.collectIsDraggedAsState()
    val scope = rememberCoroutineScope()

    val animatable = remember { Animatable(0f) }

    // Целевая фракция после seek (блокировка до подтверждения)
    var seekTargetFraction by remember { mutableFloatStateOf(-1f) }

    // ── Загрузка длительности при смене трека ─────────────────────────────
    LaunchedEffect(currentTrack?.path) {
        playbackPositionMs = 0L
        seekTargetFraction = -1f
        animatable.snapTo(0f)

        var d = GlobalUtils.getCurrentTrackDurationMs()
        if (d == 0L) {
            val path = currentTrack?.path
            if (path != null) {
                val appContext = context?.applicationContext
                d = withContext(Dispatchers.IO) {
                    val db = appContext?.let { AppDatabase.getDatabase(it) }
                    db?.audioMetadataDao()?.getMetadata(path)?.duration ?: 0L
                }
            }
        }
        durationMs = if (d > 0) d else 0L
    }

    // ── Цикл обновления позиции (каждые 500 мс) ───────────────────────────
    // Отдельная корутина, которая только обновляет playbackPositionMs и
    // вычисляет текущую целевую фракцию.
    val targetFractionState = remember { mutableFloatStateOf(0f) }
    LaunchedEffect(currentTrack?.path) {
        while (true) {
            val newDuration = GlobalUtils.getCurrentTrackDurationMs()
            if (newDuration > 0 && newDuration != durationMs) {
                durationMs = newDuration
            }

            if (!isDragging) {
                val newPos = GlobalUtils.getCurrentPositionMs()
                playbackPositionMs = newPos

                if (durationMs > 0) {
                    val target = (newPos.toFloat() / durationMs).coerceIn(0f, 1f)
                    targetFractionState.floatValue = target
                }
            }

            delay(500L)
        }
    }

    // ── Анимация (реагирует на изменение targetFraction и isPlaying) ──────
    LaunchedEffect(targetFractionState.floatValue, isPlaying) {
        if (!isDragging && seekTargetFraction < 0f) {
            if (isPlaying) {
                // Плавная анимация к цели
                animatable.animateTo(
                    targetFractionState.floatValue,
                    animationSpec = tween(600)
                )
            } else {
                // При паузе: немедленно в текущую позицию (без анимации)
                val currentPos = GlobalUtils.getCurrentPositionMs()
                playbackPositionMs = currentPos
                val currentFraction = if (durationMs > 0) (currentPos.toFloat() / durationMs).coerceIn(0f, 1f) else 0f
                animatable.snapTo(currentFraction)
            }
        }
    }

    // ── Логика seek (остаётся без изменений) ──────────────────────────────
    LaunchedEffect(currentTrack?.path) {
        // Дополнительный наблюдатель за подтверждением seek
        while (true) {
            if (seekTargetFraction >= 0f) {
                val newPos = GlobalUtils.getCurrentPositionMs()
                if (durationMs > 0) {
                    val targetPosMs = (seekTargetFraction * durationMs).toLong()
                    if (newPos >= targetPosMs - 100 || newPos == 0L) {
                        seekTargetFraction = -1f
                    }
                }
            }
            delay(500L)
        }
    }

    // Отображаемая фракция (приоритет: драг, seekTarget, анимация)
    val displayFraction = when {
        isDragging            -> dragFraction
        seekTargetFraction >= 0f -> seekTargetFraction
        else                  -> animatable.value
    }

    Column(modifier = modifier) {
        Slider(
            value = displayFraction,
            onValueChange = { f ->
                dragFraction = f
                playbackPositionMs = (f * durationMs).toLong()
            },
            onValueChangeFinished = {
                val seekMs = (dragFraction * durationMs).toLong()
                seekTargetFraction = dragFraction
                scope.launch { animatable.snapTo(dragFraction) }
                PlayerController.seekTo(seekMs)
            },
            interactionSource = interactionSource,
            colors = SliderDefaults.colors(
                thumbColor = MaterialTheme.colorScheme.primary,
                activeTrackColor = MaterialTheme.colorScheme.primary,
                inactiveTrackColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.24f),
            ),
            modifier = Modifier.fillMaxWidth(),
        )

        if (showTimeLabels && durationMs > 0) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = formatMs(playbackPositionMs),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    text = formatMs(durationMs),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

private fun formatMs(ms: Long): String {
    val totalSec = ms / 1000L
    val h = totalSec / 3600
    val m = (totalSec % 3600) / 60
    val s = totalSec % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, s)
    else "%d:%02d".format(m, s)
}