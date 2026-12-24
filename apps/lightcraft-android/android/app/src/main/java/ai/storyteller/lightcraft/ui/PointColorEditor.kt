package ai.storyteller.lightcraft.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.launch
import org.json.JSONObject

/** Color › Point Color: the photo's samples. */
class PointColorEditor(private val vm: AppViewModel) {
    /** Read the samples again; [select] picks one (else the picked one stays, or the first). */
    internal fun refresh(select: Int? = null) {
        val ed = vm.editor ?: return
        val e = vm.engine ?: return
        vm.viewModelScope.launch {
            runCatching { e.command { pointColors(ed.photoId) } }.onSuccess { samples ->
                ed.pointColors = samples
                ed.selectedPointColor = (select ?: ed.selectedPointColor ?: 0).coerceAtMost(samples.lastIndex).takeIf { it >= 0 }
            }
        }
    }

    /** Sample the colour at [x], [y] across and down the view (0–1). */
    fun pick(x: Float, y: Float) {
        val ed = vm.editor ?: return
        ed.picking = null
        var added: Int? = null
        vm.edit(after = { refresh(added) }) { s ->
            val (px, py) = s.viewGeometry(ed.photoId)?.let { g -> Affine.of(g.toPhoto)?.apply(x.toDouble(), y.toDouble()) } ?: (x.toDouble() to y.toDouble())
            added = JSONObject(s.execute("pointColor.pick", JSONObject().put("x", px).put("y", py).toString())).getInt("index")
        }
    }

    fun delete() {
        val ed = vm.editor ?: return
        val i = ed.selectedPointColor ?: return
        vm.edit(after = { refresh() }) { it.execute("pointColor.delete", JSONObject().put("index", i).toString()) }
    }
}
