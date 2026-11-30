package com.m3u.tv

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.Player
import com.m3u.business.setting.ExtensionSettingsOperationQueue
import com.m3u.business.setting.ProviderDiscoveryState
import com.m3u.business.setting.ProviderSubscriptionForm
import com.m3u.business.setting.ProviderSubscriptionFormBuildResult
import com.m3u.business.setting.supports
import com.m3u.core.foundation.architecture.preferences.PreferencesKeys
import com.m3u.core.foundation.architecture.preferences.Settings
import com.m3u.core.foundation.architecture.preferences.set
import com.m3u.data.database.model.Channel
import com.m3u.data.database.model.DataSource
import com.m3u.data.database.model.Playlist
import com.m3u.data.repository.channel.ChannelRepository
import com.m3u.data.repository.extension.ExtensionSettingEditToken
import com.m3u.data.repository.extension.ExtensionSettingUpdateResult
import com.m3u.data.repository.extension.ExtensionSettingsConfiguration
import com.m3u.data.repository.extension.ExtensionSettingsRepository
import com.m3u.data.repository.playlist.PlaylistRepository
import com.m3u.data.repository.plugin.ExtensionPluginRepository
import com.m3u.data.repository.plugin.InstalledPlugin
import com.m3u.data.repository.plugin.PluginAuthorizationToken
import com.m3u.data.repository.plugin.PluginDataClearResult
import com.m3u.data.repository.plugin.PluginEnableResult
import com.m3u.data.repository.provider.DiscoveredSubscriptionProvider
import com.m3u.data.repository.provider.ProviderAccountSummary
import com.m3u.data.repository.provider.ProviderDiscoveryException
import com.m3u.data.repository.provider.SubscriptionProviderRepository
import com.m3u.data.repository.tv.TvRepository
import com.m3u.data.service.DPadReactionService
import com.m3u.data.service.MediaCommand
import com.m3u.data.service.PlayerManager
import com.m3u.extension.api.ExtensionId
import com.m3u.extension.api.subscription.SubscriptionProviderDescriptor
import dagger.hilt.android.lifecycle.HiltViewModel
import java.util.Locale
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import com.m3u.data.database.model.type
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Immutable
data class TvUiState(
    val playlists: List<Playlist> = emptyList(),
    val counts: Map<Playlist, Int> = emptyMap(),
    val selectedPlaylist: Playlist? = null,
    val channels: List<Channel> = emptyList(),
    val favorites: List<Channel> = emptyList(),
    val recent: Channel? = null,
    val loadingChannels: Boolean = false,
    val externalExtensionsEnabled: Boolean = false,
    val extensionPlugins: List<InstalledPlugin> = emptyList(),
    val extensionSettings: ExtensionSettingsConfiguration? = null,
    val extensionPluginOperationFailed: Boolean = false,
    val providerDiscoveryState: ProviderDiscoveryState = ProviderDiscoveryState.Loading,
    val providerAccounts: List<ProviderAccountSummary> = emptyList(),
    val providerSubscriptionForm: ProviderSubscriptionForm? = null,
    val providerSubscriptionDescriptor: SubscriptionProviderDescriptor? = null,
    val providerSubscriptionUnavailable: Boolean = false,
    val providerSubscriptionTitle: String = "",
    val providerSubscriptionInProgress: Boolean = false,
    val providerSubscriptionFeedback: TvProviderSubscriptionFeedback? = null,
    // Guavaplayer: TiviMate-like library (categories on the left, channels in the middle)
    val categories: List<TvCategory> = emptyList(),
    val channelsByCategory: Map<String, List<Channel>> = emptyMap(),
    val selectedCategory: String? = null,
    val searchQuery: String = "",
    val searchResults: List<Channel> = emptyList(),
    /** Guavaplayer: language prefix shown first ("FR"), or null for the provider order. */
    val preferredLanguage: String? = null,
    val languageChoices: List<String> = emptyList(),
) {
    val categoryChannels: List<Channel>
        get() = if (selectedCategory == SEARCH_CATEGORY) searchResults
        else selectedCategory?.let { channelsByCategory[it] } ?: emptyList()

    companion object {
        /** Guavaplayer: pseudo category holding the search results. */
        const val SEARCH_CATEGORY = "\u0000search"
    }
    val channelCount: Int get() = counts.values.sum()
    val heroChannel: Channel? get() = recent ?: channels.firstOrNull()
}

sealed interface TvProviderSubscriptionFeedback {
    data object InvalidSettings : TvProviderSubscriptionFeedback
    data object Failed : TvProviderSubscriptionFeedback
    data class Added(val channelCount: Int) : TvProviderSubscriptionFeedback
}

@HiltViewModel
class TvHomeViewModel @Inject constructor(
    private val playlistRepository: PlaylistRepository,
    private val channelRepository: ChannelRepository,
    private val playerManager: PlayerManager,
    private val extensionPluginRepository: ExtensionPluginRepository,
    private val extensionSettingsRepository: ExtensionSettingsRepository,
    private val subscriptionProviderRepository: SubscriptionProviderRepository,
    private val settings: Settings,
    workManager: androidx.work.WorkManager,
    private val programmeRepository: com.m3u.data.repository.programme.ProgrammeRepository,
    @dagger.hilt.android.qualifiers.ApplicationContext private val appContext: android.content.Context,
    tvRepository: TvRepository,
    dPadReactionService: DPadReactionService
) : ViewModel() {
    private val _state = MutableStateFlow(TvUiState())
    val state: StateFlow<TvUiState> = _state.asStateFlow()
    private val _extensionDiagnostics = MutableSharedFlow<String>(extraBufferCapacity = 1)
    val extensionDiagnostics = _extensionDiagnostics.asSharedFlow()

    val player: StateFlow<Player?> = playerManager.player
    val currentChannel: StateFlow<Channel?> = playerManager.channel
    val isPlaying: StateFlow<Boolean> = playerManager.isPlaying
    val playbackState: StateFlow<Int> = playerManager.playbackState

    /** Guavaplayer: readable playback error, shown on screen (no adb on Fire TV). */
    val playbackError: StateFlow<String?> = playerManager.playbackException
        .map { e ->
            e?.let {
                val cause = generateSequence(it.cause) { c -> c.cause }.lastOrNull()
                buildString {
                    append(it.errorCodeName)
                    (cause?.message ?: it.message)?.let { msg -> append(" : ").append(msg.take(200)) }
                }
            }
        }
        .stateIn(viewModelScope, kotlinx.coroutines.flow.SharingStarted.WhileSubscribed(5_000), null)
    val remoteControlCode: StateFlow<Int?> = tvRepository.broadcastCodeOnTv
    val remoteDirections = dPadReactionService.incoming

    private val activeImportIds = java.util.Collections.synchronizedSet(mutableSetOf<java.util.UUID>())

    /** Guavaplayer: visible feedback on the TV while a playlist import is queued or running. */
    val importStatus: StateFlow<TvImportStatus?> = workManager
        .getWorkInfosByTagFlow(com.m3u.data.worker.SubscriptionWorker.TAG)
        .map { infos ->
            val running = infos.firstOrNull { it.state == androidx.work.WorkInfo.State.RUNNING }
            val queued = infos.firstOrNull {
                it.state == androidx.work.WorkInfo.State.ENQUEUED ||
                    it.state == androidx.work.WorkInfo.State.BLOCKED
            }
            infos.filter { it.state == androidx.work.WorkInfo.State.RUNNING || it.state == androidx.work.WorkInfo.State.ENQUEUED }
                .forEach { activeImportIds += it.id }
            val info = running ?: queued
            if (info == null) {
                // Show how the last import of this session ended (success or error).
                val finished = infos.lastOrNull {
                    it.id in activeImportIds && it.state.isFinished
                } ?: return@map null
                val out = finished.outputData
                return@map TvImportStatus(
                    title = out.getString(com.m3u.data.worker.SubscriptionWorker.OUTPUT_STRING_TITLE),
                    count = out.getInt(com.m3u.data.worker.SubscriptionWorker.OUTPUT_INT_COUNT, -1)
                        .takeIf { it >= 0 },
                    saving = false,
                    queued = false,
                    finished = true,
                    succeeded = finished.state == androidx.work.WorkInfo.State.SUCCEEDED,
                    error = out.getString(com.m3u.data.worker.SubscriptionWorker.OUTPUT_STRING_ERROR),
                    workId = finished.id.toString(),
                )
            }
            val progress = info.progress
            TvImportStatus(
                title = progress.getString(com.m3u.data.worker.SubscriptionWorker.PROGRESS_STRING_TITLE),
                count = progress.getInt(com.m3u.data.worker.SubscriptionWorker.PROGRESS_INT_COUNT, -1)
                    .takeIf { it >= 0 },
                saving = progress.getBoolean(com.m3u.data.worker.SubscriptionWorker.PROGRESS_BOOLEAN_SAVING, false),
                queued = running == null,
                workId = info.id.toString(),
            )
        }
        .stateIn(viewModelScope, kotlinx.coroutines.flow.SharingStarted.WhileSubscribed(5_000), null)
    private var loadChannelsJob: Job? = null
    private var providerDiscoveryJob: Job? = null
    private var providerDiscoveryGeneration: Long = 0L
    private var providerReauthenticationJob: Job? = null
    private var providerSubscriptionJob: Job? = null
    private var providerLocaleTag: String? = null
    private var extensionSettingsLoadJob: Job? = null
    private var extensionSettingsRequestedId: ExtensionId? = null
    @Volatile
    private var sortLocale: Locale = Locale.getDefault()

    fun updateLocale(localeTag: String) {
        val requestedLocaleTag = localeTag.trim().takeIf(String::isNotEmpty)
        val providerLocaleChanged = providerLocaleTag != requestedLocaleTag
        providerLocaleTag = requestedLocaleTag
        val locale = requestedLocaleTag
            ?.let(Locale::forLanguageTag)
            ?: Locale.getDefault()
        if (locale != sortLocale) {
            sortLocale = locale
            _state.update { state ->
                state.copy(
                    playlists = state.playlists.sortedWith(
                        localeAwareComparator(
                            primarySelector = Playlist::title,
                            locale = locale,
                        )
                    ),
                )
            }
        }
        if (providerLocaleChanged) {
            startSubscriptionProviderDiscovery(requestedLocaleTag)
            extensionSettingsRequestedId?.value?.let { extensionId ->
                openExtensionSettings(extensionId, requestedLocaleTag)
            }
        }
    }
    private var extensionSettingsGeneration = 0L
    private var extensionSettingsUpdateGeneration = 0L
    private val extensionSettingsOperationQueue = ExtensionSettingsOperationQueue(
        scope = viewModelScope,
        onFailure = {
            _state.update {
                it.copy(
                    extensionPluginOperationFailed = true,
                )
            }
        },
    )

    init {
        _state.update {
            it.copy(
                preferredLanguage = runCatching {
                    appContext.getSharedPreferences("guavaplayer", android.content.Context.MODE_PRIVATE)
                        .getString("preferred_language", null)
                }.getOrNull()
            )
        }
        observePlaylists()
        observeFavorites()
        observeRecent()
        observeExternalExtensions()
        observeProviderAccounts()
        refreshSubscriptionProviders()
    }

    fun selectPlaylist(playlist: Playlist) {
        if (_state.value.selectedPlaylist?.url == playlist.url) return
        _state.update { it.copy(selectedPlaylist = playlist, selectedCategory = null) }
        loadChannels(playlist.url)
    }

    private val _fullscreenRequests = kotlinx.coroutines.flow.MutableSharedFlow<Unit>(extraBufferCapacity = 1)

    /** Guavaplayer: emitted when the mini player asks to go full screen. */
    val fullscreenRequests: kotlinx.coroutines.flow.SharedFlow<Unit> = _fullscreenRequests

    /**
     * Guavaplayer (Smarters-like): first OK plays the channel in the mini player,
     * OK again on the channel already playing opens it full screen.
     */
    fun previewOrFullscreen(channel: Channel) {
        if (currentChannel.value?.id == channel.id && player.value != null) {
            _fullscreenRequests.tryEmit(Unit)
        } else {
            play(channel)
        }
    }

    /** Bumped when full screen closes so the mini player re-attaches its video surface. */
    val previewKey = kotlinx.coroutines.flow.MutableStateFlow(0)

    /** Guavaplayer: up/down zapping in the full-screen player (within the current category). */
    fun zap(delta: Int) {
        val current = currentChannel.value ?: return
        val state = _state.value
        val list = state.categoryChannels.takeIf { list -> list.any { it.id == current.id } }
            ?: state.channels
        val index = list.indexOfFirst { it.id == current.id }
        if (index < 0 || list.isEmpty()) return
        val next = list[(index + delta).mod(list.size)]
        play(next)
    }

    private val guavaPrefs by lazy {
        appContext.getSharedPreferences("guavaplayer", android.content.Context.MODE_PRIVATE)
    }

    /** Cycles the language shown first: none → most common prefixes (FR, EN, …) → none. */
    fun cyclePreferredLanguage() {
        val state = _state.value
        val options = listOf<String?>(null) + state.languageChoices
        val next = options[(options.indexOf(state.preferredLanguage) + 1).mod(options.size)]
        guavaPrefs.edit().putString("preferred_language", next).apply()
        _state.update { it.copy(preferredLanguage = next) }
        state.selectedPlaylist?.let { loadChannels(it.url) }
    }

    private var searchJob: kotlinx.coroutines.Job? = null

    /** Guavaplayer: search the channels of the selected tab (accents and case ignored). */
    fun search(query: String) {
        _state.update { it.copy(searchQuery = query, selectedCategory = TvUiState.SEARCH_CATEGORY) }
        searchJob?.cancel()
        searchJob = viewModelScope.launch(Dispatchers.Default) {
            kotlinx.coroutines.delay(250)
            // "mob land" must find "MobLand": compare letters and digits only.
            val needle = query.normalizedForSearch().compactForSearch()
            val results = if (needle.length < 2) emptyList() else _state.value.channels
                .asSequence()
                .filter { it.title.normalizedForSearch().compactForSearch().contains(needle) }
                .take(500)
                .toList()
            _state.update { it.copy(searchResults = results) }
        }
    }

    private val _nowPlaying = MutableStateFlow<com.m3u.data.database.model.Programme?>(null)

    /** Guavaplayer: programme currently on air for the channel shown in the info panel. */
    val nowPlaying: StateFlow<com.m3u.data.database.model.Programme?> = _nowPlaying.asStateFlow()
    private var nowPlayingJob: kotlinx.coroutines.Job? = null

    fun loadNowPlaying(channel: Channel?) {
        nowPlayingJob?.cancel()
        _nowPlaying.value = null
        channel ?: return
        nowPlayingJob = viewModelScope.launch(Dispatchers.IO) {
            kotlinx.coroutines.delay(300)
            _nowPlaying.value = runCatching { programmeRepository.getProgrammeCurrently(channel.id) }.getOrNull()
        }
    }

    /** True while the full-screen player is shown: the mini player must not grab the video. */
    val fullscreenActive = MutableStateFlow(false)

    private val _openPlayerRequests = kotlinx.coroutines.flow.MutableSharedFlow<Unit>(extraBufferCapacity = 1)

    /** Guavaplayer: emitted when an episode starts and the full-screen player must open. */
    val openPlayerRequests: kotlinx.coroutines.flow.SharedFlow<Unit> = _openPlayerRequests

    private val _series = MutableStateFlow<TvSeriesState?>(null)

    /** Guavaplayer: seasons/episodes panel of the series opened on TV. */
    val series: StateFlow<TvSeriesState?> = _series.asStateFlow()

    fun openSeries(channel: Channel) {
        _series.value = TvSeriesState(series = channel, loading = true)
        viewModelScope.launch(Dispatchers.IO) {
            val result = runCatching { playlistRepository.readEpisodesOrThrow(channel) }
            _series.update { current ->
                if (current?.series?.id != channel.id) current
                else current.copy(
                    loading = false,
                    episodes = result.getOrDefault(emptyList()),
                    error = result.exceptionOrNull()?.let { it.message ?: it.javaClass.simpleName },
                )
            }
        }
    }

    fun closeSeries() {
        _series.value = null
    }

    fun playEpisode(episode: com.m3u.data.parser.xtream.XtreamEpisodeInfo) {
        val seriesChannel = _series.value?.series ?: return
        viewModelScope.launch {
            playerManager.play(MediaCommand.XtreamEpisode(channelId = seriesChannel.id, episode = episode))
            _openPlayerRequests.tryEmit(Unit)
        }
    }

    fun selectCategory(name: String) {
        if (_state.value.selectedCategory == name) return
        _state.update { it.copy(selectedCategory = name) }
    }

    fun refreshSelectedPlaylist() {
        val playlist = state.value.selectedPlaylist ?: return
        viewModelScope.launch {
            playlistRepository.refresh(playlist.url)
            loadChannels(playlist.url)
        }
    }

    fun play(channel: Channel) {
        viewModelScope.launch {
            playerManager.play(MediaCommand.Common(channel.id))
            channelRepository.reportPlayed(channel.id)
        }
    }

    fun playRecent() {
        state.value.recent?.let(::play)
    }

    fun toggleFavorite(channel: Channel) {
        viewModelScope.launch {
            channelRepository.favouriteOrUnfavourite(channel.id)
        }
    }

    fun pauseOrContinue(continuePlayback: Boolean) {
        playerManager.pauseOrContinue(continuePlayback)
    }

    fun releasePlayer() {
        playerManager.release()
    }

    fun setExternalExtensionsEnabled(enabled: Boolean) {
        viewModelScope.launch { settings[PreferencesKeys.EXTERNAL_EXTENSIONS] = enabled }
    }

    fun enableExtensionPlugin(
        packageName: String,
        serviceName: String,
        authorizationToken: PluginAuthorizationToken,
    ) {
        viewModelScope.launch {
            updateExtensionPluginResult(
                extensionPluginRepository.enable(
                    packageName,
                    serviceName,
                    authorizationToken,
                )
            )
            refreshExtensionPlugins()
        }
    }

    fun reauthorizeExtensionPlugin(
        packageName: String,
        serviceName: String,
        authorizationToken: PluginAuthorizationToken,
    ) {
        viewModelScope.launch {
            updateExtensionPluginResult(
                extensionPluginRepository.reauthorize(
                    packageName,
                    serviceName,
                    authorizationToken,
                )
            )
            refreshExtensionPlugins()
        }
    }

    fun disableExtensionPlugin(extensionId: String) {
        closeExtensionSettingsIfActive(extensionId)
        viewModelScope.launch {
            extensionPluginRepository.disable(extensionId)
            refreshExtensionPlugins()
        }
    }

    fun revokeExtensionPlugin(
        packageName: String,
        serviceName: String,
        extensionId: String?,
    ) {
        if (extensionId == null) {
            reportExtensionOperationFailure()
            return
        }
        closeExtensionSettingsIfActive(extensionId)
        extensionSettingsOperationQueue.launchDestructive(extensionId) {
            extensionPluginRepository.revoke(packageName, serviceName)
            _state.update {
                it.copy(
                    extensionPluginOperationFailed = false,
                )
            }
            refreshExtensionPlugins()
        }
    }

    fun openExtensionSettings(extensionId: String, localeTag: String?) {
        val requestedExtensionId = ExtensionId(extensionId)
        val generation = ++extensionSettingsGeneration
        extensionSettingsLoadJob?.cancel()
        extensionSettingsRequestedId = requestedExtensionId
        _state.update { it.copy(extensionSettings = null) }
        extensionSettingsLoadJob = extensionSettingsOperationQueue.launchOperation(extensionId) {
            val configuration = withContext(Dispatchers.IO) {
                extensionSettingsRepository.configuration(
                    requestedExtensionId,
                    localeTag,
                    TV_SETTINGS_SURFACE,
                )
            }
            if (generation == extensionSettingsGeneration) {
                _state.update {
                    it.copy(
                        extensionSettings = configuration,
                        extensionPluginOperationFailed = false,
                    )
                }
            }
        }
    }

    fun closeExtensionSettings() {
        extensionSettingsGeneration++
        extensionSettingsLoadJob?.cancel()
        extensionSettingsLoadJob = null
        extensionSettingsRequestedId = null
        _state.update { it.copy(extensionSettings = null) }
    }

    private fun closeExtensionSettingsIfActive(extensionId: String) {
        if (
            state.value.extensionSettings?.extensionId?.value == extensionId ||
            extensionSettingsRequestedId?.value == extensionId
        ) {
            closeExtensionSettings()
        }
    }

    fun clearExtensionData(
        packageName: String,
        serviceName: String,
        extensionId: String?,
    ) {
        if (extensionId == null) {
            reportExtensionOperationFailure()
            return
        }
        closeExtensionSettingsIfActive(extensionId)
        extensionSettingsOperationQueue.launchDestructive(extensionId) {
            when (
                val result = withContext(Dispatchers.IO) {
                    extensionPluginRepository.clearData(packageName, serviceName)
                }
            ) {
                is PluginDataClearResult.Cleared -> {
                    _state.update {
                        it.copy(
                            extensionPluginOperationFailed = false,
                        )
                    }
                }
                is PluginDataClearResult.Rejected -> {
                    _state.update {
                        it.copy(
                            extensionPluginOperationFailed = true,
                        )
                    }
                }
            }
        }
    }

    fun exportExtensionDiagnostics(extensionId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            extensionPluginRepository.diagnostics(extensionId)?.let { payload ->
                _extensionDiagnostics.emit(payload)
            }
        }
    }

    fun updateExtensionSetting(
        sectionId: String,
        fieldKey: String,
        editToken: ExtensionSettingEditToken,
        rawValue: String?,
        localeTag: String?,
    ) {
        val extensionId = state.value.extensionSettings?.extensionId ?: return
        val generation = extensionSettingsGeneration
        val updateGeneration = ++extensionSettingsUpdateGeneration
        extensionSettingsOperationQueue.launchUpdate(extensionId.value) update@{
            val result = withContext(Dispatchers.IO) {
                val update = extensionSettingsRepository.update(
                    extensionId,
                    sectionId,
                    fieldKey,
                    editToken,
                    rawValue,
                )
                TvExtensionSettingsRefreshResult(
                    configuration = extensionSettingsRepository.configuration(
                        extensionId,
                        localeTag,
                        TV_SETTINGS_SURFACE,
                    ),
                    rejected = update is ExtensionSettingUpdateResult.Rejected,
                )
            }
            if (
                generation != extensionSettingsGeneration ||
                updateGeneration != extensionSettingsUpdateGeneration ||
                state.value.extensionSettings?.extensionId != extensionId
            ) {
                return@update
            }
            _state.update {
                it.copy(
                    extensionSettings = result.configuration,
                    extensionPluginOperationFailed = result.rejected,
                )
            }
        }
    }

    fun refreshSubscriptionProviders() {
        startSubscriptionProviderDiscovery(providerLocaleTag)
    }

    private fun startSubscriptionProviderDiscovery(localeTag: String?): Job {
        val previousJob = providerDiscoveryJob
        val generation = ++providerDiscoveryGeneration
        return viewModelScope.launch {
            previousJob?.cancelAndJoin()
            try {
                loadSubscriptionProviders(localeTag)
            } finally {
                if (providerDiscoveryGeneration == generation) {
                    providerDiscoveryJob = null
                }
            }
        }.also { job -> providerDiscoveryJob = job }
    }

    private suspend fun awaitLatestSubscriptionProviderDiscovery(
        forceRefresh: Boolean,
    ) {
        var awaitedJob = if (forceRefresh) {
            startSubscriptionProviderDiscovery(providerLocaleTag)
        } else {
            providerDiscoveryJob ?: startSubscriptionProviderDiscovery(providerLocaleTag)
        }
        while (true) {
            awaitedJob.join()
            val latestJob = providerDiscoveryJob
            if (latestJob == null || latestJob === awaitedJob) return
            awaitedJob = latestJob
        }
    }

    private suspend fun loadSubscriptionProviders(
        localeTag: String?,
    ): List<DiscoveredSubscriptionProvider>? {
        val previousDiscoveryState = state.value.providerDiscoveryState
        val previousProviderUnavailable = state.value.providerSubscriptionUnavailable
        _state.update { current ->
            current.copy(
                providerDiscoveryState = ProviderDiscoveryState.Loading,
                providerSubscriptionUnavailable = false,
            )
        }
        return try {
            val providers = withContext(Dispatchers.IO) {
                subscriptionProviderRepository.discoverProviders(localeTag)
            }
            val discoveryState = if (providers.isEmpty()) {
                ProviderDiscoveryState.Empty
            } else {
                ProviderDiscoveryState.Ready(providers)
            }
            _state.update { current ->
                val form = current.providerSubscriptionForm
                val matchingProvider = form?.let { activeForm ->
                    providers.firstOrNull { provider ->
                        provider.descriptor.providerId == activeForm.providerId &&
                            provider.descriptor.variants.any { variant ->
                                variant.kind == activeForm.providerKind
                            }
                    }
                }
                current.copy(
                    providerDiscoveryState = discoveryState,
                    providerSubscriptionForm = matchingProvider
                        ?.descriptor
                        ?.let { descriptor -> requireNotNull(form).updateDescriptor(descriptor) }
                        ?: form,
                    providerSubscriptionDescriptor = when {
                        form == null -> null
                        matchingProvider != null -> matchingProvider.descriptor
                        else -> current.providerSubscriptionDescriptor
                    },
                    providerSubscriptionUnavailable = form != null && !discoveryState.supports(form),
                )
            }
            providers
        } catch (cancelled: CancellationException) {
            _state.update { current ->
                if (current.providerDiscoveryState is ProviderDiscoveryState.Loading) {
                    current.copy(
                        providerDiscoveryState = previousDiscoveryState,
                        providerSubscriptionUnavailable = previousProviderUnavailable,
                    )
                } else {
                    current
                }
            }
            throw cancelled
        } catch (error: Exception) {
            _state.update { current ->
                current.copy(
                    providerDiscoveryState = ProviderDiscoveryState.Failed(
                        failureCount = (error as? ProviderDiscoveryException)?.failureCount,
                    ),
                    providerSubscriptionUnavailable =
                        current.providerSubscriptionForm != null,
                )
            }
            null
        }
    }

    fun openProviderSubscription(providerId: String, providerKind: String) {
        val descriptor = currentProviders().firstOrNull { provider ->
            provider.descriptor.providerId.value == providerId
        }?.descriptor ?: return
        val kind = descriptor.variants.firstOrNull { variant ->
            variant.kind.value == providerKind && variant.userSelectable
        }?.kind ?: return
        _state.update { state ->
            state.copy(
                providerSubscriptionForm = ProviderSubscriptionForm.create(descriptor, kind),
                providerSubscriptionDescriptor = descriptor,
                providerSubscriptionUnavailable = false,
                providerSubscriptionTitle = descriptor.displayName,
                providerSubscriptionFeedback = null,
            )
        }
    }

    fun reauthenticateProviderAccount(playlistUrl: String) {
        val account = state.value.providerAccounts.firstOrNull { summary ->
            summary.playlistUrl == playlistUrl && summary.requiresReauthentication
        } ?: return
        providerReauthenticationJob?.cancel()
        providerReauthenticationJob = viewModelScope.launch {
            awaitLatestSubscriptionProviderDiscovery(forceRefresh = false)
            var descriptor = currentProviders().providerFor(account)?.descriptor
            if (descriptor == null) {
                awaitLatestSubscriptionProviderDiscovery(forceRefresh = true)
                descriptor = currentProviders().providerFor(account)?.descriptor
            }
            if (descriptor == null) {
                _state.update {
                    it.copy(providerSubscriptionFeedback = TvProviderSubscriptionFeedback.Failed)
                }
                return@launch
            }
            _state.update { current ->
                current.copy(
                    providerSubscriptionForm = ProviderSubscriptionForm.createForReauthentication(
                        descriptor = descriptor,
                        account = account,
                    ),
                    providerSubscriptionDescriptor = descriptor,
                    providerSubscriptionUnavailable = false,
                    providerSubscriptionTitle = account.playlistTitle,
                    providerSubscriptionFeedback = null,
                )
            }
        }
    }

    fun closeProviderSubscription() {
        if (state.value.providerSubscriptionInProgress) return
        _state.update { current ->
            current.copy(
                providerSubscriptionForm = null,
                providerSubscriptionDescriptor = null,
                providerSubscriptionUnavailable = false,
                providerSubscriptionTitle = "",
                providerSubscriptionFeedback = null,
            )
        }
    }

    fun updateProviderSubscriptionTitle(title: String) {
        _state.update {
            it.copy(providerSubscriptionTitle = title, providerSubscriptionFeedback = null)
        }
    }

    fun selectProviderKind(kindValue: String) {
        val currentState = state.value
        if (currentState.providerSubscriptionUnavailable) return
        val form = currentState.providerSubscriptionForm ?: return
        val descriptor = currentState.providerSubscriptionDescriptor
            ?.takeIf { it.providerId == form.providerId }
            ?: return
        val kind = descriptor.variants.firstOrNull { variant ->
            variant.kind.value == kindValue
        }?.kind ?: return
        if (kind == form.providerKind) return
        _state.update { current ->
            current.copy(
                providerSubscriptionForm = ProviderSubscriptionForm.create(descriptor, kind),
                providerSubscriptionDescriptor = descriptor,
                providerSubscriptionFeedback = null,
            )
        }
    }

    fun updateProviderSetting(fieldKey: String, value: String?) {
        _state.update { current ->
            current.copy(
                providerSubscriptionForm = current.providerSubscriptionForm?.update(fieldKey, value),
                providerSubscriptionFeedback = null,
            )
        }
    }

    fun submitProviderSubscription() {
        if (providerSubscriptionJob?.isActive == true) return
        val current = state.value
        val form = current.providerSubscriptionForm ?: return
        if (
            current.providerSubscriptionUnavailable ||
            !current.providerDiscoveryState.supports(form)
        ) {
            return
        }
        if (current.providerSubscriptionTitle.isBlank()) {
            _state.update {
                it.copy(providerSubscriptionFeedback = TvProviderSubscriptionFeedback.InvalidSettings)
            }
            return
        }
        val buildResult = runCatching {
            form.buildRequest(
                title = current.providerSubscriptionTitle,
                stageCredential = subscriptionProviderRepository::stageCredential,
            )
        }.getOrElse {
            _state.update {
                it.copy(providerSubscriptionFeedback = TvProviderSubscriptionFeedback.Failed)
            }
            return
        }
        when (val result = buildResult) {
            is ProviderSubscriptionFormBuildResult.Invalid -> {
                _state.update {
                    it.copy(
                        providerSubscriptionForm = result.form,
                        providerSubscriptionFeedback = TvProviderSubscriptionFeedback.InvalidSettings,
                    )
                }
            }

            is ProviderSubscriptionFormBuildResult.Ready -> {
                providerSubscriptionJob = viewModelScope.launch {
                    _state.update {
                        it.copy(
                            providerSubscriptionInProgress = true,
                            providerSubscriptionFeedback = null,
                        )
                    }
                    try {
                        val subscription = withContext(Dispatchers.IO) {
                            subscriptionProviderRepository.subscribe(result.request)
                        }
                        _state.update {
                            it.copy(
                                providerSubscriptionForm = null,
                                providerSubscriptionDescriptor = null,
                                providerSubscriptionUnavailable = false,
                                providerSubscriptionTitle = "",
                                providerSubscriptionInProgress = false,
                                providerSubscriptionFeedback = TvProviderSubscriptionFeedback.Added(
                                    subscription.channelCount
                                ),
                            )
                        }
                    } catch (cancelled: CancellationException) {
                        _state.update { it.copy(providerSubscriptionInProgress = false) }
                        throw cancelled
                    } catch (_: Exception) {
                        _state.update {
                            it.copy(
                                providerSubscriptionInProgress = false,
                                providerSubscriptionFeedback = TvProviderSubscriptionFeedback.Failed,
                            )
                        }
                    }
                }
            }
        }
    }

    private fun observeExternalExtensions() {
        viewModelScope.launch {
            settings.data
                .map { preferences -> preferences[PreferencesKeys.EXTERNAL_EXTENSIONS] ?: false }
                .collect { enabled ->
                    _state.update { it.copy(externalExtensionsEnabled = enabled) }
                    refreshExtensionPlugins()
                }
        }
    }

    private fun refreshExtensionPlugins() {
        viewModelScope.launch {
            val plugins = withContext(Dispatchers.IO) {
                extensionPluginRepository.installedPlugins()
            }
            _state.update { it.copy(extensionPlugins = plugins) }
            refreshSubscriptionProviders()
        }
    }

    private fun observeProviderAccounts() {
        viewModelScope.launch {
            subscriptionProviderRepository.observeAccountSummaries().collect { accounts ->
                _state.update { it.copy(providerAccounts = accounts) }
            }
        }
    }

    private fun currentProviders(): List<DiscoveredSubscriptionProvider> =
        (state.value.providerDiscoveryState as? ProviderDiscoveryState.Ready)
            ?.providers
            .orEmpty()

    private fun updateExtensionPluginResult(result: PluginEnableResult) {
        _state.update { state ->
            state.copy(
                extensionPluginOperationFailed = result is PluginEnableResult.Rejected,
            )
        }
    }

    private fun reportExtensionOperationFailure() {
        _state.update {
            it.copy(
                extensionPluginOperationFailed = true,
            )
        }
    }

    private fun observePlaylists() {
        viewModelScope.launch {
            playlistRepository
                .observeAllCounts()
                .flowOn(Dispatchers.Default)
                // Guavaplayer: counts change constantly during an import; don't reload
                // tens of thousands of channels on every change (slow on Fire TV).
                .conflate()
                .collect { counts ->
                    val state = _state.value
                    val playlists = counts.keys
                        .filterNot { it.source == DataSource.EPG }
                        .sortedWith(
                            localeAwareComparator(
                                primarySelector = Playlist::title,
                                locale = sortLocale,
                            )
                        )
                    val previous = state.selectedPlaylist
                    val selected = previous
                        ?.let { active -> playlists.firstOrNull { it.url == active.url } }
                        ?: playlists.firstOrNull { it.type == DataSource.Xtream.TYPE_LIVE }
                        ?: playlists.firstOrNull()
                    val previousCount = previous?.let { playlist -> state.counts.countFor(playlist.url) }
                    val selectedCount = selected?.let { playlist -> counts.countFor(playlist.url) }

                    _state.update {
                        it.copy(
                            playlists = playlists,
                            counts = counts,
                            selectedPlaylist = selected
                        )
                    }

                    if (selected != null && (selected.url != previous?.url || selectedCount != previousCount)) {
                        loadChannels(selected.url)
                        kotlinx.coroutines.delay(5_000)
                    }
                }
        }
    }

    private fun observeFavorites() {
        viewModelScope.launch {
            channelRepository.observeAllFavorite().collect { favorites ->
                _state.update { it.copy(favorites = favorites) }
            }
        }
    }

    private fun observeRecent() {
        viewModelScope.launch {
            channelRepository.observePlayedRecently().collect { recent ->
                _state.update { it.copy(recent = recent) }
            }
        }
    }

    private fun loadChannels(url: String) {
        loadChannelsJob?.cancel()
        loadChannelsJob = viewModelScope.launch(Dispatchers.IO) {
            _state.update { it.copy(loadingChannels = true) }
            // Guavaplayer: keep the provider's order (like TiviMate / Smarters), not A-Z.
            val channels = channelRepository
                .getByPlaylistUrl(url)
                .filterNot { it.hidden }
                .sortedBy { it.id }
            _state.update { state ->
                if (state.selectedPlaylist?.url == url) {
                    val byCategory = LinkedHashMap<String, MutableList<Channel>>()
                    channels.forEach { channel ->
                        byCategory.getOrPut(channel.category) { mutableListOf() }.add(channel)
                    }
                    val language = state.preferredLanguage
                    val categories = byCategory
                        .map { (name, list) -> TvCategory(name, list.size) }
                        .sortedBy { if (language != null && categoryLanguage(it.name) == language) 0 else 1 }
                    val choices = byCategory.keys
                        .mapNotNull(::categoryLanguage)
                        .groupingBy { it }
                        .eachCount()
                        .entries
                        .sortedByDescending { it.value }
                        .take(12)
                        .map { it.key }
                    state.copy(
                        channels = channels,
                        loadingChannels = false,
                        categories = categories,
                        languageChoices = (listOfNotNull(language) + choices).distinct(),
                        channelsByCategory = byCategory,
                        selectedCategory = state.selectedCategory
                            ?.takeIf { it in byCategory || it == TvUiState.SEARCH_CATEGORY }
                            ?: categories.firstOrNull()?.name,
                    )
                } else {
                    state
                }
            }
        }
    }

    private fun Map<Playlist, Int>.countFor(url: String): Int? =
        entries.firstOrNull { it.key.url == url }?.value

    private companion object {
        const val TV_SETTINGS_SURFACE = "tv"
    }
}

private data class TvExtensionSettingsRefreshResult(
    val configuration: ExtensionSettingsConfiguration?,
    val rejected: Boolean,
)

private fun List<DiscoveredSubscriptionProvider>.providerFor(
    account: ProviderAccountSummary,
): DiscoveredSubscriptionProvider? = singleOrNull { provider ->
    provider.descriptor.providerId == account.providerId &&
        provider.descriptor.variants.any { variant ->
            variant.kind == account.providerKind
        }
}

data class TvImportStatus(
    val title: String?,
    val count: Int?,
    val saving: Boolean,
    val queued: Boolean,
    val finished: Boolean = false,
    val succeeded: Boolean = false,
    val error: String? = null,
    val workId: String = "",
)

data class TvCategory(
    val name: String,
    val count: Int,
)

private fun String.compactForSearch(): String = filter(Char::isLetterOrDigit)

private fun String.normalizedForSearch(): String =
    java.text.Normalizer.normalize(this, java.text.Normalizer.Form.NFD)
        .replace(Regex("\\p{Mn}+"), "")
        .lowercase()
        .trim()

private val CATEGORY_LANGUAGE = Regex("""^\W*([A-Za-z]{2,3})\W*?\s*[|:\-\]]""")

/** "FR | Sport", "FR: Cinéma", "[FR] Info", "FR - Jeunesse" → "FR". */
internal fun categoryLanguage(name: String): String? =
    CATEGORY_LANGUAGE.find(name)?.groupValues?.get(1)?.uppercase()

data class TvSeriesState(
    val series: Channel,
    val loading: Boolean = false,
    val episodes: List<com.m3u.data.parser.xtream.XtreamEpisodeInfo> = emptyList(),
    val error: String? = null,
)
