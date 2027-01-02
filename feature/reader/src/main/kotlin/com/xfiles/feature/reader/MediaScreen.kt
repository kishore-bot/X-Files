package com.xfiles.feature.reader

import android.content.pm.ActivityInfo
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.decoder.ffmpeg.FfmpegLibrary
import androidx.media3.exoplayer.ExoPlaybackException
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import kotlinx.coroutines.delay
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import com.xfiles.core.documents.FileEntry

/**
 * Hosts one media file: creates the ExoPlayer while the file is open, keeps its place across rotation and process
 * death, and shares audio playback with the system while the reader stays open.
 */
@androidx.annotation.OptIn(UnstableApi::class)
@Composable
internal fun MediaScreen(file: FileEntry, video: Boolean, onClose: () -> Unit, onFily: (() -> Unit)? = null) {
    val context = LocalContext.current.applicationContext
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val activity = LocalActivity.current
    val pip = LocalMediaPip.current
    val progress = LocalViewerProgress.current
    val viewModel: MediaPlayerViewModel = hiltViewModel(key = file.uri.toString())
    var session by remember(file.uri) { mutableStateOf<AndroidMediaSession?>(null) }
    var preferSoftware by rememberSaveable(file.uri) { mutableStateOf(false) }
    var retried by rememberSaveable(file.uri) { mutableStateOf(false) }
    var handoff by remember(file.uri) { mutableStateOf<AudioRecovery?>(null) }
    fun switchAudio(active: ExoPlayer, software: Boolean) {
        if (preferSoftware == software || session?.player !== active) return
        handoff = AudioRecovery(
            active.currentMediaItem, active.resumePosition(viewModel.positionToSave(active)),
            active.playWhenReady, active.trackSelectionParameters,
        )
        preferSoftware = software
    }
    // Survives rotation and process death, so the video picks up where it was instead of restarting.
    var resumeAt by rememberSaveable(file.uri) { mutableLongStateOf(progress?.read("media-at")?.toLongOrNull()?.coerceAtLeast(0) ?: 0L) }
    var resumePlaying by rememberSaveable(file.uri) { mutableStateOf(false) }

    // The orientation the reader had comes back when the player closes.
    DisposableEffect(activity) {
        val original = activity?.requestedOrientation
        onDispose {
            if (activity != null) activity.requestedOrientation = original ?: ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
    }

    DisposableEffect(file.uri, lifecycle, preferSoftware, video) {
        val recovery = handoff
        val activePlayer = ExoPlayer.Builder(
            context,
            MediaRenderersFactory(context)
                // The phone's own decoders first; FFmpeg only for what they can't play (AC3, DTS, TrueHD, DivX...).
                .setExtensionRendererMode(
                    if (preferSoftware) DefaultRenderersFactory.EXTENSION_RENDERER_MODE_PREFER
                    else DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON,
                )
                .setEnableDecoderFallback(true),
            DefaultMediaSourceFactory(context, MediaExtractorsFactory()),
        )
            .setSeekBackIncrementMs(SKIP_MS)
            .setSeekForwardIncrementMs(SKIP_MS)
            .build()
        val playbackListener = object : Player.Listener {
            private var clamped = false

            override fun onPlayerError(error: PlaybackException) {
                if (retried || preferSoftware || !canRetryAudio(activePlayer, error)) return
                retried = true
                switchAudio(activePlayer, software = true)
            }

            override fun onEvents(player: Player, events: Player.Events) {
                val duration = player.duration
                if (!clamped && player.isCurrentMediaItemSeekable && duration > 0L) {
                    clamped = true
                    if (player.currentPosition > duration) player.seekTo(duration)
                }
            }
        }
        activePlayer.addListener(playbackListener)
        activePlayer.setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(C.USAGE_MEDIA)
                .setContentType(if (video) C.AUDIO_CONTENT_TYPE_MOVIE else C.AUDIO_CONTENT_TYPE_MUSIC)
                .build(),
            true,
        )
        activePlayer.setHandleAudioBecomingNoisy(true)
        if (!video) activePlayer.setWakeMode(C.WAKE_MODE_LOCAL)
        recovery?.let { activePlayer.trackSelectionParameters = it.tracks }
        val item = recovery?.item ?: MediaItem.Builder().setUri(file.uri)
            .setMediaMetadata(androidx.media3.common.MediaMetadata.Builder().setTitle(file.name).build())
            .build()
        activePlayer.setMediaItem(item, recovery?.position ?: resumeAt)
        val audioBinding = if (video) null else AudioBinding(context, activePlayer)
        activePlayer.playWhenReady = recovery?.play ?: resumePlaying
        handoff = null
        val monitor = MediaOutputMonitor(context, activePlayer, video)
        monitor.start()
        session = AndroidMediaSession(activePlayer, monitor)
        viewModel.attach(activePlayer, file, video)
        activePlayer.prepare()
        fun keepPlace() {
            if (activePlayer.playerError == null && activePlayer.playbackState != Player.STATE_IDLE) {
                resumeAt = activePlayer.resumePosition(viewModel.positionToSave(activePlayer))
                progress?.let { it.store.savePlayback(it.file, resumeAt, activePlayer.duration) }
            }
            // Restore play intent only across rotation. Background audio keeps its live player.
            resumePlaying = activePlayer.playWhenReady && activity?.isChangingConfigurations == true
        }
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) {
                val keepPlaying = !video || activity?.isChangingConfigurations == true || pip.isInPictureInPicture.value
                viewModel.cancelScrub(resume = keepPlaying)
                keepPlace()
                // Picture-in-Picture keeps the picture playing: the window shrinks, it is not left.
                if (!keepPlaying) activePlayer.pause()
            }
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            keepPlace()
            viewModel.detach(activePlayer)
            activePlayer.removeListener(playbackListener)
            monitor.close()
            audioBinding?.close()
            activePlayer.release()
            session = null
        }
    }

    val activeSession = session
    val activePlayer = activeSession?.player
    LaunchedEffect(activePlayer, progress) {
        if (activePlayer == null || progress == null) return@LaunchedEffect
        while (true) {
            delay(4_000)
            if (activePlayer.playerError == null && activePlayer.playbackState != Player.STATE_IDLE) {
                progress.store.savePlayback(
                    progress.file, activePlayer.resumePosition(viewModel.positionToSave(activePlayer)), activePlayer.duration,
                )
            }
        }
    }
    if (activeSession == null) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            CircularProgressIndicator()
        }
    } else {
        MediaPlayerContent(viewModel, activeSession.player, activeSession.output, video, file, onClose, onFily, preferSoftware) {
            switchAudio(activeSession.player, software = !preferSoftware)
        }
    }
}

private fun Player.resumePosition(positionMs: Long): Long {
    val position = positionMs.coerceAtLeast(0L)
    return if (duration > 0L) position.coerceAtMost(duration) else position
}

private const val SKIP_MS = 10_000L

private data class AndroidMediaSession(val player: ExoPlayer, val output: MediaOutputMonitor)

private data class AudioRecovery(val item: MediaItem?, val position: Long, val play: Boolean, val tracks: TrackSelectionParameters)

@androidx.annotation.OptIn(UnstableApi::class)
private fun canRetryAudio(player: ExoPlayer, error: PlaybackException): Boolean {
    val renderer = error as? ExoPlaybackException
    val rendererMime = renderer?.rendererFormat?.sampleMimeType
    val sinkError = error.errorCode == PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED ||
        error.errorCode == PlaybackException.ERROR_CODE_AUDIO_TRACK_WRITE_FAILED
    if (!sinkError && !MimeTypes.isAudio(rendererMime.orEmpty()) &&
        renderer?.rendererName?.contains("AudioRenderer") != true) return false
    val mime = rendererMime ?: player.audioFormat?.sampleMimeType ?: player.currentTracks.groups
        .firstOrNull { it.type == C.TRACK_TYPE_AUDIO && it.isSelected }
        ?.getTrackFormat(0)?.sampleMimeType
    return mime?.let(FfmpegLibrary::supportsFormat) == true
}
