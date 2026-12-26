package com.automattic.simplenote

import android.content.pm.PackageManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Document
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

class BackupRulesTest {
    @Test
    fun legacyBackupRulesExcludeSimperiumSessionPreferences() {
        val rules = parse("src/main/res/xml/backup_rules.xml")

        assertEquals("full-backup-content", rules.documentElement.tagName)
        assertTrue(hasExclusion(rules.documentElement, "sharedpref", SIMPERIUM_PREFS))
    }

    @Test
    fun dataExtractionRulesExcludeSimperiumSessionPreferencesFromBothTransports() {
        val rules = parse("src/main/res/xml/data_extraction_rules.xml")

        assertEquals("data-extraction-rules", rules.documentElement.tagName)
        for (transport in listOf("cloud-backup", "device-transfer")) {
            val sections = rules.getElementsByTagName(transport)
            assertEquals(transport, 1, sections.length)
            assertTrue(transport, hasExclusion(sections.item(0) as Element, "sharedpref", SIMPERIUM_PREFS))
        }
    }

    @Test
    fun legacyBackupRulesExcludeWordPressTokenStore() {
        val rules = parse("src/main/res/xml/backup_rules.xml")

        assertTrue(hasExclusion(rules.documentElement, "sharedpref", WORDPRESS_PREFS))
    }

    @Test
    fun dataExtractionRulesExcludeWordPressTokenStoreFromBothTransports() {
        val rules = parse("src/main/res/xml/data_extraction_rules.xml")

        for (transport in listOf("cloud-backup", "device-transfer")) {
            val section = rules.getElementsByTagName(transport).item(0) as Element
            assertTrue(transport, hasExclusion(section, "sharedpref", WORDPRESS_PREFS))
        }
    }

    @Test
    fun legacyBackupRulesExcludeTracksDeliveryQueue() {
        val rules = parse("src/main/res/xml/backup_rules.xml")

        for (path in TRACKS_DATABASE_PATHS) {
            assertTrue(path, hasExclusion(rules.documentElement, "database", path))
        }
    }

    @Test
    fun dataExtractionRulesExcludeTracksDeliveryQueueFromBothTransports() {
        val rules = parse("src/main/res/xml/data_extraction_rules.xml")

        for (transport in listOf("cloud-backup", "device-transfer")) {
            val section = rules.getElementsByTagName(transport).item(0) as Element
            for (path in TRACKS_DATABASE_PATHS) {
                assertTrue("$transport/$path", hasExclusion(section, "database", path))
            }
        }
    }

    @Test
    fun everyRuleSetLeavesOutTheWebViewFolderLast() {
        val legacy = parse("src/main/res/xml/backup_rules.xml").documentElement
        val modern = parse("src/main/res/xml/data_extraction_rules.xml")
        val sections = listOf(legacy) + listOf("cloud-backup", "device-transfer").map {
            modern.getElementsByTagName(it).item(0) as Element
        }

        for (section in sections) {
            assertTrue(section.tagName, hasExclusion(section, "root", "app_webview"))
            // Older restore checks can stop at an excluded folder and skip the rules after it.
            val excludes = section.getElementsByTagName("exclude")
            val last = excludes.item(excludes.length - 1) as Element
            assertEquals(section.tagName, "app_webview", last.getAttribute("path"))
        }
    }

    @Test
    fun backupAndRestoreRunWithoutTheAppsOwnStartup() {
        val properties = parse("src/main/AndroidManifest.xml").getElementsByTagName("property")
        val restricted = (0 until properties.length)
            .map { properties.item(it) as Element }
            .filter { it.getAttribute("android:name") == PackageManager.PROPERTY_USE_RESTRICTED_BACKUP_MODE }

        assertEquals(listOf("true"), restricted.map { it.getAttribute("android:value") })
    }

    private fun parse(modulePath: String): Document {
        var file = File(modulePath)
        if (!file.exists()) {
            file = File("Simplenote", modulePath)
        }
        assertTrue("missing $modulePath", file.exists())
        return DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file)
    }

    private fun hasExclusion(section: Element, domain: String, path: String): Boolean {
        val excludes = section.getElementsByTagName("exclude")
        for (index in 0 until excludes.length) {
            val exclude = excludes.item(index)
            if (exclude.parentNode !== section) {
                continue
            }
            val element = exclude as Element
            if (domain == element.getAttribute("domain") && path == element.getAttribute("path")) {
                return true
            }
        }
        return false
    }

    private companion object {
        const val SIMPERIUM_PREFS = "simperium.xml"
        const val WORDPRESS_PREFS = "wordpress_auth.xml"
        val TRACKS_DATABASE_PATHS = arrayOf("tracks.db", "tracks.db-journal", "tracks.db-wal", "tracks.db-shm")
    }
}
