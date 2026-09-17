package com.patrick.underlay.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * Tiny JSON-in-SharedPreferences store. No database, no extra dependency —
 * persists master gain, per-layer config, and presets across launches so the
 * Quick Settings tile can restore the last-used mix from cold.
 */
class Persistence(context: Context) {

    private val prefs = context.getSharedPreferences("underlay", Context.MODE_PRIVATE)

    private companion object {
        // Bumped when the sound library changed shape (synths -> bundled files),
        // so a stale saved mix is ignored and fresh defaults apply.
        const val MIX_KEY = "mix_v2"
    }

    fun saveMix(masterGain: Float, layers: Map<String, LayerCfg>) {
        val obj = JSONObject()
        obj.put("master", masterGain.toDouble())
        val l = JSONObject()
        for ((id, cfg) in layers) {
            l.put(id, JSONObject().apply {
                put("enabled", cfg.enabled)
                put("gain", cfg.gain.toDouble())
            })
        }
        obj.put("layers", l)
        prefs.edit().putString(MIX_KEY, obj.toString()).apply()
    }

    /** Returns master gain and layer configs, or null if nothing saved yet. */
    fun loadMix(): Pair<Float, Map<String, LayerCfg>>? {
        val s = prefs.getString(MIX_KEY, null) ?: return null
        return try {
            val obj = JSONObject(s)
            val master = obj.optDouble("master", 0.6).toFloat()
            val map = HashMap<String, LayerCfg>()
            val l = obj.optJSONObject("layers") ?: JSONObject()
            for (key in l.keys()) {
                val c = l.getJSONObject(key)
                map[key] = LayerCfg(c.optBoolean("enabled", false), c.optDouble("gain", 0.6).toFloat())
            }
            master to map
        } catch (_: Throwable) {
            null
        }
    }

    fun savePresets(presets: List<Preset>) {
        val arr = JSONArray()
        for (p in presets) {
            val o = JSONObject()
            o.put("name", p.name)
            o.put("master", p.masterGain.toDouble())
            val l = JSONObject()
            for ((id, g) in p.layers) l.put(id, g.toDouble())
            o.put("layers", l)
            arr.put(o)
        }
        prefs.edit().putString("presets", arr.toString()).apply()
    }

    fun loadPresets(): List<Preset> {
        val s = prefs.getString("presets", null) ?: return emptyList()
        return try {
            val arr = JSONArray(s)
            buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    val l = o.optJSONObject("layers") ?: JSONObject()
                    val map = HashMap<String, Float>()
                    for (key in l.keys()) map[key] = l.getDouble(key).toFloat()
                    add(Preset(o.getString("name"), o.optDouble("master", 0.6).toFloat(), map))
                }
            }
        } catch (_: Throwable) {
            emptyList()
        }
    }
}
