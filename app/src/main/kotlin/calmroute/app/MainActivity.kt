package calmroute.app

import android.Manifest.permission.ACCESS_COARSE_LOCATION
import android.Manifest.permission.ACCESS_FINE_LOCATION
import android.Manifest.permission.POST_NOTIFICATIONS
import android.app.Activity
import android.content.Intent
import android.content.res.Configuration
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings as SystemSettings
import android.view.View
import android.view.Window
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.*
import calmroute.router.LatLng

class MainActivity : Activity() {
    private lateinit var start: PlaceField
    private lateinit var finish: PlaceField
    private lateinit var swap: Button
    private lateinit var mapText: TextView
    private lateinit var mapButton: Button
    private lateinit var result: TextView
    private lateinit var sketch: RouteSketch
    private lateinit var planButton: Button
    private lateinit var go: Button
    private lateinit var overlayHint: Button
    private val refresh: () -> Unit = {
        result.text = Trip.summary()
        sketch.plan = Trip.plan
        go.isEnabled = Trip.plan != null
        go.text = if (Trip.start == null) "Start in Google Maps" else "Show in Google Maps"
        planButton.isEnabled = !Trip.busy
        start.show(Trip.start); finish.show(Trip.finish)
    }

    /** Follows a map download while the screen is open. */
    private val watchMap = object : Runnable {
        override fun run() {
            val s = SavedMap.state(this@MainActivity)
            mapText.text = s.text
            mapButton.text = if (s.ready) "Update saved map" else "Save ${SavedMap.REGION} map"
            mapButton.isEnabled = !s.downloading
            mapText.removeCallbacks(this)
            if (s.downloading) mapText.postDelayed(this, 1000)
        }
    }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        requestWindowFeature(Window.FEATURE_NO_TITLE)
        val column = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(16), dp(20), dp(24)) }
        fun <T : View> add(v: T) = v.also {
            column.addView(it, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                .apply { if (v is Button) topMargin = dp(8) })
        }
        add(TextView(this).apply { text = getString(R.string.app_name); textSize = 26f })
        // Takes the initial focus, so the suggestions don't pop open on launch.
        column.isFocusableInTouchMode = true
        fun field(label: String, pinned: Place?, near: () -> LatLng?, find: String, onPick: (Place?) -> Unit): PlaceField {
            val box = PlaceField(this, label, pinned, near, onPick)
            add(LinearLayout(this).apply {
                addView(box, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                addView(ImageButton(this@MainActivity).apply {
                    setImageResource(R.drawable.ic_find); contentDescription = find
                    setOnClickListener { findInGoogleMaps(box) }
                }, LinearLayout.LayoutParams(dp(52), dp(52)))
            })
            return box
        }
        start = field("From: current location", Place("Current location", null), { Locator.lastKnown(this) }, "Find the start in Google Maps") {
            Trip.set(start = it, finish = finish.value()); if (Trip.finish != null) planTyped()
        }
        finish = field("To: address or place", null, { Trip.start?.pos ?: Locator.lastKnown(this) }, "Find the destination in Google Maps") { planTyped() }
        start.imeOptions = EditorInfo.IME_ACTION_NEXT
        finish.imeOptions = EditorInfo.IME_ACTION_SEARCH
        finish.setOnEditorActionListener { _, _, _ -> planTyped(); true }
        swap = add(Button(this).apply {
            text = "Swap start and finish"
            setOnClickListener {
                val a = start.value(); val b = finish.value()
                if (a == null) Toast.makeText(this@MainActivity, "Fill in a start first.", Toast.LENGTH_SHORT).show()
                else Trip.set(start = b, finish = a)
            }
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
        mapText = add(TextView(this).apply { textSize = 15f; setPadding(0, dp(16), 0, 0) })
        mapButton = add(Button(this).apply { setOnClickListener { SavedMap.download(this@MainActivity); watchMap.run() } })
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
        // Dark status bar icons on the light theme.
        val night = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
        val bars = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
        window.insetsController?.setSystemBarsAppearance(if (night) 0 else bars, bars)
        if (state == null) handle(intent)
        // Asked up front, once, because address suggestions are much better with it.
        val asked = getPreferences(MODE_PRIVATE)
        if (!Locator.allowed(this) && !Trip.busy && !asked.getBoolean("asked_location", false)) {
            asked.edit().putBoolean("asked_location", true).apply()
            if (Trip.finish == null) askForLocation(EARLY)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handle(intent)
    }

    override fun onStart() { super.onStart(); Trip.listen(refresh); watchMap.run() }
    override fun onStop() { Trip.unlisten(refresh); mapText.removeCallbacks(watchMap); super.onStop() }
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
        // The share menu offers two entries, "Start here" and "Go here"; see the manifest.
        if (intent.component?.className?.endsWith(".StartHere") == true) Trip.set(start = Place.shared(text), finish = finish.value())
        else Trip.set(start = start.value(), finish = Place.shared(text))
        if (Trip.finish != null) plan()
    }

    private fun findInGoogleMaps(box: PlaceField) {
        val maps = "com.google.android.apps.maps"
        val typed = box.text.toString().trim()
        val intent = if (typed.isEmpty()) packageManager.getLaunchIntentForPackage(maps)
        else Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=" + Uri.encode(typed))).setPackage(maps)
        if (intent == null || runCatching { startActivity(intent) }.isFailure) {
            Toast.makeText(this, "Google Maps isn't installed.", Toast.LENGTH_LONG).show()
            return
        }
        val choice = if (box === start) "Start here" else "Go here"
        Toast.makeText(this, "Open a place, tap Share, then \"$choice\"", Toast.LENGTH_LONG).show()
    }

    private fun planTyped() {
        Trip.set(start = start.value(), finish = finish.value())
        if (Trip.finish == null) return
        start.dismissDropDown(); finish.dismissDropDown()
        start.clearFocus(); finish.clearFocus()
        service<InputMethodManager>().hideSoftInputFromWindow(finish.windowToken, 0)
        plan()
    }

    private fun plan() {
        if (Trip.start != null || Locator.allowed(this)) Trip.plan(this) else askForLocation(PLAN)
    }

    private fun askForLocation(code: Int) {
        val wanted = mutableListOf(ACCESS_FINE_LOCATION, ACCESS_COARSE_LOCATION)
        if (Build.VERSION.SDK_INT >= 33) wanted += POST_NOTIFICATIONS
        requestPermissions(wanted.toTypedArray(), code)
    }

    override fun onRequestPermissionsResult(code: Int, permissions: Array<out String>, results: IntArray) {
        if (code == OPEN) return launchMaps()
        // If refused, planning reports why location is needed.
        if (code == PLAN) Trip.plan(this)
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
        const val EARLY = 3
    }
}
