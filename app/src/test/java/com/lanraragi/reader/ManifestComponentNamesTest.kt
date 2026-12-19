package com.lanraragi.reader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element

/**
 * The component names other apps and the system store: launcher icons and
 * pinned shortcuts point at the launcher alias and at ShortcutsActivity, a
 * placed widget at its provider, pending intents at MainActivity and
 * DownloadService. Renaming one (class and manifest together, as an IDE
 * refactoring does) silently breaks what users already have on their home
 * screen, so the names are pinned here as the literal strings they are on
 * a device.
 */
class ManifestComponentNamesTest {

    private fun component(tag: String, name: String): Element = SourceManifest.component(tag, name)

    private fun Element.names(tag: String): List<String> = elements(tag).map { it.android("name") }

    @Test
    fun `the launcher entry is the alias users have on their home screen`() {
        val alias = component("activity-alias", "com.lanraragi.reader.ui.splash.SplashActivity")

        assertEquals("com.lanraragi.reader.ui.MainActivity", alias.android("targetActivity"))
        assertEquals("true", alias.android("exported"))
        assertTrue("android.intent.action.MAIN" in alias.names("action"))
        assertTrue("android.intent.category.LAUNCHER" in alias.names("category"))
    }

    @Test
    fun `the components that outlive an update keep their names and classes`() {
        val kept = listOf(
            "activity" to "com.lanraragi.reader.ui.MainActivity",
            "activity" to "com.lanraragi.reader.shortcuts.ShortcutsActivity",
            "service" to "com.lanraragi.reader.download.DownloadService",
            "receiver" to "com.lanraragi.reader.appwidget.ContinueReadingWidgetProvider",
        )
        for ((tag, name) in kept) {
            component(tag, name)
            // The manifest entry names a real class.
            Class.forName(name, false, javaClass.classLoader)
        }
    }

    @Test
    fun `the widget provider still answers widget updates`() {
        val provider = component("receiver", "com.lanraragi.reader.appwidget.ContinueReadingWidgetProvider")

        assertTrue("android.appwidget.action.APPWIDGET_UPDATE" in provider.names("action"))
    }
}
