package com.lanraragi.reader.ui.reader

import android.annotation.SuppressLint
import kotlinx.coroutines.launch
import android.content.Context
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.TextView
import androidx.appcompat.widget.AppCompatButton
import androidx.appcompat.widget.SwitchCompat
import androidx.core.view.children
import com.lanraragi.reader.R
import com.lanraragi.reader.reading.ReaderLayout
import com.lanraragi.reader.settings.ReadingSettings as Keys

/** The inherited entry has its own position, including when the user pins today's default. */
internal class BookLayoutEditor(
    private val context: Context,
    private var defaults: ReaderLayout,
    overrides: Map<String, Int>,
    private val save: (Map<String, Int?>) -> Unit,
) {
    @SuppressLint("InflateParams")
    val view = LayoutInflater.from(context).inflate(R.layout.dialog_gallery_menu, null) as ViewGroup
    private val fields = overrides.toMutableMap()
    private val container = view.getChildAt(0) as LinearLayout
    private val split = view.findViewById<SwitchCompat>(R.id.split_wide_pages)
    private val straighten = view.findViewById<SwitchCompat>(R.id.straighten_sideways)

    init {
        val start = container.indexOfChild(view.findViewById<Spinner>(R.id.reading_direction).parent as View)
        val end = container.indexOfChild(straighten)
        container.children.forEachIndexed { index, child -> if (index !in start..end) child.visibility = View.GONE }
        view.findViewById<TextView>(R.id.two_page_note).text = context.getString(R.string.settings_read_two_page_summary, "").trim()
        choice(R.id.reading_direction, Keys.KEY_READING_DIRECTION, defaults.direction)
        choice(R.id.page_scaling, Keys.KEY_PAGE_SCALING, defaults.scale)
        choice(R.id.start_position, Keys.KEY_START_POSITION, defaults.start)
        choice(R.id.two_page, Keys.KEY_SPREAD_READING, defaults.spread)
        toggle(view.findViewById(R.id.first_page_alone), Keys.KEY_SPREAD_FIRST_PAGE_ALONE, defaults.firstAlone)
        toggle(split, Keys.KEY_SPLIT_WIDE_PAGES, defaults.split)
        toggle(straighten, Keys.KEY_STRAIGHTEN_SIDEWAYS, defaults.straighten)
        updateAvailability()
    }

    fun reset() {
        val reset = fields.filterKeys { !it.startsWith("comic_") }
        if (reset.isNotEmpty()) save(reset.mapValues { null })
        fields.keys.removeAll(reset.keys)
    }

    fun directionControls(
        info: () -> String, inherited: () -> Int,
        detect: suspend () -> String, scope: kotlinx.coroutines.CoroutineScope,
    ) {
        val status = TextView(context)
        val type = Spinner(context)
        type.contentDescription = context.getString(R.string.direction_type)
        val labels = intArrayOf(R.string.direction_auto, R.string.direction_ordinary,
            R.string.direction_strip, R.string.direction_bypass).map(context::getString)
        type.adapter = ArrayAdapter(context, android.R.layout.simple_spinner_dropdown_item, labels)
        type.setSelection(fields["comic_type"] ?: 0)
        type.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                if (position == type.selectedItemPosition && position != (fields["comic_type"] ?: 0)) {
                    edit("comic_type", position.takeIf { it != 0 })
                }
            }
        }
        val mute = SwitchCompat(context).apply {
            setText(R.string.direction_mute)
            isChecked = fields["comic_mute"] == 1
            setOnCheckedChangeListener { _, checked -> edit("comic_mute", if (checked) 1 else 0) }
        }
        val retry = AppCompatButton(context)
        var job: kotlinx.coroutines.Job? = null
        retry.setText(R.string.direction_detect)
        retry.setOnClickListener {
            if (job?.isActive == true) job?.cancel()
            else job = scope.launch {
                retry.setText(android.R.string.cancel)
                try {
                    status.text = detect()
                } finally {
                    retry.setText(R.string.direction_detect)
                }
            }
        }
        val follow = AppCompatButton(context).apply {
            setText(R.string.book_inherited)
            setOnClickListener {
                val spinner = view.findViewById<Spinner>(R.id.reading_direction)
                spinner.setSelection(spinner.count - 1)
                edit(Keys.KEY_READING_DIRECTION, null)
            }
        }
        update = {
            status.text = info()
            if (Keys.KEY_READING_DIRECTION !in fields && defaults.direction != inherited()) {
                defaults = defaults.copy(direction = inherited())
                choice(R.id.reading_direction, Keys.KEY_READING_DIRECTION, defaults.direction)
                updateAvailability()
            }
            follow.visibility = if (Keys.KEY_READING_DIRECTION in fields) View.VISIBLE else View.GONE
        }
        update()
        listOf(status, type, follow, retry, mute).forEachIndexed { index, child -> container.addView(child, index) }
    }

    private var update: () -> Unit = {}

    fun refreshDirection() = update()

    private fun edit(key: String, value: Int?) {
        if (fields[key] == value) return
        if (value == null) fields.remove(key) else fields[key] = value
        updateAvailability()
        save(mapOf(key to value))
        update()
    }

    private fun updateAvailability() {
        val layout = defaults.resolve(fields)
        split.isEnabled = Keys.splitWideAllowed(layout.direction, layout.spread)
        straighten.isEnabled = layout.sampling.splitWide
    }

    private fun choice(id: Int, key: String, inherited: Int) {
        val spinner = view.findViewById<Spinner>(id)
        spinner.onItemSelectedListener = null
        val labels = if (id == R.id.reading_direction) context.resources.getStringArray(R.array.reading_direction_entries).toList()
        else List(spinner.count) { spinner.getItemAtPosition(it).toString() }
        val entry = context.getString(R.string.book_inherited) + " · " + labels[inherited]
        spinner.adapter = ArrayAdapter(context, android.R.layout.simple_spinner_item, labels + entry).also {
            it.setDropDownViewResource(androidx.appcompat.R.layout.support_simple_spinner_dropdown_item)
        }
        spinner.setSelection(fields[key] ?: labels.size)
        spinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                if (position == spinner.selectedItemPosition) edit(key, position.takeIf { it in labels.indices })
            }
        }
    }

    private fun toggle(control: SwitchCompat, key: String, inherited: Boolean) {
        val at = container.indexOfChild(control)
        val row = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
        container.removeView(control)
        container.addView(row, at)
        row.addView(control, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val origin = AppCompatButton(context, null, androidx.appcompat.R.attr.borderlessButtonStyle)
        row.addView(origin)
        var rendering = false
        fun render() {
            rendering = true
            control.isChecked = fields[key]?.let { it == 1 } ?: inherited
            rendering = false
            origin.setText(if (key in fields) R.string.book_layout else R.string.book_inherited)
            origin.contentDescription = "${control.text} · ${origin.text}"
        }
        render()
        control.setOnCheckedChangeListener { _, checked ->
            if (rendering) return@setOnCheckedChangeListener
            edit(key, if (checked) 1 else 0)
            render()
        }
        origin.setOnClickListener {
            edit(key, if (key in fields) null else if (inherited) 1 else 0)
            render()
        }
    }
}
