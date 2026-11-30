package com.m3u.tv

import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.LiveTv
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.VideoLibrary
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Icon
import androidx.tv.material3.Text
import com.m3u.data.database.model.Channel
import com.m3u.data.database.model.DataSource
import com.m3u.data.database.model.Playlist
import com.m3u.data.database.model.type
import com.m3u.i18n.R.string
import kotlinx.coroutines.yield

/**
 * Guavaplayer: Smarters-like home. Three big tiles (live TV, movies, series)
 * and a "resume" tile for the last watched channel.
 */
@Composable
internal fun GuavaHomeScreen(
    state: TvUiState,
    onPlaylist: (Playlist) -> Unit,
    onPlayRecent: () -> Unit,
) {
    val live = state.playlists.firstOrNull { it.type == DataSource.Xtream.TYPE_LIVE }
    val movies = state.playlists.firstOrNull { it.type == DataSource.Xtream.TYPE_VOD }
    val series = state.playlists.firstOrNull { it.type == DataSource.Xtream.TYPE_SERIES }
    val others = state.playlists.filter { it.type == null }
    val firstFocus = remember { FocusRequester() }

    LaunchedEffect(state.playlists.isNotEmpty()) {
        if (state.playlists.isNotEmpty()) {
            yield()
            runCatching { firstFocus.requestFocus() }
        }
    }

    Column(
        verticalArrangement = Arrangement.spacedBy(24.dp),
        modifier = Modifier
            .fillMaxSize()
            .padding(start = 32.dp, top = 40.dp, end = 40.dp, bottom = 32.dp)
    ) {
        Text(
            text = "Guavaplayer",
            color = TvColors.TextPrimary,
            fontFamily = TvFonts.Body,
            fontSize = 34.sp,
            fontWeight = FontWeight.Bold,
        )
        Row(
            horizontalArrangement = Arrangement.spacedBy(24.dp),
            modifier = Modifier
                .fillMaxWidth()
                .height(220.dp)
                .focusGroup()
        ) {
            val tiles = buildList {
                live?.let { add(Triple(it, Icons.Rounded.LiveTv, stringResource(string.guava_tab_live))) }
                movies?.let { add(Triple(it, Icons.Rounded.Movie, stringResource(string.guava_tab_movies))) }
                series?.let { add(Triple(it, Icons.Rounded.VideoLibrary, stringResource(string.guava_tab_series))) }
                others.take(3).forEach { add(Triple(it, Icons.Rounded.LiveTv, it.title)) }
            }
            tiles.forEachIndexed { index, (playlist, icon, label) ->
                HomeTile(
                    label = label,
                    detail = (state.counts[playlist] ?: 0).toString(),
                    icon = icon,
                    colors = TILE_GRADIENTS[index % TILE_GRADIENTS.size],
                    onClick = { onPlaylist(playlist) },
                    focusRequester = firstFocus.takeIf { index == 0 },
                    modifier = Modifier.weight(1f)
                )
            }
        }
        state.recent?.let { recent ->
            ResumeTile(channel = recent, onClick = onPlayRecent)
        }
    }
}

@Composable
private fun HomeTile(
    label: String,
    detail: String,
    icon: ImageVector,
    colors: List<Color>,
    onClick: () -> Unit,
    focusRequester: FocusRequester?,
    modifier: Modifier = Modifier,
) {
    FocusFrame(
        onClick = onClick,
        focusRequester = focusRequester,
        focusedScale = 1.05f,
        shape = RoundedCornerShape(20.dp),
        modifier = modifier.fillMaxSize()
    ) { _ ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Brush.linearGradient(colors))
                .padding(24.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = Color.White,
                modifier = Modifier
                    .size(72.dp)
                    .align(Alignment.TopStart)
            )
            Column(modifier = Modifier.align(Alignment.BottomStart)) {
                Text(
                    text = label,
                    color = Color.White,
                    fontFamily = TvFonts.Body,
                    fontSize = 28.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = detail,
                    color = Color.White.copy(alpha = 0.8f),
                    fontFamily = TvFonts.Body,
                    fontSize = 16.sp,
                )
            }
        }
    }
}

@Composable
private fun ResumeTile(channel: Channel, onClick: () -> Unit) {
    FocusFrame(
        onClick = onClick,
        focusedScale = 1.03f,
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier.fillMaxWidth()
    ) { focused ->
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 16.dp)
        ) {
            Icon(
                imageVector = Icons.Rounded.PlayArrow,
                contentDescription = null,
                tint = if (focused) TvColors.OnFocus else TvColors.TextPrimary,
                modifier = Modifier.size(32.dp)
            )
            Text(
                text = stringResource(string.guava_resume, channel.title),
                color = if (focused) TvColors.OnFocus else TvColors.TextPrimary,
                fontFamily = TvFonts.Body,
                fontSize = 20.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

private val TILE_GRADIENTS = listOf(
    listOf(Color(0xFF1E8E5A), Color(0xFF0F4D33)),
    listOf(Color(0xFFE2557A), Color(0xFF7A1F3D)),
    listOf(Color(0xFF6C5CE7), Color(0xFF2E2470)),
    listOf(Color(0xFF2D9CDB), Color(0xFF124A6B)),
)
