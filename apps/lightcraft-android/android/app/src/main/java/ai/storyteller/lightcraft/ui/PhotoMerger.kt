package ai.storyteller.lightcraft.ui

import ai.storyteller.lightcraft.R
import ai.storyteller.lightcraft.core.MergeListener
import ai.storyteller.lightcraft.core.PhotoInfo
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.graphics.createBitmap
import androidx.lifecycle.viewModelScope
import org.json.JSONObject
import java.nio.ByteBuffer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What Photo Merge makes: its command, its name and the fewest photos it takes. */
enum class MergeKind(val command: String, val label: Int, val fewest: Int) {
    HDR("merge.hdr", R.string.merge_hdr, 2),
    PANORAMA("merge.panorama", R.string.merge_panorama, 2),
    HDR_PANORAMA("merge.hdrPanorama", R.string.merge_hdr_panorama, 4),
}

/** The merge commands' options, as the sheet has them (the engine's defaults). */
data class MergeOptions(
    val kind: MergeKind = MergeKind.HDR,
    val align: Boolean = true,
    val deghost: String = "none",
    val overlay: Boolean = false,
    val projection: String = "auto",
    val boundaryWarp: Double = 0.0,
    val autoCrop: Boolean = false,
    val fillEdges: Boolean = false,
    /** Exposures at each position of an HDR panorama (0: from the photos' EXIF). */
    val bracket: Int = 0,
    /** The largest panorama, in megapixels (0: as large as the photos and memory allow). */
    val megapixels: Int = 0,
    val autoSettings: Boolean = true,
    val stack: Boolean = false,
)

/** The chosen photos in the order they were taken (by name where that's the same): a bracketed panorama's sets follow it. */
fun captureOrder(photos: List<PhotoInfo>, chosen: Set<ULong>): List<ULong> =
    photos.filter { it.id in chosen }.sortedWith(compareBy({ it.captured.orEmpty() }, { it.fileName })).map { it.id }

/** Photo Merge of the library's chosen photos: the sheet's state, and the one merge running. */
class PhotoMerger(private val vm: AppViewModel) {
    /** The options sheet is up. */
    var open by mutableStateOf(false)
    var options by mutableStateOf(MergeOptions())
    var preview by mutableStateOf<ImageBitmap?>(null)
        private set

    /** What the last preview or merge said: why it failed, or what a preview left out. */
    var note by mutableStateOf<String?>(null)
        private set

    /** A merge or preview is running: true a preview, false a merge, null none. */
    var running by mutableStateOf<Boolean?>(null)
        private set
    var progress by mutableFloatStateOf(0f)
        private set
    var cancelling by mutableStateOf(false)
        private set

    // read by the engine's threads
    @Volatile private var cancelled = false

    fun show() {
        if (running != null) return
        preview = null
        note = null
        if (vm.selected.size < options.kind.fewest) options = options.copy(kind = MergeKind.HDR)
        open = true
    }

    /** New options: the preview no longer shows them. */
    fun change(to: MergeOptions) {
        options = to
        preview = null
        note = null
    }

    fun cancel() {
        cancelled = true
        cancelling = true
    }

    fun run(asPreview: Boolean) {
        val e = vm.engine ?: return
        val o = options
        val ids = captureOrder(vm.photos, vm.selected)
        if (running != null || ids.size < o.kind.fewest) return
        val params = JSONObject()
            .put("align", o.align)
            .put("deghost", o.deghost)
            .put("showOverlay", o.overlay && o.deghost != "none")
            .put("projection", o.projection)
            .put("boundaryWarp", o.boundaryWarp)
            .put("autoCrop", o.autoCrop)
            .put("fillEdges", o.fillEdges)
            .put("bracket", o.bracket)
            .put("maxMegapixels", o.megapixels)
            .put("autoSettings", o.autoSettings)
            .put("stack", o.stack)
            .put("preview", asPreview)
            .toString()
        running = asPreview
        open = false
        note = null
        progress = 0f
        cancelled = false
        cancelling = false
        vm.viewModelScope.launch {
            val listener = object : MergeListener {
                override fun progress(fraction: Float): Boolean {
                    progress = fraction
                    return isActive && !cancelled
                }
            }
            // not on the command thread: the library stays usable to the engine while this runs
            val result = runCatching { withContext(Dispatchers.IO) { e.session.merge(o.kind.command, ids, params, listener) } }
            running = null
            result.onSuccess { r ->
                val warnings = listOfNotNull(
                    r.leftOut.toInt().takeIf { it > 0 }?.let { vm.quantity(R.plurals.merge_left_out, it) },
                    vm.str(R.string.merge_reduced).takeIf { r.reduced },
                )
                if (asPreview) {
                    preview = r.preview?.let { p ->
                        createBitmap(p.width.toInt(), p.height.toInt())
                            .apply { copyPixelsFromBuffer(ByteBuffer.wrap(p.rgba)) }
                            .asImageBitmap()
                    }
                    note = warnings.joinToString("\n").ifEmpty { null }
                    open = true
                } else {
                    vm.endSelecting()
                    vm.refreshPhotos()
                    val done = vm.str(if (r.reused) R.string.merge_exists else R.string.merge_done)
                    vm.say((listOf(done) + warnings).joinToString("\n"), vm.str(R.string.merge_open)) {
                        vm.photos.find { it.id == r.id }?.let { vm.openEditor(it) }
                    }
                }
            }.onFailure {
                if (!cancelled) note = vm.str(R.string.merge_failed, it.message)
                open = true
            }
        }
    }
}
