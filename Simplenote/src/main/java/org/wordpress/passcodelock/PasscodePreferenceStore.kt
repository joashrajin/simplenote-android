package org.wordpress.passcodelock

import android.annotation.SuppressLint
import android.content.Context
import android.content.SharedPreferences
import androidx.annotation.VisibleForTesting
import androidx.core.content.edit
import androidx.preference.PreferenceManager
import java.math.BigInteger
import java.nio.charset.StandardCharsets
import java.security.MessageDigest

/**
 * Isolates passcode verifiers and biometric preferences into a dedicated SharedPreferences file
 * excluded from Android Auto Backup and device transfer, migrating from default SharedPreferences
 * with commit-before-delete semantics.
 */
class PasscodePreferenceStore internal constructor(
    private val preferences: SharedPreferences,
    private val legacyPreferences: SharedPreferences,
    private val onClearKeystore: () -> Unit = { PasscodeHmacVerifier().deleteKey() },
) {

    internal fun getPassword(): StoredPassword? = synchronized(PASSCODE_LOCK) {
        getEffectiveStateLocked().getPassword()
    }

    /** App starts in which the key couldn't check a PIN, since it last could or the passcode changed. */
    internal fun getKeyErrorStarts(): Int = synchronized(PASSCODE_LOCK) {
        preferences.all[KEY_ERROR_STARTS_KEY] as? Int ?: 0
    }

    @SuppressLint("UseKtx")
    internal fun setKeyErrorStarts(starts: Int): Unit = synchronized(PASSCODE_LOCK) {
        preferences.edit().putInt(KEY_ERROR_STARTS_KEY, starts).commit()
    }

    /**
     * A passcode in either store. Unlike [getPassword] it also counts one that a restore put back into the old
     * store of an install that had already moved to the new one, and it changes nothing.
     */
    internal fun hasPasswordInEitherStore(): Boolean = synchronized(PASSCODE_LOCK) {
        PasscodeState.merge(readSnapshot(preferences).state, readSnapshot(legacyPreferences).state)
            .getPassword() != null
    }

    internal fun setPasswordHmac(encodedHmac: String): Boolean = synchronized(PASSCODE_LOCK) {
        val state = getEffectiveStateLocked().withPasswordHmac(encodedHmac)
        commitMutationLocked(state)
    }

    internal fun clearPassword(): Boolean = synchronized(PASSCODE_LOCK) {
        val state = getEffectiveStateLocked().withoutPassword()
        commitMutationLocked(state)
    }

    internal fun isFingerprintEnabled(): Boolean = synchronized(PASSCODE_LOCK) {
        getEffectiveStateLocked().isFingerprintEnabled()
    }

    internal fun setFingerprintEnabled(enabled: Boolean): Boolean = synchronized(PASSCODE_LOCK) {
        val state = getEffectiveStateLocked().withFingerprintEnabled(enabled)
        // Switching it off or on starts again with the prompt opening by itself.
        setPinChosen(false)
        commitMutationLocked(state)
    }

    /** Only decides whether the fingerprint prompt opens by itself, never what unlocks. */
    internal fun isPinChosen(): Boolean = preferences.getBoolean(PIN_CHOSEN_KEY, false)

    internal fun setPinChosen(chosen: Boolean) {
        preferences.edit { putBoolean(PIN_CHOSEN_KEY, chosen) }
    }

    fun prepareForBackup(): Boolean = synchronized(PASSCODE_LOCK) {
        val dedicated = readSnapshot(preferences)
        val legacy = readSnapshot(legacyPreferences)
        val state = when {
            !dedicated.migrationComplete -> PasscodeState.merge(dedicated.state, legacy.state)
            legacy.hasPinSetSinceTheMove(dedicated) -> legacy.state.replacing(dedicated.state)
            else -> dedicated.state
        }

        if (!state.hasValidTypes()) {
            return false
        }

        if (dedicated.migrationComplete && !legacy.hasPasscodeValues && !legacyCleanupPending) {
            return true
        }

        commitState(state) && removeLegacyState()
    }

    fun clearPasscodeWithRetry(): Boolean = synchronized(PASSCODE_LOCK) {
        val cleared = clearPasscodeLocked() || clearPasscodeLocked()
        if (cleared) {
            onClearKeystore()
        }
        cleared
    }

    private fun getEffectiveStateLocked(): PasscodeState {
        val dedicated = readSnapshot(preferences)
        val legacy = readSnapshot(legacyPreferences)
        if (dedicated.migrationComplete) {
            // Only 2.40 writes there, so a PIN it set after the move is the one the user knows.
            if (legacy.hasPinSetSinceTheMove(dedicated)) {
                val newer = legacy.state.replacing(dedicated.state)
                persistDedicatedStateBeforeRemovingLegacy(newer, hasLegacyState = true)
                return newer
            }
            persistDedicatedStateBeforeRemovingLegacy(
                dedicated.state,
                legacy.hasPasscodeValues || legacyCleanupPending,
            )
            return dedicated.state
        }

        val effective = PasscodeState.merge(dedicated.state, legacy.state)
        if (effective.hasValidTypes() && commitState(effective)) {
            removeLegacyState()
        }
        return effective
    }

    private fun commitMutationLocked(state: PasscodeState): Boolean {
        if (!state.hasValidTypes() || !commitState(state)) {
            return false
        }
        removeLegacyState()
        return true
    }

    private fun persistDedicatedStateBeforeRemovingLegacy(
        state: PasscodeState,
        hasLegacyState: Boolean,
    ) {
        if (!hasLegacyState || !state.hasValidTypes()) {
            return
        }
        if (commitState(state)) {
            removeLegacyState()
        }
    }

    private fun clearPasscodeLocked(): Boolean {
        val stateCommitted = commitState(PasscodeState.empty())
        val legacyRemoved = removeLegacyState()
        return stateCommitted && legacyRemoved
    }

    @SuppressLint("UseKtx")
    private fun commitState(state: PasscodeState): Boolean {
        val editor = preferences.edit()
            .remove(HMAC_PASSWORD_KEY)
            .remove(OLD_PASSWORD_KEY)
            .remove(PASSWORD_KEY)
            .remove(FINGERPRINT_KEY)
        if (state.hmacPasswordPresent) {
            editor.putString(HMAC_PASSWORD_KEY, state.hmacPassword as String)
        }
        if (state.oldPasswordPresent) {
            editor.putString(OLD_PASSWORD_KEY, state.oldPassword as String)
        }
        if (state.passwordPresent) {
            when (val value = state.password) {
                is Int -> editor.putInt(PASSWORD_KEY, value)
                is String -> editor.putString(PASSWORD_KEY, value)
            }
        }
        if (state.fingerprintPresent) {
            editor.putBoolean(FINGERPRINT_KEY, state.fingerprintEnabled as Boolean)
        }
        // A new passcode starts with the prompt opening by itself.
        if (state.getPassword() == null) {
            editor.remove(PIN_CHOSEN_KEY)
        }
        editor.putBoolean(MIGRATION_COMPLETE_KEY, true)
        // What is about to be removed from the old place is noted, so that if the removal fails, the leftover isn't
        // taken for a new PIN. After a failed removal the values only look gone until the process ends, so the note
        // stays then.
        val legacy = readSnapshot(legacyPreferences)
        if (legacy.hasPasscodeValues) {
            editor.putString(SUPERSEDED_PIN_KEY, legacy.state.pinDigest())
        } else if (!legacyCleanupPending) {
            editor.remove(SUPERSEDED_PIN_KEY)
        }
        return editor.commit()
    }

    @SuppressLint("UseKtx")
    private fun removeLegacyState(): Boolean {
        val legacy = readSnapshot(legacyPreferences)
        if (!legacy.hasPasscodeValues && !legacyCleanupPending) {
            return true
        }

        legacyCleanupPending = true
        val removed = legacyPreferences.edit()
            .remove(HMAC_PASSWORD_KEY)
            .remove(OLD_PASSWORD_KEY)
            .remove(PASSWORD_KEY)
            .remove(FINGERPRINT_KEY)
            .commit()
        legacyCleanupPending = !removed
        if (removed) {
            preferences.edit().remove(SUPERSEDED_PIN_KEY).commit()
        }
        return removed
    }

    internal sealed class StoredPassword {
        data class HmacV1(val encoded: String) : StoredPassword()
        data class LegacyMd5(val hexDigest: String) : StoredPassword()
        data class LegacyHashCode(val hashCode: Int) : StoredPassword()
        data class LegacyDes(val ciphertext: String) : StoredPassword()
        data object Invalid : StoredPassword()
    }

    private data class Snapshot(
        val state: PasscodeState,
        val migrationComplete: Boolean,
        val hasPasscodeValues: Boolean,
        val supersededPin: Any?,
    ) {
        /** For the old place: whether it holds a PIN that wasn't there when [moved] took over from it. */
        fun hasPinSetSinceTheMove(moved: Snapshot): Boolean =
            state.hasPin() && state.hasValidTypes() && state.pinDigest() != moved.supersededPin
    }

    private data class PasscodeState(
        val hmacPasswordPresent: Boolean,
        val hmacPassword: Any?,
        val oldPasswordPresent: Boolean,
        val oldPassword: Any?,
        val passwordPresent: Boolean,
        val password: Any?,
        val fingerprintPresent: Boolean,
        val fingerprintEnabled: Any?,
    ) {
        fun withPasswordHmac(encodedHmac: String): PasscodeState {
            val validFingerprint = fingerprintPresent && fingerprintEnabled is Boolean
            return PasscodeState(
                hmacPasswordPresent = true,
                hmacPassword = encodedHmac,
                oldPasswordPresent = false,
                oldPassword = null,
                passwordPresent = false,
                password = null,
                fingerprintPresent = validFingerprint,
                fingerprintEnabled = if (validFingerprint) fingerprintEnabled else null,
            )
        }

        fun withoutPassword(): PasscodeState = PasscodeState(
            hmacPasswordPresent = false,
            hmacPassword = null,
            oldPasswordPresent = false,
            oldPassword = null,
            passwordPresent = false,
            password = null,
            fingerprintPresent = false,
            fingerprintEnabled = null,
        )

        fun withFingerprintEnabled(enabled: Boolean): PasscodeState = copy(
            fingerprintPresent = true,
            fingerprintEnabled = enabled,
        )

        /** This PIN from 2.40 in place of [current], keeping the fingerprint choice if 2.40 stored none. */
        fun replacing(current: PasscodeState): PasscodeState = copy(
            hmacPasswordPresent = false,
            hmacPassword = null,
            fingerprintPresent = fingerprintPresent || current.fingerprintPresent,
            fingerprintEnabled = if (fingerprintPresent) fingerprintEnabled else current.fingerprintEnabled,
        )

        /** A PIN in one of the forms 2.40 and earlier stored. */
        fun hasPin(): Boolean = passwordPresent || oldPasswordPresent

        fun pinDigest(): String {
            val pin = "${password?.javaClass?.simpleName}:$password|$oldPassword"
            val digest = MessageDigest.getInstance("SHA-256").digest(pin.toByteArray(StandardCharsets.UTF_8))
            return BigInteger(1, digest).toString(16)
        }

        fun hasPasscodeValues(): Boolean =
            hmacPasswordPresent || oldPasswordPresent || passwordPresent || fingerprintPresent

        fun hasValidTypes(): Boolean =
            (!hmacPasswordPresent || hmacPassword is String) &&
                (!oldPasswordPresent || oldPassword is String) &&
                (!passwordPresent || password is Int || password is String) &&
                (!fingerprintPresent || fingerprintEnabled is Boolean)

        fun getPassword(): StoredPassword? {
            if (hmacPasswordPresent) {
                return (hmacPassword as? String)?.let { StoredPassword.HmacV1(it) }
                    ?: StoredPassword.Invalid
            }
            if (oldPasswordPresent) {
                return (oldPassword as? String)?.let { StoredPassword.LegacyMd5(it) }
                    ?: StoredPassword.Invalid
            }
            if (!passwordPresent) {
                return null
            }
            return when (val value = password) {
                is Int -> StoredPassword.LegacyHashCode(value)
                // 2.40 accepted any string here; DefaultAppLock reads it the same way.
                is String -> StoredPassword.LegacyDes(value)
                else -> StoredPassword.Invalid
            }
        }

        fun isFingerprintEnabled(): Boolean {
            if (!fingerprintPresent) return true
            return fingerprintEnabled as? Boolean ?: false
        }

        companion object {
            fun empty(): PasscodeState = PasscodeState(
                hmacPasswordPresent = false,
                hmacPassword = null,
                oldPasswordPresent = false,
                oldPassword = null,
                passwordPresent = false,
                password = null,
                fingerprintPresent = false,
                fingerprintEnabled = null,
            )

            fun merge(preferred: PasscodeState, fallback: PasscodeState): PasscodeState = PasscodeState(
                hmacPasswordPresent = preferred.hmacPasswordPresent || fallback.hmacPasswordPresent,
                hmacPassword = if (preferred.hmacPasswordPresent) preferred.hmacPassword else fallback.hmacPassword,
                oldPasswordPresent = preferred.oldPasswordPresent || fallback.oldPasswordPresent,
                oldPassword = if (preferred.oldPasswordPresent) preferred.oldPassword else fallback.oldPassword,
                passwordPresent = preferred.passwordPresent || fallback.passwordPresent,
                password = if (preferred.passwordPresent) preferred.password else fallback.password,
                fingerprintPresent = preferred.fingerprintPresent || fallback.fingerprintPresent,
                fingerprintEnabled = if (preferred.fingerprintPresent) {
                    preferred.fingerprintEnabled
                } else {
                    fallback.fingerprintEnabled
                },
            )
        }
    }

    companion object {
        const val PREFERENCES_NAME = "passcode_lock"
        const val KEY_ERROR_STARTS_KEY = "passcode_key_error_starts"
        const val HMAC_PASSWORD_KEY = "passcode_lock_prefs_password_hmac_v1"
        const val PASSWORD_KEY = "passcode_lock_prefs_password_key"
        const val OLD_PASSWORD_KEY = "wp_app_lock_password_key"
        const val FINGERPRINT_KEY = "passcode_lock_prefs_fingerprint_enabled_key"
        const val MIGRATION_COMPLETE_KEY = "legacy_migration_complete"
        const val PIN_CHOSEN_KEY = "passcode_lock_prefs_pin_chosen_key"
        const val SUPERSEDED_PIN_KEY = "legacy_pin_being_removed"

        private val PASSCODE_LOCK = Any()
        private var legacyCleanupPending = false

        @JvmStatic
        fun from(context: Context): PasscodePreferenceStore {
            val appContext = context.applicationContext ?: context
            return PasscodePreferenceStore(
                preferences = appContext.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE),
                legacyPreferences = PreferenceManager.getDefaultSharedPreferences(appContext),
            )
        }

        private fun readSnapshot(preferences: SharedPreferences): Snapshot {
            val values: Map<String, *> = preferences.all ?: emptyMap<String, Any>()
            val state = PasscodeState(
                hmacPasswordPresent = values.containsKey(HMAC_PASSWORD_KEY),
                hmacPassword = values[HMAC_PASSWORD_KEY],
                oldPasswordPresent = values.containsKey(OLD_PASSWORD_KEY),
                oldPassword = values[OLD_PASSWORD_KEY],
                passwordPresent = values.containsKey(PASSWORD_KEY),
                password = values[PASSWORD_KEY],
                fingerprintPresent = values.containsKey(FINGERPRINT_KEY),
                fingerprintEnabled = values[FINGERPRINT_KEY],
            )
            return Snapshot(
                state = state,
                migrationComplete = values[MIGRATION_COMPLETE_KEY] == true,
                hasPasscodeValues = state.hasPasscodeValues(),
                supersededPin = values[SUPERSEDED_PIN_KEY],
            )
        }

        @VisibleForTesting
        internal fun resetPendingCleanupForTesting() {
            synchronized(PASSCODE_LOCK) {
                legacyCleanupPending = false
            }
        }
    }
}
