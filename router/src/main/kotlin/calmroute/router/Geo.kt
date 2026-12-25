package calmroute.router

import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot

data class LatLng(val lat: Double, val lng: Double)

object Geo {
    private const val M_PER_DEG = 6_371_008.8 * PI / 180

    private fun dx(a: LatLng, b: LatLng) = (b.lng - a.lng) * M_PER_DEG * cos((a.lat + b.lat) * PI / 360)
    private fun dy(a: LatLng, b: LatLng) = (b.lat - a.lat) * M_PER_DEG

    /** Metres. Flat-earth approximation, accurate enough at driving distances. */
    fun distance(a: LatLng, b: LatLng): Double = hypot(dx(a, b), dy(a, b))

    /** Compass bearing in degrees. */
    fun bearing(a: LatLng, b: LatLng): Double = (atan2(dx(a, b), dy(a, b)) * 180 / PI + 360) % 360

    /** Signed difference in (-180, 180]; positive means [to] is clockwise (to the right) of [from]. */
    fun turn(from: Double, to: Double): Double {
        val d = ((to - from) % 360 + 360) % 360
        return if (d > 180) d - 360 else d
    }

    fun lerp(a: LatLng, b: LatLng, t: Double) = LatLng(a.lat + (b.lat - a.lat) * t, a.lng + (b.lng - a.lng) * t)

    /** Position (0..1) along a-b closest to p. */
    fun project(p: LatLng, a: LatLng, b: LatLng): Double {
        val x = dx(a, b); val y = dy(a, b)
        val len2 = x * x + y * y
        return if (len2 == 0.0) 0.0 else ((dx(a, p) * x + dy(a, p) * y) / len2).coerceIn(0.0, 1.0)
    }

    /** Point [metres] along a polyline. */
    fun along(pts: List<LatLng>, metres: Double): LatLng {
        var left = metres
        for (i in 1 until pts.size) {
            val d = distance(pts[i - 1], pts[i])
            if (left <= d && d > 0) return lerp(pts[i - 1], pts[i], left / d)
            left -= d
        }
        return pts.last()
    }
}
