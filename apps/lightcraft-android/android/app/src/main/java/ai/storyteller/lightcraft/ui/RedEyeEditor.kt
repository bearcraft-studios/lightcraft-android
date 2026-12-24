package ai.storyteller.lightcraft.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

/** The Red Eye tool: the photo's eye corrections. */
class RedEyeEditor(private val vm: AppViewModel) {
    /** Read the eyes again; [select] picks one of them (else the picked one stays, if it's still there). */
    internal fun refresh(select: Int? = null) {
        val ed = vm.editor ?: return
        val e = vm.engine ?: return
        vm.viewModelScope.launch {
            runCatching { e.command { redEyes(ed.photoId) to viewGeometry(ed.photoId) } }.onSuccess { (eyes, g) ->
                ed.redEyes = eyes
                ed.selectedRedEye = (select ?: ed.selectedRedEye)?.takeIf { it < eyes.size }
                ed.geometry = g
            }
        }
    }

    /** A new correction around [x], [y] (the photo's 0–1); [radius] (of the long edge) from a drag, else the engine's. */
    fun add(x: Double, y: Double, radius: Double? = null) {
        val ed = vm.editor ?: return
        val params = JSONObject().put("center", JSONArray().put(x).put(y)).put("pet", ed.petEye)
        radius?.let { params.put("rx", it).put("ry", it) }
        var added: Int? = null
        vm.edit(after = { refresh(added) }) { added = JSONObject(it.execute("redeye.add", params.toString())).getInt("index") }
    }

    /** Pick eye [index] (none: null); the Red Eye / Pet Eye tabs follow it. */
    fun select(index: Int?) {
        val ed = vm.editor ?: return
        ed.selectedRedEye = index
        index?.let { ed.redEyes.getOrNull(it) }?.let { ed.petEye = it.pet }
    }

    /** The tabs: the kind of the next corrections. */
    fun setPet(pet: Boolean) {
        val ed = vm.editor ?: return
        ed.petEye = pet
        ed.selectedRedEye = null
    }

    fun delete() {
        val ed = vm.editor ?: return
        val i = ed.selectedRedEye ?: return
        ed.selectedRedEye = null
        vm.edit(after = { refresh() }) { it.execute("redeye.delete", JSONObject().put("index", i).toString()) }
    }

    fun setCatchlight(on: Boolean) {
        val ed = vm.editor ?: return
        val i = ed.selectedRedEye ?: return
        vm.edit(after = { refresh() }) { it.execute("redeye.catchlight", JSONObject().put("index", i).put("on", on).toString()) }
    }

    /** Every correction gone (one step). */
    fun deleteAll() {
        vm.editor?.selectedRedEye = null
        vm.edit(after = { refresh() }) {
            it.execute("develop.merge", JSONObject().put("settings", JSONObject().put("red_eye", JSONArray())).put("label", "Reset Red Eye").toString())
        }
    }
}
