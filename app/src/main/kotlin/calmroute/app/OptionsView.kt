package calmroute.app

import android.content.Context
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import calmroute.router.DriveSide
import calmroute.router.Preferences

/** The routing options, used both in the app and in the overlay. */
class OptionsView(context: Context, compact: Boolean) : LinearLayout(context) {
    private val settings = Settings(context)
    private val levels = listOf("don't mind", "avoid a little", "avoid", "avoid strongly")

    init {
        orientation = VERTICAL
        val p = settings.preferences
        level("Turns across traffic", p.crossTraffic) { copy(crossTraffic = it) }
        level("Traffic lights", p.trafficLights) { copy(trafficLights = it) }
        level("U-turns and doubling back", p.uTurns) { copy(uTurns = it) }
        if (!compact) {
            level("Roundabouts", p.roundabouts) { copy(roundabouts = it) }
            level("Small back streets", p.smallRoads) { copy(smallRoads = it) }
            level("Motorways", p.motorways) { copy(motorways = it) }
        }
        slider("Extra time allowed", p.maxExtraMinutes / 5, 6, { "up to ${it * 5} min" }) {
            settings.preferences = settings.preferences.copy(maxExtraMinutes = it * 5)
        }
        if (!compact) {
            check("Turning across traffic is easier at lights", p.easierAtLights) { copy(easierAtLights = it) }
            check("Avoid tolls", p.avoidTolls) { copy(avoidTolls = it) }
            val sides = listOf(null, DriveSide.LEFT, DriveSide.RIGHT)
            slider("Drive on the", sides.indexOf(settings.side), 2, { listOf("side used in this country", "left", "right")[it] }) {
                settings.side = sides[it]
            }
        }
    }

    private fun level(name: String, value: Int, change: Preferences.(Int) -> Preferences) =
        slider(name, value, 3, { levels[it] }) { settings.preferences = settings.preferences.change(it) }

    private fun slider(name: String, value: Int, max: Int, describe: (Int) -> String, save: (Int) -> Unit) {
        val label = TextView(context).apply { text = "$name: ${describe(value)}"; textSize = 16f; setPadding(0, dp(10), 0, 0) }
        addView(label)
        addView(SeekBar(context).apply {
            this.max = max; progress = value
            contentDescription = name
            minimumHeight = dp(48)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(bar: SeekBar, v: Int, fromUser: Boolean) {
                    label.text = "$name: ${describe(v)}"
                    if (fromUser) save(v)
                }
                override fun onStartTrackingTouch(bar: SeekBar) = Unit
                override fun onStopTrackingTouch(bar: SeekBar) = Unit
            })
        }, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
    }

    private fun check(name: String, value: Boolean, change: Preferences.(Boolean) -> Preferences) =
        addView(CheckBox(context).apply {
            text = name; isChecked = value; textSize = 16f; minHeight = dp(48)
            setOnCheckedChangeListener { _, v -> settings.preferences = settings.preferences.change(v) }
        })
}

internal fun Context.dp(n: Int) = (n * resources.displayMetrics.density).toInt()
internal fun android.view.View.dp(n: Int) = context.dp(n)
internal inline fun <reified T : Any> Context.service(): T = getSystemService(T::class.java)!!
