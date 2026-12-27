package calmroute.app

import android.app.*
import android.content.Intent
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.IBinder
import android.util.TypedValue
import android.view.*
import android.view.WindowManager.LayoutParams
import android.view.WindowManager.LayoutParams.*
import android.widget.*
import kotlin.math.abs

/** Floating button over Google Maps that opens the options and re-routes from where you are. */
class OverlayService : Service() {
    private lateinit var windows: WindowManager
    private lateinit var themed: ContextThemeWrapper
    private var bubble: View? = null
    private var panel: View? = null
    private var onTrip: (() -> Unit)? = null
    private val spot = LayoutParams(
        WRAP_CONTENT, WRAP_CONTENT, TYPE_APPLICATION_OVERLAY, FLAG_NOT_FOCUSABLE, PixelFormat.TRANSLUCENT,
    ).apply { gravity = Gravity.TOP or Gravity.START }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        windows = service<WindowManager>()
        themed = ContextThemeWrapper(this, android.R.style.Theme_DeviceDefault_DayNight)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) { stopSelf(); return START_NOT_STICKY }
        service<NotificationManager>()
            .createNotificationChannel(NotificationChannel(CHANNEL, "Floating button", NotificationManager.IMPORTANCE_LOW))
        val stop = PendingIntent.getService(this, 0, Intent(this, javaClass).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE)
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val note = Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_route).setContentTitle("Calm Route is ready to re-route")
            .setContentIntent(open).setOngoing(true)
            .addAction(Notification.Action.Builder(null, "Close", stop).build()).build()
        startForeground(1, note, ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
        if (bubble == null && panel == null) showBubble()
        return START_NOT_STICKY
    }

    override fun onDestroy() { hidePanel(); hideBubble(); super.onDestroy() }

    override fun onConfigurationChanged(c: Configuration) {
        super.onConfigurationChanged(c)
        // Rotation can leave the button off screen.
        if (bubble != null) { hideBubble(); spot.x = 0; spot.y = 0; showBubble() }
    }

    private fun showBubble() {
        val size = dp(60)
        if (spot.y == 0) spot.y = resources.displayMetrics.heightPixels / 2
        val v = ImageView(themed).apply {
            setImageResource(R.drawable.ic_route); setPadding(dp(16), dp(16), dp(16), dp(16))
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(0xFF00695C.toInt()) }
            contentDescription = "Calm Route options"
            setOnClickListener { hideBubble(); showPanel() }
        }
        val slop = ViewConfiguration.get(this).scaledTouchSlop
        var downX = 0f; var downY = 0f; var baseX = 0; var baseY = 0; var dragging = false
        v.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { downX = e.rawX; downY = e.rawY; baseX = spot.x; baseY = spot.y; dragging = false }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - downX; val dy = e.rawY - downY
                    if (abs(dx) > slop || abs(dy) > slop) dragging = true
                    if (dragging) {
                        val m = resources.displayMetrics
                        spot.x = (baseX + dx.toInt()).coerceIn(0, m.widthPixels - size)
                        spot.y = (baseY + dy.toInt()).coerceIn(0, m.heightPixels - size)
                        windows.updateViewLayout(v, spot)
                    }
                }
                MotionEvent.ACTION_UP -> if (!dragging) v.performClick()
            }
            true
        }
        spot.width = size; spot.height = size
        windows.addView(v, spot)
        bubble = v
    }

    private fun hideBubble() { bubble?.let { windows.removeView(it) }; bubble = null }

    private fun showPanel() {
        val column = LinearLayout(themed).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(16), dp(20), dp(16)) }
        val title = TextView(themed).apply { textSize = 18f }
        val status = TextView(themed).apply { textSize = 15f; accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }
        fun button(name: String, action: () -> Unit) = Button(themed).apply { text = name; minHeight = dp(60); setOnClickListener { action() } }
        val reroute = button("Re-route from here") {
            Trip.plan(this, fromHere = true) {
                // The panel can be closed while planning; only take over the screen if it is still open.
                if (panel != null) {
                    val problem = Trip.openInGoogleMaps(this)
                    if (problem != null) Toast.makeText(this, problem, Toast.LENGTH_LONG).show()
                    hidePanel(); showBubble()
                }
            }
        }
        column.addView(title)
        column.addView(OptionsView(themed, compact = true))
        column.addView(status)
        column.addView(reroute)
        column.addView(button("Back to map") { hidePanel(); showBubble() })
        column.addView(button("Close Calm Route") { stopSelf() })

        val colour = TypedValue().also { themed.theme.resolveAttribute(android.R.attr.colorBackground, it, true) }.data
        val root = ScrollView(themed).apply {
            background = GradientDrawable().apply { cornerRadius = dp(20).toFloat(); setColor(colour) }
            addView(column)
        }
        val width = minOf(resources.displayMetrics.widthPixels - dp(24), dp(420))
        windows.addView(root, LayoutParams(width, WRAP_CONTENT, TYPE_APPLICATION_OVERLAY, FLAG_NOT_FOCUSABLE, PixelFormat.TRANSLUCENT)
            .apply { gravity = Gravity.CENTER })
        panel = root
        onTrip = {
            title.text = "To ${Trip.finish?.name ?: "…"}"
            status.text = Trip.summary()
            reroute.isEnabled = !Trip.busy && Trip.finish != null
        }.also { Trip.listen(it) }
    }

    private fun hidePanel() {
        onTrip?.let { Trip.unlisten(it) }; onTrip = null
        panel?.let { windows.removeView(it) }; panel = null
    }

    private companion object {
        const val CHANNEL = "overlay"
        const val ACTION_STOP = "calmroute.app.STOP"
    }
}
