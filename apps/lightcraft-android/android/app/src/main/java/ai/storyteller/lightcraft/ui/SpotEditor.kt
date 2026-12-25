package ai.storyteller.lightcraft.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

/** The Remove tool: the photo's spots and the brush that makes them. */
class SpotEditor(private val vm: AppViewModel) {
    internal fun refreshSpots() {
        val ed = vm.editor ?: return
        val e = vm.engine ?: return
        vm.viewModelScope.launch {
            runCatching { e.command { Triple(spots(ed.photoId), selectedSpot(), viewGeometry(ed.photoId)) } }.onSuccess { (sp, sel, g) ->
                ed.spots = sp
                ed.selectedSpot = sel?.toInt()?.takeIf { it < sp.size }
                ed.geometry = g
            }
        }
    }

    /** A spot over [points] (the photo's 0–1): one point a round spot, more a brushed path. */
    fun addSpot(points: List<Pair<Double, Double>>) {
        val ed = vm.editor ?: return
        if (points.isEmpty()) return
        val params = JSONObject()
            .put("mode", ed.removeMode)
            .put("points", JSONArray(points.map { (x, y) -> JSONArray().put(x).put(y) }))
            .put("size", ed.brushSize.toDouble())
            .put("feather", ed.brushFeather.toDouble())
            .put("opacity", ed.brushOpacity.toDouble())
        vm.edit(after = { refreshSpots() }) { it.execute("spot.add", params.toString()) }
    }

    /** Pick spot [index]: the panel's sliders become its settings. */
    fun selectSpot(index: Int) {
        val ed = vm.editor ?: return
        val e = vm.engine ?: return
        ed.selectedSpot = index
        ed.spots.getOrNull(index)?.let {
            ed.brushSize = it.size.toFloat()
            ed.brushFeather = it.feather.toFloat()
            ed.brushOpacity = it.opacity.toFloat()
        }
        vm.viewModelScope.launch { runCatching { e.command { execute("spot.select", JSONObject().put("index", index).toString()) } } }
    }

    /** The picked spot moved by [dx], [dy] (the photo's 0–1); its source goes along (one step). */
    fun moveSpot(dx: Double, dy: Double) = updateSpot(JSONObject().put("move", JSONArray().put(dx).put(dy)))

    /** The picked spot's source moved by [dx], [dy] (one step). */
    fun moveSpotSource(dx: Double, dy: Double) = updateSpot(JSONObject().put("moveSource", JSONArray().put(dx).put(dy)))

    private fun updateSpot(params: JSONObject) {
        val ed = vm.editor ?: return
        val i = ed.selectedSpot ?: return
        vm.edit(after = { refreshSpots() }) { it.execute("spot.update", params.put("index", i).toString()) }
    }

    /** The spot menu's new source: the engine's next-best source for the picked spot (one step). */
    fun newSpotSource() {
        val ed = vm.editor ?: return
        val i = ed.selectedSpot ?: return
        vm.edit(after = { refreshSpots() }) { it.execute("spot.refreshSource", JSONObject().put("index", i).toString()) }
    }

    fun deleteSpot() {
        val ed = vm.editor ?: return
        val i = ed.selectedSpot ?: return
        ed.selectedSpot = null
        vm.edit(after = { refreshSpots() }) { it.execute("spot.delete", JSONObject().put("index", i).toString()) }
    }

    /** Remove, heal or clone: for the picked spot, else for the next ones. */
    fun setRemoveMode(mode: String) {
        val ed = vm.editor ?: return
        val i = ed.selectedSpot
        if (i == null) {
            ed.removeMode = mode
            return
        }
        vm.edit(after = { refreshSpots() }) { it.execute("spot.update", JSONObject().put("index", i).put("mode", mode).toString()) }
    }

    /** The brush's size (of the long edge), feather or opacity while a slider moves. */
    fun setBrush(size: Float? = null, feather: Float? = null, opacity: Float? = null) {
        val ed = vm.editor ?: return
        size?.let { ed.brushSize = it.coerceIn(0.002f, 0.1f) }
        feather?.let { ed.brushFeather = it }
        opacity?.let { ed.brushOpacity = it }
    }

    /** A brush slider let go: the picked spot takes its settings (one step). */
    fun brushDone() {
        val ed = vm.editor ?: return
        val i = ed.selectedSpot ?: return
        val params = JSONObject().put("index", i).put("size", ed.brushSize.toDouble()).put("feather", ed.brushFeather.toDouble()).put("opacity", ed.brushOpacity.toDouble())
        vm.edit(after = { refreshSpots() }) { it.execute("spot.update", params.toString()) }
    }

    /** The undo card's Reset Remove: every spot removed, healed or cloned gone (one step). */
    fun deleteAllSpots() = vm.edit(after = { refreshSpots() }) {
        it.execute("develop.merge", JSONObject().put("settings", JSONObject().put("spots", JSONArray())).put("label", "Reset Remove").toString())
    }
}
