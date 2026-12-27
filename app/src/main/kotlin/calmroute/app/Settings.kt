package calmroute.app

import android.content.Context
import calmroute.router.DriveSide
import calmroute.router.Preferences

class Settings(context: Context) {
    private val store = context.getSharedPreferences("options", Context.MODE_PRIVATE)

    var preferences: Preferences
        get() = Preferences().let {
            Preferences(
                crossTraffic = store.getInt("cross", it.crossTraffic),
                trafficLights = store.getInt("lights", it.trafficLights),
                roundabouts = store.getInt("roundabouts", it.roundabouts),
                uTurns = store.getInt("u_turns", it.uTurns),
                smallRoads = store.getInt("small", it.smallRoads),
                motorways = store.getInt("motorways", it.motorways),
                avoidTolls = store.getBoolean("tolls", it.avoidTolls),
                easierAtLights = store.getBoolean("easier_at_lights", it.easierAtLights),
                maxExtraMinutes = store.getInt("max_extra", it.maxExtraMinutes),
            )
        }
        set(p) = store.edit()
            .putInt("cross", p.crossTraffic).putInt("lights", p.trafficLights)
            .putInt("roundabouts", p.roundabouts).putInt("u_turns", p.uTurns).putInt("small", p.smallRoads).putInt("motorways", p.motorways)
            .putBoolean("tolls", p.avoidTolls).putBoolean("easier_at_lights", p.easierAtLights)
            .putInt("max_extra", p.maxExtraMinutes).apply()

    /** Null means work it out from the current country. */
    var side: DriveSide?
        get() = store.getString("side", null)?.let { DriveSide.valueOf(it) }
        set(s) = store.edit().putString("side", s?.name).apply()
}
