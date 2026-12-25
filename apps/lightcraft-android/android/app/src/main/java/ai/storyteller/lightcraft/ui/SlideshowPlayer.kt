package ai.storyteller.lightcraft.ui

import ai.storyteller.lightcraft.engine.toImageBitmap
import android.content.SharedPreferences
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.unit.IntSize
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The slideshow over the grid's photos, and its options. */
class SlideshowPlayer(private val vm: AppViewModel, private val prefs: SharedPreferences) {
    /** The slideshow's photo (an index into [AppViewModel.photos]), or null when it isn't running; what it shows. */
    var slideshow by mutableStateOf<Int?>(null)
        private set
    var slideshowImage by mutableStateOf<ImageBitmap?>(null)
        private set
    private var slideSize = IntSize.Zero

    /** The grid's photos full screen, from the first (more › slideshow), or from [photo] (the editor's Start Slideshow). */
    fun startSlideshow(photo: ULong? = null) {
        if (vm.photos.isEmpty()) return
        vm.endSelecting()
        val first = photo?.let { id -> vm.photos.indexOfFirst { it.id == id } }?.takeIf { it >= 0 } ?: 0
        slideshowImage = null
        slideshow = first
        showSlide(first)
    }

    fun stopSlideshow() {
        slideshow = null
        slideshowImage = null
    }

    /** The next (+1) or previous (−1) photo, wrapping. */
    fun stepSlideshow(step: Int) {
        val i = slideshow ?: return
        val n = vm.photos.size
        if (n == 0) return stopSlideshow()
        val next = ((i + step) % n + n) % n
        slideshow = next
        showSlide(next)
    }

    fun onSlideshowSize(size: IntSize) {
        if (size == slideSize) return
        slideSize = size
        slideshow?.let { showSlide(it) }
    }

    /** Photo [i]: its grid thumbnail at once, then its render at the screen's size; the next one rendered ahead. */
    private fun showSlide(i: Int) {
        val e = vm.engine ?: return
        val p = vm.photos.getOrNull(i) ?: return
        vm.thumbnails.peek(vm.thumbnailKey(p))?.let { slideshowImage = it }
        val size = slideSize.takeIf { it.width > 0 && it.height > 0 } ?: return
        vm.viewModelScope.launch {
            val img = withContext(e.viewRenders) {
                runCatching { e.session.renderView(p.id, size.width.toUInt(), size.height.toUInt(), false, false, null).toImageBitmap() }.getOrNull()
            }
            if (slideshow == i && img != null) slideshowImage = img
            vm.photos.getOrNull((i + 1) % vm.photos.size)?.let { n ->
                launch(e.prefetch) { runCatching { e.session.prefetchView(n.id, size.width.toUInt(), size.height.toUInt()) } }
            }
        }
    }

    /** How the slideshow moves from photo to photo (`none`, `fade`, `wipe`, `flip`) and how long each stays (s), kept between launches. */
    var slideTransition by mutableStateOf(prefs.getString("slideTransition", "fade") ?: "fade")
        private set
    var slideSeconds by mutableStateOf(prefs.getInt("slideSeconds", 4))
        private set

    fun setSlideshow(transition: String = slideTransition, seconds: Int = slideSeconds) {
        slideTransition = transition
        slideSeconds = seconds.coerceIn(1, 10)
        prefs.edit().putString("slideTransition", slideTransition).putInt("slideSeconds", slideSeconds).apply()
    }
}
