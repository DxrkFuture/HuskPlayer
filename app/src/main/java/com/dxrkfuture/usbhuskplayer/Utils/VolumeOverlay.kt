package com.dxrkfuture.usbhuskplayer.Utils

import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.VolumeDown
import androidx.compose.material.icons.filled.VolumeMute
import androidx.compose.material.icons.filled.VolumeOff
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

// ─── Volume Overlay State Controller ─────────────────────────────────────────

object VolumeOverlayController {
    const val VOLUME_MIN = 0
    const val VOLUME_MAX = 100

    private val _volume = MutableStateFlow(100)
    val volume: StateFlow<Int> = _volume.asStateFlow()

    private val _visible = MutableStateFlow(false)
    val visible: StateFlow<Boolean> = _visible.asStateFlow()

    /** Показать оверлей с новым значением громкости (вызывается из onKeyDown) */
    fun show(volumePercent: Int) {
        _volume.value = volumePercent.coerceIn(VOLUME_MIN, VOLUME_MAX)
        _visible.value = true
    }

    /** Скрыть вручную (вызывается таймером или свайпом) */
    fun hide() {
        _visible.value = false
    }

    /** Изменить громкость из слайдера (применяет и сохраняет) */
    fun setVolume(volumePercent: Int) {
        val clamped = volumePercent.coerceIn(VOLUME_MIN, VOLUME_MAX)
        _volume.value = clamped
        GlobalUtils.setFilterVolume(clamped)
    }

    /** Синхронизировать начальное значение при старте приложения */
    fun syncFromGlobal() {
        _volume.value = GlobalUtils.getFilterVolume().coerceIn(VOLUME_MIN, VOLUME_MAX)
    }
}

// ─── VolumeOverlay Composable ─────────────────────────────────────────────────

@Composable
fun VolumeOverlay(modifier: Modifier = Modifier) {
    val visible by VolumeOverlayController.visible.collectAsState()
    val volume by VolumeOverlayController.volume.collectAsState()

    // Автоскрытие через 2.5 секунды после последнего изменения
    // Каждый раз когда меняется volume (или появляется visible), таймер перезапускается
    LaunchedEffect(visible, volume) {
        if (visible) {
            delay(2500)
            VolumeOverlayController.hide()
        }
    }

    AnimatedVisibility(
        visible = visible,
        modifier = modifier,
        enter = slideInVertically(
            initialOffsetY = { -it },
            animationSpec = spring(
                dampingRatio = Spring.DampingRatioMediumBouncy,
                stiffness = Spring.StiffnessMediumLow
            )
        ) + fadeIn(animationSpec = tween(150)),
        exit = slideOutVertically(
            targetOffsetY = { -it },
            animationSpec = tween(250, easing = FastOutLinearInEasing)
        ) + fadeOut(animationSpec = tween(200))
    ) {
        VolumeOverlayCard(volume = volume)
    }
}

@Composable
private fun VolumeOverlayCard(volume: Int) {
    val colorScheme = MaterialTheme.colorScheme

    // Цвет акцента зависит от уровня громкости
    val accentColor by animateColorAsState(
        targetValue = when {
            volume == 0   -> colorScheme.error
            volume <= 30  -> colorScheme.tertiary
            else          -> colorScheme.primary
        },
        animationSpec = tween(300),
        label = "volumeAccentColor"
    )

    // Заглушить при нажатии на иконку
    var isMuted by remember { mutableStateOf(false) }
    var volumeBeforeMute by remember { mutableIntStateOf(volume) }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp)
    ) {
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(20.dp),
            color = colorScheme.surface,
            tonalElevation = 12.dp,
            shadowElevation = 16.dp
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)
            ) {
                // ── Верхняя строка: иконка + процент ─────────────────────────
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    // Иконка громкости (нажимаемая — mute/unmute)
                    IconButton(
                        onClick = {
                            if (isMuted) {
                                VolumeOverlayController.setVolume(volumeBeforeMute)
                                isMuted = false
                            } else {
                                volumeBeforeMute = volume
                                VolumeOverlayController.setVolume(0)
                                isMuted = true
                            }
                        },
                        modifier = Modifier.size(36.dp)
                    ) {
                        val icon = when {
                            volume == 0    -> Icons.Default.VolumeOff
                            volume < 50    -> Icons.Default.VolumeDown
                            else           -> Icons.Default.VolumeUp
                        }
                        Icon(
                            imageVector = icon,
                            contentDescription = if (isMuted) "Включить звук" else "Заглушить",
                            tint = accentColor,
                            modifier = Modifier.size(22.dp)
                        )
                    }

                    Spacer(Modifier.weight(1f))

                    // Процент громкости с анимацией
                    val animatedVolume by animateIntAsState(
                        targetValue = volume,
                        animationSpec = tween(200),
                        label = "volumeNumber"
                    )

                    Text(
                        text = "$animatedVolume%",
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = accentColor,
                        textAlign = TextAlign.End
                    )
                }

                Spacer(Modifier.height(2.dp))

                // ── Горизонтальный слайдер ────────────────────────────────────
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    // Мини-метка "0"
                    Text(
                        text = "0",
                        fontSize = 10.sp,
                        color = colorScheme.onSurface.copy(alpha = 0.35f)
                    )

                    Slider(
                        value = volume.toFloat(),
                        onValueChange = { newVal ->
                            isMuted = false
                            VolumeOverlayController.setVolume(newVal.toInt())
                        },
                        valueRange = 0f..100f,
                        colors = SliderDefaults.colors(
                            thumbColor = accentColor,
                            activeTrackColor = accentColor,
                            inactiveTrackColor = colorScheme.onSurface.copy(alpha = 0.12f)
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .padding(horizontal = 4.dp)
                    )

                    // Мини-метка "100%"
                    Text(
                        text = "100",
                        fontSize = 10.sp,
                        color = colorScheme.onSurface.copy(alpha = 0.35f)
                    )
                }

                // ── Подсказки под слайдером ───────────────────────────────────
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 4.dp),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    // Делаем маленькие риски для 0%, 50%, 100%
                    listOf("", "50%", "100%", "").forEachIndexed { i, label ->
                        Text(
                            text = label,
                            fontSize = 9.sp,
                            color = colorScheme.onSurface.copy(alpha = 0.3f)
                        )
                    }
                }
            }
        }
    }
}