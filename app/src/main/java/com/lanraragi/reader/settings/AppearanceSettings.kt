package com.lanraragi.reader.settings

import android.app.LocaleManager
import android.content.Context
import android.content.SharedPreferences
import android.content.res.Configuration
import android.content.res.Resources
import android.os.Build
import android.os.LocaleList
import androidx.annotation.DimenRes
import androidx.core.content.edit
import com.lanraragi.reader.R
import com.lanraragi.reader.Settings
import com.lanraragi.reader.archive.LRRUtils
import java.util.Locale

/**
 * Appearance-related settings extracted from Settings.java.
 * Covers theme, list mode, thumbnail size, title display, tag translations, etc.
 */
object AppearanceSettings {

    // --- Theme ---
    const val KEY_THEME = "theme"
    const val THEME_LIGHT = 0
    const val THEME_DARK = 1

    // The Black theme was removed in favour of a single Dark theme; installs
    // and backups that stored it read as Dark.
    private const val LEGACY_THEME_BLACK = 2
    private const val KEY_LEGACY_DARK_THEME_VARIANT = "dark_theme_variant"
    private const val DEFAULT_THEME = THEME_LIGHT

    /**
     * Rewrites a stored Black theme as Dark (so the theme preference shows
     * Dark) and drops the old dark-variant key. Runs at startup, which also
     * follows a backup restore.
     */
    @JvmStatic
    fun migrateLegacyTheme() {
        if (Settings.getIntFromStr(KEY_THEME, DEFAULT_THEME) == LEGACY_THEME_BLACK) putTheme(THEME_DARK)
        val prefs = Settings.getPreferences()
        if (prefs.contains(KEY_LEGACY_DARK_THEME_VARIANT)) prefs.edit { remove(KEY_LEGACY_DARK_THEME_VARIANT) }
    }

    @JvmStatic
    fun getTheme(): Int = when (val theme = Settings.getIntFromStr(KEY_THEME, DEFAULT_THEME)) {
        LEGACY_THEME_BLACK -> THEME_DARK
        else -> theme
    }

    @JvmStatic
    fun putTheme(theme: Int) = Settings.putIntToStr(KEY_THEME, theme)

    /**
     * A theme picked directly (the drawer's theme row).
     *
     * With follow-system on, a pick on the system's side (Dark while the
     * system is dark, Light while it is light) keeps following. A pick on the
     * other side turns follow-system off: following would undo it at the next
     * system change.
     *
     * @return true when the pick turned follow-system off.
     */
    @JvmStatic
    fun pickTheme(theme: Int, isSystemDark: Boolean): Boolean {
        putTheme(theme)
        if (!isThemeAutoSwitchAvailable() || (theme != THEME_LIGHT) == isSystemDark) return false
        Settings.putBoolean(KEY_THEME_AUTO_SWITCH, false)
        return true
    }

    /**
     * Whether the system is in dark mode now. Reads the system configuration:
     * app and activity contexts here carry a locale override made with
     * createConfigurationContext, whose copied uiMode keeps the value it had
     * when the context was made, so [getDarkModeStatus] on one of them can
     * still say light after the system turned dark.
     */
    @JvmStatic
    fun isSystemInDarkMode(): Boolean =
        Resources.getSystem().configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES

    @JvmStatic
    fun getDarkModeStatus(context: Context): Boolean {
        val mode = context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
        return mode == Configuration.UI_MODE_NIGHT_YES
    }

    // --- Theme Auto Switch ---
    const val KEY_THEME_AUTO_SWITCH = "theme_auto_switch"

    @JvmStatic
    fun isThemeAutoSwitchAvailable(): Boolean = Settings.getBoolean(KEY_THEME_AUTO_SWITCH, false)

    /**
     * Mirror the system dark mode into the app theme. Shared by cold start
     * ([com.lanraragi.reader.Settings.initialize]), the runtime uiMode change
     * (BaseActivity.onConfigurationChanged), and enabling the auto-switch
     * preference.
     *
     * @return true when the persisted theme changed (caller should recreate).
     */
    @JvmStatic
    fun syncThemeWithSystem(isSystemDark: Boolean): Boolean {
        val isAppDark = getTheme() != THEME_LIGHT
        if (isSystemDark == isAppDark) return false
        putTheme(if (isSystemDark) THEME_DARK else THEME_LIGHT)
        return true
    }

    // --- Launch Page ---
    private const val KEY_LAUNCH_PAGE = "launch_page"
    private const val DEFAULT_LAUNCH_PAGE = 0

    /** 0 = home, 1 = subscription, 2 = what's hot (GalleryListScene.launchPageAction maps it). */
    @JvmStatic
    fun getLaunchPage(): Int = Settings.getIntFromStr(KEY_LAUNCH_PAGE, DEFAULT_LAUNCH_PAGE)

    // --- List Mode ---
    const val KEY_LIST_MODE = "list_mode"
    private const val DEFAULT_LIST_MODE = 0

    @JvmStatic
    fun getListMode(): Int = Settings.getIntFromStr(KEY_LIST_MODE, DEFAULT_LIST_MODE)

    // --- Detail Size ---
    const val KEY_DETAIL_SIZE = "detail_size"
    private const val DEFAULT_DETAIL_SIZE = 0

    @JvmStatic
    fun getDetailSize(): Int = Settings.getIntFromStr(KEY_DETAIL_SIZE, DEFAULT_DETAIL_SIZE)

    @JvmStatic
    @DimenRes
    fun getDetailSizeResId(): Int = when (getDetailSize()) {
        1 -> R.dimen.gallery_list_column_width_short
        else -> R.dimen.gallery_list_column_width_long
    }

    // --- Thumb Size ---
    const val KEY_THUMB_SIZE = "thumb_size"
    private const val DEFAULT_THUMB_SIZE = 1

    @JvmStatic
    fun getThumbSize(): Int = Settings.getIntFromStr(KEY_THUMB_SIZE, DEFAULT_THUMB_SIZE)

    @JvmStatic
    @DimenRes
    fun getThumbSizeResId(): Int = when (getThumbSize()) {
        0 -> R.dimen.gallery_grid_column_width_large
        2 -> R.dimen.gallery_grid_column_width_small
        else -> R.dimen.gallery_grid_column_width_middle
    }

    // --- Detail Page Thumb Size ---
    // Picks the target tile width for the per-page thumbnail grid on
    // the archive detail page. Separate from KEY_THUMB_SIZE (which
    // sizes the gallery-list grid) so the user can run a dense list
    // with chunky preview tiles or vice versa.
    const val KEY_DETAIL_PAGE_THUMB_SIZE = "detail_page_thumb_size"
    private const val DEFAULT_DETAIL_PAGE_THUMB_SIZE = 1

    @JvmStatic
    fun getDetailPageThumbSize(): Int =
        Settings.getIntFromStr(KEY_DETAIL_PAGE_THUMB_SIZE, DEFAULT_DETAIL_PAGE_THUMB_SIZE)

    @JvmStatic
    @DimenRes
    fun getDetailPageThumbSizeResId(): Int = when (getDetailPageThumbSize()) {
        0 -> R.dimen.page_thumb_target_width_large
        2 -> R.dimen.page_thumb_target_width_small
        else -> R.dimen.page_thumb_target_width_middle
    }

    // --- Show Gallery Pages ---
    private const val KEY_SHOW_GALLERY_PAGES = "show_gallery_pages"

    @JvmStatic
    fun getShowGalleryPages(): Boolean = Settings.getBoolean(KEY_SHOW_GALLERY_PAGES, false)

    // --- Tankoubon grouping in browse/search (LANraragi groupby_tanks) ---
    const val KEY_GROUP_TANKS = "search_group_tanks"
    private const val DEFAULT_GROUP_TANKS = true

    @JvmStatic
    fun getGroupTanks(): Boolean = Settings.getBoolean(KEY_GROUP_TANKS, DEFAULT_GROUP_TANKS)

    @JvmStatic
    fun putGroupTanks(value: Boolean) = Settings.putBoolean(KEY_GROUP_TANKS, value)

    // --- Tanks-only list sort (local; the server cannot sort tanks) ---
    const val KEY_TANK_LIST_SORT = "tank_list_sort"

    /** The saved tank list sort's name, or null; TankBrowse.Sort.saved() parses it. */
    @JvmStatic
    fun getTankListSortName(): String? = Settings.getString(KEY_TANK_LIST_SORT, null)

    @JvmStatic
    fun putTankListSortName(name: String) = Settings.putString(KEY_TANK_LIST_SORT, name)

    // --- Hide completed archives in browse/search (LANraragi hidecompleted, 0.9.8+) ---
    const val KEY_HIDE_COMPLETED = "search_hide_completed"
    private const val DEFAULT_HIDE_COMPLETED = false

    @JvmStatic
    fun getHideCompleted(): Boolean = Settings.getBoolean(KEY_HIDE_COMPLETED, DEFAULT_HIDE_COMPLETED)

    @JvmStatic
    fun putHideCompleted(value: Boolean) = Settings.putBoolean(KEY_HIDE_COMPLETED, value)

    // --- Statistics page: the side shown last (reading or library) ---
    private const val KEY_STATS_SHOW_LIBRARY = "stats_show_library"

    fun getStatsShowLibrary(): Boolean = Settings.getBoolean(KEY_STATS_SHOW_LIBRARY, false)

    fun putStatsShowLibrary(value: Boolean) = Settings.putBoolean(KEY_STATS_SHOW_LIBRARY, value)

    // --- Show Tag Translations ---
    const val KEY_SHOW_TAG_TRANSLATIONS = "show_tag_translations"

    @JvmStatic
    fun getShowTagTranslations(): Boolean {
        if ("zh" != Locale.getDefault().language) return false
        return Settings.getBoolean(KEY_SHOW_TAG_TRANSLATIONS, true)
    }

    // --- Search suggestions from the tag translation dataset ---
    // The dataset is E-Hentai's tag list, unrelated to the user's own
    // library; readers who don't use those tags can drop its rows from the
    // search bar. Server tags and history are unaffected.
    const val KEY_DATASET_SEARCH_SUGGESTIONS = "search_dataset_suggestions"

    @JvmStatic
    fun getDatasetSearchSuggestions(): Boolean = Settings.getBoolean(KEY_DATASET_SEARCH_SUGGESTIONS, true)

    // --- Default Categories ---
    const val KEY_DEFAULT_CATEGORIES = "default_categories"
    @JvmField val DEFAULT_DEFAULT_CATEGORIES = LRRUtils.ALL_CATEGORY

    @JvmStatic
    fun getDefaultCategories(): Int = Settings.getInt(KEY_DEFAULT_CATEGORIES, DEFAULT_DEFAULT_CATEGORIES)

    @JvmStatic
    fun putDefaultCategories(value: Int) = Settings.putInt(KEY_DEFAULT_CATEGORIES, value)

    // --- Show Gallery Comment ---
    const val KEY_SHOW_GALLERY_COMMENT = "show_gallery_comment"

    @JvmStatic
    fun getShowGalleryComment(): Boolean = Settings.getBoolean(KEY_SHOW_GALLERY_COMMENT, true)

    @JvmStatic
    fun setShowGalleryComment(value: Boolean) = Settings.putBoolean(KEY_SHOW_GALLERY_COMMENT, value)

    // --- Show Gallery Rating ---
    const val KEY_SHOW_GALLERY_RATING = "show_gallery_rating"

    @JvmStatic
    fun getShowGalleryRating(): Boolean = Settings.getBoolean(KEY_SHOW_GALLERY_RATING, true)

    @JvmStatic
    fun setShowGalleryRating(value: Boolean) = Settings.putBoolean(KEY_SHOW_GALLERY_RATING, value)

    // --- App Language ---
    const val KEY_APP_LANGUAGE = "app_language"
    private const val DEFAULT_APP_LANGUAGE = "system"

    @JvmStatic
    fun getAppLanguage(): String = Settings.getString(KEY_APP_LANGUAGE, DEFAULT_APP_LANGUAGE) ?: DEFAULT_APP_LANGUAGE

    @JvmStatic
    fun putAppLanguage(value: String?) {
        // Persist synchronously (commit, not apply): a language change immediately
        // restarts the process via Process.killProcess, and a hard kill does not
        // flush QueuedWork — an async apply() could lose the write, leaving the
        // fresh process to read the old locale in attachBaseContext. Writes to the
        // default SharedPreferences, the exact store attachBaseContext reads.
        Settings.getPreferences().edit(commit = true) { putString(KEY_APP_LANGUAGE, value) }
    }

    private const val KEY_APP_LANGUAGE_RESTART_ROUTE = "app_language_restart_route"

    /**
     * Persist a language switch together with the restart-route mark in one
     * synchronous commit (single fsync — Process.killProcess follows
     * immediately, so both writes must be on disk and batching them keeps the
     * pre-kill latency down). The route mark sends the fresh process back to
     * the Advanced settings screen, see [consumeLanguageRestartRoute].
     */
    @JvmStatic
    fun putAppLanguageForRestart(value: String?) {
        Settings.getPreferences().edit(commit = true) {
            putString(KEY_APP_LANGUAGE, value)
            putBoolean(KEY_APP_LANGUAGE_RESTART_ROUTE, true)
        }
    }

    /**
     * One-shot consume of [markLanguageRestartRoute]: true exactly once after a
     * language-switch restart, false on every other boot.
     */
    @JvmStatic
    fun consumeLanguageRestartRoute(): Boolean {
        val marked = Settings.getBoolean(KEY_APP_LANGUAGE_RESTART_ROUTE, false)
        if (marked) {
            Settings.putBoolean(KEY_APP_LANGUAGE_RESTART_ROUTE, false)
        }
        return marked
    }

    /**
     * Resolve a persisted [KEY_APP_LANGUAGE] value into a [Locale].
     *
     * [DEFAULT_APP_LANGUAGE] ("system"), `null`, or an unparseable value all mean
     * "follow the device locale" and return the system configuration locale.
     * Otherwise the value is a hyphen-separated tag: `ja`, `zh-CN`, `de-DE-POSIX`.
     *
     * Pure function — it takes the already-read preference string, so it is safe
     * to call from `attachBaseContext` before [Settings] is initialized. Shared by
     * `LRReaderApplication` and `BaseActivity` so process-context and per-activity locale
     * resolution can never drift.
     */
    @JvmStatic
    fun resolveAppLocale(language: String?): Locale {
        if (language != null && language != DEFAULT_APP_LANGUAGE) {
            val split = language.split("-")
            val parsed = when (split.size) {
                1 -> Locale(split[0])
                2 -> Locale(split[0], split[1])
                3 -> Locale(split[0], split[1], split[2])
                else -> null
            }
            if (parsed != null) return parsed
        }
        return Resources.getSystem().configuration.locale
    }

    /**
     * The [KEY_APP_LANGUAGE] value last written to the system's per-app language
     * (API 33+, system Settings → App languages). It differs from the preference
     * only after the preference changed on the app's side: an upgrade from a
     * version that never wrote it, the in-app picker, a backup restore.
     * Device-local, so it stays out of BackupSettings.KEYS.
     */
    private const val KEY_APP_LANGUAGE_MIRRORED = "app_language_mirrored"

    // Picker values that are a bare language code; the Chinese ones carry a region.
    private val PLAIN_APP_LANGUAGES = setOf("de", "en", "es", "fr", "ja", "ko", "th")

    /**
     * The system per-app language list, as comma-separated language tags, for a
     * [KEY_APP_LANGUAGE] value: empty for [DEFAULT_APP_LANGUAGE], otherwise the
     * value itself, which is already a language tag.
     */
    @JvmStatic
    fun appLanguageToTags(language: String): String =
        if (language == DEFAULT_APP_LANGUAGE) "" else language

    /**
     * The [KEY_APP_LANGUAGE] value for a system per-app language list given as
     * comma-separated language tags; the first tag decides. Chinese maps by
     * region, then script, to one of the three Chinese values. An empty list or
     * a language the picker does not offer is [DEFAULT_APP_LANGUAGE].
     */
    @JvmStatic
    fun appLanguageFromTags(tags: String): String {
        val locale = Locale.forLanguageTag(tags.substringBefore(','))
        return when {
            locale.language == "zh" -> when {
                locale.country == "HK" || locale.country == "MO" -> "zh-HK"
                locale.country == "TW" || locale.script == "Hant" -> "zh-TW"
                else -> "zh-CN"
            }
            locale.language in PLAIN_APP_LANGUAGES -> locale.language
            else -> DEFAULT_APP_LANGUAGE
        }
    }

    /**
     * Brings [KEY_APP_LANGUAGE] and the system's per-app language to one value
     * and returns it; below API 33 it returns the stored value. Called from
     * `attachBaseContext` of the application and of every activity.
     *
     * If the preference changed since it was last mirrored
     * ([KEY_APP_LANGUAGE_MIRRORED]), the preference wins and is written to the
     * system. Otherwise only the system's App languages page can have changed
     * the list, so the preference takes the system's value. With no preference
     * stored yet (a fresh install, cleared data) the system's value is taken
     * too: the user may have set it before the first launch, or the system may
     * have restored it from its own backup. Writes commit synchronously: a lost
     * write would let the next start pick the wrong side.
     *
     * [prefs] is the default SharedPreferences, passed in because [Settings] is
     * not initialized yet in the application's `attachBaseContext`.
     */
    @JvmStatic
    fun syncAppLanguage(context: Context, prefs: SharedPreferences): String {
        val stored = prefs.getString(KEY_APP_LANGUAGE, null)
        val language = stored ?: DEFAULT_APP_LANGUAGE
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return language
        val localeManager = context.getSystemService(LocaleManager::class.java) ?: return language
        val mirrored = prefs.getString(KEY_APP_LANGUAGE_MIRRORED, null)
        if (stored != null && mirrored != stored) {
            localeManager.applicationLocales = systemLocales(stored)
            prefs.edit(commit = true) { putString(KEY_APP_LANGUAGE_MIRRORED, stored) }
            return stored
        }
        val system = appLanguageFromTags(localeManager.applicationLocales.toLanguageTags())
        if (system != language || mirrored != system) {
            prefs.edit(commit = true) {
                putString(KEY_APP_LANGUAGE, system)
                putString(KEY_APP_LANGUAGE_MIRRORED, system)
            }
        }
        return system
    }

    /**
     * In-app picker, between [putAppLanguageForRestart] and the restart: writes
     * [language] to the system's per-app language (API 33+) while the old
     * process still runs. Left to the fresh process's [syncAppLanguage], that
     * write would make the system recreate the fresh process's first activity.
     * The fresh process still records the mirror.
     */
    @JvmStatic
    fun mirrorAppLanguageToSystem(context: Context, language: String) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        val localeManager = context.getSystemService(LocaleManager::class.java) ?: return
        localeManager.applicationLocales = systemLocales(language)
    }

    private fun systemLocales(language: String): LocaleList =
        LocaleList.forLanguageTags(appLanguageToTags(language))

    // --- History Info Size ---
    const val KEY_HISTORY_INFO_SIZE = "history_info_size"
    const val DEFAULT_HISTORY_INFO_SIZE = 100

    @JvmStatic
    fun getHistoryInfoSize(): Int {
        val size = Settings.getIntFromStr(KEY_HISTORY_INFO_SIZE, DEFAULT_HISTORY_INFO_SIZE)
        if (size < DEFAULT_HISTORY_INFO_SIZE) {
            setHistoryInfoSize(DEFAULT_HISTORY_INFO_SIZE)
            return DEFAULT_HISTORY_INFO_SIZE
        }
        return size
    }

    @JvmStatic
    fun setHistoryInfoSize(value: Int) = Settings.putIntToStr(KEY_HISTORY_INFO_SIZE, value)

}
