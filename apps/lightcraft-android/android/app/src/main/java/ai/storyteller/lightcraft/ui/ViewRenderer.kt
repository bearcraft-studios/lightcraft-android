package ai.storyteller.lightcraft.ui

import ai.storyteller.lightcraft.R
import ai.storyteller.lightcraft.core.MaskOverlay
import ai.storyteller.lightcraft.engine.Engine
import ai.storyteller.lightcraft.engine.toImageBitmap
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.lifecycle.viewModelScope
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Renders the editor's view of the photo: the whole photo, and zoomed in the part on screen. */
class ViewRenderer(private val vm: AppViewModel) {
    /** Photos (and looks, and sizes) already prepared for the editor. */
    private val prefetched = HashSet<String>()

    private data class ViewRequest(val photo: ULong, val width: Int, val height: Int, val draft: Boolean, val before: Boolean, val crop: Boolean, val mask: MaskOverlay?, val seq: Long)

    /** The part of the zoomed view to render sharp over [base] (see [ViewDetail]). */
    private class DetailRequest(val photo: ULong, val frame: IntSize, val window: IntRect, val before: Boolean, val mask: MaskOverlay?, val base: ImageBitmap)

    /** The latest view the editor wants: a busy render loop skips straight to the newest. */
    private val viewRequests = MutableStateFlow<ViewRequest?>(null)
    internal var requestSeq = 0L
        private set

    /** The latest sharp part a zoomed view wants (null: none). */
    private val detailRequests = MutableStateFlow<DetailRequest?>(null)

    fun onViewport(size: IntSize) {
        val ed = vm.editor ?: return
        if (size == ed.viewport) return
        ed.viewport = size
        requestView()
    }

    /**
     * The photo settled at [zoom], moved by [pan] (a pinch, a drag or a double-tap ended): zoomed in,
     * the part on screen is rendered sharp over the whole photo (the reference's two layers), so a
     * zoomed view costs what the screen shows, whatever the zoom.
     */
    fun onViewMoved(zoom: Float, pan: Offset) {
        val ed = vm.editor ?: return
        ed.zoom = zoom.coerceAtLeast(1f)
        ed.pan = pan
        requestDetail()
    }

    fun showBefore(before: Boolean) {
        val ed = vm.editor ?: return
        if (ed.showingBefore == before) return
        ed.showingBefore = before
        requestView()
    }

    internal fun requestView(draft: Boolean = false) {
        val ed = vm.editor ?: return
        val vp = ed.viewport
        if (vp.width <= 0 || vp.height <= 0) return
        // the whole photo at the view's size (zoomed in, [requestDetail] adds the part on screen);
        // drafts (slider drags) at 0.6 of it, like the desktop loupe
        val scale = if (draft) 0.6f else 1f
        val w = (vp.width * scale).roundToInt().coerceAtLeast(1)
        val h = (vp.height * scale).roundToInt().coerceAtLeast(1)
        val mask = vm.masking.viewMask(ed)
        // Crop's Aspect shows the whole photo under its frame; its Geometry, the photo as it comes out
        // Guided Upright draws its guides on the photo as the crop tool shows it
        val cropView = ed.tool == MainTool.CROP && (ed.cropTab != "geometry" || ed.state?.upright == "guided")
        viewRequests.value = ViewRequest(ed.photoId, w, h, draft, ed.showingBefore && ed.tool != MainTool.CROP, cropView, mask, ++requestSeq)
    }

    /**
     * Zoomed in, ask for the part of the photo on screen at the zoom (never past the photo's own
     * pixels: beyond 100 % it is magnified), to draw sharp over the whole-photo render.
     */
    private fun requestDetail() {
        val ed = vm.editor ?: return
        val base = ed.image
        val vp = ed.viewport
        val wanted = base?.takeIf { !ed.showingCropView && ed.tool != MainTool.CROP }
            ?.let { detailWindow(vp, IntSize(it.width, it.height), ed.info.width.toInt(), vm.engine?.zoomEdge ?: 2560, ed.zoom, ed.pan) }
        if (base == null || wanted == null) {
            detailRequests.value = null
            ed.detail = null
            return
        }
        val (frame, rect) = wanted
        val current = ed.detail
        // what is on screen is already there
        if (current != null && current.base === base && current.frame == frame && current.window.covers(rect)) return
        detailRequests.value = DetailRequest(ed.photoId, frame, rect, ed.showingBefore, vm.masking.viewMask(ed), base)
    }

    internal suspend fun renderDetails(e: Engine) {
        detailRequests.filterNotNull().collect { req ->
            val ed = vm.editor?.takeIf { it.photoId == req.photo && it.image === req.base } ?: return@collect
            val w = req.window
            val image = withContext(e.viewRenders) {
                runCatching {
                    e.session.renderViewWindow(
                        req.photo, req.frame.width.toUInt(), req.frame.height.toUInt(),
                        w.left.toUInt(), w.top.toUInt(), w.width.toUInt(), w.height.toUInt(), req.before, req.mask,
                    )?.toImageBitmap()
                }.getOrNull()
            }
            // (a failed or refused window leaves the whole photo, magnified: never a blank view)
            if (vm.editor === ed && ed.image === req.base && detailRequests.value === req) {
                ed.detail = image?.let { ViewDetail(it, req.frame, IntRect(w.left, w.top, w.left + it.width, w.top + it.height), req.base) }
            }
        }
    }

    internal suspend fun renderViews(e: Engine) {
        viewRequests.filterNotNull().collect { req ->
            val ed = vm.editor?.takeIf { it.photoId == req.photo } ?: return@collect
            ed.rendering = true
            val result = withContext(e.viewRenders) {
                runCatching {
                    val img = if (req.crop) {
                        e.session.renderCropView(req.photo, req.width.toUInt(), req.height.toUInt(), req.draft)
                    } else {
                        e.session.renderView(req.photo, req.width.toUInt(), req.height.toUInt(), req.draft, req.before, req.mask)
                    }
                    img.histogram to img.toImageBitmap()
                }
            }
            if (vm.editor === ed) {
                result
                    .onSuccess { (histogram, bitmap) ->
                        ed.image = bitmap
                        // zoomed in, the part on screen again, of this render (a draft's comes with the next)
                        if (!req.draft) requestDetail()
                        ed.histogram = histogram
                        ed.rendered = true
                        ed.showingCropView = req.crop
                        vm.cropping.takePendingCrop(ed, req.seq)
                        if (!req.draft && !req.before && !req.crop && ed.adjusting == null) prefetchNeighbours(e, ed, req.width, req.height)
                    }
                    .onFailure {
                        vm.cropping.takePendingCrop(ed, req.seq)
                        if (!req.draft) vm.say(vm.str(R.string.editor_cant_show, ed.info.fileName, it.message))
                    }
                ed.rendering = false
            }
        }
    }

    /**
     * Once a photo is on screen, get its neighbours in grid order ready in the background (source
     * decoded, view rendered and cached), as the desktop does, so swiping to them is instant.
     */
    private fun prefetchNeighbours(e: Engine, ed: EditorState, width: Int, height: Int) {
        val i = vm.photos.indexOfFirst { it.id == ed.photoId }
        if (i < 0) return
        for (n in listOfNotNull(vm.photos.getOrNull(i + 1), vm.photos.getOrNull(i - 1))) {
            if (!prefetched.add("${n.id}:${n.settingsHash}:${width}x$height")) continue
            vm.viewModelScope.launch(e.prefetch) { runCatching { e.session.prefetchView(n.id, width.toUInt(), height.toUInt()) } }
        }
    }
}
