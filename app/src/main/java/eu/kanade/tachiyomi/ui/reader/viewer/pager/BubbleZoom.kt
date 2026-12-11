package eu.kanade.tachiyomi.ui.reader.viewer.pager

import android.animation.ValueAnimator
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Picture
import android.graphics.PointF
import android.graphics.Rect
import android.graphics.RectF
import android.os.Build
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.view.animation.Interpolator
import android.view.animation.OvershootInterpolator
import androidx.annotation.RequiresApi
import androidx.core.animation.doOnEnd
import androidx.core.graphics.createBitmap
import androidx.interpolator.view.animation.FastOutSlowInInterpolator
import androidx.viewpager.widget.ViewPager
import com.davemorrissey.labs.subscaleview.SubsamplingScaleImageView
import eu.kanade.tachiyomi.data.coil.TachiyomiImageDecoder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import logcat.LogPriority
import okio.Buffer
import tachiyomi.core.common.util.system.logcat
import tachiyomi.decoder.ImageDecoder
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Tegaki: a double tap on a speech bubble lifts it off the page, enlarged, Google Play Books style.
 * With one open, a tap puts it back (or opens the bubble tapped instead), and a swipe down or up
 * goes to the next or previous one in reading order. A double tap anywhere else zooms as usual.
 *
 * Bubbles are looked for in a picture of the page as it is on screen (see [BubbleFinder]), and the
 * open one is then drawn again from the page's file at its full resolution.
 */
@RequiresApi(Build.VERSION_CODES.P)
class BubbleZoom(
    private val pager: Pager,
    private val scope: CoroutineScope,
    private val rightToLeft: Boolean,
    private val enabled: () -> Boolean,
    private val cropBorders: () -> Boolean,
    /** The page being read. */
    private val currentHolder: () -> PagerPageHolder?,
    /** Told when a bubble opens, and when it has gone. */
    private val onShown: (Boolean) -> Unit,
) : Pager.TopLayer {

    /** A page as it is on screen. */
    private class Shot(
        val holder: PagerPageHolder,
        val image: SubsamplingScaleImageView,
        /** Where the image's corner is in the pager, and its size there per image pixel. */
        val origin: PointF,
        val scale: Float,
        /** The part of the pager it covers. */
        val bounds: Rect,
        val pagerWidth: Int,
        val pagerHeight: Int,
        val imageWidth: Int,
        val imageHeight: Int,
        val cropBorders: Boolean,
        val file: Buffer?,
    ) {
        lateinit var pixels: Deferred<Pixels?>
    }

    private class Pixels(val argb: IntArray, val width: Int, val height: Int, val parts: List<Part>)

    /** A page of the picture: all of it, or one side of a spread. */
    private class Part(
        val left: Int,
        val width: Int,
        val height: Int,
        val map: InkMap,
        val openEdge: BubbleFinder.OpenEdge,
    ) {
        val bubbles by lazy { BubbleFinder.findAll(map, openEdge) }
    }

    private class Bubble(
        val shot: Shot,
        val part: Part,
        val found: BubbleFinder.Found,
        /** Where it is on the page, in the pager. */
        val rect: RectF,
        val zoom: Float,
        val targetX: Float,
        val targetY: Float,
        val shape: Bitmap,
        var picture: Bitmap,
    ) {
        /** 0 on the page to 1 open. */
        var progress = 0f

        fun isSame(other: Bubble) = part === other.part && found.isSame(other.found)

        fun at(t: Float, out: RectF) {
            val z = 1f + (zoom - 1f) * t
            val x = rect.centerX() + (targetX - rect.centerX()) * t
            val y = rect.centerY() + (targetY - rect.centerY()) * t
            out.set(
                x - rect.width() * z / 2,
                y - rect.height() * z / 2,
                x + rect.width() * z / 2,
                y + rect.height() * z / 2,
            )
        }
    }

    /** A first tap, and the bubble under it, in case a second one follows. */
    private class FirstTap(val x: Float, val y: Float, val time: Long, val bubble: Deferred<Bubble?>)

    private val viewConfiguration = ViewConfiguration.get(pager.context)
    private val slop = viewConfiguration.scaledTouchSlop
    private val doubleTapSlop = viewConfiguration.scaledDoubleTapSlop

    private var shot: Shot? = null
    private var firstTap: FirstTap? = null

    private var current: Bubble? = null
    private var closing = false
    private var animator: ValueAnimator? = null
    private var job: Job? = null
    private var sharpenJob: Job? = null

    private var idle = true

    // The gesture under way
    private var downX = 0f
    private var downY = 0f
    private var isTap = false
    private var taken = false
    private var opening = false

    /** A touch before this belongs to the tap that closed the bubble. */
    private var quietUntil = 0L

    val pageChangeListener = object : ViewPager.SimpleOnPageChangeListener() {
        override fun onPageSelected(position: Int) = drop()

        override fun onPageScrollStateChanged(state: Int) {
            idle = state == ViewPager.SCROLL_STATE_IDLE
            if (!idle) drop()
        }
    }

    // region Touch

    /** Whether this touch is for a bubble, so the pages mustn't see it: decided as it goes down. */
    override fun onTouch(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = ev.x
                downY = ev.y
                isTap = true
                opening = false
                taken = current != null || ev.eventTime < quietUntil
                if (!taken) {
                    val bubble = secondTap(ev)
                    if (bubble != null) {
                        taken = true
                        opening = true
                        open(bubble)
                    }
                }
            }
            MotionEvent.ACTION_POINTER_DOWN -> isTap = false
            MotionEvent.ACTION_MOVE -> if (hypot(ev.x - downX, ev.y - downY) > slop) isTap = false
            MotionEvent.ACTION_UP -> {
                if (!taken) {
                    if (isTap && ev.eventTime - ev.downTime < ViewConfiguration.getLongPressTimeout()) firstTap(ev)
                } else if (!opening && current != null && !closing) {
                    touched(ev)
                }
            }
        }
        return taken
    }

    /** Looks for a bubble under a tap right away, to know by the second one whether there is one. */
    private fun firstTap(ev: MotionEvent) {
        firstTap = null
        if (!enabled() || !idle || pager.overlay?.isActive == true) return
        val shot = shot() ?: return
        val x = ev.x
        val y = ev.y
        firstTap = FirstTap(x, y, ev.eventTime, scope.async(Dispatchers.Default) { safely { find(shot, x, y) } })
    }

    private fun secondTap(ev: MotionEvent): Bubble? {
        val tap = firstTap ?: return null
        firstTap = null
        if (!enabled() || !idle) return null
        if (ev.eventTime - tap.time > ViewConfiguration.getDoubleTapTimeout()) return null
        if (hypot(ev.x - tap.x, ev.y - tap.y) > doubleTapSlop) return null
        // Found by now, as a rule: it takes a few tens of milliseconds, and a finger takes longer.
        // Too slow counts as no bubble, and the page zooms.
        val bubble = runBlocking {
            withTimeoutOrNull(MAX_WAIT) {
                try {
                    tap.bubble.await()
                } catch (_: CancellationException) {
                    null
                }
            }
        }
        return bubble?.takeIf { isCurrent(it.shot) }
    }

    /** A touch with a bubble open. */
    private fun touched(ev: MotionEvent) {
        val bubble = current ?: return
        val dx = ev.x - downX
        val dy = ev.y - downY
        quietUntil = ev.eventTime + ViewConfiguration.getDoubleTapTimeout()
        when {
            // Reading runs down the page
            abs(dy) > 3 * slop && abs(dy) > abs(dx) -> switch(bubble) { next(bubble, if (dy > 0) 1 else -1) }
            isTap && !bubble.contains(ev.x, ev.y) -> switch(bubble) { find(bubble.shot, ev.x, ev.y) }
            else -> close()
        }
    }

    private fun Bubble.contains(x: Float, y: Float): Boolean {
        at(1f, drawn)
        return drawn.contains(x, y)
    }

    // endregion

    // region Finding

    /** The picture of the page being read, if it lies still at its normal size. */
    private fun shot(): Shot? {
        shot?.takeIf { isCurrent(it) }?.let { return it }
        shot = null
        val holder = currentHolder() ?: return null
        val image = holder.subsamplingView ?: return null
        if (!holder.isImageShown || !image.isReady || image.sWidth <= 0 || image.sHeight <= 0) return null
        if (image.scale > image.minScale * HOME_SCALE) return null
        val origin = image.sourceToViewCoord(0f, 0f) ?: return null
        val corner = image.sourceToViewCoord(image.sWidth.toFloat(), image.sHeight.toFloat()) ?: return null
        val bounds = Rect(
            max(0, ceil(origin.x).toInt()),
            max(0, ceil(origin.y).toInt()),
            min(pager.width, floor(corner.x).toInt()),
            min(pager.height, floor(corner.y).toInt()),
        )
        if (bounds.width() < MIN_SIDE || bounds.height() < MIN_SIDE) return null

        val picture = Picture()
        val canvas = picture.beginRecording(bounds.width(), bounds.height())
        canvas.drawColor(Color.WHITE)
        canvas.translate(-bounds.left.toFloat(), -bounds.top.toFloat())
        image.draw(canvas)
        picture.endRecording()

        val spread = holder.isJoined
        val taken = Shot(
            holder = holder,
            image = image,
            origin = origin,
            scale = image.scale,
            bounds = bounds,
            pagerWidth = pager.width,
            pagerHeight = pager.height,
            imageWidth = image.sWidth,
            imageHeight = image.sHeight,
            cropBorders = cropBorders(),
            file = holder.imageFile,
        )
        taken.pixels = scope.async(Dispatchers.Default) {
            safely { read(picture, bounds.width(), bounds.height(), spread) }
        }
        shot = taken
        return taken
    }

    private fun read(picture: Picture, width: Int, height: Int, spread: Boolean): Pixels? {
        // Drawn by the GPU, since pages are hardware bitmaps, then read back
        val hardware = Bitmap.createBitmap(picture)
        val bitmap = hardware.copy(Bitmap.Config.ARGB_8888, false) ?: return null
        hardware.recycle()
        val argb = IntArray(width * height)
        bitmap.getPixels(argb, 0, width, 0, 0, width, height)
        bitmap.recycle()

        fun part(left: Int, right: Int, openEdge: BubbleFinder.OpenEdge) = Part(
            left = left,
            width = right - left,
            height = height,
            map = InkMap.from(argb, width, left, 0, right - left, height),
            openEdge = openEdge,
        )
        val parts = if (spread) {
            // A bubble may be cut by the seam between the two pages
            listOf(
                part(0, width / 2, BubbleFinder.OpenEdge.RIGHT),
                part(width / 2, width, BubbleFinder.OpenEdge.LEFT),
            )
        } else {
            listOf(part(0, width, BubbleFinder.OpenEdge.NONE))
        }
        return Pixels(argb, width, height, parts)
    }

    private fun isCurrent(shot: Shot): Boolean {
        if (shot.pagerWidth != pager.width || shot.pagerHeight != pager.height) return false
        if (shot.holder !== currentHolder() || shot.holder.subsamplingView !== shot.image) return false
        if (!shot.holder.isImageShown || !shot.image.isReady || shot.image.scale != shot.scale) return false
        return shot.image.sourceToViewCoord(0f, 0f) == shot.origin
    }

    /** Runs [block], logging anything that goes wrong: at worst a bubble doesn't open. */
    private inline fun <T> safely(block: () -> T?): T? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        logcat(LogPriority.WARN, e) { "Bubble zoom" }
        null
    }

    /** The bubble at a point of the pager. */
    private suspend fun find(shot: Shot, x: Float, y: Float): Bubble? {
        val pixels = shot.pixels.await() ?: return null
        val px = x - shot.bounds.left
        val py = y - shot.bounds.top
        if (px < 0 || py < 0 || px >= pixels.width || py >= pixels.height) return null
        val part = pixels.parts.first { px < it.left + it.width }
        val found = BubbleFinder.find(
            map = part.map,
            x = ((px - part.left) / part.width * part.map.width).toInt(),
            y = (py / part.height * part.map.height).toInt(),
            openEdge = part.openEdge,
        ) ?: return null
        return place(shot, pixels, part, found)
    }

    /** The bubble [delta] places on from [bubble] in reading order. */
    private suspend fun next(bubble: Bubble, delta: Int): Bubble? {
        val pixels = bubble.shot.pixels.await() ?: return null
        val parts = if (rightToLeft) pixels.parts.reversed() else pixels.parts
        val all = parts.flatMap { part ->
            var bubbles = part.bubbles
            // The open one may have been found by the tap alone
            if (part === bubble.part && bubbles.none { it.isSame(bubble.found) }) bubbles = bubbles + bubble.found
            BubbleFinder.inReadingOrder(part.map, bubbles, rightToLeft).map { part to it }
        }
        var at = all.indexOfFirst { (part, found) -> part === bubble.part && found.isSame(bubble.found) } + delta
        while (at in all.indices) {
            val (part, found) = all[at]
            place(bubble.shot, pixels, part, found)?.let { return it }
            at += delta
        }
        return null
    }

    /** Where a bubble opens to: where it is, as large as fits, moved to be all on screen. */
    private fun place(shot: Shot, pixels: Pixels, part: Part, found: BubbleFinder.Found): Bubble? {
        val sx = part.width.toFloat() / part.map.width
        val sy = part.height.toFloat() / part.map.height
        val rect = RectF(
            part.left + found.x0 * sx,
            found.y0 * sy,
            part.left + (found.x0 + found.width) * sx,
            found.bottom * sy,
        )
        val argb = BubbleImage.resize(
            pixels.argb, pixels.width, pixels.height,
            rect.left, rect.top, rect.right, rect.bottom,
            rect.width().roundToInt(), rect.height().roundToInt(),
        )
        val picture = cutOut(argb, rect.width().roundToInt(), rect.height().roundToInt(), found)
        rect.offset(shot.bounds.left.toFloat(), shot.bounds.top.toFloat())

        val width = shot.pagerWidth.toFloat()
        val height = shot.pagerHeight.toFloat()
        val zoom = min(MAX_ZOOM, min(FIT_WIDTH * width / rect.width(), FIT_HEIGHT * height / rect.height()))
        if (zoom < MIN_ZOOM) return null
        fun settle(center: Float, size: Float, room: Float, margin: Float): Float {
            val half = size * zoom / 2 + margin * room
            return if (half >= room / 2) room / 2 else center.coerceIn(half, room - half)
        }
        val shape = createBitmap(found.width, found.height)
        val black = IntArray(found.width * found.height) { (found.mask[it].toInt() and 0xFF) shl 24 }
        shape.setPixels(black, 0, found.width, 0, 0, found.width, found.height)
        return Bubble(
            shot = shot,
            part = part,
            found = found,
            rect = rect,
            zoom = zoom,
            targetX = settle(rect.centerX(), rect.width(), width, 0.03f),
            targetY = settle(rect.centerY(), rect.height(), height, 0.05f),
            shape = shape,
            picture = picture,
        )
    }

    /** [bubble] at the size it opens to, from the page's file where possible. */
    private fun sharpen(bubble: Bubble): Bitmap? {
        val shot = bubble.shot
        val scale = min(bubble.zoom, MAX_SIDE / max(bubble.rect.width(), bubble.rect.height()))
        val width = (bubble.rect.width() * scale).roundToInt()
        val height = (bubble.rect.height() * scale).roundToInt()
        // In image pixels
        val area = RectF(
            (bubble.rect.left - shot.origin.x) / shot.scale,
            (bubble.rect.top - shot.origin.y) / shot.scale,
            (bubble.rect.right - shot.origin.x) / shot.scale,
            (bubble.rect.bottom - shot.origin.y) / shot.scale,
        )
        val region = Rect(
            max(0, floor(area.left).toInt() - 4),
            max(0, floor(area.top).toInt() - 4),
            min(shot.imageWidth, ceil(area.right).toInt() + 4),
            min(shot.imageHeight, ceil(area.bottom).toInt() + 4),
        )
        val file = shot.file?.clone() ?: return null
        val decoder = ImageDecoder.newInstance(
            file.inputStream(),
            shot.cropBorders,
            TachiyomiImageDecoder.displayProfile,
        ) ?: return null
        val source = try {
            // Not the image on screen, somehow
            if (decoder.width != shot.imageWidth || decoder.height != shot.imageHeight) return null
            var sample = 1
            while (region.width() / (sample * 2) >= width) sample *= 2
            decoder.decode(region, sample) ?: return null
        } finally {
            decoder.recycle()
        }
        val sx = source.width.toFloat() / region.width()
        val sy = source.height.toFloat() / region.height()
        val sourceWidth = source.width
        val sourceHeight = source.height
        val pixels = IntArray(sourceWidth * sourceHeight)
        source.getPixels(pixels, 0, sourceWidth, 0, 0, sourceWidth, sourceHeight)
        source.recycle()
        val argb = BubbleImage.resize(
            pixels, sourceWidth, sourceHeight,
            (area.left - region.left) * sx, (area.top - region.top) * sy,
            (area.right - region.left) * sx, (area.bottom - region.top) * sy,
            width, height,
        )
        val stroke = (width / (area.width() * sx)).roundToInt().coerceIn(1, 3)
        BubbleImage.clean(argb, width, height, stroke)
        return cutOut(argb, width, height, bubble.found)
    }

    private fun cutOut(argb: IntArray, width: Int, height: Int, found: BubbleFinder.Found): Bitmap {
        BubbleImage.cutOut(argb, width, height, found.mask, found.width, found.height)
        return createBitmap(width, height).apply { setPixels(argb, 0, width, 0, 0, width, height) }
    }

    // endregion

    // region Showing

    private fun open(bubble: Bubble) {
        current = bubble
        closing = false
        onShown(true)
        animate(bubble, 1f, OPEN_DURATION, OvershootInterpolator(0.8f))
        sharpenJob?.cancel()
        sharpenJob = scope.launch {
            val sharp = withContext(Dispatchers.Default) { safely { sharpen(bubble) } }
            if (sharp != null && current === bubble) {
                bubble.picture = sharp
                pager.postInvalidateOnAnimation()
            }
        }
    }

    /** Puts the open bubble back on the page. */
    fun close() {
        val bubble = current ?: return
        if (closing) return
        closing = true
        animate(bubble, 0f, CLOSE_DURATION, FastOutSlowInInterpolator()) { drop() }
    }

    /** Opens the bubble [find] comes up with in place of [bubble], or just closes it if none. */
    private fun switch(bubble: Bubble, find: suspend () -> Bubble?) {
        if (job?.isActive == true) return
        job = scope.launch {
            val next = withContext(Dispatchers.Default) { safely { find() } }
            if (current !== bubble || closing) return@launch
            if (next == null || next.isSame(bubble) || !isCurrent(bubble.shot)) {
                close()
            } else {
                closing = true
                animate(bubble, 0f, SWITCH_DURATION, FastOutSlowInInterpolator()) { open(next) }
            }
        }
    }

    /** Takes the open bubble away at once, as the page is going. */
    fun drop() {
        firstTap = null
        shot = null
        animator?.run {
            removeAllListeners()
            cancel()
        }
        animator = null
        if (current == null) return
        current = null
        closing = false
        job?.cancel()
        sharpenJob?.cancel()
        onShown(false)
        pager.invalidate()
    }

    private fun animate(
        bubble: Bubble,
        to: Float,
        time: Long,
        curve: Interpolator,
        onEnd: () -> Unit = {},
    ) {
        animator?.run {
            removeAllListeners()
            cancel()
        }
        animator = ValueAnimator.ofFloat(bubble.progress, to).apply {
            duration = time
            interpolator = curve
            addUpdateListener {
                bubble.progress = it.animatedValue as Float
                pager.postInvalidateOnAnimation()
            }
            doOnEnd {
                bubble.progress = to
                animator = null
                onEnd()
            }
            start()
        }
    }

    private val drawn = RectF()
    private val shadow = RectF()
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)

    override fun draw(canvas: Canvas) {
        val bubble = current ?: return
        if (!isCurrent(bubble.shot)) {
            pager.post { if (current === bubble) drop() }
            return
        }
        val t = bubble.progress
        val shade = t.coerceIn(0f, 1f)
        bubble.at(t, drawn)
        canvas.drawColor(Color.argb((DIM * shade * 255).roundToInt(), 0, 0, 0))

        // A soft shadow below it, longer as it lifts
        paint.alpha = (SHADOW * shade * 255).roundToInt()
        val drop = 0.012f * pager.height * shade
        val blur = 0.008f * min(pager.width, pager.height) * shade
        for ((dx, dy) in SHADOW_OFFSETS) {
            shadow.set(drawn)
            shadow.offset(dx * blur, drop + dy * blur)
            canvas.drawBitmap(bubble.shape, null, shadow, paint)
        }
        paint.alpha = 255
        canvas.drawBitmap(bubble.picture, null, drawn, paint)
    }

    // endregion

    private companion object {
        /** How long a second tap may wait to hear whether it is on a bubble, in milliseconds. */
        const val MAX_WAIT = 120L

        const val OPEN_DURATION = 260L
        const val CLOSE_DURATION = 180L
        const val SWITCH_DURATION = 120L

        /** How much larger a bubble gets at most, and at least to be worth opening. */
        const val MAX_ZOOM = 3.2f
        const val MIN_ZOOM = 1.3f

        /** How much of the screen an open bubble may fill across and down. */
        const val FIT_WIDTH = 0.9f
        const val FIT_HEIGHT = 0.62f

        /** Largest side of an open bubble's picture, in pixels. */
        const val MAX_SIDE = 2048f

        /** A page scaled more than this, next to its normal size, is zoomed in. */
        const val HOME_SCALE = 1.02f
        const val MIN_SIDE = 100

        const val DIM = 0.45f
        const val SHADOW = 0.1f
        val SHADOW_OFFSETS = listOf(0f to 0f, 1f to 0f, -1f to 0f, 0f to 1f, 0f to -1f)
    }
}
