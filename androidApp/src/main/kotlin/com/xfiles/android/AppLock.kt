package com.xfiles.android

import com.xfiles.design.libraryBackground
import com.xfiles.design.glassCard
import com.xfiles.design.PrimaryActionButton
import com.xfiles.design.EzIcons
import com.xfiles.design.EzColors
import androidx.compose.ui.unit.dp
import androidx.compose.material3.Icon
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Arrangement
import android.content.Context
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.os.CancellationSignal
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.glance.appwidget.updateAll
import androidx.lifecycle.lifecycleScope
import com.xfiles.android.shortcuts.refreshRecentShortcuts
import com.xfiles.android.widget.XfilesWidget
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

@Composable
internal fun LockScreen(unlock: () -> Unit, exit: () -> Unit) {
    Dialog(
        onDismissRequest = exit,
        properties = DialogProperties(
            dismissOnClickOutside = false, usePlatformDefaultWidth = false,
            securePolicy = SecureFlagPolicy.SecureOn, decorFitsSystemWindows = false,
        ),
    ) {
        Surface(Modifier.fillMaxSize()) {
            Column(
                Modifier.fillMaxSize().libraryBackground().padding(32.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(32.dp, Alignment.CenterVertically),
            ) {
                Box(Modifier.size(140.dp).glassCard(CircleShape, 0.6f), contentAlignment = Alignment.Center) {
                    Icon(EzIcons.Lock, null, Modifier.size(72.dp), tint = EzColors.Accent)
                }
                PrimaryActionButton("Unlock Xfiles", null, unlock)
            }
        }
    }
}

/** Keep authentication in memory only. Never restore an unlocked session from saved state. */
internal class AppLock(private val activity: ComponentActivity) {
    companion object {
        fun isEnabled(context: Context) =
            context.getSharedPreferences("privacy", Context.MODE_PRIVATE).getBoolean("app_lock", false)
    }
    private val methods = BiometricManager.Authenticators.BIOMETRIC_WEAK or
        BiometricManager.Authenticators.DEVICE_CREDENTIAL
    private var prompt: CancellationSignal? = null
    private var promptOnResume = true
    var enabled by mutableStateOf(isEnabled(activity))
        private set
    var locked by mutableStateOf(enabled)
        private set
    var opened by mutableStateOf(!enabled)
        private set

    init { secureWindow() }

    private fun secureWindow() {
        val flag = WindowManager.LayoutParams.FLAG_SECURE
        if (enabled) activity.window.addFlags(flag) else activity.window.clearFlags(flag)
    }

    fun background() {
        val previous = prompt
        prompt = null
        previous?.cancel()
        locked = enabled
        promptOnResume = true
        if (enabled) concealContent(true)
    }

    // Hide the underlying activity immediately, before Compose can draw the secure dialog.
    private fun concealContent(hidden: Boolean) {
        activity.window.decorView.apply {
            alpha = if (hidden) 0f else 1f
            importantForAccessibility = if (hidden) android.view.View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                else android.view.View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
        }
    }

    fun foreground() {
        val current = isEnabled(activity)
        if (current != enabled) {
            enabled = current
            locked = current
            if (!current) opened = true
            secureWindow()
        }
        concealContent(locked)
        if (promptOnResume) {
            promptOnResume = false
            unlock()
        }
    }

    fun unlock() {
        if (locked) authenticate("Unlock Xfiles") {
            locked = false
            opened = true
            concealContent(false)
        }
    }

    fun configure(value: Boolean) {
        if (locked || enabled == value) return
        authenticate(if (value) "Enable app lock" else "Disable app lock") {
            activity.getSharedPreferences("privacy", Context.MODE_PRIVATE).edit().putBoolean("app_lock", value).apply()
            enabled = value
            secureWindow()
            activity.lifecycleScope.launch(Dispatchers.IO) {
                refreshRecentShortcuts(activity)
                try {
                    XfilesWidget().updateAll(activity.applicationContext)
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    // The next recents refresh also applies the widget privacy preference.
                }
            }
        }
    }

    private fun authenticate(title: String, success: () -> Unit) {
        if (prompt != null) return
        val manager = activity.getSystemService(BiometricManager::class.java)
        if (manager?.canAuthenticate(methods) != BiometricManager.BIOMETRIC_SUCCESS) {
            Toast.makeText(activity, "Set up a device screen lock in Settings, then try again.", Toast.LENGTH_LONG).show()
            return
        }
        val signal = CancellationSignal()
        prompt = signal
        BiometricPrompt.Builder(activity).setTitle(title).setAllowedAuthenticators(methods).build()
            .authenticate(signal, activity.mainExecutor, object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    if (prompt !== signal) return
                    prompt = null
                    success()
                }
                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    if (prompt !== signal) return
                    prompt = null
                    Toast.makeText(activity, errString, Toast.LENGTH_SHORT).show()
                }
            })
    }
}
