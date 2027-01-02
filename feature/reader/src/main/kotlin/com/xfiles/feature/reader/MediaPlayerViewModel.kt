package com.xfiles.feature.reader

import android.net.Uri
import android.os.SystemClock
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.VideoSize
import androidx.media3.common.text.CueGroup
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import com.xfiles.core.documents.FileEntry
import com.xfiles.core.documents.PerformanceTrace
import com.xfiles.feature.reader.domain.MediaAudioTrack
import com.xfiles.feature.reader.domain.MediaMetadataUseCase
import com.xfiles.feature.reader.domain.MediaSubtitleFile
import com.xfiles.feature.reader.domain.MediaTextTrack
import com.xfiles.feature.reader.domain.MediaSubtitleFilesUseCase
import com.xfiles.feature.reader.domain.MediaTracksUseCase
import com.xfiles.feature.reader.domain.subtitleMimeFor
import com.xfiles.feature.reader.domain.SubtitleTimeline
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * The player's state machine. The screen attaches the ExoPlayer it owns while it is on screen and detaches it
 * when the view goes away; state survives rotation, and nothing here holds the player after detach.
 */
@HiltViewModel
@androidx.annotation.OptIn(UnstableApi::class)
internal class MediaPlayerViewModel @Inject constructor(
    private val tracks: MediaTracksUseCase,
    private val subtitleFiles: MediaSubtitleFilesUseCase,
    private val metadata: MediaMetadataUseCase,
    private val styleStore: SubtitleStyleStore,
    private val progress: com.xfiles.core.documents.FileProgress,
) : ViewModel() {
    private val mutableState = MutableStateFlow(MediaPlayerUiState(subtitleStyle = styleStore.load()))
    val state: StateFlow<MediaPlayerUiState> = mutableState.asStateFlow()

    private var player: ExoPlayer? = null
    private var media: FileEntry? = null
    private var nearbyFiles: List<MediaSubtitleFile> = emptyList()
    private val loadedFiles = mutableListOf<MediaSubtitleFile>()
    private var audioToRestore: String? = null
    private var subtitleToRestore: String? = null
    private var resumeAfterScrub = false
    private var positionBeforeScrub = 0L
    private var pollJob: Job? = null
    private var hideJob: Job? = null
    private var subtitleClock: Job? = null
    private var subtitleLoad: Job? = null
    private var subtitleSelectionChanged = false
    private val timelines = mutableMapOf<String, SubtitleTimeline>()
    private var activeTimeline: SubtitleTimeline? = null

    private var seekEnd: (() -> Unit)? = null
    private var seekStartedAt = 0L
    private var seekTimeout: Job? = null
    private var droppedFrames = 0L
    private val analytics = object : AnalyticsListener {
        override fun onDroppedVideoFrames(eventTime: AnalyticsListener.EventTime, droppedFrames: Int, elapsedMs: Long) {
            this@MediaPlayerViewModel.droppedFrames += droppedFrames
            PerformanceTrace.counter("XfilesVideoDroppedFrames", this@MediaPlayerViewModel.droppedFrames)
        }
    }

    private val listener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) {
            if (events.contains(Player.EVENT_TRACKS_CHANGED)) refreshTracks(player)
            readPlayback(player)
            updateTimedCues(player)
        }

        override fun onRenderedFirstFrame() {
            if (seekEnd != null) {
                PerformanceTrace.counter("XfilesVideoSeekToFrameMs", SystemClock.elapsedRealtime() - seekStartedAt)
                endSeekMeasurement()
            }
        }

        override fun onCues(cueGroup: CueGroup) {
            if (activeTimeline == null) {
                val lines = cueGroup.cues.mapNotNull { it.text?.toString()?.trim()?.takeIf(String::isNotEmpty) }
                mutableState.update { it.copy(cues = lines) }
            }
        }
    }

    /** Binds the session's player to this ViewModel. Calling it again with the same player does nothing. */
    fun attach(exo: ExoPlayer, file: FileEntry, video: Boolean) {
        if (player === exo) return
        detach()
        player = exo
        media = file
        val key = file.uri.toString()
        audioToRestore = progress.read(key, "media-audio")
        subtitleToRestore = progress.read(key, "media-subtitle")?.takeIf(String::isNotEmpty)
        subtitleSelectionChanged = false
        loadedFiles.clear()
        timelines.clear()
        activeTimeline = null
        nearbyFiles = emptyList()
        mutableState.update { previous ->
            MediaPlayerUiState(
                video = video,
                title = file.name.substringBeforeLast('.'),
                attached = true,
                speedIndex = (progress.read(key, "media-speed")?.toIntOrNull() ?: MediaSpeedDefault).coerceIn(MediaSpeedSteps.indices),
                scale = VideoScale.entries.firstOrNull { it.name == progress.read(key, "video-scale") } ?: VideoScale.Fit,
                rotationLocked = progress.read(key, "video-lock") == "true",
                repeatOne = progress.read(key, "media-repeat") == "true",
                subtitleStyle = previous.subtitleStyle,
                subtitleDelayMs = (progress.read(key, "media-subtitle-offset")?.toLongOrNull() ?: 0L)
                    .coerceIn(-MAX_DELAY_MS, MAX_DELAY_MS),
            )
        }
        exo.addListener(listener)
        if (video) {
            droppedFrames = 0
            PerformanceTrace.counter("XfilesVideoDroppedFrames", 0)
            exo.addAnalyticsListener(analytics)
        }
        exo.setPlaybackSpeed(MediaSpeedSteps[state.value.speedIndex])
        exo.repeatMode = if (state.value.repeatOne) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
        if (subtitleToRestore == SUBTITLES_OFF) chooseSubtitle(exo, null)
        refreshTracks(exo)
        readPlayback(exo)
        startPolling()
        scheduleHide()
        if (!video) {
            viewModelScope.launch {
                val info = metadata(file.uri)
                if (media?.uri != file.uri) return@launch
                mutableState.update {
                    it.copy(
                        title = info.title ?: it.title,
                        artist = info.artist,
                        album = info.album,
                        artwork = info.artwork,
                    )
                }
            }
        } else {
            viewModelScope.launch {
                val found = subtitleFiles.nearby(file.uri)
                val savedSidecar = progress.read(key, "media-sidecar")?.takeIf(String::isNotEmpty)
                val sidecar = savedSidecar?.let { subtitleFiles.readable(Uri.parse(it)) }
                if (player !== exo) return@launch
                nearbyFiles = found
                if (sidecar != null && progress.read(key, "media-sidecar") == savedSidecar) {
                    addSubtitle(sidecar, restoring = true)
                }
                refreshTracks(exo)
            }
        }
    }

    /** Unbinds the player; the state stays for the next attach. */
    fun detach(exo: ExoPlayer? = player) {
        if (exo == null || player !== exo) return
        exo.removeListener(listener)
        exo.removeAnalyticsListener(analytics)
        endSeekMeasurement()
        pollJob?.cancel()
        hideJob?.cancel()
        subtitleClock?.cancel()
        subtitleLoad?.cancel()
        player = null
        media = null
        mutableState.update {
            it.copy(attached = false, playing = false, playbackActive = false, cues = emptyList(), scrubFraction = null, dragging = false, sheet = null)
        }
    }

    fun onEvent(event: MediaPlayerEvent) {
        val exo = player
        when (event) {
            MediaPlayerEvent.PlayPause -> exo?.togglePlayback()
            MediaPlayerEvent.SeekBack -> exo?.takeIf { it.isCurrentMediaItemSeekable }?.let {
                beginSeekMeasurement(it, it.currentPosition - it.seekBackIncrement)
                it.seekBack()
            }
            MediaPlayerEvent.SeekForward -> exo?.takeIf { it.isCurrentMediaItemSeekable }?.let {
                beginSeekMeasurement(it, it.currentPosition + it.seekForwardIncrement)
                it.seekForward()
            }
            is MediaPlayerEvent.SeekTo -> exo?.takeIf { it.isCurrentMediaItemSeekable && it.duration > 0L }?.let {
                val target = event.positionMs.coerceIn(0L, it.duration)
                beginSeekMeasurement(it, target)
                it.seekTo(target)
            }
            is MediaPlayerEvent.Scrub -> scrub(exo, event.fraction)
            MediaPlayerEvent.ScrubFinished -> finishScrub(exo)
            MediaPlayerEvent.ScrubCancelled -> {
                cancelScrub(resume = true)
                return
            }
            is MediaPlayerEvent.SetDragging -> {
                mutableState.update { it.copy(dragging = event.active) }
                if (!event.active) scheduleHide()
            }
            is MediaPlayerEvent.SetSpeed -> {
                mutableState.update { it.copy(speedIndex = event.index) }
                exo?.setPlaybackSpeed(MediaSpeedSteps[event.index])
                rememberSetting("media-speed", event.index.toString())
            }
            is MediaPlayerEvent.Boost -> {
                mutableState.update { it.copy(boosted = event.on) }
                exo?.setPlaybackSpeed(if (event.on) BOOST_SPEED else MediaSpeedSteps[state.value.speedIndex])
            }
            MediaPlayerEvent.ToggleRepeat -> {
                val on = !state.value.repeatOne
                mutableState.update { it.copy(repeatOne = on) }
                exo?.repeatMode = if (on) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
                rememberSetting("media-repeat", on.toString())
            }
            is MediaPlayerEvent.SetVideoScale -> {
                mutableState.update { it.copy(scale = event.scale) }
                rememberSetting("video-scale", state.value.scale.name)
            }
            MediaPlayerEvent.ToggleRotationLock -> {
                mutableState.update { it.copy(rotationLocked = !it.rotationLocked) }
                rememberSetting("video-lock", state.value.rotationLocked.toString())
            }
            MediaPlayerEvent.ToggleControls -> {
                if (state.value.sheet != null) mutableState.update { it.copy(sheet = null) }
                else if (state.value.controlsVisible) hideControls() else showControls()
                return
            }
            MediaPlayerEvent.TouchControls -> showControls()
            is MediaPlayerEvent.OpenSheet -> mutableState.update {
                it.copy(
                    sheet = event.sheet,
                    subtitleLevel = if (event.sheet == MediaSheet.Subtitles) SubtitleLevel.Tracks else it.subtitleLevel,
                    subtitleNotice = null,
                )
            }
            is MediaPlayerEvent.SetSubtitleLevel -> mutableState.update { it.copy(subtitleLevel = event.level) }
            is MediaPlayerEvent.ChooseAudio -> {
                chooseAudio(exo, event.track)
                mutableState.update { it.copy(sheet = null) }
            }
            is MediaPlayerEvent.ChooseSubtitle -> {
                subtitleSelectionChanged = true
                subtitleLoad?.cancel()
                mutableState.update { it.copy(subtitleLoading = false) }
                chooseSubtitle(exo, event.track)
            }
            is MediaPlayerEvent.ChooseNearbySubtitle -> loadSubtitle(event.file.uri, event.file.name)
            is MediaPlayerEvent.LoadSubtitle -> loadSubtitle(event.uri)
            is MediaPlayerEvent.UpdateStyle -> {
                mutableState.update { it.copy(subtitleStyle = event.style) }
                styleStore.save(event.style)
            }
            is MediaPlayerEvent.SubtitleDelay -> {
                if (activeTimeline != null) {
                    val offset = (state.value.subtitleDelayMs + event.deltaMs).coerceIn(-MAX_DELAY_MS, MAX_DELAY_MS)
                    mutableState.update { it.copy(subtitleDelayMs = offset) }
                    rememberSetting("media-subtitle-offset", offset.toString())
                    exo?.let(::updateTimedCues)
                }
            }
        }
        if (event !is MediaPlayerEvent.SetDragging && event !is MediaPlayerEvent.Scrub && event !is MediaPlayerEvent.Boost) {
            showControls()
        }
    }

    private fun beginSeekMeasurement(exo: ExoPlayer, target: Long) {
        endSeekMeasurement()
        if (!state.value.video || !exo.isCurrentMediaItemSeekable || exo.duration <= 0 ||
            exo.currentPosition == target.coerceIn(0L, exo.duration)
        ) return
        seekEnd = PerformanceTrace.begin("XfilesVideoSeekPending") ?: return
        seekStartedAt = SystemClock.elapsedRealtime()
        seekTimeout = viewModelScope.launch {
            delay(5_000)
            endSeekMeasurement()
        }
    }

    private fun endSeekMeasurement() {
        seekEnd?.invoke()
        seekEnd = null
        seekTimeout?.cancel()
        seekTimeout = null
    }

    private fun readPlayback(exo: Player) {
        val before = state.value.playbackActive
        val playing = exo.playerError == null && exo.playWhenReady &&
            (exo.playbackState == Player.STATE_BUFFERING || exo.playbackState == Player.STATE_READY)
        val playbackActive = playing && exo.playbackSuppressionReason == Player.PLAYBACK_SUPPRESSION_REASON_NONE
        mutableState.update {
            it.copy(
                attached = true,
                playerState = exo.playbackState,
                playing = playing,
                playbackActive = playbackActive,
                position = exo.currentPosition.coerceAtLeast(0L),
                duration = exo.duration.coerceAtLeast(0L),
                seekable = exo.isCurrentMediaItemSeekable,
                failed = exo.playerError != null,
                playbackError = exo.playerError?.errorCodeName,
                playbackErrorCause = exo.playerError?.causeLabel(),
                color = (exo as? ExoPlayer)?.videoFormat.mediaColor(),
                aspect = exo.videoSize.displayAspect(),
            )
        }
        if (exo.playbackState == Player.STATE_ENDED) showControls()
        else if (playbackActive && !before) scheduleHide()
        else if (!playbackActive && before && state.value.scrubFraction == null) showControls()
    }

    private fun startPolling() {
        pollJob?.cancel()
        pollJob = viewModelScope.launch {
            while (isActive) {
                player?.let { exo -> if (state.value.playing) readPlayback(exo) }
                delay(POLL_MS)
            }
        }
    }

    private fun scrub(exo: ExoPlayer?, fraction: Float) {
        if (exo == null || !exo.isCurrentMediaItemSeekable || exo.duration <= 0L || !fraction.isFinite()) return
        val clamped = fraction.coerceIn(0f, 1f)
        if (state.value.scrubFraction == null) {
            positionBeforeScrub = exo.currentPosition
            resumeAfterScrub = exo.playWhenReady && exo.playbackState != Player.STATE_ENDED
            exo.pause()
            exo.isScrubbingModeEnabled = true
        }
        mutableState.update { it.copy(scrubFraction = clamped) }
        if (state.value.video) exo.seekTo((clamped.toDouble() * exo.duration).toLong())
    }

    private fun finishScrub(exo: ExoPlayer?) {
        val fraction = state.value.scrubFraction ?: return
        if (exo == null || !exo.isCurrentMediaItemSeekable || exo.duration <= 0L) {
            cancelScrub(resume = true)
            return
        }
        val target = (fraction.toDouble() * exo.duration).toLong()
        exo.isScrubbingModeEnabled = false
        beginSeekMeasurement(exo, target)
        exo.seekTo(target)
        if (resumeAfterScrub) exo.play()
        mutableState.update { it.copy(scrubFraction = null) }
        readPlayback(exo)
    }

    fun cancelScrub(resume: Boolean) {
        if (state.value.scrubFraction == null) return
        player?.let { exo ->
            exo.isScrubbingModeEnabled = false
            if (state.value.video && exo.isCurrentMediaItemSeekable) exo.seekTo(positionBeforeScrub)
            if (resume && resumeAfterScrub && exo.playerError == null) exo.play()
            readPlayback(exo)
        }
        mutableState.update { it.copy(scrubFraction = null) }
        scheduleHide()
    }

    fun positionToSave(exo: ExoPlayer): Long =
        if (player === exo && state.value.scrubFraction != null) positionBeforeScrub else exo.currentPosition

    private fun refreshTracks(exo: Player) {
        val names = loadedFiles.map { it.label() }.toSet()
        val set = tracks(exo.currentTracks, names)
        if (exo is ExoPlayer) {
            if (audioToRestore != null && set.audio.isNotEmpty()) {
                val match = set.audio.firstOrNull { it.group.resumeKey() == audioToRestore && it.supported }
                audioToRestore = null
                match?.let { chooseAudio(exo, it) }
            }
            if (subtitleToRestore != null && set.text.isNotEmpty()) {
                val match = set.text.firstOrNull { it.group.resumeKey() == subtitleToRestore && it.supported }
                subtitleToRestore = null
                match?.let { chooseSubtitle(exo, it) }
            }
        }
        val loadedUris = loadedFiles.map { it.uri }.toSet()
        val selectedLabel = set.text.firstOrNull { it.selected }?.group?.getTrackFormat(0)?.label
        val timeline = timelines[selectedLabel]
        if (activeTimeline !== timeline) {
            subtitleClock?.cancel()
            activeTimeline = timeline
            val cues = timeline?.at(exo.currentPosition, state.value.subtitleDelayMs)
                ?: exo.currentCues.cues.mapNotNull { it.text?.toString() }
            mutableState.update { it.copy(cues = cues, canAdjustSubtitleTiming = timeline != null) }
            if (timeline != null) subtitleClock = viewModelScope.launch {
                while (isActive) {
                    updateTimedCues(exo)
                    delay(50)
                }
            }
        }
        mutableState.update {
            it.copy(
                audioTracks = set.audio,
                textTracks = set.text,
                nearbySubtitles = nearbyFiles.filter { file -> file.uri !in loadedUris },
            )
        }
    }

    private fun rememberSetting(key: String, value: String) {
        media?.let { progress.write(it.uri.toString(), key, value) }
    }

    private fun chooseAudio(exo: ExoPlayer?, track: MediaAudioTrack) {
        if (exo == null) return
        audioToRestore = null
        rememberSetting("media-audio", track.group.resumeKey())
        exo.trackSelectionParameters = exo.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, false)
            .setOverrideForType(TrackSelectionOverride(track.group.mediaTrackGroup, 0))
            .build()
    }

    private fun chooseSubtitle(exo: ExoPlayer?, track: MediaTextTrack?) {
        exo ?: return
        subtitleToRestore = null
        rememberSetting("media-subtitle", track?.group?.resumeKey() ?: SUBTITLES_OFF)
        val sidecar = loadedFiles.firstOrNull { it.label() == track?.group?.getTrackFormat(0)?.label }
        rememberSetting("media-sidecar", sidecar?.uri?.toString().orEmpty())
        exo.trackSelectionParameters = exo.trackSelectionParameters.buildUpon().apply {
            if (track == null) {
                setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
            } else {
                setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                setOverrideForType(TrackSelectionOverride(track.group.mediaTrackGroup, 0))
            }
        }.build()
        mutableState.update { it.copy(subtitleNotice = null) }
    }

    private fun loadSubtitle(uri: Uri, knownName: String? = null) {
        val active = player ?: return
        subtitleSelectionChanged = true
        subtitleLoad?.cancel()
        subtitleLoad = viewModelScope.launch {
            mutableState.update { it.copy(subtitleLoading = true) }
            subtitleFiles.keepReadAccess(uri)
            val name = knownName ?: subtitleFiles.displayName(uri)
            if (player !== active) return@launch
            if (subtitleMimeFor(name) == null) {
                mutableState.update { it.copy(subtitleNotice = "Choose an SRT, VTT, ASS, SSA, or TTML subtitle file.") }
            } else if (!subtitleFiles.canRead(uri)) {
                mutableState.update { it.copy(subtitleNotice = "This subtitle file could not be opened.") }
            } else {
                addSubtitle(MediaSubtitleFile(uri, name))
            }
            mutableState.update { it.copy(subtitleLoading = false) }
        }
    }

    /** Adds a subtitle file to the playing video, keeping its place, and turns it on. */
    private suspend fun addSubtitle(file: MediaSubtitleFile, restoring: Boolean = false) {
        val exo = player ?: return
        val source = media ?: return
        if (restoring && subtitleSelectionChanged) return
        val timeline = subtitleFiles.timeline(file)
        if (player !== exo || media !== source || restoring && subtitleSelectionChanged) return
        if (loadedFiles.none { it.uri == file.uri }) loadedFiles += file
        if (timeline != null) timelines[file.label()] = timeline else timelines.remove(file.label())
        subtitleToRestore = null
        rememberSetting("media-subtitle", "")
        rememberSetting("media-sidecar", file.uri.toString())
        val configurations = loadedFiles.map { sub ->
            MediaItem.SubtitleConfiguration.Builder(sub.uri)
                .setMimeType(subtitleMimeFor(sub.name) ?: MimeTypes.APPLICATION_SUBRIP)
                .setLabel(sub.label())
                .setSelectionFlags(if (sub.uri == file.uri) C.SELECTION_FLAG_DEFAULT else 0)
                .build()
        }
        val position = exo.currentPosition
        val playing = exo.playWhenReady
        exo.trackSelectionParameters = exo.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
            .clearOverridesOfType(C.TRACK_TYPE_TEXT)
            .build()
        exo.setMediaItem(MediaItem.Builder().setUri(source.uri).setSubtitleConfigurations(configurations).build(), position)
        exo.playWhenReady = playing
        exo.prepare()
        mutableState.update { it.copy(subtitleNotice = null) }
    }

    private fun updateTimedCues(player: Player) {
        val timeline = activeTimeline ?: return
        val current = state.value
        val cues = if (player.playbackState == Player.STATE_ENDED) emptyList()
            else timeline.at(player.currentPosition.coerceAtLeast(0), current.subtitleDelayMs)
        if (current.cues != cues) mutableState.update { it.copy(cues = cues) }
    }

    private fun scheduleHide() {
        hideJob?.cancel()
        hideJob = viewModelScope.launch {
            delay(CONTROLS_HIDE_MS)
            val now = state.value
            if (now.video && now.playbackActive && now.scrubFraction == null && !now.dragging && now.sheet == null) {
                mutableState.update { it.copy(controlsVisible = false) }
            }
        }
    }

    private fun showControls() {
        mutableState.update { it.copy(controlsVisible = true) }
        scheduleHide()
    }

    private fun hideControls() {
        hideJob?.cancel()
        mutableState.update { it.copy(controlsVisible = false) }
    }

    private fun MediaSubtitleFile.label(): String {
        val base = name.substringBeforeLast('.')
        val earlier = loadedFiles.takeWhile { it.uri != uri }.count { it.name.substringBeforeLast('.') == base }
        return if (earlier == 0) base else "$base (${earlier + 1})"
    }

    private companion object {
        /** How long the controls stay after the last touch while a video plays. */
        const val CONTROLS_HIDE_MS = 3_000L
        const val POLL_MS = 250L
        const val SUBTITLES_OFF = "off"
        const val MAX_DELAY_MS = 5_000L
        /** Speed while a long press holds the picture. */
        const val BOOST_SPEED = 2f
    }
}

private fun androidx.media3.common.Tracks.Group.resumeKey(): String {
    val format = getTrackFormat(0)
    val description = listOf(mediaTrackGroup.id, format.id, format.language, format.label, format.sampleMimeType)
        .joinToString("") { value -> "${value.orEmpty().length}:${value.orEmpty()}" }
    return android.util.Base64.encodeToString(description.toByteArray(), android.util.Base64.NO_WRAP)
}

private fun VideoSize.displayAspect(): Float =
    if (width > 0 && height > 0) width * pixelWidthHeightRatio / height else 0f

/** What was thrown under a playback error, and where: the error code alone covers many unrelated faults. */
private fun Throwable.causeLabel(): String? {
    val root = generateSequence(cause) { it.cause }.take(8).lastOrNull() ?: return null
    val place = root.stackTrace.take(3).joinToString(" < ") {
        "${it.className.substringAfterLast('.')}.${it.methodName}:${it.lineNumber}"
    }
    return listOfNotNull(root.javaClass.simpleName, root.message?.takeIf(String::isNotBlank), place.ifEmpty { null })
        .joinToString(" \u00B7 ")
}
