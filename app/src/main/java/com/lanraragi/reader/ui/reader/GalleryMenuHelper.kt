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

package com.lanraragi.reader.ui.reader

import android.annotation.SuppressLint
import android.content.Context
import android.view.LayoutInflater
import android.view.View
import android.widget.AdapterView
import android.widget.SeekBar
import android.widget.Spinner
import android.widget.TextView
import androidx.appcompat.widget.SwitchCompat
import com.lanraragi.reader.R
import com.lanraragi.reader.settings.ReadingSettings

/**
 * Constructs and manages the reading settings dialog (screen rotation,
 * reading direction, page scaling, lightness, etc.).
 * Settings take effect immediately when changed.
 */
class GalleryMenuHelper @SuppressLint("InflateParams") constructor(
    context: Context,
    private val mCallback: SettingsCallback?,
    lightnessPreviewListener: SeekBar.OnSeekBarChangeListener?
) {

    /** Callback for applying settings changes that require Activity-level access. */
    interface SettingsCallback {
        fun onGlobalDirectionChanged() = Unit

        fun onSettingsApplied(
            screenRotation: Int, layoutMode: Int, scaleMode: Int,
            startPosition: Int, keepScreenOn: Boolean,
            showClock: Boolean, showProgress: Boolean, showBattery: Boolean,
            showPageInterval: Boolean, volumePage: Boolean,
            reverseVolumePage: Boolean, readingFullscreen: Boolean,
            customScreenLightness: Boolean, screenLightness: Int,
            transferTime: Int
        )

        /**
         * Fullscreen is applied only when the reader is created; called after
         * [onSettingsApplied] when the menu changed it.
         */
        fun onReadingFullscreenChanged()
    }

    companion object {
        /** Hands [callback] the stored settings, after one was changed outside the dialog. */
        fun applyStoredSettings(callback: SettingsCallback) {
            callback.onSettingsApplied(
                ReadingSettings.getScreenRotation(),
                ReadingSettings.getReadingDirection(),
                ReadingSettings.getPageScaling(),
                ReadingSettings.getStartPosition(),
                ReadingSettings.getKeepScreenOn(),
                ReadingSettings.getShowClock(),
                ReadingSettings.getShowProgress(),
                ReadingSettings.getShowBattery(),
                ReadingSettings.getShowPageInterval(),
                ReadingSettings.getVolumePage(),
                ReadingSettings.getReverseVolumePage(),
                ReadingSettings.getReadingFullscreen(),
                ReadingSettings.getCustomScreenLightness(),
                ReadingSettings.getScreenLightness(),
                ReadingSettings.getStartTransferTime(),
            )
        }
    }

    val view: View
    private val mScreenRotation: Spinner
    private val mReadingDirection: Spinner
    private val mScaleMode: Spinner
    private val mStartPosition: Spinner
    private val mTwoPage: Spinner
    private val mFirstPageAlone: SwitchCompat
    private val mSplitWidePages: SwitchCompat
    private val mStraightenSideways: SwitchCompat
    private val mStartTransferTime: SeekBar
    private val mKeepScreenOn: SwitchCompat
    private val mReaderContinuation: SwitchCompat
    private val mReaderContinuationSwipe: SwitchCompat
    private val mReaderStamps: SwitchCompat
    private val mShowClock: SwitchCompat
    private val mShowProgress: SwitchCompat
    private val mShowBattery: SwitchCompat
    private val mShowPageInterval: SwitchCompat
    private val mVolumePage: SwitchCompat
    private val mReverseVolumePage: SwitchCompat
    private val mReadingFullscreen: SwitchCompat
    private val mCustomScreenLightness: SwitchCompat
    private val mScreenLightness: SeekBar
    private val mStartTransferTimeValue: TextView
    private val mScreenLightnessValue: TextView

    private var initialized = false

    val isCustomScreenLightnessChecked: Boolean
        get() = mCustomScreenLightness.isChecked

    init {
        view = LayoutInflater.from(context).inflate(R.layout.dialog_gallery_menu, null)
        mScreenRotation = view.findViewById(R.id.screen_rotation)
        mReadingDirection = view.findViewById(R.id.reading_direction)
        mScaleMode = view.findViewById(R.id.page_scaling)
        mStartPosition = view.findViewById(R.id.start_position)
        mTwoPage = view.findViewById(R.id.two_page)
        mFirstPageAlone = view.findViewById(R.id.first_page_alone)
        mSplitWidePages = view.findViewById(R.id.split_wide_pages)
        mStraightenSideways = view.findViewById(R.id.straighten_sideways)
        // The settings screen's summary is "<choice>\n<note>"; the dialog shows the choice in its spinner.
        view.findViewById<TextView>(R.id.two_page_note).text =
            context.getString(R.string.settings_read_two_page_summary, "").trim()
        mStartTransferTime = view.findViewById(R.id.start_transfer_time)
        mKeepScreenOn = view.findViewById(R.id.keep_screen_on)
        mReaderContinuation = view.findViewById(R.id.reader_continuation)
        mReaderContinuationSwipe = view.findViewById(R.id.reader_continuation_swipe)
        mReaderStamps = view.findViewById(R.id.reader_stamps)
        mShowClock = view.findViewById(R.id.show_clock)
        mShowProgress = view.findViewById(R.id.show_progress)
        mShowBattery = view.findViewById(R.id.show_battery)
        mShowPageInterval = view.findViewById(R.id.show_page_interval)
        mVolumePage = view.findViewById(R.id.volume_page)
        mReverseVolumePage = view.findViewById(R.id.reverse_volume_page)
        mReadingFullscreen = view.findViewById(R.id.reading_fullscreen)
        mCustomScreenLightness = view.findViewById(R.id.custom_screen_lightness)
        mScreenLightness = view.findViewById(R.id.screen_lightness)
        mStartTransferTimeValue = view.findViewById(R.id.start_transfer_time_value)
        mScreenLightnessValue = view.findViewById(R.id.screen_lightness_value)

        // Load current values
        mScreenRotation.setSelection(ReadingSettings.getScreenRotation())
        mReadingDirection.setSelection(ReadingSettings.getReadingDirection())
        mScaleMode.setSelection(ReadingSettings.getPageScaling())
        mStartPosition.setSelection(ReadingSettings.getStartPosition())
        mTwoPage.setSelection(ReadingSettings.getSpreadReading())
        mFirstPageAlone.isChecked = ReadingSettings.getSpreadFirstPageAlone()
        mSplitWidePages.isChecked = ReadingSettings.getSplitWidePages()
        mStraightenSideways.isChecked = ReadingSettings.getStraightenSideways()
        updateSplitEnabled()
        mStartTransferTime.progress = ReadingSettings.getStartTransferTime()
        mKeepScreenOn.isChecked = ReadingSettings.getKeepScreenOn()
        mReaderContinuation.isChecked = ReadingSettings.getReaderContinuation()
        mReaderContinuationSwipe.isChecked = ReadingSettings.getReaderContinuationSwipe()
        mReaderStamps.isChecked = ReadingSettings.getReaderStamps()
        mShowClock.isChecked = ReadingSettings.getShowClock()
        mShowProgress.isChecked = ReadingSettings.getShowProgress()
        mShowBattery.isChecked = ReadingSettings.getShowBattery()
        mShowPageInterval.isChecked = ReadingSettings.getShowPageInterval()
        mVolumePage.isChecked = ReadingSettings.getVolumePage()
        mReverseVolumePage.isChecked = ReadingSettings.getReverseVolumePage()
        mReadingFullscreen.isChecked = ReadingSettings.getReadingFullscreen()
        mCustomScreenLightness.isChecked = ReadingSettings.getCustomScreenLightness()
        mScreenLightness.progress = ReadingSettings.getScreenLightness()
        mScreenLightness.isEnabled = ReadingSettings.getCustomScreenLightness()
        mStartTransferTimeValue.text = ReaderSliderValues.transferTime(context, mStartTransferTime.progress)
        mScreenLightnessValue.text = ReaderSliderValues.lightness(context, mScreenLightness.progress)
        mScreenLightnessValue.isEnabled = mScreenLightness.isEnabled

        mReverseVolumePage.visibility = if (ReadingSettings.getVolumePage()) View.VISIBLE else View.GONE

        // --- Immediate-apply listeners ---

        val spinnerListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                updateSplitEnabled()
                if (initialized) applyCurrentSettings()
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }
        mScreenRotation.onItemSelectedListener = spinnerListener
        mReadingDirection.onItemSelectedListener = spinnerListener
        mScaleMode.onItemSelectedListener = spinnerListener
        mStartPosition.onItemSelectedListener = spinnerListener
        mTwoPage.onItemSelectedListener = spinnerListener

        mStartTransferTime.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar, progress: Int, fromUser: Boolean) {
                mStartTransferTimeValue.text = ReaderSliderValues.transferTime(seekBar.context, progress)
                if (fromUser && initialized) applyCurrentSettings()
            }
            override fun onStartTrackingTouch(seekBar: SeekBar) {}
            override fun onStopTrackingTouch(seekBar: SeekBar) {}
        })

        mVolumePage.setOnCheckedChangeListener { _, isChecked ->
            mReverseVolumePage.visibility = if (isChecked) View.VISIBLE else View.GONE
            if (initialized) applyCurrentSettings()
        }

        mCustomScreenLightness.setOnCheckedChangeListener { _, isChecked ->
            mScreenLightness.isEnabled = isChecked
            mScreenLightnessValue.isEnabled = isChecked
            if (initialized) applyCurrentSettings()
        }

        val switchListener = { _: Any, _: Boolean ->
            if (initialized) applyCurrentSettings()
        }
        mKeepScreenOn.setOnCheckedChangeListener(switchListener)
        mFirstPageAlone.setOnCheckedChangeListener(switchListener)
        mSplitWidePages.setOnCheckedChangeListener { _, _ ->
            updateSplitEnabled()
            if (initialized) applyCurrentSettings()
        }
        mStraightenSideways.setOnCheckedChangeListener(switchListener)
        mReaderContinuation.setOnCheckedChangeListener(switchListener)
        mReaderContinuationSwipe.setOnCheckedChangeListener(switchListener)
        mReaderStamps.setOnCheckedChangeListener(switchListener)
        mShowClock.setOnCheckedChangeListener(switchListener)
        mShowProgress.setOnCheckedChangeListener(switchListener)
        mShowBattery.setOnCheckedChangeListener(switchListener)
        mShowPageInterval.setOnCheckedChangeListener(switchListener)
        mReverseVolumePage.setOnCheckedChangeListener(switchListener)
        mReadingFullscreen.setOnCheckedChangeListener(switchListener)

        // Brightness: live preview + immediate apply
        mScreenLightness.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar, progress: Int, fromUser: Boolean) {
                mScreenLightnessValue.text = ReaderSliderValues.lightness(seekBar.context, progress)
                if (fromUser) {
                    lightnessPreviewListener?.onProgressChanged(seekBar, progress, fromUser)
                    if (initialized) applyCurrentSettings()
                }
            }
            override fun onStartTrackingTouch(seekBar: SeekBar) {
                lightnessPreviewListener?.onStartTrackingTouch(seekBar)
            }
            override fun onStopTrackingTouch(seekBar: SeekBar) {
                lightnessPreviewListener?.onStopTrackingTouch(seekBar)
            }
        })

        // Mark initialization complete — listeners above will now fire applyCurrentSettings
        initialized = true
    }

    /**
     * The long strip shows pages whole, and two-page reading "always" shows
     * spreads, so splitting is off there (the choice is kept), by the rule
     * [ReadingSettings.isSplitWideEffective] uses. Straightening sideways
     * spreads acts only on split pages: it follows the split switch.
     */
    private fun updateSplitEnabled() {
        mSplitWidePages.isEnabled =
            ReadingSettings.splitWideAllowed(mReadingDirection.selectedItemPosition, mTwoPage.selectedItemPosition)
        mStraightenSideways.isEnabled = mSplitWidePages.isEnabled && mSplitWidePages.isChecked
    }

    private fun applyCurrentSettings() {
        val screenRotation = mScreenRotation.selectedItemPosition
        val layoutMode = com.lanraragi.framework.lib.glgallery.GalleryView.sanitizeLayoutMode(
            mReadingDirection.selectedItemPosition
        )
        val scaleMode = com.lanraragi.framework.lib.glgallery.GalleryView.sanitizeScaleMode(
            mScaleMode.selectedItemPosition
        )
        val startPosition = com.lanraragi.framework.lib.glgallery.GalleryView.sanitizeStartPosition(
            mStartPosition.selectedItemPosition
        )
        val keepScreenOn = mKeepScreenOn.isChecked
        val readerContinuation = mReaderContinuation.isChecked
        val readerContinuationSwipe = mReaderContinuationSwipe.isChecked
        val showClock = mShowClock.isChecked
        val showProgress = mShowProgress.isChecked
        val showBattery = mShowBattery.isChecked
        val showPageInterval = mShowPageInterval.isChecked
        val volumePage = mVolumePage.isChecked
        val reverseVolumePage = mReverseVolumePage.isChecked
        val readingFullscreen = mReadingFullscreen.isChecked
        val customScreenLightness = mCustomScreenLightness.isChecked
        val screenLightness = mScreenLightness.progress
        val transferTime = mStartTransferTime.progress

        // Compare before the put below overwrites the stored value;
        // afterwards the two are always equal.
        val readingFullscreenChanged = readingFullscreen != ReadingSettings.getReadingFullscreen()

        // Persist all settings
        ReadingSettings.putScreenRotation(screenRotation)
        if (layoutMode != ReadingSettings.getReadingDirection()) mCallback?.onGlobalDirectionChanged()
        ReadingSettings.putReadingDirection(layoutMode)
        ReadingSettings.putPageScaling(scaleMode)
        ReadingSettings.putStartPosition(startPosition)
        // Read back by ReaderPageHost.applySettings; spinner positions are the SPREAD_* values.
        ReadingSettings.putSpreadReading(mTwoPage.selectedItemPosition)
        ReadingSettings.putSpreadFirstPageAlone(mFirstPageAlone.isChecked)
        ReadingSettings.putSplitWidePages(mSplitWidePages.isChecked)
        ReadingSettings.putStraightenSideways(mStraightenSideways.isChecked)
        ReadingSettings.putStartTransferTime(transferTime)
        ReadingSettings.putKeepScreenOn(keepScreenOn)
        ReadingSettings.putReaderContinuation(readerContinuation)
        ReadingSettings.putReaderContinuationSwipe(readerContinuationSwipe)
        ReadingSettings.putReaderStamps(mReaderStamps.isChecked)
        ReadingSettings.putShowClock(showClock)
        ReadingSettings.putShowProgress(showProgress)
        ReadingSettings.putShowBattery(showBattery)
        ReadingSettings.putShowPageInterval(showPageInterval)
        ReadingSettings.putVolumePage(volumePage)
        ReadingSettings.putReadingFullscreen(readingFullscreen)
        ReadingSettings.putCustomScreenLightness(customScreenLightness)
        ReadingSettings.putScreenLightness(screenLightness)
        ReadingSettings.putReverseVolumePage(reverseVolumePage)

        // Notify Activity to apply changes
        mCallback?.onSettingsApplied(
            screenRotation, layoutMode, scaleMode, startPosition,
            keepScreenOn, showClock, showProgress, showBattery, showPageInterval,
            volumePage, reverseVolumePage, readingFullscreen,
            customScreenLightness, screenLightness, transferTime
        )
        if (readingFullscreenChanged) mCallback?.onReadingFullscreenChanged()
    }
}
