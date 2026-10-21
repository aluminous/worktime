package us.alumino.worktime.map

import android.content.Context
import android.content.SharedPreferences

/**
 * Last map layout, one "x,y" (metres) per BSSID in the `bssid_map` preferences
 * file. Used as the warm start of the next computation so the map evolves
 * instead of flipping or rotating with every new scan.
 */
class LayoutStore(context: Context) {

    private val sp: SharedPreferences =
        context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    fun load(): Map<String, Point> = sp.all.mapNotNull { (bssid, value) ->
        val parts = (value as? String)?.split(',') ?: return@mapNotNull null
        val x = parts.getOrNull(0)?.toDoubleOrNull() ?: return@mapNotNull null
        val y = parts.getOrNull(1)?.toDoubleOrNull() ?: return@mapNotNull null
        bssid to Point(x, y)
    }.toMap()

    /**
     * Replaces the stored layout with [layout]. Isolated BSSIDs are left out: their
     * spot in the row of dots means nothing once they gain a neighbour.
     */
    fun save(graph: CoGraph, layout: MapLayout) {
        val edit = sp.edit().clear()
        for (comp in graph.components) if (comp.size > 1) for (i in comp) {
            edit.putString(graph.nodes[i].bssid, "${layout.x(i)},${layout.y(i)}")
        }
        edit.apply()
    }

    fun clear() = sp.edit().clear().apply()

    private companion object {
        const val FILE = "bssid_map"
    }
}
