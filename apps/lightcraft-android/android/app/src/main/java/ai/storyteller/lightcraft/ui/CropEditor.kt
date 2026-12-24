package ai.storyteller.lightcraft.ui

import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

/** The Crop tool: the crop's frame, aspects and turns, and Guided Upright's guides. */
class CropEditor(private val vm: AppViewModel) {
    /** Crop's tab: Aspect (the frame over the whole photo) or Geometry (the photo alone, as the reference's). */
    fun setCropTab(tab: String) {
        val ed = vm.editor ?: return
        if (ed.cropTab == tab) return
        ed.cropTab = tab
        vm.renderer.requestView()
    }

    internal fun refreshCrop() {
        val ed = vm.editor ?: return
        val e = vm.engine ?: return
        vm.viewModelScope.launch { runCatching { e.command { cropFrame(ed.photoId) } }.onSuccess { ed.crop = it } }
    }

    /** Crop › Geometry's switch: crop the corners an Upright or transform leaves blank (one step Cancel takes back). */
    fun setConstrainCrop(on: Boolean) =
        cropCommand("develop.merge", JSONObject().put("settings", JSONObject().put("geometry", JSONObject().put("constrain_crop", on))).put("label", "Constrain Crop"))

    /** Read Guided Upright's guides again (after a change, on opening Geometry). */
    fun refreshGuides() {
        val ed = vm.editor ?: return
        val e = vm.engine ?: return
        vm.viewModelScope.launch { runCatching { e.command { uprightGuides(ed.photoId) } }.onSuccess { if (vm.editor === ed) ed.guides = it } }
    }

    /** Guided Upright: the mode, which shows the photo without its crop to draw on (or back off). */
    fun setGuided(on: Boolean) {
        val mode = JSONObject().put("mode", if (on) "guided" else "off").toString()
        vm.edit(after = {
            refreshCrop()
            refreshGuides()
        }) { it.execute("geometry.upright", mode) }
    }

    /** A guide drawn on the crop view from [a] to [b] (normalized): the fifth drops the oldest (one step). */
    fun addGuide(a: Pair<Double, Double>, b: Pair<Double, Double>) {
        val ed = vm.editor ?: return
        val e = vm.engine ?: return
        vm.viewModelScope.launch {
            val ends = runCatching { e.command { guidePoint(ed.photoId, a.first, a.second) to guidePoint(ed.photoId, b.first, b.second) } }.getOrNull() ?: return@launch
            val (p, q) = ends
            if (p.size != 2 || q.size != 2) return@launch
            val guide = JSONArray().put(JSONArray().put(p[0]).put(p[1]).put(q[0]).put(q[1]))
            val params = JSONObject().put("guides", guide).put("add", true).toString()
            vm.edit(after = {
                refreshCrop()
                refreshGuides()
            }) { it.execute("geometry.guides", params) }
        }
    }

    /** Guided Upright's Clear: no guides (one step). */
    fun clearGuides() {
        val params = JSONObject().put("guides", JSONArray()).toString()
        vm.edit(after = {
            refreshCrop()
            refreshGuides()
        }) { it.execute("geometry.guides", params) }
    }

    /** Leave Crop keeping what it did, back to the tool open before it. */
    fun applyCrop() {
        val ed = vm.editor ?: return
        leaveCrop(ed)
        ed.modeMark = null
        vm.renderer.requestView()
    }

    /** Leave Crop taking back everything done in it, back to the tool open before it. */
    fun cancelCrop() {
        val ed = vm.editor ?: return
        leaveCrop(ed)
        // taken back for good: Redo doesn't bring a cancelled crop back
        vm.discardMode(ed)
    }

    private fun leaveCrop(ed: EditorState) {
        ed.tool = ed.toolBeforeCrop
        ed.toolBeforeCrop = null
        ed.crop = null
        ed.pendingCrop = null
        when (ed.tool) {
            MainTool.MASKING -> vm.masking.refreshMasks()
            MainTool.REMOVE -> vm.spots.refreshSpots()
            MainTool.RED_EYE -> vm.redEye.refresh()
            else -> {}
        }
    }

    /** A crop command (`crop.reset`, `photo.rotateLeft`…) on the photo: one step Cancel can take back. */
    fun cropCommand(id: String, params: JSONObject = JSONObject(), photo: Boolean = false) {
        val ed = vm.editor ?: return
        if (photo) params.put("ids", JSONArray().put(ed.photoId.toLong()))
        // a turn, flip or Upright changes the picture under the frame: the new frame waits for it
        if (!photo && id != "geometry.upright") {
            vm.edit(after = { refreshCrop() }) { it.execute(id, params.toString()) }
            return
        }
        val e = vm.engine ?: return
        vm.viewModelScope.launch {
            runCatching { e.command { execute(id, params.toString()); snapshot(ed.photoId) to cropFrame(ed.photoId) } }
                .onSuccess { (snap, frame) ->
                    ed.update(snap)
                    vm.renderer.requestView()
                    if (ed.tool == MainTool.CROP) {
                        ed.pendingCrop = frame
                        ed.pendingCropSeq = vm.renderer.requestSeq
                    }
                }
                .onFailure { vm.say(it.message) }
        }
    }

    /** The waiting crop frame, once the render it waits for (request [seq] or later) is in. */
    internal fun takePendingCrop(ed: EditorState, seq: Long) {
        val frame = ed.pendingCrop ?: return
        if (seq < ed.pendingCropSeq) return
        ed.pendingCrop = null
        if (ed.tool == MainTool.CROP) ed.crop = frame
    }

    /** [level]: straighten back to 0° too (the Original tile, as the reference's). */
    fun setCropAspect(aspect: String, level: Boolean = false) {
        vm.editor?.cropFormat = null
        cropCommand("crop.aspect", JSONObject().put("aspect", aspect).put("level", level))
    }

    /** A social format's shape, the way round it has (a story is upright on any photo). */
    fun setCropFormat(format: CropFormat) {
        vm.editor?.cropFormat = format.id
        cropCommand("crop.aspect", JSONObject().put("aspect", JSONArray().put(format.w).put(format.h)).put("asGiven", true))
    }

    /** A finger takes a crop handle: what it does until it lifts is one step. */
    fun beginCropDrag() {
        val ed = vm.editor ?: return
        val e = vm.engine ?: return
        ed.adjusting = "crop"
        vm.viewModelScope.launch { runCatching { e.command { beginAdjustment("Crop") } } }
    }

    /** The crop while a handle moves ([rect]: `x0, y0, x1, y1` in the straightened frame). */
    fun dragCrop(rect: DoubleArray) {
        val e = vm.engine ?: return
        val params = JSONObject().put("rect", JSONArray(rect.toList())).toString()
        vm.viewModelScope.launch { runCatching { e.command { execute("crop.set", params) } } }
    }

    fun endCropDrag() {
        val ed = vm.editor ?: return
        val e = vm.engine ?: return
        ed.adjusting = null
        vm.viewModelScope.launch {
            runCatching { e.command { endAdjustment(); snapshot(ed.photoId) to cropFrame(ed.photoId) } }.onSuccess { (snap, frame) ->
                ed.update(snap)
                ed.crop = frame
            }
        }
    }
}
