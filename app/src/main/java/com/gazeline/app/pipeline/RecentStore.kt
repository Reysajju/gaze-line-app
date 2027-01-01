package com.gazeline.app.pipeline

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Small persisted list of recently processed videos (name, hash, cached path). */
object RecentStore {
    private const val PREFS = "gaze_recent"
    private const val KEY = "recent"

    data class Entry(val sha: String, val name: String, val path: String, val duration: Double, val time: Long) {
        val video: File get() = File(path)
        val gazeJson: File get() = File(File(path).parentFile?.parentFile, "gaze/$sha.json")
    }

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun list(ctx: Context): List<Entry> {
        val arr = JSONArray(prefs(ctx).getString(KEY, "[]"))
        val out = ArrayList<Entry>()
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            out.add(Entry(o.optString("sha"), o.optString("name"), o.optString("path"), o.optDouble("duration"), o.optLong("when")))
        }
        return out.sortedByDescending { it.time }
    }

    fun add(ctx: Context, sha: String, name: String, path: String, duration: Double) {
        val list = list(ctx).filter { it.sha != sha }.toMutableList()
        list.add(0, Entry(sha, name, path, duration, System.currentTimeMillis()))
        save(ctx, list.take(20))
    }

    fun remove(ctx: Context, sha: String) {
        save(ctx, list(ctx).filter { it.sha != sha })
    }

    private fun save(ctx: Context, list: List<Entry>) {
        val arr = JSONArray()
        list.forEach { e ->
            arr.put(JSONObject().put("sha", e.sha).put("name", e.name).put("path", e.path).put("duration", e.duration).put("when", e.time))
        }
        prefs(ctx).edit().putString(KEY, arr.toString()).apply()
    }
}
