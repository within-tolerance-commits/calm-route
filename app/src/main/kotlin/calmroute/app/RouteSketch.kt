package calmroute.app

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.view.View
import calmroute.router.LatLng
import calmroute.router.Path
import calmroute.router.Plan
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min

/** A north-up outline of the calm route (green) over the fastest one (grey). Red dots cross traffic. */
class RouteSketch(context: Context) : View(context) {
    var plan: Plan? = null
        set(p) { field = p; visibility = if (p == null) GONE else VISIBLE; invalidate() }

    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeJoin = Paint.Join.ROUND; strokeCap = Paint.Cap.ROUND
    }
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG)

    init { contentDescription = "Sketch of the calm route and the fastest route"; visibility = GONE }

    override fun onDraw(canvas: Canvas) {
        val p = plan ?: return
        val all = p.chosen.points + p.fastest.points
        val north = all.maxOf { it.lat }; val south = all.minOf { it.lat }
        val west = all.minOf { it.lng }; val east = all.maxOf { it.lng }
        val squash = cos(Math.toRadians((north + south) / 2))
        val pad = dp(16).toFloat()
        val scale = min((width - 2 * pad) / max((east - west) * squash, 1e-5), (height - 2 * pad) / max(north - south, 1e-5))
        fun x(q: LatLng) = (width / 2 + (q.lng - (west + east) / 2) * squash * scale).toFloat()
        fun y(q: LatLng) = (height / 2 - (q.lat - (north + south) / 2) * scale).toFloat()
        fun draw(route: Path, colour: Int, w: Int) {
            val shape = android.graphics.Path()
            route.points.forEachIndexed { i, q -> if (i == 0) shape.moveTo(x(q), y(q)) else shape.lineTo(x(q), y(q)) }
            line.color = colour; line.strokeWidth = dp(w).toFloat()
            canvas.drawPath(shape, line)
            dot.color = 0xFFD32F2F.toInt()
            for (q in route.crossings) canvas.drawCircle(x(q), y(q), dp(5).toFloat(), dot)
        }
        draw(p.fastest, 0xFF9E9E9E.toInt(), 6)
        draw(p.chosen, 0xFF00897B.toInt(), 4)
        dot.color = 0xFF1976D2.toInt()
        canvas.drawCircle(x(p.chosen.points.first()), y(p.chosen.points.first()), dp(7).toFloat(), dot)
        dot.color = 0xFF00695C.toInt()
        canvas.drawCircle(x(p.chosen.points.last()), y(p.chosen.points.last()), dp(7).toFloat(), dot)
    }
}
