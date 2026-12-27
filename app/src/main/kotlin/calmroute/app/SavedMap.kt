package calmroute.app

import android.app.DownloadManager
import android.content.Context
import android.net.Uri
import calmroute.router.OfflineMap
import java.io.File

/** The road map kept on the phone, so planning doesn't wait for a download. */
object SavedMap {
    const val REGION = "Australia"
    private const val URL = "https://github.com/within-tolerance-commits/calm-route/releases/download/map-australia/australia.calmmap"
    private const val PART = "australia.part"

    class State(val ready: Boolean, val downloading: Boolean, val text: String)

    private var open: OfflineMap? = null

    private fun prefs(c: Context) = c.getSharedPreferences("saved_map", Context.MODE_PRIVATE)
    private fun folder(c: Context) = c.getExternalFilesDir(null)
    private fun file(c: Context) = File(folder(c), "australia.calmmap")

    /** Null if there is no usable map. Safe from any thread. */
    @Synchronized fun get(context: Context): OfflineMap? {
        finishDownload(context)
        open?.let { return it }
        val f = file(context)
        if (!f.exists()) return null
        return runCatching { OfflineMap.open(f) }.getOrNull()?.also { open = it }
    }

    @Synchronized fun download(context: Context) {
        val dm = context.service<DownloadManager>()
        prefs(context).getLong("id", -1).takeIf { it >= 0 }?.let { dm.remove(it) }
        File(folder(context), PART).delete()
        val request = DownloadManager.Request(Uri.parse(URL))
            .setTitle("Calm Route: $REGION road map")
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE)
            .setDestinationInExternalFilesDir(context, null, PART)
        prefs(context).edit().putLong("id", dm.enqueue(request)).remove("error").apply()
    }

    @Synchronized fun state(context: Context): State {
        val progress = finishDownload(context)
        val p = prefs(context)
        val ready = file(context).exists()
        return State(ready, progress != null, when {
            progress != null -> progress
            p.contains("error") -> p.getString("error", "")!!
            ready -> "$REGION roads are saved on this phone (${file(context).length() / 1_000_000} MB, from ${p.getString("date", "?")})."
            else -> "Save $REGION's roads on this phone to skip the download on every trip."
        })
    }

    /** Puts a completed download into use. Returns progress text while one is still running. */
    private fun finishDownload(context: Context): String? {
        val p = prefs(context)
        val id = p.getLong("id", -1)
        if (id < 0) return null
        fun done(error: String?) {
            p.edit().remove("id").apply { if (error == null) remove("error") else putString("error", error) }.apply()
        }
        val dm = context.service<DownloadManager>()
        dm.query(DownloadManager.Query().setFilterById(id)).use { c ->
            if (c == null || !c.moveToFirst()) { done("The map download was cancelled."); return null }
            fun long(name: String) = c.getLong(c.getColumnIndexOrThrow(name))
            fun int(name: String) = c.getInt(c.getColumnIndexOrThrow(name))
            when (int(DownloadManager.COLUMN_STATUS)) {
                DownloadManager.STATUS_SUCCESSFUL -> {
                    val part = File(folder(context), PART)
                    val date = runCatching { OfflineMap.open(part).use { it.date } }.getOrNull()
                    if (date != null && part.renameTo(file(context))) {
                        // Not closed: a plan may still be reading the old one.
                        open = null
                        p.edit().putString("date", date).apply()
                        done(null)
                    } else done("The map download was damaged. Please try again.")
                    dm.remove(id)
                }
                DownloadManager.STATUS_FAILED -> {
                    done("The map download failed (${int(DownloadManager.COLUMN_REASON)}). Please try again."); dm.remove(id)
                }
                DownloadManager.STATUS_PAUSED -> return "Map download paused, waiting for a connection…"
                else -> {
                    val got = long(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR); val total = long(DownloadManager.COLUMN_TOTAL_SIZE_BYTES)
                    return "Downloading $REGION roads… " + if (total > 0) "${got * 100 / total}% of ${total / 1_000_000} MB" else ""
                }
            }
        }
        return null
    }
}
