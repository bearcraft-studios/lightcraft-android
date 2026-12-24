package ai.storyteller.lightcraft.ui

import ai.storyteller.lightcraft.R
import ai.storyteller.lightcraft.core.CropFrame
import ai.storyteller.lightcraft.core.DevelopControl
import ai.storyteller.lightcraft.core.DevelopState
import ai.storyteller.lightcraft.core.EditHistory
import ai.storyteller.lightcraft.core.ImageHistogram
import ai.storyteller.lightcraft.core.MaskInfo
import ai.storyteller.lightcraft.core.MobileSession
import ai.storyteller.lightcraft.core.PhotoInfo
import ai.storyteller.lightcraft.core.PointColorInfo
import ai.storyteller.lightcraft.core.PresetInfo
import ai.storyteller.lightcraft.core.RedEyeInfo
import ai.storyteller.lightcraft.core.SpotInfo
import ai.storyteller.lightcraft.core.ToneCurveInfo
import ai.storyteller.lightcraft.core.ViewGeometry
import ai.storyteller.lightcraft.engine.DevicePhoto
import androidx.annotation.StringRes
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize

/** A snackbar message, with an optional action. */
class UiMessage(val text: String, val actionLabel: String? = null, val action: (() -> Unit)? = null)

/**
 * The editor's main tools along the bottom, the reference app's row. Labelled, a tool is as wide as
 * the reference's (its label and 17.5 dp, at least 53.5 dp), so they land on its bounds.
 */
enum class MainTool(@StringRes val label: Int, val icon: Glyph, val labelledWidth: Float = 53.5f) {
    ACTIONS(R.string.tool_actions, MdIcon.AutoFixHigh),
    PRESETS(R.string.tool_presets, LcIcon.ToolPresets),
    CROP(R.string.tool_crop, MdIcon.CropRotate),
    EDIT(R.string.tool_edit, LcIcon.Sliders),
    MASKING(R.string.tool_masking, LcIcon.ToolMasking, 55.9f),
    REMOVE(R.string.tool_remove, LcIcon.ToolRemove, 55.4f),
    RED_EYE(R.string.tool_red_eye, MdIcon.Visibility, 55.4f),
}

/**
 * Actions' row, where Edit's sections go: one-tap edits. The reference's others (enhance, subject,
 * background) need AI models the phone doesn't have; rating is More › Info and rating, as there.
 */
enum class QuickAction(@StringRes val label: Int, val icon: Glyph, val width: Float = 53.5f) {
    AUTO(R.string.action_auto, LcIcon.SectionAuto),
    FIX_ANGLE(R.string.action_fix_angle, LcIcon.AngleGrid, 57.4f),
}

/** Edit's sections, the row above the tools when Edit is open. */
enum class EditSection(@StringRes val label: Int, val icon: Glyph, val sections: List<String>) {
    AUTO(R.string.section_auto, LcIcon.SectionAuto, emptyList()),
    LIGHT(R.string.section_light, MdIcon.LightMode, listOf("light", "curve")),
    COLOR(R.string.section_color, MdIcon.Thermostat, listOf("color", "mixer", "bwMix", "grading")),
    EFFECTS(R.string.section_effects, LcIcon.SectionEffects, listOf("effects", "vignette", "grain")),
    DETAIL(R.string.section_detail, LcIcon.SectionDetail, listOf("detail")),
    OPTICS(R.string.section_optics, LcIcon.SectionOptics, listOf("optics")),
    PROFILES(R.string.section_profiles, MdIcon.AutoAwesomeMotion, listOf("profile")),
}

/** A photo opened from the phone's gallery: which, and whether this visit added its copy to the library. */
class DeviceOrigin(val photo: DevicePhoto, val added: Boolean)

/** The editor, for the photo being edited ([device]: opened from the Device tab). */
@Stable
class EditorState(val photoId: ULong, info: PhotoInfo, val device: DeviceOrigin? = null) {
    var info by mutableStateOf(info)
    var controls by mutableStateOf<List<DevelopControl>>(emptyList())
    var state by mutableStateOf<DevelopState?>(null)

    /** The open main tool (none: just the photo and the tool row). */
    var tool by mutableStateOf<MainTool?>(null)

    /** Actions' open panel (Rate's), if any. */
    var action by mutableStateOf<QuickAction?>(null)

    /** Edit's open section (none: just its row of sections). */
    var section by mutableStateOf<EditSection?>(null)

    /** Profiles is a mode with Cancel and Apply: the profile it started from, to go back to. */
    var profileFrom by mutableStateOf<String?>(null)

    /** A panel's sub-panel: `curve` (Light), `mix`, `point` and `grading` (Color). */
    var sub by mutableStateOf<String?>(null)
    var detailTab by mutableStateOf("sharpening")

    /** Light › Curve: the channel shown (`parametric`, `master`, `red`, `green`, `blue`), the curves, the points while a finger moves one. */
    var curveChannel by mutableStateOf("master")
    var curve by mutableStateOf<ToneCurveInfo?>(null)
    var liveCurve by mutableStateOf<List<Pair<Double, Double>>?>(null)
    var effectsTab by mutableStateOf("effects")

    /** The eyedropper is armed: the next tap on the photo picks a neutral spot (`wb`) or a Point Color sample (`point`). */
    var picking by mutableStateOf<String?>(null)

    /** Color › Point Color: the samples and the one picked. */
    var pointColors by mutableStateOf<List<PointColorInfo>>(emptyList())
    var selectedPointColor by mutableStateOf<Int?>(null)

    /** Targeted adjustment is on: a vertical drag on the photo moves `curve` (Light › Curve) or the mixer's `hue`, `sat` or `lum` (Color › Mix) there. */
    var targeting by mutableStateOf<String?>(null)

    /** Crop mode: the crop as the engine has it and the panel's tab. */
    var crop by mutableStateOf<CropFrame?>(null)
    var cropTab by mutableStateOf("aspect")

    /**
     * A crop frame waiting for its picture: after a turn, flip or Upright the frame takes the view
     * render asked for at [pendingCropSeq] or later, so the two show together in one frame (an old
     * picture under the new frame showed at the wrong size for a moment).
     */
    var pendingCrop: CropFrame? = null
    var pendingCropSeq = 0L

    /** The social format last picked (`ig.story`…): its name is the pill's while the crop keeps its shape. */
    var cropFormat by mutableStateOf<String?>(null)

    /** Where the history was as a mode (Crop, Profiles) opened: its Cancel takes back every step after it. */
    internal var modeMark: ULong? = null

    /** The tool open before Crop (a mode): Crop's Apply and Cancel go back to it, as the reference's. */
    internal var toolBeforeCrop: MainTool? = null

    /** Guided Upright's guides as the crop view shows them (x0, y0, x1, y1 each, normalized). */
    var guides by mutableStateOf<List<Double>>(emptyList())

    /** Remove: the spots, the one picked, the view ↔ photo map and the brush. */
    var spots by mutableStateOf<List<SpotInfo>>(emptyList())
    var selectedSpot by mutableStateOf<Int?>(null)

    /** The picked spot's menu (a long press on a spot, or a tap on the picked one). */
    var spotMenu by mutableStateOf(false)
    var geometry by mutableStateOf<ViewGeometry?>(null)

    /** Red Eye: the corrections, the one picked and whether new ones are for pets. */
    var redEyes by mutableStateOf<List<RedEyeInfo>>(emptyList())
    var selectedRedEye by mutableStateOf<Int?>(null)
    var petEye by mutableStateOf(false)
    var removeMode by mutableStateOf("remove")
    var brushSize by mutableFloatStateOf(0.025f)
    var brushFeather by mutableFloatStateOf(50f)
    var brushOpacity by mutableFloatStateOf(100f)

    /** Masking: the masks, the one being edited, what its panel shows (`new`, `mask`, or a section: `light`…), the brush. */
    var masks by mutableStateOf<List<MaskInfo>>(emptyList())
    var selectedMask by mutableStateOf<UInt?>(null)

    /** The part of the edited mask its handles and tools edit (an index of its parts; −1: the mask itself). */
    var maskPart by mutableIntStateOf(0)
    var maskSection by mutableStateOf<String?>(null)
    var maskErase by mutableStateOf(false)
    var maskBrushSize by mutableFloatStateOf(0.03f)
    // the reference's brush defaults: fully feathered, half flow
    var maskBrushFeather by mutableFloatStateOf(100f)
    var maskBrushFlow by mutableFloatStateOf(50f)

    /** The mask tinted over the photo (the top bar's toggle). */
    var showMaskOverlay by mutableStateOf(false)

    /** The masking options sheet (the top bar's More while Masking is open). */
    var maskOptions by mutableStateOf(false)

    /** Masking's sheet over the editor: `new` (create a mask) or `list` (the photo's masks), if open. */
    var maskPicker by mutableStateOf<String?>(null)

    /** The colour or luminance range picker, while it's open (its sheet takes the rows' place). */
    var rangePicker by mutableStateOf<RangePicker?>(null)

    /** The pill under the top bar while a value's slider beside the mask part's bar is open ("Refine: +50"). */
    var barPill by mutableStateOf<String?>(null)

    /** The masks' pictures in Masking's column: what each selects, white on black (by mask id). */
    var maskThumbs by mutableStateOf<Map<UInt, ImageBitmap>>(emptyMap())

    /** A luminance range's four lightnesses while the picker's slider moves them (before the engine has them back). */
    var liveStops by mutableStateOf<List<Double>?>(null)

    /** Where the history was as Masking opened: its Cancel takes back every step after it. */
    internal var maskingMark: ULong? = null

    /** Masking's Cancel is asking whether to discard its changes. */
    var discardMasking by mutableStateOf(false)

    /** There are steps since Masking opened (its Cancel would take them back). */
    var maskingEdited by mutableStateOf(false)

    /** Masking is a mode (its Cancel and Apply where the tools were): it has masks, or changes to discard. */
    val maskingMode: Boolean get() = tool == MainTool.MASKING && (masks.isNotEmpty() || maskingEdited)

    /** Values while a finger moves them (before the engine has them back): local sliders, a shape's numbers, a dragged shape. */
    var liveLocal by mutableStateOf<Map<String, Double>>(emptyMap())
    var liveShape by mutableStateOf<Map<String, Double>>(emptyMap())
    var liveShapeJson by mutableStateOf<String?>(null)

    /** The profile browser's sheet over the editor: `options` (its More) or `manage` (Manage Profiles), if open. */
    var profileSheet by mutableStateOf<String?>(null)

    /** The view shows the photo uncropped (the crop tool's): its frame is drawn over it. */
    var showingCropView by mutableStateOf(false)
    var presetTab by mutableStateOf("lightcraft")
    var mixerBand by mutableIntStateOf(0)
    var gradingRange by mutableStateOf("shadows")
    var lastPreset by mutableStateOf<PresetInfo?>(null)
    var presetAmount by mutableFloatStateOf(100f)
    var image by mutableStateOf<ImageBitmap?>(null)

    /**
     * Zoomed in, the part of the photo on screen rendered sharp, drawn over [image] (the reference's
     * foreground layer over its whole-photo one): only while it belongs to the [image] shown.
     */
    var detail by mutableStateOf<ViewDetail?>(null)
    var histogram by mutableStateOf<ImageHistogram?>(null)
    var showingBefore by mutableStateOf(false)

    /** View options' sheet is open over the editor. */
    var viewOptions by mutableStateOf(false)

    /** The photo's whole develop settings (JSON) as the editor opened it: Reset › To Open. */
    var openSettings: String? = null

    /** Info and rating's page is open over the editor (its More menu). */
    var infoPage by mutableStateOf(false)

    /** The preset options sheet (the top bar's More while Presets is open), Manage Presets, and the preset held. */
    var presetOptions by mutableStateOf(false)
    var managePresets by mutableStateOf(false)
    var presetHeld by mutableStateOf<PresetInfo?>(null)

    /** Versions' page is open over the editor (the undo card's). */
    var versionsPage by mutableStateOf(false)

    /** Copy Settings' page of settings groups is open over the editor (its More menu). */
    var copyPicker by mutableStateOf(false)

    /** Organize's album list is open over the editor (its More menu). */
    var organize by mutableStateOf(false)

    /** The photo alone on the screen (a tap on it): no bars, panel or rows, the system's bars hidden. */
    var immersive by mutableStateOf(false)
    var history by mutableStateOf(EditHistory(null, null))
    var exporting by mutableStateOf(false)
    var rendering by mutableStateOf(false)
    internal var viewport = IntSize.Zero
    internal var zoom = 1f

    /** How far the zoomed photo is moved from the middle of the view (px). */
    internal var pan = Offset.Zero

    /** The view has the photo's own render (not a stand-in). */
    internal var rendered = false

    /** The control being dragged: an engine interaction is open for it (one undo step). */
    internal var adjusting: String? = null

    /** The crop a straighten gesture started from (rect, angle): every move works from it (issue 8). */
    internal var straightenFrom: Pair<DoubleArray, Double>? = null

    fun control(id: String): DevelopControl? = controls.firstOrNull { it.id == id }
}

/**
 * [image]: the `window` (in pixels of the zoomed frame) of the view as it would look rendered whole
 * at `frame` (the photo fitted to that size), sharp where the whole-photo render [base] is
 * magnified.
 */
class ViewDetail(val image: ImageBitmap, val frame: IntSize, val window: IntRect, val base: ImageBitmap)

internal fun IntRect.covers(r: IntRect) = r.left >= left && r.top >= top && r.right <= right && r.bottom <= bottom

/** What an edit can change, read back from the engine in one go. */
internal class Snapshot(val controls: List<DevelopControl>, val state: DevelopState?, val history: EditHistory, val info: PhotoInfo?)

internal fun MobileSession.snapshot(id: ULong) = Snapshot(developControls(), developState(), history(), photo(id))

internal fun EditorState.update(s: Snapshot) {
    controls = s.controls
    state = s.state
    history = s.history
    s.info?.let { info = it }
}
