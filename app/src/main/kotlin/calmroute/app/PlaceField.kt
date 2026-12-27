package calmroute.app

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Rect
import android.widget.ArrayAdapter
import android.widget.AutoCompleteTextView
import android.widget.Filter
import calmroute.router.LatLng

/** An address box that suggests recent places and matching addresses as you type. */
@SuppressLint("ViewConstructor", "AppCompatCustomView")
class PlaceField(context: Context, label: String, private val pinned: Place?, private val near: () -> LatLng?, private val onPick: (Place?) -> Unit) :
    AutoCompleteTextView(context) {
    private var shown: Place? = null
    private val recents = Recents(context)

    init {
        hint = label
        setSingleLine()
        setSelectAllOnFocus(true)
        minimumHeight = dp(52)
        val app = context.applicationContext
        setAdapter(object : ArrayAdapter<Place>(context, android.R.layout.simple_list_item_1, ArrayList()) {
            private val search = object : Filter() {
                override fun convertResultToString(value: Any?) = (value as Place).name
                override fun performFiltering(text: CharSequence?): FilterResults {
                    // An untouched box offers recent places rather than searching for what it already holds.
                    val q = text?.toString()?.trim().orEmpty().takeUnless { it == shown?.name }.orEmpty()
                    val known = recents.all().filter { q.isEmpty() || it.name.contains(q, ignoreCase = true) }
                    val found = if (q.length < 3 || "://" in q) emptyList() else {
                        Thread.sleep(250) // Newer keystrokes replace queued searches, so this limits lookups.
                        Places.suggest(app, q, near())
                    }
                    val all = (listOfNotNull(pinned.takeIf { q.isEmpty() }) + known.take(if (q.isEmpty()) 8 else 2) + found).distinctBy { it.name }
                    return FilterResults().apply { values = all; count = all.size }
                }
                @Suppress("UNCHECKED_CAST")
                override fun publishResults(text: CharSequence?, results: FilterResults?) {
                    clear(); addAll(results?.values as? List<Place> ?: emptyList()); notifyDataSetChanged()
                }
            }
            override fun getFilter() = search
        })
        setOnItemClickListener { parent, _, i, _ ->
            val p = (parent.getItemAtPosition(i) as Place).takeIf { it !== pinned }
            put(p); onPick(p)
        }
    }

    override fun enoughToFilter() = true

    override fun onFocusChanged(focused: Boolean, direction: Int, previous: Rect?) {
        super.onFocusChanged(focused, direction, previous)
        if (focused) post { if (hasFocus() && isAttachedToWindow) performFiltering(text, 0) }
    }

    /** Shows [p] unless it is already there, so typing isn't disturbed by unrelated updates. */
    fun show(p: Place?) { if (p !== shown) put(p) }

    private fun put(p: Place?) {
        shown = p
        setText(p?.name.orEmpty(), false)
        dismissDropDown()
    }

    /** The picked place, or whatever was typed for looking up later. Null when empty. */
    fun value(): Place? {
        val t = text.toString().trim()
        return if (t.isEmpty()) null else shown?.takeIf { it.name == t } ?: Place(t, null).also { shown = it }
    }
}
