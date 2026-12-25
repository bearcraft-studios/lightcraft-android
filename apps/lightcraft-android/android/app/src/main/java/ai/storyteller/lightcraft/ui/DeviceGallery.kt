package ai.storyteller.lightcraft.ui

import ai.storyteller.lightcraft.R
import ai.storyteller.lightcraft.core.AlbumInfo
import ai.storyteller.lightcraft.engine.DeviceAccess
import ai.storyteller.lightcraft.engine.DeviceMedia
import ai.storyteller.lightcraft.engine.DevicePhoto
import ai.storyteller.lightcraft.engine.Engine
import ai.storyteller.lightcraft.engine.PhotoFiles
import android.app.Application
import android.content.SharedPreferences
import android.net.Uri
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.lifecycle.viewModelScope
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/** The Gallery tab: the phone's own photos, the ones chosen there, and importing, sharing and deleting them. */
class DeviceGallery(private val vm: AppViewModel, private val prefs: SharedPreferences) {
    /** What the Device tab may see of the gallery, its photos, and the album (folder) it shows (null: all). */
    var deviceAccess by mutableStateOf(DeviceAccess.NONE)
        private set
    var devicePhotos by mutableStateOf<List<DevicePhoto>>(emptyList())
        private set
    var deviceAlbum by mutableStateOf<String?>(null)
        private set

    /** The Gallery tab's kinds of photo shown (`jpg`: JPEGs, PNGs and the like; `raw`): both at first, and again each launch. */
    var deviceKinds by mutableStateOf(deviceKindsAll)
        private set

    /** The Gallery tab's order by the date taken: oldest first, else newest first (kept between launches). */
    var deviceAscending by mutableStateOf(prefs.getBoolean("deviceAscending", false))
        private set

    /** The Gallery tab's headings: `none`, `year`, `month`, `day` (at first) or `hour` (kept between launches). */
    var deviceSegment by mutableStateOf(prefs.getString("deviceSegment", "day")?.takeIf { u -> segmentUnits.any { it.first == u } } ?: "day")
        private set

    /** How large the Gallery tab's photos are (pinched, as the library's grid), kept between launches. */
    var deviceGridSize by mutableIntStateOf(prefs.getInt("deviceGridSize", 2).coerceIn(0, AppViewModel.GRID_SIZES.lastIndex))
        private set

    /** A kind of photo is left out. */
    val deviceFiltered: Boolean get() = deviceKinds != deviceKindsAll

    private val shownDevice = derivedStateOf {
        val inAlbum = deviceAlbum?.let { a -> devicePhotos.filter { it.album == a } } ?: devicePhotos
        val kinds = deviceKinds
        val shown = if (kinds == deviceKindsAll) inAlbum else inAlbum.filter { deviceKind(it) in kinds }
        if (deviceAscending) shown.asReversed() else shown
    }

    /** The Gallery tab's photos: its folder's, of the kinds shown, by the date taken. */
    val shownDevicePhotos: List<DevicePhoto> get() = shownDevice.value

    /** Show or leave out a kind of photo ([deviceKindsAll]); the last one shown stays. */
    fun toggleDeviceKind(kind: String) {
        val next = if (kind in deviceKinds) deviceKinds - kind else deviceKinds + kind
        if (next.isNotEmpty()) deviceKinds = next
    }

    fun clearDeviceFilter() {
        deviceKinds = deviceKindsAll
    }

    fun toggleDeviceOrder() {
        deviceAscending = !deviceAscending
        prefs.edit().putBoolean("deviceAscending", deviceAscending).apply()
    }

    fun setDeviceSegments(unit: String) {
        deviceSegment = unit
        prefs.edit().putString("deviceSegment", unit).apply()
    }

    fun stepDeviceGridSize(by: Int) {
        val next = (deviceGridSize + by).coerceIn(0, AppViewModel.GRID_SIZES.lastIndex)
        if (next == deviceGridSize) return
        deviceGridSize = next
        prefs.edit().putInt("deviceGridSize", next).apply()
    }

    /** The gallery's thumbnails. */
    private val deviceThumbs = BitmapCache(32 shl 20)

    /** The Gallery tab's photos chosen in select mode (the tab's own choice, by the gallery's ids). */
    var deviceSelected by mutableStateOf<Set<Long>>(emptySet())
        private set

    /** A long press on a gallery photo: select mode, with it chosen. */
    fun startDeviceSelecting(p: DevicePhoto) {
        vm.selecting = true
        deviceSelected = setOf(p.id)
    }

    fun toggleDevice(p: DevicePhoto) {
        deviceSelected = if (p.id in deviceSelected) deviceSelected - p.id else deviceSelected + p.id
    }

    /** Select every gallery photo shown (the select bar's overflow). */
    fun selectAllDevice() {
        vm.selecting = true
        deviceSelected = shownDevicePhotos.map { it.id }.toSet()
    }

    fun selectNoDevice() {
        deviceSelected = emptySet()
    }

    /** A heading tapped while choosing: its photos chosen, or (all of them chosen) not. */
    fun toggleDeviceGroup(photos: List<DevicePhoto>) {
        val ids = photos.map { it.id }.toSet()
        deviceSelected = if (deviceSelected.containsAll(ids)) deviceSelected - ids else deviceSelected + ids
    }

    /** Grid Settings' Select: select mode with nothing chosen yet. */
    fun startDeviceSelectingNone() {
        vm.selecting = true
        deviceSelected = emptySet()
    }

    private fun chosenDevicePhotos() = shownDevicePhotos.filter { it.id in deviceSelected }

    /** Select mode's Import on the Gallery tab: the chosen photos into the library (and into [album]). */
    fun importDeviceSelected(album: AlbumInfo? = null) = importDevice(chosenDevicePhotos()) { album?.id }

    /** Import into a new album named [name]: the photos first (and the duplicate question), then the album. */
    fun importDeviceSelectedToNewAlbum(name: String) {
        if (name.isBlank()) return
        importDevice(chosenDevicePhotos()) { e ->
            val made = runCatching { JSONObject(e.command { execute("album.create", JSONObject().put("name", name.trim()).toString()) }).optLong("id", -1L) }.getOrDefault(-1L)
            if (made < 0) {
                vm.say(vm.str(R.string.gallery_album_not_made))
                null
            } else {
                made.toULong()
            }
        }
    }

    /** The question Import asks when some chosen photos are in the library already: those photos, and whether all are. */
    class DuplicateQuestion(val photos: List<DevicePhoto>, val all: Boolean, val answer: (Boolean?) -> Unit)

    var duplicateQuestion by mutableStateOf<DuplicateQuestion?>(null)
        private set

    /**
     * Import [photos] from the gallery: each is copied in; any the library has already (the same
     * file) are asked about once for all: import them as photos of their own, skip them (and import
     * the rest), or (when every one is) cancel. Then into the album [album] gives, if any.
     */
    private fun importDevice(photos: List<DevicePhoto>, album: suspend (Engine) -> ULong?) {
        if (photos.isEmpty() || vm.importing) return
        vm.endSelecting()
        vm.viewModelScope.launch {
            val e = vm.lightcraft.engine.await().getOrNull() ?: return@launch
            vm.importing = true
            val staged = withContext(Dispatchers.IO) {
                photos.mapNotNull { p -> PhotoFiles.stage(vm.getApplication(), listOf(p.uri), e.stagingDir).firstOrNull()?.let { p to it } }
            }
            // the copies the library has already (by content), by file name (each copy's is its own)
            val same = runCatching {
                val r = JSONObject(e.command { execute("library.importPreview", JSONObject().put("paths", JSONArray(staged.map { it.second.absolutePath })).toString()) })
                val c = r.optJSONArray("candidates") ?: JSONArray()
                (0 until c.length()).mapNotNull { i -> c.optJSONObject(i)?.takeIf { it.has("duplicate") }?.optString("path")?.let { File(it).name } }.toSet()
            }.getOrDefault(emptySet())
            vm.importing = false
            val dups = staged.filter { it.second.name in same }
            val take: Boolean? = if (dups.isEmpty()) {
                false
            } else {
                kotlinx.coroutines.suspendCancellableCoroutine { k -> duplicateQuestion = DuplicateQuestion(dups.map { it.first }, dups.size == staged.size) { a -> if (k.isActive) k.resumeWith(Result.success(a)) } }
            }
            duplicateQuestion = null
            val files = when (take) {
                null -> emptyList()
                true -> staged.map { it.second }
                false -> staged.filter { it.second.name !in same }.map { it.second }
            }
            withContext(Dispatchers.IO) { (staged.map { it.second } - files.toSet()).forEach { it.delete() } }
            if (staged.isEmpty()) vm.say(vm.str(R.string.import_failed, vm.str(R.string.import_files_unreadable)))
            if (files.isEmpty()) return@launch
            vm.importFiles(album(e), duplicates = take == true) { files }
        }
    }

    /** Select mode's Share on the Gallery tab: the chosen photos as they are, to one share sheet. */
    fun shareDeviceSelected() {
        val uris = chosenDevicePhotos().map { it.uri }
        if (uris.isEmpty()) return
        runCatching { PhotoFiles.shareMany(vm.getApplication(), uris, "image/*") }.onFailure { vm.say(it.message) }
    }

    /** Delete from the gallery without asking first (the question's "Don't ask again"), kept between launches. */
    var deviceDeleteUnasked by mutableStateOf(prefs.getBoolean("deviceDeleteUnasked", false))
        private set

    fun stopAskingBeforeDelete(on: Boolean) {
        deviceDeleteUnasked = on
        prefs.edit().putBoolean("deviceDeleteUnasked", on).apply()
    }

    /**
     * Deleting gallery photos: the photos, cut into the batches the system is asked about (up to
     * [DELETE_BATCH] each; Android 10 asks about each photo it won't let go of), how far it got, and
     * (once over) the outcome.
     */
    class DeviceDeletion(val uris: List<Uri>, val batches: List<List<Uri>>) {
        var batch by mutableIntStateOf(0)
        /** Answers so far (each asks for the next request). */
        var answers by mutableIntStateOf(0)
        /** Android 10: the photo of the batch the system is asking about. */
        var pending: Uri? = null
        var stopped by mutableStateOf(false)
        var finishing = false
        var done by mutableStateOf(false)
        var deleted by mutableIntStateOf(0)
    }

    var deviceDeletion by mutableStateOf<DeviceDeletion?>(null)
        private set

    /** Select mode's Delete on the Gallery tab (after its question, unless that's turned off): the chosen photos, batch by batch. */
    fun startDeviceDelete() {
        val uris = chosenDevicePhotos().map { it.uri }
        if (uris.isEmpty()) return
        deviceDeletion = DeviceDeletion(uris, uris.chunked(DELETE_BATCH))
    }

    /** The system's request for the deletion's next batch (null: nothing to ask; the deletion moves on by itself). */
    fun nextDeleteRequest(): android.content.IntentSender? {
        val d = deviceDeletion ?: return null
        val resolver = vm.getApplication<Application>().contentResolver
        while (!d.finishing) {
            val batch = d.batches.getOrNull(d.batch) ?: return finishDelete(d)
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
                return runCatching { android.provider.MediaStore.createDeleteRequest(resolver, batch).intentSender }.getOrElse {
                    d.batch++
                    null
                } ?: continue
            }
            // Android 10: one by one, asking the person about each the system won't let go of
            var asked: android.content.IntentSender? = null
            for (uri in batch.dropWhile { d.pending != null && it != d.pending }) {
                try {
                    resolver.delete(uri, null, null)
                } catch (x: android.app.RecoverableSecurityException) {
                    d.pending = uri
                    asked = x.userAction.actionIntent.intentSender
                    break
                } catch (_: Exception) {
                }
            }
            if (asked != null) return asked
            d.pending = null
            d.batch++
        }
        return null
    }

    /** The system's answer about the current batch: on to the next, or (refused) stop there. */
    fun deleteBatchAnswered(ok: Boolean) {
        val d = deviceDeletion ?: return
        d.answers++
        if (!ok) {
            d.stopped = true
            finishDelete(d)
            return
        }
        // Android 10: the photo asked about may go now; the batch goes on from it
        if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.R) return
        d.batch++
    }

    private fun finishDelete(d: DeviceDeletion): android.content.IntentSender? {
        if (d.finishing) return null
        d.finishing = true
        val resolver = vm.getApplication<Application>().contentResolver
        vm.viewModelScope.launch {
            // what's gone is what the gallery no longer has
            d.deleted = withContext(Dispatchers.IO) {
                d.uris.count { uri -> runCatching { resolver.query(uri, arrayOf(android.provider.MediaStore.MediaColumns._ID), null, null, null)?.use { it.count == 0 } ?: true }.getOrDefault(false) }
            }
            d.done = true
            if (d.deleted > 0) vm.endSelecting()
            refreshDevice()
        }
        return null
    }

    fun closeDeviceDeletion() {
        deviceDeletion = null
    }

    fun showDeviceAlbum(album: String?) {
        deviceAlbum = album
    }

    /** Read the gallery again: when the tab shows, after the permission changes, back in the app. */
    fun refreshDevice() {
        val app = vm.getApplication<Application>()
        val access = DeviceMedia.access(app)
        deviceAccess = access
        if (access == DeviceAccess.NONE) {
            devicePhotos = emptyList()
            return
        }
        vm.viewModelScope.launch {
            val list = withContext(Dispatchers.IO) { runCatching { DeviceMedia.load(app) }.getOrDefault(emptyList()) }
            devicePhotos = list
            if (deviceAlbum != null && list.none { it.album == deviceAlbum }) deviceAlbum = null
        }
    }

    fun peekDeviceThumbnail(p: DevicePhoto): ImageBitmap? = deviceThumbs.peek("${p.id}")

    suspend fun deviceThumbnail(p: DevicePhoto): ImageBitmap? =
        deviceThumbs.load("${p.id}") { withContext(Dispatchers.IO) { DeviceMedia.thumbnail(vm.getApplication(), p, AppViewModel.THUMB_EDGE)?.asImageBitmap() } }

    companion object {
        /** The most photos the system is asked to delete at once. */
        const val DELETE_BATCH = 500
    }
}
