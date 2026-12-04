package com.dxrkfuture.usbhuskplayer

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.dxrkfuture.usbhuskplayer.Utils.AppDatabase
import com.dxrkfuture.usbhuskplayer.Utils.GlobalUtils
import com.dxrkfuture.usbhuskplayer.Utils.PlayerController
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlaybackSeekBar(
    modifier: Modifier = Modifier,
    showTimeLabels: Boolean = true,
    activeColor: Color = MaterialTheme.colorScheme.primary,
    inactiveColor: Color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.16f),
    labelColor: Color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f)
) {
    val isPlaying by PlayerController.isPlaying.collectAsState()
    val currentTrack by PlayerController.currentTrack.collectAsState()

    val context = LocalContext.current

    var durationMs by remember { mutableLongStateOf(0L) }
    var playbackPositionMs by remember { mutableLongStateOf(0L) }
    var dragFraction by remember { mutableFloatStateOf(0f) }

    val interactionSource = remember { MutableInteractionSource() }
    val isDragging by interactionSource.collectIsDraggedAsState()
    val scope = rememberCoroutineScope()

    val animatable = remember { Animatable(0f) }
    var seekTargetFraction by remember { mutableFloatStateOf(-1f) }

    LaunchedEffect(currentTrack?.path, currentTrack?.metadata?.get("duration")) {
        val path = currentTrack?.path
        val isNet = com.dxrkfuture.usbhuskplayer.streaming.isNetworkStreamUrl(path)
        var d = GlobalUtils.getCurrentTrackDurationMs()
        if (d <= 0L) {
            d = currentTrack?.metadata?.get("duration")?.toLongOrNull() ?: 0L
        }
        if (d <= 0L && path != null && !isNet) {
            d = withContext(Dispatchers.IO) {
                val db = AppDatabase.getDatabase(context.applicationContext)
                db.audioMetadataDao().getMetadata(path)?.duration ?: 0L
            }
        }
        durationMs = if (d > 0) d else 0L
    }

    LaunchedEffect(currentTrack?.path) {
        playbackPositionMs = 0L
        seekTargetFraction = -1f
        animatable.snapTo(0f)
    }

    val targetFractionState = remember { mutableFloatStateOf(0f) }
    LaunchedEffect(currentTrack?.path) {
        while (true) {
            val newDuration = GlobalUtils.getCurrentTrackDurationMs()
            if (newDuration != durationMs && newDuration > 0L) {
                durationMs = newDuration
            }

            if (!isDragging) {
                val newPos = GlobalUtils.getCurrentPositionMs()
                playbackPositionMs = newPos

                if (durationMs > 0) {
                    val target = (newPos.toFloat() / durationMs).coerceIn(0f, 1f)
                    targetFractionState.floatValue = target
                } else {
                    targetFractionState.floatValue = 0f
                }
            }

            delay(500L)
        }
    }

    LaunchedEffect(targetFractionState.floatValue, isPlaying) {
        if (!isDragging && seekTargetFraction < 0f) {
            if (isPlaying) {
                animatable.animateTo(
                    targetFractionState.floatValue,
                    animationSpec = tween(durationMillis = 420, easing = LinearEasing)
                )
            } else {
                val currentPos = GlobalUtils.getCurrentPositionMs()
                playbackPositionMs = currentPos
                val currentFraction = if (durationMs > 0) {
                    (currentPos.toFloat() / durationMs).coerceIn(0f, 1f)
                } else 0f
                animatable.snapTo(currentFraction)
            }
        }
    }

    LaunchedEffect(currentTrack?.path) {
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

    val displayFraction = when {
        isDragging -> dragFraction
        seekTargetFraction >= 0f -> seekTargetFraction
        else -> animatable.value
    }

    val thumbSize by animateDpAsState(
        targetValue = if (isDragging) 14.dp else 8.dp,
        animationSpec = tween(150),
        label = "seekThumbSize"
    )
    val trackHeight by animateDpAsState(
        targetValue = if (isDragging) 4.dp else 2.5.dp,
        animationSpec = tween(150),
        label = "seekTrackHeight"
    )

    val seekEnabled = durationMs > 0L

    Column(modifier = modifier) {
        if (!seekEnabled) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(26.dp),
                contentAlignment = Alignment.Center
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(2.5.dp)
                        .clip(CircleShape)
                        .background(inactiveColor)
                )
            }
            if (showTimeLabels) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 2.dp, vertical = 2.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = formatMs(playbackPositionMs),
                        style = MaterialTheme.typography.labelMedium.copy(
                            fontFeatureSettings = "tnum"
                        ),
                        color = labelColor
                    )
                    Text(
                        text = stringResource(R.string.player_live_stream),
                        style = MaterialTheme.typography.labelMedium,
                        color = activeColor
                    )
                }
            }
        } else {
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
                    thumbColor = activeColor,
                    activeTrackColor = activeColor,
                    inactiveTrackColor = inactiveColor
                ),
                thumb = {
                    Box(
                        modifier = Modifier
                            .size(20.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Box(
                            modifier = Modifier
                                .size(thumbSize)
                                .clip(CircleShape)
                                .background(activeColor)
                        )
                    }
                },
                track = { sliderState ->
                    val fraction = ((sliderState.value - sliderState.valueRange.start) /
                        (sliderState.valueRange.endInclusive - sliderState.valueRange.start)
                        ).coerceIn(0f, 1f)
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(trackHeight)
                            .clip(CircleShape)
                            .background(inactiveColor)
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth(fraction)
                                .fillMaxHeight()
                                .clip(CircleShape)
                                .background(activeColor)
                        )
                    }
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(26.dp),
            )

            if (showTimeLabels && durationMs > 0) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 2.dp, vertical = 2.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = formatMs(playbackPositionMs),
                        style = MaterialTheme.typography.labelMedium.copy(
                            fontFeatureSettings = "tnum"
                        ),
                        color = labelColor
                    )
                    Text(
                        text = formatMs(durationMs),
                        style = MaterialTheme.typography.labelMedium.copy(
                            fontFeatureSettings = "tnum"
                        ),
                        color = labelColor
                    )
                }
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
