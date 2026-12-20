package com.xfiles.feature.reader

import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Binder
import android.os.IBinder
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService

/** Share the reader's player with system media controls. Media3 manages foreground promotion. */
@androidx.annotation.OptIn(UnstableApi::class)
class AudioPlaybackService : MediaSessionService() {
    private var session: MediaSession? = null
    internal inner class LocalBinder : Binder() {
        val service get() = this@AudioPlaybackService
    }

    override fun onBind(intent: Intent?): IBinder? {
        val controller = super.onBind(intent)
        return if (intent?.action == ATTACH) LocalBinder() else controller
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? =
        session?.takeIf { controllerInfo.isTrusted || controllerInfo.packageName == packageName }

    internal fun attach(player: Player) {
        if (session?.player === player) return
        session?.player?.pause()
        releaseSession()
        val builder = MediaSession.Builder(this, player)
        packageManager.getLaunchIntentForPackage(packageName)?.let { launch ->
            launch.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            builder.setSessionActivity(PendingIntent.getActivity(this, 0, launch,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
        }
        session = builder.build().also { addSession(it) }
    }

    internal fun detach(player: Player) {
        if (session?.player !== player) return
        releaseSession()
        stopSelf()
    }

    private fun releaseSession() {
        session?.let {
            removeSession(it)
            it.release()
        }
        session = null
    }

    override fun onDestroy() {
        releaseSession()
        super.onDestroy()
    }

    internal companion object {
        const val ATTACH = "com.xfiles.reader.ATTACH_AUDIO"
    }
}

/** Bound only while an audio document is open, including while the screen is off. */
@androidx.annotation.OptIn(UnstableApi::class)
internal class AudioBinding(private val context: Context, private val player: Player) : ServiceConnection {
    private var service: AudioPlaybackService? = null
    private var bound = context.bindService(
        Intent(context, AudioPlaybackService::class.java).setAction(AudioPlaybackService.ATTACH),
        this, Context.BIND_AUTO_CREATE,
    )

    override fun onServiceConnected(name: ComponentName, binder: IBinder) {
        if (!bound) return
        service = (binder as AudioPlaybackService.LocalBinder).service.also { it.attach(player) }
    }

    override fun onServiceDisconnected(name: ComponentName) { service = null }

    fun close() {
        if (!bound) return
        bound = false
        service?.detach(player)
        service = null
        context.unbindService(this)
    }
}
