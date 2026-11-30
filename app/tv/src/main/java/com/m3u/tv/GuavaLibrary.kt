package com.m3u.tv

import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.media3.ui.compose.SURFACE_TYPE_TEXTURE_VIEW
import androidx.media3.ui.compose.PlayerSurface
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.tv.material3.Text
import coil.compose.AsyncImage
import com.m3u.data.database.model.Channel
import com.m3u.data.database.model.DataSource
import com.m3u.data.database.model.Playlist
import com.m3u.data.database.model.type
import com.m3u.i18n.R.string
import kotlinx.coroutines.yield

/**
 * Guavaplayer: TiviMate-like library.
 * Tabs (live / movies / series) on top, categories on the left, channels in the middle,
 * preview of the focused channel on the right. Movies and series use a poster grid.
 */
@Composable
internal fun GuavaLibraryScreen(
    state: TvUiState,
    onPlaylist: (Playlist) -> Unit,
    onPlay: (Channel) -> Unit,
    viewModel: TvHomeViewModel = hiltViewModel(),
) {
    val selected = state.selectedPlaylist
    val isLive = selected?.type == null || selected.type == DataSource.Xtream.TYPE_LIVE
    var focusedChannel by remember { mutableStateOf<Channel?>(null) }
    val categoryFocus = remember { FocusRequester() }
    val player by viewModel.player.collectAsStateWithLifecycle()
    val currentChannel by viewModel.currentChannel.collectAsStateWithLifecycle()
    val playbackError by viewModel.playbackError.collectAsStateWithLifecycle()
    val previewKey by viewModel.previewKey.collectAsStateWithLifecycle()
    val fullscreenActive by viewModel.fullscreenActive.collectAsStateWithLifecycle()
    val seriesState by viewModel.series.collectAsStateWithLifecycle()
    val isSeries = selected?.type == DataSource.Xtream.TYPE_SERIES

    // Leaving the library stops the mini player.
    DisposableEffect(Unit) {
        onDispose { viewModel.releasePlayer() }
    }

    LaunchedEffect(selected?.url, state.categories.isNotEmpty()) {
        if (state.categories.isNotEmpty()) {
            yield()
            runCatching { categoryFocus.requestFocus() }
        }
    }

    Box(Modifier.fillMaxSize()) {
    Column(
        verticalArrangement = Arrangement.spacedBy(16.dp),
        modifier = Modifier
            .fillMaxSize()
            .padding(start = 24.dp, top = 24.dp, end = 32.dp, bottom = 16.dp)
    ) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth()
        ) {
        // Tabs: one per playlist (Xtream accounts give live / movies / series)
        LazyRow(
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier
                .weight(1f)
                .focusGroup()
        ) {
            items(state.playlists, key = { it.url }) { playlist ->
                FocusFrame(
                    onClick = { onPlaylist(playlist) },
                    selected = playlist.url == selected?.url,
                    focusedScale = 1.04f,
                    shape = RoundedCornerShape(20.dp),
                ) { focused ->
                    Text(
                        text = playlistLabel(playlist) + "  ·  " + (state.counts[playlist] ?: 0),
                        color = if (focused) TvColors.OnFocus else TvColors.TextPrimary,
                        fontFamily = TvFonts.Body,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        modifier = Modifier.padding(horizontal = 18.dp, vertical = 10.dp)
                    )
                }
            }
        }
        GuavaSearchField(
            query = state.searchQuery,
            onQueryChange = { query ->
                if (query.isBlank()) {
                    viewModel.search("")
                    state.categories.firstOrNull()?.let { viewModel.selectCategory(it.name) }
                } else {
                    viewModel.search(query)
                }
            },
            modifier = Modifier.width(260.dp)
        )
        FocusFrame(
            onClick = viewModel::cyclePreferredLanguage,
            focusedScale = 1.04f,
            shape = RoundedCornerShape(20.dp),
        ) { focused ->
            Text(
                text = stringResource(
                    string.guava_language_first,
                    state.preferredLanguage ?: stringResource(string.guava_language_none)
                ),
                color = if (focused) TvColors.OnFocus else TvColors.TextPrimary,
                fontFamily = TvFonts.Body,
                fontSize = 15.sp,
                maxLines = 1,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp)
            )
        }
        }

        Row(
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
        ) {
            // Categories
            LazyColumn(
                verticalArrangement = Arrangement.spacedBy(6.dp),
                contentPadding = PaddingValues(vertical = 4.dp),
                modifier = Modifier
                    .width(210.dp)
                    .fillMaxHeight()
                    .background(TvColors.Surface.copy(alpha = 0.55f), RoundedCornerShape(12.dp))
                    .padding(8.dp)
                    .focusGroup()
            ) {
                if (state.searchQuery.isNotBlank()) {
                    item(key = TvUiState.SEARCH_CATEGORY) {
                        FocusFrame(
                            onClick = { viewModel.selectCategory(TvUiState.SEARCH_CATEGORY) },
                            onFocus = { viewModel.selectCategory(TvUiState.SEARCH_CATEGORY) },
                            selected = state.selectedCategory == TvUiState.SEARCH_CATEGORY,
                            focusedScale = 1.02f,
                            focusedBorderWidth = 2.dp,
                            modifier = Modifier.fillMaxWidth()
                        ) { focused ->
                            Text(
                                text = stringResource(string.guava_search_results, state.searchResults.size),
                                color = if (focused) TvColors.OnFocus else Color(0xFFF7A1B9),
                                fontFamily = TvFonts.Body,
                                fontSize = 15.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)
                            )
                        }
                    }
                }
                itemsIndexed(state.categories, key = { _, c -> c.name }) { index, category ->
                    val isSelected = category.name == state.selectedCategory
                    FocusFrame(
                        onClick = { viewModel.selectCategory(category.name) },
                        onFocus = { viewModel.selectCategory(category.name) },
                        selected = isSelected,
                        focusedScale = 1.02f,
                        focusedBorderWidth = 2.dp,
                        focusRequester = categoryFocus.takeIf {
                            isSelected || (state.selectedCategory == null && index == 0)
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) { focused ->
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 10.dp)
                        ) {
                            Text(
                                text = category.name.ifBlank { "—" },
                                color = if (focused) TvColors.OnFocus else TvColors.TextPrimary,
                                fontFamily = TvFonts.Body,
                                fontSize = 15.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            Text(
                                text = category.count.toString(),
                                color = if (focused) TvColors.OnFocus else TvColors.TextSecondary,
                                fontFamily = TvFonts.Body,
                                fontSize = 13.sp,
                            )
                        }
                    }
                }
            }

            if (isLive) {
                // Channel list
                LazyColumn(
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    contentPadding = PaddingValues(vertical = 4.dp),
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .focusGroup()
                ) {
                    itemsIndexed(state.categoryChannels, key = { _, c -> c.id }) { index, channel ->
                        FocusFrame(
                            onClick = { viewModel.previewOrFullscreen(channel) },
                            onFocus = { focusedChannel = channel },
                            selected = channel.id == currentChannel?.id,
                            focusedScale = 1.02f,
                            focusedBorderWidth = 2.dp,
                            modifier = Modifier.fillMaxWidth()
                        ) { focused ->
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 8.dp)
                            ) {
                                Text(
                                    text = (index + 1).toString(),
                                    color = if (focused) TvColors.OnFocus else TvColors.TextMuted,
                                    fontFamily = TvFonts.Body,
                                    fontSize = 14.sp,
                                    modifier = Modifier.width(44.dp)
                                )
                                ChannelLogo(channel.cover, Modifier.size(width = 64.dp, height = 40.dp))
                                Spacer(Modifier.width(14.dp))
                                Text(
                                    text = channel.title,
                                    color = if (focused) TvColors.OnFocus else TvColors.TextPrimary,
                                    fontFamily = TvFonts.Body,
                                    fontSize = 17.sp,
                                    fontWeight = FontWeight.Medium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }

                // Mini player (Smarters-like) + info of the focused channel
                Column(
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier
                        .width(330.dp)
                        .fillMaxHeight()
                ) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .fillMaxWidth()
                            .aspectRatio(16f / 9f)
                            .clip(RoundedCornerShape(12.dp))
                            .background(Color.Black)
                    ) {
                        val previewPlayer = player
                        if (previewPlayer != null && currentChannel != null && !fullscreenActive) {
                            androidx.compose.runtime.key(previewKey) {
                                PlayerSurface(
                                    player = previewPlayer,
                                    surfaceType = SURFACE_TYPE_TEXTURE_VIEW,
                                    modifier = Modifier.fillMaxSize()
                                )
                            }
                            playbackError?.let { message ->
                                Text(
                                    text = message,
                                    color = Color.White,
                                    fontFamily = TvFonts.Body,
                                    fontSize = 12.sp,
                                    maxLines = 4,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier
                                        .align(Alignment.BottomCenter)
                                        .fillMaxWidth()
                                        .background(Color(0xCC8B1E2D))
                                        .padding(8.dp)
                                )
                            }
                        } else {
                            Text(
                                text = stringResource(string.guava_preview_hint),
                                color = TvColors.TextSecondary,
                                fontFamily = TvFonts.Body,
                                fontSize = 15.sp,
                                modifier = Modifier.padding(24.dp)
                            )
                        }
                    }
                    val info = focusedChannel?.takeIf { it.playlistUrl == selected?.url }
                        ?: currentChannel
                        ?: state.categoryChannels.firstOrNull()
                    val nowPlaying by viewModel.nowPlaying.collectAsStateWithLifecycle()
                    LaunchedEffect(info?.id) { viewModel.loadNowPlaying(info) }
                    if (info != null) {
                        Column(
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f)
                                .background(TvColors.Surface.copy(alpha = 0.55f), RoundedCornerShape(12.dp))
                                .padding(16.dp)
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                ChannelLogo(info.cover, Modifier.size(width = 72.dp, height = 44.dp))
                                Spacer(Modifier.width(12.dp))
                                Text(
                                    text = info.title,
                                    color = TvColors.TextPrimary,
                                    fontFamily = TvFonts.Body,
                                    fontSize = 20.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            Text(
                                text = info.category,
                                color = TvColors.TextSecondary,
                                fontFamily = TvFonts.Body,
                                fontSize = 15.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            nowPlaying?.let { programme ->
                                val now = System.currentTimeMillis()
                                val progress = ((now - programme.start).toFloat() /
                                    (programme.end - programme.start).coerceAtLeast(1)).coerceIn(0f, 1f)
                                Text(
                                    text = formatClock(programme.start) + " – " + formatClock(programme.end) +
                                        "  ·  " + programme.title,
                                    color = Color(0xFFF7A1B9),
                                    fontFamily = TvFonts.Body,
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.Medium,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Box(
                                    Modifier
                                        .fillMaxWidth()
                                        .height(4.dp)
                                        .clip(RoundedCornerShape(2.dp))
                                        .background(Color.White.copy(alpha = 0.15f))
                                ) {
                                    Box(
                                        Modifier
                                            .fillMaxHeight()
                                            .fillMaxWidth(progress)
                                            .background(Color(0xFFF7A1B9))
                                    )
                                }
                                if (programme.description.isNotBlank()) {
                                    Text(
                                        text = programme.description,
                                        color = TvColors.TextSecondary,
                                        fontFamily = TvFonts.Body,
                                        fontSize = 13.sp,
                                        maxLines = 3,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                            Text(
                                text = stringResource(string.guava_preview_ok_hint),
                                color = TvColors.TextMuted,
                                fontFamily = TvFonts.Body,
                                fontSize = 13.sp,
                            )
                        }
                    }
                }
            } else {
                // Movies / series: poster grid of the selected category
                LazyVerticalGrid(
                    columns = GridCells.Adaptive(150.dp),
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                    contentPadding = PaddingValues(bottom = 24.dp),
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .focusGroup()
                ) {
                    itemsIndexed(state.categoryChannels, key = { _, c -> c.id }) { _, channel ->
                        ChannelCard(
                            channel = channel,
                            onPlay = {
                                if (isSeries) viewModel.openSeries(channel) else onPlay(channel)
                            },
                            compact = true,
                            modifier = Modifier.aspectRatio(2f / 3f)
                        )
                    }
                }
            }
        }
    }
    seriesState?.let { seriesPanel ->
        SeriesEpisodesPanel(
            state = seriesPanel,
            onEpisode = viewModel::playEpisode,
            onClose = viewModel::closeSeries,
        )
    }
    }
}

@Composable
private fun SeriesEpisodesPanel(
    state: TvSeriesState,
    onEpisode: (com.m3u.data.parser.xtream.XtreamEpisodeInfo) -> Unit,
    onClose: () -> Unit,
) {
    androidx.activity.compose.BackHandler(onBack = onClose)
    val firstEpisode = remember { FocusRequester() }
    LaunchedEffect(state.episodes.isNotEmpty()) {
        if (state.episodes.isNotEmpty()) {
            yield()
            runCatching { firstEpisode.requestFocus() }
        }
    }
    Row(
        horizontalArrangement = Arrangement.spacedBy(32.dp),
        modifier = Modifier
            .fillMaxSize()
            .background(TvColors.Background.copy(alpha = 0.96f))
            .padding(40.dp)
    ) {
        Column(
            verticalArrangement = Arrangement.spacedBy(16.dp),
            modifier = Modifier.width(260.dp)
        ) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .aspectRatio(2f / 3f)
                    .clip(RoundedCornerShape(12.dp))
                    .background(TvColors.Surface)
            ) {
                AsyncImage(
                    model = state.series.cover,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            }
            Text(
                text = state.series.title,
                color = TvColors.TextPrimary,
                fontFamily = TvFonts.Body,
                fontSize = 22.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Column(
            verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight()
        ) {
            Text(
                text = stringResource(string.guava_series_episodes),
                color = TvColors.TextSecondary,
                fontFamily = TvFonts.Body,
                fontSize = 18.sp,
            )
            when {
                state.loading -> Text(
                    text = stringResource(string.guava_series_loading),
                    color = TvColors.TextSecondary,
                    fontFamily = TvFonts.Body,
                    fontSize = 16.sp,
                )
                state.error != null || state.episodes.isEmpty() -> Text(
                    text = stringResource(string.guava_series_empty) +
                        (state.error?.let { " (" + it.take(120) + ")" } ?: ""),
                    color = TvColors.TextSecondary,
                    fontFamily = TvFonts.Body,
                    fontSize = 16.sp,
                )
                else -> LazyColumn(
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier
                        .fillMaxSize()
                        .focusGroup()
                ) {
                    itemsIndexed(state.episodes, key = { index, e -> e.id ?: index.toString() }) { index, episode ->
                        FocusFrame(
                            onClick = { onEpisode(episode) },
                            focusRequester = firstEpisode.takeIf { index == 0 },
                            focusedScale = 1.02f,
                            focusedBorderWidth = 2.dp,
                            modifier = Modifier.fillMaxWidth()
                        ) { focused ->
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)
                            ) {
                                Text(
                                    text = episode.episodeNum?.let { "E$it" } ?: "",
                                    color = if (focused) TvColors.OnFocus else Color(0xFFF7A1B9),
                                    fontFamily = TvFonts.Body,
                                    fontSize = 16.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier.width(64.dp)
                                )
                                Text(
                                    text = episode.title.orEmpty(),
                                    color = if (focused) TvColors.OnFocus else TvColors.TextPrimary,
                                    fontFamily = TvFonts.Body,
                                    fontSize = 17.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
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
private fun ChannelLogo(model: String?, modifier: Modifier = Modifier) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .clip(RoundedCornerShape(6.dp))
            .background(Color.White.copy(alpha = 0.08f))
    ) {
        if (!model.isNullOrBlank()) {
            AsyncImage(
                model = model,
                contentDescription = null,
                contentScale = ContentScale.Fit,
                modifier = Modifier
                    .fillMaxSize()
                    .padding(4.dp)
            )
        }
    }
}

@Composable
private fun playlistLabel(playlist: Playlist): String = when (playlist.type) {
    DataSource.Xtream.TYPE_LIVE -> stringResource(string.guava_tab_live)
    DataSource.Xtream.TYPE_VOD -> stringResource(string.guava_tab_movies)
    DataSource.Xtream.TYPE_SERIES -> stringResource(string.guava_tab_series)
    else -> playlist.title
}

private fun formatClock(epochMillis: Long): String =
    java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault()).format(java.util.Date(epochMillis))

@Composable
private fun GuavaSearchField(
    query: String,
    onQueryChange: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    // Guavaplayer: the keyboard opens only after OK, not as soon as the field gets focus.
    var editing by remember { mutableStateOf(false) }
    var hadFocus by remember(editing) { mutableStateOf(false) }
    val fieldFocus = remember { FocusRequester() }
    val keyboard = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
    LaunchedEffect(editing) {
        if (editing) {
            yield()
            runCatching { fieldFocus.requestFocus() }
            keyboard?.show()
        }
    }
    if (!editing) {
        FocusFrame(
            onClick = { editing = true },
            focusedScale = 1.04f,
            shape = RoundedCornerShape(20.dp),
            modifier = modifier
        ) { focused ->
            Text(
                text = query.ifEmpty { stringResource(string.guava_search_hint) },
                color = when {
                    focused -> TvColors.OnFocus
                    query.isEmpty() -> TvColors.TextMuted
                    else -> TvColors.TextPrimary
                },
                fontFamily = TvFonts.Body,
                fontSize = 15.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp)
            )
        }
    } else {
        Box(
            contentAlignment = Alignment.CenterStart,
            modifier = modifier
                .clip(RoundedCornerShape(20.dp))
                .background(TvColors.Focus)
                .padding(horizontal = 16.dp, vertical = 10.dp)
        ) {
            androidx.compose.foundation.text.BasicTextField(
                value = query,
                onValueChange = onQueryChange,
                singleLine = true,
                textStyle = androidx.compose.ui.text.TextStyle(
                    color = TvColors.OnFocus,
                    fontSize = 15.sp,
                    fontFamily = TvFonts.Body,
                ),
                keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                    imeAction = androidx.compose.ui.text.input.ImeAction.Search
                ),
                keyboardActions = androidx.compose.foundation.text.KeyboardActions(
                    onSearch = {
                        keyboard?.hide()
                        editing = false
                    }
                ),
                cursorBrush = androidx.compose.ui.graphics.SolidColor(TvColors.OnFocus),
                modifier = Modifier
                    .fillMaxWidth()
                    .focusRequester(fieldFocus)
                    .onFocusChanged {
                        if (it.isFocused) hadFocus = true
                        else if (hadFocus) editing = false
                    }
            )
        }
    }
}
