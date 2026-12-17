package com.hod.chatarchive

import android.app.KeyguardManager
import android.content.Context
import android.content.res.Configuration
import android.hardware.biometrics.BiometricManager.Authenticators.BIOMETRIC_WEAK
import android.hardware.biometrics.BiometricManager.Authenticators.DEVICE_CREDENTIAL
import android.hardware.biometrics.BiometricPrompt
import android.os.Bundle
import android.os.CancellationSignal
import android.os.SystemClock
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import com.hod.chatarchive.ui.AppRoot
import com.hod.chatarchive.ui.Home

class MainActivity : ComponentActivity() {
    private val home: Home by viewModels()
    private var leftAt = 0L
    private val made = Texts.locale.language // the language this screen was made in

    /** The language of the app also for the parts Android supplies, such as the calendar. */
    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(base)
        applyOverrideConfiguration(Configuration().apply { setLocale(Texts.locale) })
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val language = Texts.locale.language
        if (savedInstanceState?.getString("language", language).let { it != null && it != language }) home.languageChanged()
        setContent { AppRoot(home) }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString("language", made)
    }

    override fun onStart() {
        super.onStart()
        // A short visit to another app, such as a document viewer, does not ask again.
        if (leftAt > 0 && SystemClock.elapsedRealtime() - leftAt > RELOCK_MS) home.lock()
        protectPreview()
        home.start()
    }

    override fun onStop() {
        super.onStop()
        leftAt = SystemClock.elapsedRealtime()
        home.stop()
    }

    /** With the app lock on, the list of recent apps shows no messages either. */
    fun protectPreview() {
        if (Prefs(this).appLock) window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
    }

    val canUnlock: Boolean get() = getSystemService(KeyguardManager::class.java).isDeviceSecure

    /** Fingerprint, face or the phone's own code. A phone without any lock has nothing to ask for. */
    fun unlock(title: String, done: (Boolean) -> Unit) {
        if (!canUnlock) return done(true)
        BiometricPrompt.Builder(this).setTitle(title)
            .setAllowedAuthenticators(BIOMETRIC_WEAK or DEVICE_CREDENTIAL).build()
            .authenticate(CancellationSignal(), mainExecutor, object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) = done(true)
                override fun onAuthenticationError(code: Int, message: CharSequence) = done(false)
            })
    }

    private companion object {
        const val RELOCK_MS = 60_000L
    }
}
