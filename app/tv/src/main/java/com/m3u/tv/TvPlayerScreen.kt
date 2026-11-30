package com.m3u.tv

import android.view.ViewGroup
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AspectRatio
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Forward10
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Replay10
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import androidx.tv.material3.Text
import com.m3u.core.foundation.util.basic.title
import com.m3u.data.database.model.Channel
import com.m3u.i18n.R.string
import kotlinx.coroutines.delay
import kotlinx.coroutines.yield

/** Guavaplayer: picture formats offered by the "Format" button. */
private enum class TvPictureFormat { FIT, FILL, ZOOM, RATIO_16_9, RATIO_4_3 }

private const val CONTROLS_TIMEOUT_MS = 5_000L
private const val SEEK_STEP_MS = 10_000L

/**
 * Guavaplayer full-screen player:
 * - controls hide by themselves after a few seconds, any key brings them back;
 * - "Format" button cycles fit / fill / zoom / 16:9 / 4:3;
 * - movies: left/right seek 10 s, progress bar;
 * - live TV: up/down zaps to the previous/next channel of the category.
 */
@Composable
fun TvPlayerScreen(
    player: Player?,
    channel: Channel?,
    isPlaying: Boolean,
    playbackState: Int,
    error: String? = null,
    onPlayPause: () -> Unit,
    onBack: () -> Unit,
    onClose: () -> Unit,
    onZap: (Int) -> Unit = {},
) {
    BackHandler(onBack = onBack)
    val playPauseFocusRequester = remember { FocusRequester() }
    val rootFocusRequester = remember { FocusRequester() }
    var controlsVisible by remember { mutableStateOf(true) }
    var lastInteraction by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var formatIndex by remember { mutableIntStateOf(0) }
    val format = TvPictureFormat.entries[formatIndex]
    var position by remember { mutableLongStateOf(0L) }
    var duration by remember { mutableLongStateOf(C.TIME_UNSET) }
    val isLive = player == null || duration == C.TIME_UNSET || player.isCurrentMediaItemLive

    fun touch() {
        lastInteraction = System.currentTimeMillis()
        controlsVisible = true
    }

    // Auto-hide
    LaunchedEffect(controlsVisible, lastInteraction) {
        if (controlsVisible) {
            delay(CONTROLS_TIMEOUT_MS)
            if (System.currentTimeMillis() - lastInteraction >= CONTROLS_TIMEOUT_MS) {
                controlsVisible = false
            }
        }
    }
    // Focus: buttons when visible, the root (to receive keys) when hidden
    LaunchedEffect(controlsVisible) {
        yield()
        runCatching {
            if (controlsVisible) playPauseFocusRequester.requestFocus()
            else rootFocusRequester.requestFocus()
        }
    }
    // Progress
    LaunchedEffect(player) {
        while (true) {
            player?.let {
                position = it.currentPosition
                duration = it.duration
            }
            delay(500)
        }
    }

    fun seek(delta: Long) {
        val p = player ?: return
        p.seekTo((p.currentPosition + delta).coerceIn(0L, p.duration.coerceAtLeast(0L)))
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .focusRequester(rootFocusRequester)
            .focusable()
            .onPreviewKeyEvent { event ->
                if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                if (event.key == Key.Back || event.key == Key.Escape) return@onPreviewKeyEvent false
                val wasHidden = !controlsVisible
                touch()
                if (!wasHidden) return@onPreviewKeyEvent false
                when (event.key) {
                    Key.DirectionUp, Key.ChannelUp -> {
                        if (isLive) onZap(-1)
                        true
                    }
                    Key.DirectionDown, Key.ChannelDown -> {
                        if (isLive) onZap(1)
                        true
                    }
                    Key.DirectionLeft, Key.MediaRewind -> {
                        if (!isLive) seek(-SEEK_STEP_MS)
                        true
                    }
                    Key.DirectionRight, Key.MediaFastForward -> {
                        if (!isLive) seek(SEEK_STEP_MS)
                        true
                    }
                    Key.MediaPlayPause -> {
                        onPlayPause()
                        true
                    }
                    else -> true // first press only shows the controls
                }
            }
    ) {
        if (player != null) {
            val frameModifier = when (format) {
                TvPictureFormat.RATIO_16_9 -> Modifier
                    .align(Alignment.Center)
                    .fillMaxHeight()
                    .aspectRatio(16f / 9f, matchHeightConstraintsFirst = true)
                TvPictureFormat.RATIO_4_3 -> Modifier
                    .align(Alignment.Center)
                    .fillMaxHeight()
                    .aspectRatio(4f / 3f, matchHeightConstraintsFirst = true)
                else -> Modifier.fillMaxSize()
            }
            AndroidView(
                factory = { context ->
                    PlayerView(context).apply {
                        useController = false
                        setKeepContentOnPlayerReset(true)
                        layoutParams = ViewGroup.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.MATCH_PARENT
                        )
                        isFocusable = false
                    }
                },
                update = { view ->
                    view.player = player
                    view.resizeMode = when (format) {
                        TvPictureFormat.FIT -> AspectRatioFrameLayout.RESIZE_MODE_FIT
                        TvPictureFormat.ZOOM -> AspectRatioFrameLayout.RESIZE_MODE_ZOOM
                        else -> AspectRatioFrameLayout.RESIZE_MODE_FILL
                    }
                },
                onRelease = { view -> view.player = null },
                modifier = frameModifier
            )
        }
        if (error != null) {
            Text(
                text = error,
                color = Color.White,
                fontSize = 18.sp,
                modifier = Modifier
                    .align(Alignment.Center)
                    .padding(48.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(Color(0xCC8B1E2D))
                    .padding(horizontal = 24.dp, vertical = 16.dp)
            )
        }

        AnimatedVisibility(
            visible = controlsVisible,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.align(Alignment.BottomCenter)
        ) {
            Column(
                verticalArrangement = Arrangement.spacedBy(14.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .background(
                        Brush.verticalGradient(
                            listOf(Color.Transparent, Color.Black.copy(alpha = 0.85f))
                        )
                    )
                    .padding(start = 40.dp, end = 40.dp, top = 48.dp, bottom = 28.dp)
            ) {
                Text(
                    text = channel?.title?.title().orEmpty(),
                    color = TvColors.TextPrimary,
                    fontSize = 26.sp,
                    fontWeight = FontWeight.SemiBold,
                    fontFamily = TvFonts.Body,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (!isLive && duration > 0) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = formatTime(position),
                            color = TvColors.TextSecondary,
                            fontSize = 14.sp,
                            fontFamily = TvFonts.Body,
                        )
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .padding(horizontal = 16.dp)
                                .height(6.dp)
                                .clip(RoundedCornerShape(3.dp))
                                .background(Color.White.copy(alpha = 0.25f))
                        ) {
                            Box(
                                Modifier
                                    .fillMaxHeight()
                                    .fillMaxWidth((position.toFloat() / duration).coerceIn(0f, 1f))
                                    .background(Color(0xFFF7A1B9))
                            )
                        }
                        Text(
                            text = formatTime(duration),
                            color = TvColors.TextSecondary,
                            fontSize = 14.sp,
                            fontFamily = TvFonts.Body,
                        )
                    }
                }
                Row(
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .clip(RoundedCornerShape(32.dp))
                        .background(Color.Black.copy(alpha = 0.6f))
                        .border(BorderStroke(1.dp, Color.White.copy(alpha = 0.18f)), RoundedCornerShape(32.dp))
                        .padding(12.dp)
                        .focusGroup()
                ) {
                    if (!isLive) {
                        TvIconActionButton(
                            icon = Icons.Rounded.Replay10,
                            contentDescription = stringResource(string.guava_player_rewind),
                            onClick = { touch(); seek(-SEEK_STEP_MS) }
                        )
                    }
                    TvIconActionButton(
                        icon = if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                        contentDescription = if (isPlaying) {
                            stringResource(string.tv_action_pause)
                        } else {
                            stringResource(string.tv_action_play)
                        },
                        onClick = { touch(); onPlayPause() },
                        focusRequester = playPauseFocusRequester
                    )
                    if (!isLive) {
                        TvIconActionButton(
                            icon = Icons.Rounded.Forward10,
                            contentDescription = stringResource(string.guava_player_forward),
                            onClick = { touch(); seek(SEEK_STEP_MS) }
                        )
                    }
                    TvIconActionButton(
                        icon = Icons.Rounded.AspectRatio,
                        contentDescription = stringResource(string.guava_player_format),
                        onClick = {
                            touch()
                            formatIndex = (formatIndex + 1) % TvPictureFormat.entries.size
                        }
                    )
                    TvIconActionButton(
                        icon = Icons.Rounded.Close,
                        contentDescription = stringResource(string.tv_action_close_player),
                        onClick = onClose
                    )
                    Spacer(Modifier.width(8.dp))
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = stringResource(string.guava_player_format) + " : " + formatLabel(format),
                            color = TvColors.TextPrimary,
                            fontSize = 15.sp,
                            fontFamily = TvFonts.Body,
                        )
                        Text(
                            text = playerStateText(playbackState) +
                                if (isLive) "  ·  " + stringResource(string.guava_player_zap_hint) else "",
                            color = TvColors.TextSecondary,
                            fontSize = 13.sp,
                            fontFamily = TvFonts.Body,
                            maxLines = 1
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun formatLabel(format: TvPictureFormat): String = when (format) {
    TvPictureFormat.FIT -> stringResource(string.guava_format_fit)
    TvPictureFormat.FILL -> stringResource(string.guava_format_fill)
    TvPictureFormat.ZOOM -> stringResource(string.guava_format_zoom)
    TvPictureFormat.RATIO_16_9 -> "16:9"
    TvPictureFormat.RATIO_4_3 -> "4:3"
}

private fun formatTime(ms: Long): String {
    if (ms <= 0) return "0:00"
    val total = ms / 1000
    val h = total / 3600
    val m = (total % 3600) / 60
    val s = total % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
}

@Composable
private fun playerStateText(playbackState: Int): String = when (playbackState) {
    Player.STATE_BUFFERING -> stringResource(string.feat_channel_playback_state_buffering)
    Player.STATE_READY -> stringResource(string.feat_channel_playback_state_ready)
    Player.STATE_ENDED -> stringResource(string.feat_channel_playback_state_ended)
    else -> stringResource(string.feat_channel_playback_state_idle)
}
