/*
 * Copyright 2016 Hippo Seven
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.lanraragi.reader

import android.annotation.SuppressLint
import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import androidx.core.content.edit
import androidx.preference.PreferenceManager
import com.lanraragi.reader.settings.AppearanceSettings
import com.lanraragi.reader.settings.ReadingSettings

object Settings {

    private const val TAG = "Settings"

    @SuppressLint("StaticFieldLeak") // Safe: holds Application Context, not Activity
    private lateinit var sContext: Context
    private lateinit var sSettingsPre: SharedPreferences
    @JvmStatic
    fun initialize(context: Context) {
        sContext = context.applicationContext
        sSettingsPre = PreferenceManager.getDefaultSharedPreferences(sContext)
        if (com.lanraragi.reader.reading.ReadingDirections.AVAILABLE) {
            com.lanraragi.reader.settings.DirectionDefaults.snapshot(sSettingsPre)
        }
        com.lanraragi.reader.settings.DownloadSettings.initialize(sContext)
        AppearanceSettings.migrateLegacyTheme()
        if (AppearanceSettings.isThemeAutoSwitchAvailable()) {
            // Mirror the current system mode in both directions on cold start.
            // See AppearanceSettings.syncThemeWithSystem.
            AppearanceSettings.syncThemeWithSystem(AppearanceSettings.getDarkModeStatus(context))
        }
        ReadingSettings.initialize()
    }

    /** Exposed for modular settings objects. */
    @JvmStatic
    fun getContext(): Context = sContext

    /** Exposed for modular settings objects that need batch editor access. */
    @JvmStatic
    fun getPreferences(): SharedPreferences = sSettingsPre

    @JvmStatic
    fun getBoolean(key: String, defValue: Boolean): Boolean {
        return try {
            sSettingsPre.getBoolean(key, defValue)
        } catch (e: ClassCastException) {
            Log.d(TAG, "Get ClassCastException when get $key value", e)
            defValue
        }
    }

    @JvmStatic
    fun putBoolean(key: String, value: Boolean) {
        sSettingsPre.edit { putBoolean(key, value) }
    }

    @JvmStatic
    fun getInt(key: String, defValue: Int): Int {
        return try {
            sSettingsPre.getInt(key, defValue)
        } catch (e: ClassCastException) {
            Log.d(TAG, "Get ClassCastException when get $key value", e)
            defValue
        }
    }

    @JvmStatic
    fun putInt(key: String, value: Int) {
        sSettingsPre.edit { putInt(key, value) }
    }

    @JvmStatic
    fun getLong(key: String, defValue: Long): Long {
        return try {
            sSettingsPre.getLong(key, defValue)
        } catch (e: ClassCastException) {
            Log.d(TAG, "Get ClassCastException when get $key value", e)
            defValue
        }
    }

    @JvmStatic
    fun putLong(key: String, value: Long) {
        sSettingsPre.edit { putLong(key, value) }
    }

    @JvmStatic
    fun getFloat(key: String, defValue: Float): Float {
        return try {
            sSettingsPre.getFloat(key, defValue)
        } catch (e: ClassCastException) {
            Log.d(TAG, "Get ClassCastException when get $key value", e)
            defValue
        }
    }

    @JvmStatic
    fun putFloat(key: String, value: Float) {
        sSettingsPre.edit { putFloat(key, value) }
    }

    @JvmStatic
    fun getString(key: String, defValue: String?): String? {
        return try {
            sSettingsPre.getString(key, defValue)
        } catch (e: ClassCastException) {
            Log.d(TAG, "Get ClassCastException when get $key value", e)
            defValue
        }
    }

    @JvmStatic
    fun putString(key: String, value: String?) {
        sSettingsPre.edit { putString(key, value) }
    }

    @JvmStatic
    fun getIntFromStr(key: String, defValue: Int): Int {
        return try {
            sSettingsPre.getString(key, defValue.toString())?.toIntOrNull() ?: defValue
        } catch (e: ClassCastException) {
            Log.d(TAG, "Get ClassCastException when get $key value", e)
            defValue
        }
    }

    @JvmStatic
    fun putIntToStr(key: String, value: Int) {
        sSettingsPre.edit { putString(key, value.toString()) }
    }
}
