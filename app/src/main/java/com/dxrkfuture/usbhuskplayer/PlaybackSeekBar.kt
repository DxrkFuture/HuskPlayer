package com.dxrkfuture.usbhuskplayer

import androidx.compose.animation.core.animateFloatAsState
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
import kotlinx.coroutines.withContext

/**
 * PlaybackSeekBar — полоса прогресса с перемоткой.
 *
 * Использует GlobalUtils.getCurrentPositionMs() для текущей позиции
 * и PlayerController.seekTo() для перемотки.
 *
 * Вставка в MiniPlayer (компактный вид, без меток времени):
 *   PlaybackSeekBar(showTimeLabels = false, modifier = Modifier.fillMaxWidth())
 *
 * Вставка в ExpandedPlayer (полный вид с метками):
 *   PlaybackSeekBar(showTimeLabels = true, modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp))
 */
@Composable
fun PlaybackSeekBar(
    modifier: Modifier = Modifier,
    showTimeLabels: Boolean = true,
) {
    val isPlaying by PlayerController.isPlaying.collectAsState()

    var durationMs by remember { mutableLongStateOf(0L) }

    val interactionSource = remember { MutableInteractionSource() }
    val isDragging by interactionSource.collectIsDraggedAsState()

    var playbackPositionMs by remember { mutableLongStateOf(0L) }
    var dragFraction by remember { mutableFloatStateOf(0f) }

    LaunchedEffect(Unit) {
        // Сразу устанавливаем позицию (даже на паузе)
        playbackPositionMs = GlobalUtils.getCurrentPositionMs()

        // Пытаемся получить длительность из кэша
        var d = GlobalUtils.getCurrentTrackDurationMs()
        if (d == 0L) {
            val path = GlobalUtils.getPlaybackState()?.currentFilePath
            if (path != null) {
                // Загружаем из базы данных в фоновом потоке
                val appContext = context?.applicationContext  // явно берём application context
                d = withContext(Dispatchers.IO) {
                    val db = appContext?.let { AppDatabase.getDatabase(it) }
                    db?.audioMetadataDao()?.getMetadata(path)?.duration ?: 0L
                }
            }
        }
        if (d > 0) durationMs = d

        while (true) {
            val newDuration = GlobalUtils.getCurrentTrackDurationMs()
            if (newDuration > 0) durationMs = newDuration

            if (!isDragging && isPlaying) {
                playbackPositionMs = GlobalUtils.getCurrentPositionMs()
            }
            delay(500L)
        }
    }

    val currentTrack by PlayerController.currentTrack.collectAsState()
    LaunchedEffect(currentTrack?.path) {
        // При смене трека также обновляем позицию и длительность
        playbackPositionMs = GlobalUtils.getCurrentPositionMs()
        val d = GlobalUtils.getCurrentTrackDurationMs()
        if (d > 0) durationMs = d
    }

    // Fraction для слайдера: если тащим — dragFraction, иначе считаем из позиции
    val fraction = if (isDragging) {
        dragFraction
    } else {
        if (durationMs > 0) (playbackPositionMs.toFloat() / durationMs).coerceIn(0f, 1f) else 0f
    }

    // Плавная анимация только когда НЕ тащим (чтобы drag был мгновенным)
    val animatedFraction by animateFloatAsState(
        targetValue   = fraction,
        animationSpec = if (isDragging) tween(0) else tween(400),
        label         = "seekbar"
    )

    Column(modifier = modifier) {
        Slider(
            value             = animatedFraction,
            onValueChange     = { f ->
                dragFraction = f
                // Немедленный визуальный фидбек позиции
                playbackPositionMs = (f * durationMs).toLong()
            },
            onValueChangeFinished = {
                // Фиксируем seek только когда отпустили — не спамим нативный слой
                val seekMs = (dragFraction * durationMs).toLong()
                PlayerController.seekTo(seekMs)
            },
            interactionSource = interactionSource,
            colors = SliderDefaults.colors(
                thumbColor         = MaterialTheme.colorScheme.primary,
                activeTrackColor   = MaterialTheme.colorScheme.primary,
                inactiveTrackColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.24f),
            ),
            modifier = Modifier.fillMaxWidth(),
        )

        // Метки времени: показываем всегда когда длительность известна,
        // независимо от состояния воспроизведения.
        if (showTimeLabels && durationMs > 0) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment     = Alignment.CenterVertically
            ) {
                Text(
                    text  = formatMs(playbackPositionMs),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    text  = formatMs(durationMs),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

/** Форматирует миллисекунды в "M:SS" или "H:MM:SS" */
private fun formatMs(ms: Long): String {
    val totalSec = ms / 1000L
    val h = totalSec / 3600
    val m = (totalSec % 3600) / 60
    val s = totalSec % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, s)
    else "%d:%02d".format(m, s)
}