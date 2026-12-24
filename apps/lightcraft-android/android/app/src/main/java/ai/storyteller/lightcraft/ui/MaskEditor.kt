package ai.storyteller.lightcraft.ui

import ai.storyteller.lightcraft.core.MaskOverlay
import ai.storyteller.lightcraft.engine.toImageBitmap
import android.content.SharedPreferences
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/** The Masking tool: the photo's masks and their parts, the range picker, and the mask overlay's options. */
class MaskEditor(private val vm: AppViewModel, private val prefs: SharedPreferences) {
    /** The mask the view shows over the photo, as the masking options ask (none outside Masking). */
    internal fun viewMask(ed: EditorState): MaskOverlay? = ed.selectedMask.takeIf { ed.tool == MainTool.MASKING && ed.showMaskOverlay }
        // Color Overlay draws as the reference's does (the engine's `tint`)
        ?.let { MaskOverlay(it, if (maskOverlayMode == "color") "tint" else maskOverlayMode, maskOverlayColor.toUInt(), maskOverlayOpacity.toUByte()) }

    /** Read the photo's masks again ([lastPart]: edit the edited mask's newest part). */
    internal fun refreshMasks(lastPart: Boolean = false) {
        val ed = vm.editor ?: return
        val e = vm.engine ?: return
        vm.viewModelScope.launch {
            runCatching { e.command { Triple(masks(ed.photoId), selectedMask(), viewGeometry(ed.photoId)) to historyDepth() } }.onSuccess { (t, depth) ->
                val (ms, sel, g) = t
                ed.maskingEdited = ed.maskingMark.let { it != null && it != depth }
                ed.masks = ms
                ed.selectedMask = sel?.takeIf { s -> ms.any { it.id == s } } ?: ms.firstOrNull()?.id
                ed.geometry = g
                if (ms.isEmpty() && ed.maskSection != null) ed.maskSection = null
                val parts = ms.firstOrNull { it.id == ed.selectedMask }?.components?.size ?: 0
                ed.maskPart = when {
                    lastPart -> (parts - 1).coerceAtLeast(0)
                    // the mask itself stays edited
                    ed.maskPart < 0 -> -1
                    else -> ed.maskPart.coerceIn(0, (parts - 1).coerceAtLeast(0))
                }
                refreshMaskThumbs(ed)
            }
        }
    }

    private var maskThumbRound = 0
    private val MASK_THUMB_EDGE = 104

    /** Render the masks' pictures again (the latest call's only), as the reference's column shows them. */
    private fun refreshMaskThumbs(ed: EditorState) {
        val e = vm.engine ?: return
        val round = ++maskThumbRound
        val ids = ed.masks.map { it.id }
        vm.viewModelScope.launch {
            val thumbs = withContext(e.looks) {
                ids.mapNotNull { id ->
                    if (round != maskThumbRound) return@withContext null
                    runCatching { e.session.renderMaskThumbnail(ed.photoId, id, MASK_THUMB_EDGE.toUInt()).toImageBitmap() }.getOrNull()?.let { id to it }
                }
            } ?: return@launch
            if (round == maskThumbRound && vm.editor === ed) ed.maskThumbs = thumbs.toMap()
        }
    }

    /** Masking's round button: no masks yet, create one; else the photo's masks. */
    fun openMaskPicker() {
        val ed = vm.editor ?: return
        ed.maskPicker = if (ed.masks.isEmpty()) "new" else "list"
    }

    /** A section of Masking's row: the edited mask's sliders of it (again: closed); no mask yet, create one. */
    fun selectMaskSection(section: String) {
        val ed = vm.editor ?: return
        if (ed.selectedMask == null) {
            ed.maskPicker = "new"
            return
        }
        ed.maskSection = if (ed.maskSection == section) null else section
    }

    /** Edit mask [id] itself (its picture in the column; its parts are picked under it). */
    fun selectMask(id: UInt) {
        val ed = vm.editor ?: return
        val e = vm.engine ?: return
        ed.selectedMask = id
        ed.maskPart = -1
        vm.viewModelScope.launch {
            runCatching { e.command { execute("mask.select", JSONObject().put("id", id.toLong()).toString()) } }
            if (ed.showMaskOverlay) vm.renderer.requestView()
        }
    }

    /** A shape of [kind] placed in the middle of the view (radial and linear; the others are painted or picked on the photo). */
    private fun shapeParams(ed: EditorState, kind: String): JSONObject {
        val toPhoto = ed.geometry?.let { Affine.of(it.toPhoto) }
        fun at(u: Double, v: Double): org.json.JSONArray {
            val (x, y) = toPhoto?.apply(u, v) ?: (u to v)
            return org.json.JSONArray().put(x).put(y)
        }
        val params = JSONObject().put("kind", kind)
        when (kind) {
            "radial" -> params.put("center", at(0.5, 0.5)).put("rx", 0.2).put("ry", 0.15)
            "linear" -> params.put("start", at(0.5, 0.25)).put("end", at(0.5, 0.6))
        }
        return params
    }

    /** A new mask of [kind] (brush, linear, radial, placed in the middle of the view; a colour or luminance range, picked next). */
    fun addMask(kind: String) {
        val ed = vm.editor ?: return
        if (kind == "colorRange" || kind == "luminanceRange") return startRangeMask(kind, null)
        val params = shapeParams(ed, kind)
        ed.maskPicker = null
        ed.maskPart = 0
        vm.edit(after = {
            refreshMasks()
            showNewMask(ed)
        }) { it.execute("mask.add", params.toString()) }
    }

    /** A part of [kind] added to the edited mask ([op] `add`) or taken from it (`subtract`); then it's the part edited. */
    fun addMaskPart(op: String, kind: String) {
        val ed = vm.editor ?: return
        val mask = ed.selectedMask ?: return
        if (kind == "colorRange" || kind == "luminanceRange") return startRangeMask(kind, op)
        val params = shapeParams(ed, kind).put("id", mask.toLong()).put("op", op)
        ed.maskPicker = null
        vm.edit(after = {
            refreshMasks(lastPart = true)
            showNewMask(ed)
        }) { it.execute("mask.addComponent", params.toString()) }
    }

    /**
     * A new colour or luminance range mask ([op] null) or part (`add`, `subtract`), then its picker,
     * as the reference's: the part and what's picked for it are one step, the picker's Cancel takes
     * them back.
     */
    private fun startRangeMask(kind: String, op: String?) {
        val ed = vm.editor ?: return
        val e = vm.engine ?: return
        val params = JSONObject().put("kind", kind)
        // a luminance range starts as the whole scale (0 / 0 to 100 / 100), ranked: by rank in the
        // photo's own luminance (both as the reference's)
        if (kind == "luminanceRange") params.put("lo", 0.0).put("hi", 1.0).put("loFeather", 0.0).put("hiFeather", 0.0).put("ranked", true)
        // a colour range selects by hue first (lightness counting little), as the reference's
        if (kind == "colorRange") params.put("hueFirst", true)
        if (op != null) params.put("id", (ed.selectedMask ?: return).toLong()).put("op", op)
        ed.maskPicker = null
        vm.viewModelScope.launch {
            runCatching {
                e.command {
                    val mark = historyDepth()
                    beginAdjustment(kindHistoryLabel(kind))
                    execute(if (op == null) "mask.add" else "mask.addComponent", params.toString())
                    Triple(mark, masks(ed.photoId), selectedMask() to viewGeometry(ed.photoId))
                }
            }.onSuccess { (mark, ms, sg) ->
                ed.masks = ms
                ed.geometry = sg.second
                val m = ms.firstOrNull { it.id == sg.first } ?: return@onSuccess
                val part = m.components.size - 1
                ed.selectedMask = m.id
                ed.maskPart = part
                // in the mode last used, as the reference's
                ed.rangePicker = RangePicker(kind, m.id, part, creating = true, mode = pickerMode, ring = null, area = null).also { it.mark = mark }
                vm.renderer.requestView()
            }.onFailure { vm.say(it.message) }
        }
    }

    /** The edited part's Pick: its picker again, at the point or over the area it last picked; Cancel puts it back as it was. */
    fun repickPart() {
        val ed = vm.editor ?: return
        val e = vm.engine ?: return
        val mask = ed.masks.firstOrNull { it.id == ed.selectedMask } ?: return
        val i = ed.maskPart
        val part = mask.components.getOrNull(i)?.takeIf { it.kind == "colorRange" || it.kind == "luminanceRange" } ?: return
        val picked = runCatching { JSONObject(part.shape).optJSONArray("picked") }.getOrNull()
        val pts = (0 until (picked?.length() ?: 0)).mapNotNull { k -> picked?.optJSONObject(k)?.let { it.optDouble("x") to it.optDouble("y") } }
        val area = pts.takeIf { it.size == 2 }?.let { listOf(it[0].first, it[0].second, it[1].first, it[1].second) }
        // an area's ring (should the mode change) is in its middle
        val ring = area?.let { ((it[0] + it[2]) / 2) to ((it[1] + it[3]) / 2) } ?: pts.firstOrNull()
        val picker = RangePicker(part.kind, mask.id, i, creating = false, mode = if (area != null) "area" else "point", ring = ring, area = area)
        ed.rangePicker = picker
        ed.maskSection = null
        vm.viewModelScope.launch {
            runCatching {
                e.command {
                    val mark = historyDepth()
                    beginAdjustment(kindHistoryLabel(part.kind))
                    mark
                }
            }.onSuccess { picker.mark = it }
        }
        showNewMask(ed)
    }

    /** The range picker's Mode last chosen (`point` or `area`): a new picker opens in it, as the reference's. */
    private var pickerMode = prefs.getString("pickerMode", "point") ?: "point"

    /** The picker's Mode: the ring (`point`) or an area (`area`); kept for the next picker. */
    fun setPickerMode(mode: String) {
        val p = vm.editor?.rangePicker ?: return
        p.mode = mode
        pickerMode = mode
        prefs.edit().putString("pickerMode", mode).apply()
    }

    private var pickBusy = false
    private var pickPending: JSONObject? = null

    /** The ring moved to [x], [y] of the photo: it samples there (the latest place only while one is under way). */
    fun pickAt(x: Double, y: Double) {
        val p = vm.editor?.rangePicker ?: return
        p.ring = x to y
        samplePicked(JSONObject().put("x", x).put("y", y))
    }

    /** An area dragged on the photo, corners [x0], [y0] and [x1], [y1]: it samples its colours (or lightnesses). */
    fun pickArea(x0: Double, y0: Double, x1: Double, y1: Double) {
        val p = vm.editor?.rangePicker ?: return
        p.area = listOf(x0, y0, x1, y1)
        p.ring = ((x0 + x1) / 2) to ((y0 + y1) / 2)
        samplePicked(JSONObject().put("x0", x0).put("y0", y0).put("x1", x1).put("y1", y1))
    }

    private fun samplePicked(at: JSONObject) {
        val ed = vm.editor ?: return
        val e = vm.engine ?: return
        val p = ed.rangePicker ?: return
        if (pickBusy) {
            pickPending = at
            return
        }
        pickBusy = true
        val params = JSONObject(at.toString()).put("id", p.mask.toLong()).put("component", p.part)
        val command = if (p.color) "mask.sampleColor" else "mask.sampleLuminance"
        vm.viewModelScope.launch {
            val r = runCatching { e.command { execute(command, params.toString()); masks(ed.photoId) } }
            pickBusy = false
            r.onSuccess { ms ->
                if (ed.rangePicker !== p) return@onSuccess
                ed.masks = ms
                ed.liveStops = null
                p.sampled = true
                // the mask shows as it's picked, as the reference's
                if (!ed.showMaskOverlay) ed.showMaskOverlay = true
                vm.renderer.requestView(draft = true)
            }
            pickPending?.let {
                pickPending = null
                samplePicked(it)
            }
        }
    }

    /** The ring let go: the photo at its full size. */
    fun pickDone() = vm.renderer.requestView()

    /** The picker's Refine (`refine`) moving. */
    fun pickerShapeValue(key: String, value: Double) {
        val ed = vm.editor ?: return
        val p = ed.rangePicker ?: return
        val mask = ed.masks.firstOrNull { it.id == p.mask } ?: return
        ed.liveShape = ed.liveShape + (key to value)
        val shape = partShape(mask, p.part).put(key, value)
        sendPickerShape(p, shape)
    }

    /** The picker's luminance range moving: its four lightnesses. */
    fun pickerStops(stops: List<Double>) {
        val ed = vm.editor ?: return
        val p = ed.rangePicker ?: return
        val mask = ed.masks.firstOrNull { it.id == p.mask } ?: return
        ed.liveStops = stops
        sendPickerShape(p, luminanceShape(partShape(mask, p.part), stops))
    }

    private fun sendPickerShape(p: RangePicker, shape: JSONObject) {
        val ed = vm.editor ?: return
        val e = vm.engine ?: return
        val params = JSONObject().put("id", p.mask.toLong()).put("component", p.part).put("shape", shape).toString()
        vm.viewModelScope.launch {
            runCatching { e.command { execute("mask.update", params); masks(ed.photoId) } }.onSuccess { ms ->
                if (ed.rangePicker === p) ed.masks = ms
                vm.renderer.requestView(draft = true)
            }
        }
    }

    /** A picker's slider let go: the photo at its full size, the values the engine's. */
    fun pickerSliderDone() {
        val ed = vm.editor ?: return
        ed.liveShape = emptyMap()
        ed.liveStops = null
        vm.renderer.requestView()
    }

    /** The picker's Apply: what was picked is one step; the part stays edited (the masks' pictures follow). */
    fun applyRangePicker() {
        val ed = vm.editor ?: return
        val e = vm.engine ?: return
        val p = ed.rangePicker?.takeIf { it.sampled } ?: return
        ed.rangePicker = null
        ed.liveShape = emptyMap()
        ed.liveStops = null
        ed.maskPart = p.part
        vm.viewModelScope.launch {
            runCatching { e.command { endAdjustment(); snapshot(ed.photoId) } }.onSuccess { ed.update(it) }
            refreshMasks()
            vm.renderer.requestView()
        }
    }

    /** The picker's Cancel: a part it made goes (its mask too, if it was the first), one picked again is put back. */
    fun cancelRangePicker() {
        val ed = vm.editor ?: return
        val p = ed.rangePicker ?: return
        ed.rangePicker = null
        ed.liveShape = emptyMap()
        ed.liveStops = null
        val mark = p.mark
        if (p.creating) ed.maskPart = (p.part - 1).coerceAtLeast(0)
        vm.edit(after = { refreshMasks() }) { if (mark != null) it.discardTo(mark) else it.endAdjustment() }
    }

    /** Edit part [i] of the edited mask (its handles on the photo, its tools on the bar). */
    fun selectMaskPart(i: Int) {
        val ed = vm.editor ?: return
        ed.maskPart = i
    }

    /** A part's `invert`, `hide` (again: show) or `delete` (the last one takes its mask with it): one step. */
    fun partCommand(i: Int, action: String) {
        val ed = vm.editor ?: return
        val mask = ed.selectedMask ?: return
        if (action == "delete") ed.maskPart = (i - 1).coerceAtLeast(0)
        val params = JSONObject().put("id", mask.toLong()).put("component", i).put("action", action)
        vm.edit(after = { refreshMasks() }) { it.execute("mask.component", params.toString()) }
    }

    /** Part [i]'s copy, named [name], just above it (the newer) and edited next. */
    fun duplicatePart(i: Int, name: String) {
        val ed = vm.editor ?: return
        val mask = ed.selectedMask ?: return
        val params = JSONObject().put("id", mask.toLong()).put("component", i).put("action", "duplicate").put("name", name)
        ed.maskPart = i + 1
        vm.edit(after = { refreshMasks() }) { it.execute("mask.component", params.toString()) }
    }

    /** Part [i] adding to its mask or subtracting from it ([op] `add`, `subtract`). */
    fun partOp(i: Int, op: String) {
        val ed = vm.editor ?: return
        val mask = ed.selectedMask ?: return
        val params = JSONObject().put("id", mask.toLong()).put("component", i).put("action", "op").put("op", op)
        vm.edit(after = { refreshMasks() }) { it.execute("mask.component", params.toString()) }
    }

    /** Part [i]'s new name (a blank one is ignored). */
    fun renamePart(i: Int, name: String) {
        val ed = vm.editor ?: return
        val mask = ed.selectedMask ?: return
        if (name.isBlank()) return
        val params = JSONObject().put("id", mask.toLong()).put("component", i).put("action", "rename").put("name", name.trim())
        vm.edit(after = { refreshMasks() }) { it.execute("mask.component", params.toString()) }
    }

    /** Masking's Cancel (its mode's X): with changes since it opened, asks first, as the reference's; else it just closes. */
    fun cancelMasking() {
        val ed = vm.editor ?: return
        val e = vm.engine ?: return
        val mark = ed.maskingMark ?: return closeMasking(ed)
        vm.viewModelScope.launch {
            runCatching { e.command { historyDepth() } }.onSuccess { depth ->
                ed.discardMasking = depth != mark
                if (depth == mark) closeMasking(ed)
            }
        }
    }

    /** The discard question's Discard changes: every step since Masking opened, taken back for good, and Masking closed. */
    fun discardMaskingChanges() {
        val ed = vm.editor ?: return
        ed.discardMasking = false
        val mark = ed.maskingMark
        closeMasking(ed)
        if (mark != null) vm.edit(after = vm::refreshToolState) { s -> s.discardTo(mark) }
    }

    /** Masking's Apply (its mode's ✓): its changes kept, Masking closed. */
    fun applyMasking() {
        val ed = vm.editor ?: return
        closeMasking(ed)
    }

    private fun closeMasking(ed: EditorState) {
        if (ed.tool != MainTool.MASKING) return
        ed.maskingEdited = false
        ed.rangePicker = null
        ed.maskPicker = null
        ed.maskSection = null
        ed.maskingMark = null
        ed.tool = null
        vm.renderer.requestView()
    }

    /** A command on the edited mask (`mask.invert`, `mask.duplicate`, `mask.delete`). */
    fun maskCommand(id: String) {
        val ed = vm.editor ?: return
        val mask = ed.selectedMask ?: return
        if (id == "mask.delete") {
            ed.selectedMask = null
            ed.maskSection = null
        }
        vm.edit(after = { refreshMasks() }) { it.execute(id, JSONObject().put("id", mask.toLong()).toString()) }
    }

    /** The edited mask's new name (its menu's Rename); a blank one is ignored. */
    fun renameMask(name: String) {
        val ed = vm.editor ?: return
        val mask = ed.selectedMask ?: return
        if (name.isBlank()) return
        vm.edit(after = { refreshMasks() }) { it.execute("mask.rename", JSONObject().put("id", mask.toLong()).put("name", name.trim()).toString()) }
    }

    /** The edited mask's effect hidden, or shown again (its menu's Hide and Show). */
    fun toggleMaskVisible() = maskCommand("mask.visible")

    /** A copy of the edited mask that selects the rest of the photo, edited next (its menu's Duplicate and invert). */
    fun duplicateInvertedMask() {
        val ed = vm.editor ?: return
        val mask = ed.selectedMask ?: return
        vm.edit(after = { refreshMasks() }) { it.execute("mask.duplicate", JSONObject().put("id", mask.toLong()).put("invert", true).toString()) }
    }

    private fun beginMaskChange() {
        val ed = vm.editor ?: return
        val e = vm.engine ?: return
        if (ed.adjusting == "mask") return
        ed.adjusting = "mask"
        vm.viewModelScope.launch { runCatching { e.command { beginAdjustment("Mask") } } }
    }

    private fun endMaskChange(after: () -> Unit) {
        val ed = vm.editor ?: return
        val e = vm.engine ?: return
        if (ed.adjusting != "mask") return after()
        ed.adjusting = null
        vm.viewModelScope.launch {
            runCatching { e.command { endAdjustment(); snapshot(ed.photoId) } }.onSuccess { ed.update(it) }
            refreshMasks()
            after()
            vm.renderer.requestView()
        }
    }

    /** A local slider moving: [key] of the edited mask (`exposure`…) to [value]. */
    fun setLocal(key: String, value: Double) {
        val ed = vm.editor ?: return
        val e = vm.engine ?: return
        val mask = ed.selectedMask ?: return
        ed.liveLocal = ed.liveLocal + (key to value)
        // the overlay goes as an adjustment begins, unless it's shown always (the reference's)
        if (ed.showMaskOverlay && !maskOverlayAlways) ed.showMaskOverlay = false
        beginMaskChange()
        val params = JSONObject().put("id", mask.toLong()).put("values", JSONObject().put(key, value)).toString()
        vm.viewModelScope.launch {
            runCatching { e.command { execute("mask.adjust", params) } }.onSuccess { vm.renderer.requestView(draft = true) }
        }
    }

    fun localDone() = endMaskChange { vm.editor?.liveLocal = emptyMap() }

    /** The edited mask's shape with [key] (`feather`, `refine`, `lo`, `hi`) at [value]. */
    fun setShapeValue(key: String, value: Double) {
        val ed = vm.editor ?: return
        val mask = ed.masks.firstOrNull { it.id == ed.selectedMask } ?: return
        ed.liveShape = ed.liveShape + (key to value)
        val shape = partShape(mask, ed.maskPart)
        ed.liveShape.forEach { (k, v) -> shape.put(k, v) }
        beginMaskChange()
        sendShape(shape)
    }

    fun shapeDone() = endMaskChange { vm.editor?.liveShape = emptyMap() }

    fun beginShapeDrag() = beginMaskChange()

    /** A radial's or linear's handle moving: the whole new shape. */
    fun dragShape(shape: JSONObject) {
        val ed = vm.editor ?: return
        ed.liveShapeJson = shape.toString()
        sendShape(shape)
    }

    fun endShapeDrag() = endMaskChange { vm.editor?.liveShapeJson = null }

    private fun sendShape(shape: JSONObject) {
        val ed = vm.editor ?: return
        val e = vm.engine ?: return
        val mask = ed.selectedMask ?: return
        val params = JSONObject().put("id", mask.toLong()).put("component", ed.maskPart).put("shape", shape).toString()
        vm.viewModelScope.launch {
            runCatching { e.command { execute("mask.update", params) } }.onSuccess { vm.renderer.requestView(draft = true) }
        }
    }

    /** A brush stroke over [points] (the photo's 0–1): painting into the mask, or erasing. */
    fun brushStroke(points: List<Pair<Double, Double>>) {
        val ed = vm.editor ?: return
        val mask = ed.selectedMask ?: return
        if (points.isEmpty()) return
        val params = JSONObject()
            .put("id", mask.toLong())
            .put("points", org.json.JSONArray(points.map { (x, y) -> org.json.JSONArray().put(x).put(y) }))
            .put("size", ed.maskBrushSize.toDouble())
            .put("feather", ed.maskBrushFeather.toDouble())
            .put("flow", ed.maskBrushFlow.toDouble())
            .put("erase", ed.maskErase)
            // painted as the reference's brush: the feather spreads past the radius, flow builds up
            .put("spread", true)
        vm.edit(after = { refreshMasks() }) { it.execute("mask.brushStroke", params.toString()) }
    }

    /**
     * The masking options, as the reference's, kept between launches: the mask overlay shown always
     * (else it shows for a new mask and goes as an adjustment begins), its mode (`color`, `colorOnBw`,
     * `imageOnBw`, `imageOnBlack`, `imageOnWhite`, `whiteOnBlack`), colour (`0xRRGGBB`) and opacity
     * (0..100); and the tool overlay (a shape's lines and handles) shown always, else while a finger is
     * on the photo.
     */
    var maskOverlayAlways by mutableStateOf(prefs.getBoolean("maskOverlayAlways", false))
        private set
    var maskOverlayMode by mutableStateOf(prefs.getString("maskOverlayMode", "color") ?: "color")
        private set
    var maskOverlayColor by mutableStateOf(prefs.getInt("maskOverlayColor", 0xFF0000))
        private set
    var maskOverlayOpacity by mutableStateOf(prefs.getInt("maskOverlayOpacity", 50))
        private set
    var toolOverlayAlways by mutableStateOf(prefs.getBoolean("toolOverlayAlways", true))
        private set

    fun setMaskOptions(
        always: Boolean = maskOverlayAlways,
        mode: String = maskOverlayMode,
        color: Int = maskOverlayColor,
        opacity: Int = maskOverlayOpacity,
        tools: Boolean = toolOverlayAlways,
    ) {
        maskOverlayAlways = always
        maskOverlayMode = mode
        maskOverlayColor = color
        maskOverlayOpacity = opacity.coerceIn(0, 100)
        toolOverlayAlways = tools
        prefs.edit().putBoolean("maskOverlayAlways", always).putString("maskOverlayMode", mode).putInt("maskOverlayColor", color)
            .putInt("maskOverlayOpacity", maskOverlayOpacity).putBoolean("toolOverlayAlways", tools).apply()
        val ed = vm.editor ?: return
        // shown always: on now; a change of look shows itself
        if (always) ed.showMaskOverlay = true
        if (ed.showMaskOverlay) vm.renderer.requestView()
    }

    /** The mask overlay for a new mask or part (the reference's), unless it's hidden for good by the toggle. */
    private fun showNewMask(ed: EditorState) {
        if (!ed.showMaskOverlay) {
            ed.showMaskOverlay = true
            vm.renderer.requestView()
        }
    }

    /** The mask tinted over the photo, or not. */
    fun toggleMaskOverlay() {
        val ed = vm.editor ?: return
        ed.showMaskOverlay = !ed.showMaskOverlay
        vm.renderer.requestView()
    }

    /** The undo card's Reset Masking: every mask gone (one step). */
    fun deleteAllMasks() = vm.edit(after = { refreshMasks() }) { it.execute("mask.deleteAll", "{}") }
}
