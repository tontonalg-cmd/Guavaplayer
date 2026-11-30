package com.m3u.tv

import android.content.Intent
import android.view.KeyEvent
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.core.animateFloat
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.tv.material3.Text
import com.m3u.data.tv.model.keyCode
import com.m3u.i18n.R.string

@Composable
fun App(
    viewModel: TvHomeViewModel = hiltViewModel()
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val player by viewModel.player.collectAsStateWithLifecycle()
    val currentChannel by viewModel.currentChannel.collectAsStateWithLifecycle()
    val isPlaying by viewModel.isPlaying.collectAsStateWithLifecycle()
    val playbackState by viewModel.playbackState.collectAsStateWithLifecycle()
    val remoteControlCode by viewModel.remoteControlCode.collectAsStateWithLifecycle()
    val importStatus by viewModel.importStatus.collectAsStateWithLifecycle()
    val playbackError by viewModel.playbackError.collectAsStateWithLifecycle()
    val view = LocalView.current
    // Guavaplayer: stop the Fire TV screensaver while a video plays (full screen or mini player).
    DisposableEffect(view, isPlaying) {
        view.keepScreenOn = isPlaying
        onDispose { view.keepScreenOn = false }
    }
    val localeTag = LocalConfiguration.current.locales[0].toLanguageTag()
    val context = LocalContext.current
    val diagnosticsShareTitle = stringResource(string.feat_setting_extension_diagnostics_share_title)
    val currentDiagnosticsShareTitle by rememberUpdatedState(diagnosticsShareTitle)
    var destination by remember { mutableStateOf(TvDestination.Home) }
    var surface by remember { mutableStateOf(TvSurface.Browse) }
    // Guavaplayer: full screen opened from the mini player keeps playing when closed.
    var fullscreenFromPreview by remember { mutableStateOf(false) }
    val closePlayer = {
        if (!fullscreenFromPreview) viewModel.releasePlayer() else viewModel.previewKey.value += 1
        fullscreenFromPreview = false
        surface = TvSurface.Browse
    }
    LaunchedEffect(viewModel) {
        viewModel.fullscreenRequests.collect {
            fullscreenFromPreview = true
            surface = TvSurface.Player
        }
    }
    LaunchedEffect(viewModel) {
        viewModel.openPlayerRequests.collect {
            fullscreenFromPreview = false
            surface = TvSurface.Player
        }
    }
    LaunchedEffect(surface) {
        viewModel.fullscreenActive.value = surface == TvSurface.Player
    }

    val backTarget = tvAppBackTarget(
        playerVisible = surface == TvSurface.Player,
        providerSubscriptionVisible = state.providerSubscriptionForm != null,
        extensionSettingsVisible = state.extensionSettings != null,
    )
    BackHandler(enabled = backTarget != TvAppBackTarget.ACTIVITY) {
        when (backTarget) {
            TvAppBackTarget.PLAYER -> closePlayer()
            TvAppBackTarget.PROVIDER_SUBSCRIPTION -> viewModel.closeProviderSubscription()
            TvAppBackTarget.EXTENSION_SETTINGS -> viewModel.closeExtensionSettings()
            TvAppBackTarget.ACTIVITY -> Unit
        }
    }

    LaunchedEffect(view) {
        viewModel.remoteDirections.collect { direction ->
            view.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, direction.keyCode))
            view.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, direction.keyCode))
        }
    }
    LaunchedEffect(viewModel, localeTag) {
        viewModel.updateLocale(localeTag)
    }
    LaunchedEffect(viewModel, context) {
        viewModel.extensionDiagnostics.collect { payload ->
            context.startActivity(
                Intent.createChooser(
                    Intent(Intent.ACTION_SEND).apply {
                        type = "application/json"
                        putExtra(Intent.EXTRA_TEXT, payload)
                    },
                    currentDiagnosticsShareTitle,
                )
            )
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(TvColors.Background)
            .windowInsetsPadding(WindowInsets.safeDrawing)
    ) {
        TvBackdrop(channel = currentChannel ?: state.heroChannel)
        Row(Modifier.fillMaxSize()) {
            TvNavigationRail(
                selected = destination,
                onSelect = { destination = it }
            )
            TvBrowsePane(
                destination = destination,
                state = state,
                onOpenLibrary = { destination = TvDestination.Library },
                onPlaylist = {
                    viewModel.selectPlaylist(it)
                    destination = TvDestination.Library
                },
                onRefresh = viewModel::refreshSelectedPlaylist,
                onPlay = {
                    viewModel.play(it)
                    fullscreenFromPreview = false
                    surface = TvSurface.Player
                },
                onPlayRecent = {
                    viewModel.playRecent()
                    surface = TvSurface.Player
                },
                onExternalExtensionsEnabled = viewModel::setExternalExtensionsEnabled,
                onEnableExtension = viewModel::enableExtensionPlugin,
                onReauthorizeExtension = viewModel::reauthorizeExtensionPlugin,
                onDisableExtension = viewModel::disableExtensionPlugin,
                onRevokeExtension = viewModel::revokeExtensionPlugin,
                onClearExtensionData = viewModel::clearExtensionData,
                onExportExtensionDiagnostics = viewModel::exportExtensionDiagnostics,
                onOpenExtensionSettings = { extensionId ->
                    viewModel.openExtensionSettings(extensionId, localeTag)
                },
                onCloseExtensionSettings = viewModel::closeExtensionSettings,
                onUpdateExtensionSetting = { sectionId, fieldKey, editToken, value ->
                    viewModel.updateExtensionSetting(
                        sectionId,
                        fieldKey,
                        editToken,
                        value,
                        localeTag,
                    )
                },
                onRefreshProviders = viewModel::refreshSubscriptionProviders,
                onOpenProviderSubscription = viewModel::openProviderSubscription,
                onReauthenticateProvider = viewModel::reauthenticateProviderAccount,
                onCloseProviderSubscription = viewModel::closeProviderSubscription,
                onUpdateProviderTitle = viewModel::updateProviderSubscriptionTitle,
                onSelectProviderKind = viewModel::selectProviderKind,
                onUpdateProviderSetting = viewModel::updateProviderSetting,
                onSubmitProviderSubscription = viewModel::submitProviderSubscription,
            )
        }

        AnimatedVisibility(
            visible = surface == TvSurface.Player,
            enter = fadeIn(),
            exit = fadeOut()
        ) {
            TvPlayerScreen(
                player = player,
                channel = currentChannel,
                isPlaying = isPlaying,
                playbackState = playbackState,
                error = playbackError,
                onPlayPause = { viewModel.pauseOrContinue(!isPlaying) },
                onBack = closePlayer,
                onClose = closePlayer,
                onZap = viewModel::zap,
            )
        }

        var dismissedImportId by remember { mutableStateOf<String?>(null) }
        LaunchedEffect(importStatus?.workId, importStatus?.finished) {
            val status = importStatus
            if (status != null && status.finished) {
                kotlinx.coroutines.delay(if (status.succeeded) 60_000L else 10 * 60_000L)
                dismissedImportId = status.workId
            }
        }
        importStatus?.takeUnless {
            (it.finished && it.workId == dismissedImportId) || surface == TvSurface.Player
        }?.let { status ->
            val name = status.title?.takeIf { it.isNotBlank() } ?: "playlist"
            val label = when {
                status.finished && status.succeeded ->
                    stringResource(string.guava_import_done, name, status.count ?: 0)
                status.finished ->
                    stringResource(string.guava_import_failed, name, status.error ?: "?")
                status.queued -> stringResource(string.guava_import_queued)
                status.saving -> stringResource(string.guava_import_saving, name, status.count ?: 0)
                status.count == null -> stringResource(string.guava_import_connecting, name)
                else -> stringResource(string.guava_import_receiving, name, status.count)
            }
            androidx.compose.foundation.layout.Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(24.dp)
                    .background(TvColors.Surface.copy(alpha = 0.92f), RoundedCornerShape(12.dp))
                    .padding(horizontal = 18.dp, vertical = 12.dp)
                    .clearAndSetSemantics {
                        contentDescription = label
                        liveRegion = LiveRegionMode.Polite
                    }
            ) {
                val pulse = androidx.compose.animation.core.rememberInfiniteTransition(label = "import-pulse")
                val pulseAlpha by pulse.animateFloat(
                    initialValue = 0.25f,
                    targetValue = 1f,
                    animationSpec = androidx.compose.animation.core.infiniteRepeatable(
                        animation = androidx.compose.animation.core.tween(700),
                        repeatMode = androidx.compose.animation.core.RepeatMode.Reverse,
                    ),
                    label = "import-pulse-alpha",
                )
                Box(
                    Modifier
                        .size(16.dp)
                        .background(
                            androidx.compose.ui.graphics.Color(0xFFF7A1B9).copy(alpha = pulseAlpha),
                            androidx.compose.foundation.shape.CircleShape,
                        )
                )
                androidx.compose.foundation.layout.Spacer(Modifier.size(14.dp))
                Text(
                    text = label,
                    color = TvColors.TextPrimary,
                    fontFamily = TvFonts.Body,
                    fontSize = 18.sp,
                )
            }
        }

        remoteControlCode?.let { code ->
            val displayCode = code.toString().padStart(6, '0')
            val spokenCode = displayCode.toCharArray().joinToString(separator = " ")
            val pairingCodeDescription =
                stringResource(string.ui_remote_control_pairing_code, spokenCode)
            Text(
                text = displayCode,
                color = TvColors.TextPrimary,
                fontFamily = TvFonts.Body,
                fontSize = 28.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(24.dp)
                    .background(TvColors.Surface.copy(alpha = 0.86f), RoundedCornerShape(8.dp))
                    .padding(horizontal = 18.dp, vertical = 10.dp)
                    .clearAndSetSemantics {
                        contentDescription = pairingCodeDescription
                        liveRegion = LiveRegionMode.Polite
                    }
            )
        }
    }
}
