package com.automattic.simplenote.upgrade

import android.content.Context
import android.content.SharedPreferences
import android.util.Base64
import androidx.preference.PreferenceManager
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.math.BigInteger
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.DESKeySpec

/**
 * The on-disk state that upstream Simplenote 2.40 (Automattic/simplenote-android trunk @ 380cff417)
 * leaves behind. Every key, file name and format here is copied literally from upstream's sources,
 * not from the fork's constants, so a rename in the fork shows up as a failing upgrade test.
 */
internal object Upstream240 {
    // Passcode, written by the PasscodeLock library into the default SharedPreferences.
    const val PASSWORD_KEY = "passcode_lock_prefs_password_key"
    const val OLD_MD5_PASSWORD_KEY = "wp_app_lock_password_key"
    const val FINGERPRINT_KEY = "passcode_lock_prefs_fingerprint_enabled_key"
    private const val OLD_MD5_SALT = "sadasauidhsuyeuihdahdiauhs"
    private const val DES_SECRET = "5-maggio-2002-Karel-Poborsky"

    // Default SharedPreferences written by PrefUtils, preferences.xml and AnalyticsTrackerNosara.
    const val SORT_ORDER = "pref_key_sort_order"
    const val CONDENSED_LIST = "pref_key_condensed_note_list"
    const val SORT_TAGS_ALPHA = "pref_key_sort_tags_alpha"
    const val FONT_SIZE = "pref_key_font_size"
    const val DETECT_LINKS = "pref_key_detect_links"
    const val THEME = "pref_key_theme"
    const val THEME_MODIFIED = "pref_theme_modified"
    const val STYLE_INDEX = "pref_key_style_index"
    const val SUSTAINER_ICON = "pref_key_sustainer_icon"
    const val ANALYTICS_SWITCH = "pref_key_analytics_switch"
    const val MARKDOWN_ENABLED = "pref_key_markdown_enabled"
    const val FIRST_LAUNCH = "pref_key_first_launch"
    const val ACCOUNT_REQUIRED = "pref_key_account_required"
    const val WP_TOKEN = "pref_key_wp_token"
    const val WORDPRESS_SITES = "pref_key_wordpress_sites"
    const val NOTE_WIDGET_PREFIX = "pref_key_note_widget_"
    const val TRACKS_ANON_ID = "nosara_tracks_anon_id"

    // Separate preference files.
    const val SCROLL_POSITION_FILE = "scroll_position"
    const val SYNC_TIME_FILE = "sync_time"

    // Widget PendingIntent extras.
    const val KEY_WIDGET_CLICK = "key_widget_click"
    const val KEY_LIST_WIDGET_CLICK = "key_list_widget_click"
    const val STAT_CLASS_NAME = "com.automattic.simplenote.analytics.AnalyticsTracker\$Stat"
    val WIDGET_STATS = listOf(
        "NOTE_WIDGET_SIGN_IN_TAPPED",
        "NOTE_WIDGET_NOTE_TAPPED",
        "NOTE_WIDGET_NOTE_NOT_FOUND_TAPPED",
        "NOTE_LIST_WIDGET_SIGN_IN_TAPPED",
        "NOTE_LIST_WIDGET_TAPPED",
        "NOTE_LIST_WIDGET_BUTTON_TAPPED",
        "NOTE_LIST_WIDGET_NOTE_TAPPED",
    )

    const val SITES_JSON = "[{\"blog_id\":1,\"url\":\"https://example.com\"}]"
    const val NOTE_KEY = "f8a1c2d3e4b5"

    fun defaultPrefs(context: Context): SharedPreferences =
        PreferenceManager.getDefaultSharedPreferences(context)

    /** Every non-secret default preference upstream writes, set away from its default, with upstream's types. */
    fun seedSettings(context: Context) {
        defaultPrefs(context).edit()
            .putString(SORT_ORDER, "4")
            .putBoolean(CONDENSED_LIST, true)
            .putBoolean(SORT_TAGS_ALPHA, true)
            .putString(FONT_SIZE, "22")
            .putBoolean(DETECT_LINKS, false)
            .putString(THEME, "1")
            .putBoolean(THEME_MODIFIED, true)
            .putInt(STYLE_INDEX, 6)
            .putBoolean(SUSTAINER_ICON, true)
            .putBoolean(ANALYTICS_SWITCH, false)
            .putBoolean(MARKDOWN_ENABLED, true)
            .putBoolean(FIRST_LAUNCH, false)
            .putBoolean(ACCOUNT_REQUIRED, true)
            .putString(WORDPRESS_SITES, SITES_JSON)
            .putString(NOTE_WIDGET_PREFIX + 7, NOTE_KEY)
            .putString(TRACKS_ANON_ID, "c0ffee00-0000-4000-8000-000000000000")
            .commit()
    }

    /** PasscodeLock's int verifier: `String.hashCode()` of the PIN. */
    fun hashCodeVerifier(pin: String): Int = pin.hashCode()

    /** PasscodeLock's old MD5 verifier: salted MD5, hex, left-padded to 32 characters. */
    fun md5Verifier(pin: String): String {
        val digest = MessageDigest.getInstance("MD5")
            .digest((OLD_MD5_SALT + pin + OLD_MD5_SALT).toByteArray(StandardCharsets.UTF_8))
        return BigInteger(1, digest).toString(16).padStart(32, '0')
    }

    /** PasscodeLock's 2014 verifier: DES of `salt + pin + salt`, Base64.DEFAULT. */
    fun desVerifier(salt: String, pin: String): String {
        val key = SecretKeyFactory.getInstance("DES")
            .generateSecret(DESKeySpec(DES_SECRET.toByteArray(StandardCharsets.UTF_8)))
        val cipher = Cipher.getInstance("DES")
        cipher.init(Cipher.ENCRYPT_MODE, key)
        val encrypted = cipher.doFinal((salt + pin + salt).toByteArray(StandardCharsets.UTF_8))
        return Base64.encodeToString(encrypted, Base64.DEFAULT)
    }

    /**
     * The bytes `ObjectOutputStream` writes for an upstream `AnalyticsTracker.Stat` constant, which is
     * how a widget PendingIntent created by 2.40 still carries it after the app is upgraded.
     */
    fun serializedStat(constant: String): ByteArray {
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use { out ->
            out.writeShort(0xACED) // STREAM_MAGIC
            out.writeShort(5) // STREAM_VERSION
            out.writeByte(0x7E) // TC_ENUM
            writeEnumClassDesc(out, STAT_CLASS_NAME)
            writeEnumClassDesc(out, "java.lang.Enum")
            out.writeByte(0x70) // TC_NULL: no further superclass
            out.writeByte(0x74) // TC_STRING
            out.writeUTF(constant)
        }
        return bytes.toByteArray()
    }

    private fun writeEnumClassDesc(out: DataOutputStream, className: String) {
        out.writeByte(0x72) // TC_CLASSDESC
        out.writeUTF(className)
        out.writeLong(0L) // enums always serialize with serialVersionUID 0
        out.writeByte(0x12) // SC_SERIALIZABLE | SC_ENUM
        out.writeShort(0) // no fields
        out.writeByte(0x78) // TC_ENDBLOCKDATA
    }
}
