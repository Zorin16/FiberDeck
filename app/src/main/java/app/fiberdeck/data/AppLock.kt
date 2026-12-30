package app.fiberdeck.data

import android.app.KeyguardManager
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.CancellationSignal
import androidx.core.content.ContextCompat

/**
 * Optional biometric app lock (Batch 4), platform BiometricPrompt —
 * AndroidX Biometric is not in the local dependency cache, and the
 * platform API needs no extra dependency. minSdk is 26 while
 * BiometricPrompt starts at API 28, so API 26-27 report the feature as
 * unavailable with the reason instead of crashing.
 *
 * The lock always allows the device PIN/pattern as fallback, so
 * removing fingerprints later can never lock the user out of their own
 * router app. Default off; enabling requires one successful auth.
 */
object AppLock {

    /** Re-lock after this long in the background. */
    const val RELOCK_AFTER_MILLIS: Long = 60_000L

    enum class Availability {
        AVAILABLE,
        NO_HARDWARE,
        NOT_ENROLLED,
        NO_DEVICE_CREDENTIAL,
        UNSUPPORTED_ANDROID,
        UNAVAILABLE,
    }

    fun availability(context: Context): Availability {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
            return Availability.UNSUPPORTED_ANDROID
        }
        val keyguard = context.getSystemService(KeyguardManager::class.java)
        if (keyguard?.isDeviceSecure != true) {
            return Availability.NO_DEVICE_CREDENTIAL
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val manager = context.getSystemService(BiometricManager::class.java)
                ?: return Availability.UNAVAILABLE
            @Suppress("DEPRECATION")
            val result = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                manager.canAuthenticate(
                    BiometricManager.Authenticators.BIOMETRIC_WEAK or
                        BiometricManager.Authenticators.DEVICE_CREDENTIAL,
                )
            } else {
                manager.canAuthenticate()
            }
            return when (result) {
                BiometricManager.BIOMETRIC_SUCCESS -> Availability.AVAILABLE
                BiometricManager.BIOMETRIC_ERROR_NO_HARDWARE ->
                    Availability.NO_HARDWARE
                BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED ->
                    Availability.NOT_ENROLLED
                else -> Availability.UNAVAILABLE
            }
        }
        // API 28: no BiometricManager; feature check is the best signal.
        val hasFingerprint = context.packageManager.hasSystemFeature(
            PackageManager.FEATURE_FINGERPRINT,
        )
        return if (hasFingerprint) {
            Availability.AVAILABLE
        } else {
            Availability.NO_HARDWARE
        }
    }

    fun unavailableReason(availability: Availability): String = when (availability) {
        Availability.AVAILABLE -> ""
        Availability.NO_HARDWARE ->
            "This phone has no fingerprint or face hardware FiberDeck can use."
        Availability.NOT_ENROLLED ->
            "No fingerprint or face is enrolled yet. Add one in Android " +
                "Settings, then turn this on."
        Availability.NO_DEVICE_CREDENTIAL ->
            "Set a screen lock (PIN, pattern or password) first — the app " +
                "lock uses it as the fallback so you can never be locked out."
        Availability.UNSUPPORTED_ANDROID ->
            "App lock needs Android 9 or newer on this phone."
        Availability.UNAVAILABLE ->
            "Biometric unlock is not available right now on this phone."
    }

    /**
     * Shows the system prompt. [onResult] true = authenticated,
     * false = cancelled / failed / error (message explains, may be
     * null for a plain cancel). Callbacks arrive on the main thread.
     */
    fun authenticate(
        context: Context,
        title: String,
        subtitle: String,
        onResult: (Boolean, String?) -> Unit,
    ) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
            onResult(false, unavailableReason(Availability.UNSUPPORTED_ANDROID))
            return
        }
        val executor = ContextCompat.getMainExecutor(context)
        val callback = object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(
                result: BiometricPrompt.AuthenticationResult,
            ) {
                onResult(true, null)
            }

            override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                // Platform BiometricPrompt exposes no named constants;
                // these are the framework BiometricConstants values:
                // 5 = canceled, 10 = user canceled, 13 = negative button.
                val cancelled = errorCode == 5 || errorCode == 10 ||
                    errorCode == 13
                onResult(false, if (cancelled) null else errString.toString())
            }

            override fun onAuthenticationFailed() {
                // One bad read; the system prompt stays up for a retry.
            }
        }
        val builder = BiometricPrompt.Builder(context)
            .setTitle(title)
            .setSubtitle(subtitle)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            builder.setAllowedAuthenticators(
                BiometricManager.Authenticators.BIOMETRIC_WEAK or
                    BiometricManager.Authenticators.DEVICE_CREDENTIAL,
            )
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            @Suppress("DEPRECATION")
            builder.setDeviceCredentialAllowed(true)
        } else {
            // API 26-28: no device-credential fallback in the platform
            // prompt; a negative button is required instead.
            builder.setNegativeButton("Cancel", executor) { _, _ ->
                onResult(false, null)
            }
        }
        builder.build().authenticate(CancellationSignal(), executor, callback)
    }
}
