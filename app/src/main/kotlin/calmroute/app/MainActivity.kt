package calmroute.app

import android.Manifest.permission.ACCESS_COARSE_LOCATION
import android.Manifest.permission.ACCESS_FINE_LOCATION
import android.Manifest.permission.POST_NOTIFICATIONS
import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings as SystemSettings
import android.view.View
import android.view.Window
import android.view.WindowInsets
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.*

class MainActivity : Activity() {
    private lateinit var start: EditText
    private lateinit var where: EditText
    private lateinit var result: TextView
    private lateinit var sketch: RouteSketch
    private lateinit var planButton: Button
    private lateinit var go: Button
    private lateinit var overlayHint: Button
    private var waitingForLocation: String? = null
    private val refresh: () -> Unit = {
        result.text = Trip.summary()
        sketch.plan = Trip.plan
        go.isEnabled = Trip.plan != null
        go.text = if (Trip.origin == null) "Start in Google Maps" else "Show in Google Maps"
        planButton.isEnabled = !Trip.busy
        Trip.destination?.let { if (!where.hasFocus() || where.text.isEmpty()) where.setText(it.name) }
    }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        requestWindowFeature(Window.FEATURE_NO_TITLE)
        val column = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(16), dp(20), dp(24)) }
        fun <T : View> add(v: T) = v.also {
            column.addView(it, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        }
        add(TextView(this).apply { text = getString(R.string.app_name); textSize = 26f })
        add(TextView(this).apply {
            text = "Type a destination, or tap Share on a place in Google Maps and pick Calm Route."
            textSize = 15f; setPadding(0, dp(4), 0, dp(8))
        })
        start = add(EditText(this).apply {
            hint = "Start: current location"; setSingleLine(); imeOptions = EditorInfo.IME_ACTION_NEXT; minHeight = dp(48)
        })
        where = add(EditText(this).apply {
            hint = "Finish: address or place"; setSingleLine(); imeOptions = EditorInfo.IME_ACTION_SEARCH; minHeight = dp(48)
            setOnEditorActionListener { _, _, _ -> planTyped(); true }
        })
        planButton = add(Button(this).apply { text = "Plan route"; setOnClickListener { planTyped() } })
        result = add(TextView(this).apply {
            textSize = 16f; setPadding(0, dp(8), 0, 0); accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        })
        sketch = RouteSketch(this)
        column.addView(sketch, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(200)))
        go = add(Button(this).apply { text = "Start in Google Maps"; setOnClickListener { openMaps() } })
        overlayHint = add(Button(this).apply {
            text = "Allow the floating button over Google Maps"
            setOnClickListener {
                startActivity(Intent(SystemSettings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
            }
        })
        add(OptionsView(this, compact = false))
        add(TextView(this).apply { text = "Road data © OpenStreetMap contributors"; textSize = 12f; setPadding(0, dp(16), 0, 0) })

        setContentView(ScrollView(this).apply {
            addView(column)
            setOnApplyWindowInsetsListener { v, insets ->
                val b = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout() or WindowInsets.Type.ime())
                v.setPadding(b.left, b.top, b.right, b.bottom)
                WindowInsets.CONSUMED
            }
        })
        if (state == null) handle(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handle(intent)
    }

    override fun onStart() { super.onStart(); Trip.listen(refresh) }
    override fun onStop() { Trip.unlisten(refresh); super.onStop() }
    override fun onResume() {
        super.onResume()
        overlayHint.visibility = if (SystemSettings.canDrawOverlays(this)) View.GONE else View.VISIBLE
    }

    private fun handle(intent: Intent) {
        // Reopening from Recents replays the old intent; don't re-plan an old trip.
        if (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return
        val text = when (intent.action) {
            Intent.ACTION_SEND -> intent.getStringExtra(Intent.EXTRA_TEXT)
            Intent.ACTION_VIEW -> intent.dataString
            else -> null
        } ?: return
        where.setText("")
        plan(text)
    }

    private fun planTyped() {
        val text = where.text.toString().trim()
        if (text.isEmpty()) return
        start.clearFocus(); where.clearFocus()
        service<InputMethodManager>().hideSoftInputFromWindow(where.windowToken, 0)
        // Unchanged name: keep the exact point from the shared link instead of searching again.
        plan(text.takeIf { it != Trip.destination?.name })
    }

    private fun plan(query: String?) {
        val from = start.text.toString().trim().ifEmpty { null }
        if (from != null || Locator.allowed(this)) return Trip.plan(this, query, from)
        waitingForLocation = query ?: Trip.destination?.name
        askForLocation(PLAN)
    }

    private fun askForLocation(code: Int) {
        val wanted = mutableListOf(ACCESS_FINE_LOCATION, ACCESS_COARSE_LOCATION)
        if (Build.VERSION.SDK_INT >= 33) wanted += POST_NOTIFICATIONS
        requestPermissions(wanted.toTypedArray(), code)
    }

    override fun onRequestPermissionsResult(code: Int, permissions: Array<out String>, results: IntArray) {
        if (code == OPEN) return launchMaps()
        // If refused, planning reports why location is needed.
        waitingForLocation?.let { waitingForLocation = null; Trip.plan(this, it) }
    }

    private fun openMaps() {
        // The floating button re-routes from the current location, even if this trip started elsewhere.
        if (SystemSettings.canDrawOverlays(this) && !Locator.allowed(this)) askForLocation(OPEN) else launchMaps()
    }

    private fun launchMaps() {
        if (SystemSettings.canDrawOverlays(this) && Locator.allowed(this)) {
            startForegroundService(Intent(this, OverlayService::class.java))
        }
        Trip.openInGoogleMaps(this)?.let { Toast.makeText(this, it, Toast.LENGTH_LONG).show() }
    }

    private companion object {
        const val PLAN = 1
        const val OPEN = 2
    }
}
