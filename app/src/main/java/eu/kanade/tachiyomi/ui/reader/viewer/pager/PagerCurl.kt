package eu.kanade.tachiyomi.ui.reader.viewer.pager

import android.animation.ValueAnimator
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Picture
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import androidx.annotation.RequiresApi
import androidx.core.animation.doOnEnd
import androidx.core.view.children
import androidx.interpolator.view.animation.FastOutSlowInInterpolator
import androidx.viewpager.widget.ViewPager
import com.davemorrissey.labs.subscaleview.SubsamplingScaleImageView
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.widget.ViewPagerAdapter
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat
import kotlin.math.max
import kotlin.math.min

/**
 * Tegaki: draws a page curl over the pager while a page is being turned, Google Play Books style.
 * The pager still does the turning (drag, fling, settle, page selection); while it is between two
 * pages this draws, from pictures of both, the sheet curling over by as much as the pager has
 * scrolled. A tap or key turn animates the curl itself, then moves the pager in one step.
 *
 * Only for left-to-right and right-to-left pagers, on Android 13 and later (runtime shaders).
 */
@RequiresApi(Build.VERSION_CODES.TIRAMISU)
class PagerCurl(
    private val pager: Pager,
    private val mirror: Boolean,
    /** Whether the curl is switched on. */
    private val enabled: () -> Boolean,
    /** The pager's item at a position: a page or pair of pages, or a chapter transition. */
    private val itemAt: (Int) -> Pair<Any, Any?>?,
    /** Whether the pager shows two pages at a time, so every item turns about the spine. */
    private val twoPages: () -> Boolean = { false },
    /** Whether a page still loading can't be turned to (see [isReady]). */
    private val waitForPages: () -> Boolean = { false },
) : Pager.Overlay {

    private val renderer by lazy {
        try {
            PageCurlRenderer()
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e) { "Page curl unavailable" }
            null
        }
    }

    /** The left of the two pager positions being turned between, and pictures of both. */
    private var left = -1
    private var shotLeft: Bitmap? = null
    private var shotRight: Bitmap? = null
    private var dual = false

    /** Whether each picture was taken with its page fully loaded, see [refresher]. */
    private var loadedLeft = true
    private var loadedRight = true

    /** Where the turning page's picture is, normalised: left, top, right, bottom. */
    private var pageBounds = FULL
    private var paper = Color.WHITE

    /** How far the pager is from [left] toward the position on its right, 0 to 1. */
    private var offset = 0f

    override var isActive = false
        private set

    // The finger, in pager pixels
    private var held = false
    private var downY = 0f
    private var lastY = 0f
    private var releaseT: Float? = null
    private var releaseDy = 0f

    /** The pager is moving because of a drag (or settling after one), not by itself. */
    private var dragging = false
    private var animator: ValueAnimator? = null

    val pageChangeListener = object : ViewPager.SimpleOnPageChangeListener() {
        override fun onPageScrolled(position: Int, positionOffset: Float, positionOffsetPixels: Int) {
            if (animator != null || !dragging) return
            show(position, positionOffset)
        }

        override fun onPageScrollStateChanged(state: Int) {
            when (state) {
                ViewPager.SCROLL_STATE_DRAGGING -> {
                    finishTurn()
                    dragging = enabled()
                }
                ViewPager.SCROLL_STATE_IDLE -> {
                    dragging = false
                    if (animator == null) hide()
                }
            }
        }
    }

    override fun onTouch(ev: MotionEvent) {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                held = true
                downY = ev.y
                lastY = ev.y
                releaseT = null
                releaseDy = 0f
            }
            MotionEvent.ACTION_MOVE -> lastY = ev.y
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (held && isActive) {
                    releaseT = turned()
                    releaseDy = fingerDy()
                }
                held = false
            }
        }
    }

    /**
     * Turns one page toward [delta] (+1 right, -1 left) with the curl. False when it can't, and the
     * caller should move the pager itself.
     */
    fun turn(delta: Int): Boolean {
        if (!enabled() || renderer == null) return false
        finishTurn()
        val current = pager.currentItem
        val target = current + delta
        val count = pager.adapter?.count ?: 0
        if (target !in 0..<count || pager.width == 0) return false
        // Not turned at all, rather than onto a page that isn't there yet
        if (waitForPages() && !isReady(target)) return true
        val left = min(current, target)
        if (!capture(left)) return false
        val from = if (current == left) 0f else 1f
        offset = from
        isActive = true
        animator = ValueAnimator.ofFloat(from, 1f - from).apply {
            duration = TURN_DURATION
            interpolator = FastOutSlowInInterpolator()
            addUpdateListener {
                offset = it.animatedValue as Float
                pager.postInvalidateOnAnimation()
            }
            doOnEnd {
                animator = null
                pager.setCurrentItem(target, false)
                hide()
            }
            start()
        }
        return true
    }

    /**
     * Whether the page at [position] can be turned to without showing blank: it has loaded (or
     * failed, so its error shows). Past either end it's up to the pager.
     */
    fun isReady(position: Int): Boolean {
        if (itemAt(position) == null) return true
        val view = viewAt(position) ?: return false
        return isLoaded(view)
    }

    /** Ends a running tap turn at once, landing on its page. */
    fun finishTurn() {
        animator?.end()
    }

    private fun show(position: Int, positionOffset: Float) {
        if (renderer == null) return
        if (position != left || shotLeft == null || shotRight == null) {
            if (!capture(position)) {
                hide()
                return
            }
        }
        offset = positionOffset
        isActive = true
        pager.postInvalidateOnAnimation()
    }

    private fun hide() {
        pager.removeCallbacks(refresher)
        if (!isActive && shotLeft == null) return
        isActive = false
        left = -1
        pageBounds = FULL
        shotLeft = null
        shotRight = null
        renderer?.release()
        pager.invalidate()
    }

    /** Takes pictures of the pages at [position] and the one on its right. */
    private fun capture(position: Int): Boolean {
        val leftView = viewAt(position) ?: return false
        val rightView = viewAt(position + 1) ?: return false
        paper = background()
        return try {
            shotLeft = snapshot(leftView)
            shotRight = snapshot(rightView)
            loadedLeft = isLoaded(leftView)
            loadedRight = isLoaded(rightView)
            left = position
            // A page on its own in two-page view sits on its side of the spread, so it turns the same way
            dual = twoPages() || itemAt(position)?.second != null || itemAt(position + 1)?.second != null
            updateBounds(leftView, rightView)
            pager.removeCallbacks(refresher)
            if (!loadedLeft || !loadedRight) pager.postDelayed(refresher, REFRESH_INTERVAL)
            true
        } catch (e: Exception) {
            logcat(LogPriority.WARN, e) { "Page curl snapshot" }
            false
        }
    }

    private fun updateBounds(leftView: View, rightView: View) {
        // The page that turns away is the earlier one
        val (earlier, later) = if (mirror) rightView to leftView else leftView to rightView
        pageBounds = imageBounds(earlier) ?: imageBounds(later) ?: FULL
    }

    /**
     * A page that was still loading when its picture was taken is pictured again once it has
     * loaded, so a quick turn shows it as soon as it can instead of a blank page.
     */
    private val refresher = object : Runnable {
        override fun run() {
            if (left < 0 || (loadedLeft && loadedRight)) return
            val leftView = viewAt(left)
            val rightView = viewAt(left + 1)
            try {
                if (!loadedLeft && leftView != null && isLoaded(leftView)) {
                    shotLeft = snapshot(leftView)
                    loadedLeft = true
                }
                if (!loadedRight && rightView != null && isLoaded(rightView)) {
                    shotRight = snapshot(rightView)
                    loadedRight = true
                }
            } catch (e: Exception) {
                logcat(LogPriority.WARN, e) { "Page curl snapshot" }
            }
            if (leftView != null && rightView != null) updateBounds(leftView, rightView)
            pager.invalidate()
            if (!loadedLeft || !loadedRight) pager.postDelayed(this, REFRESH_INTERVAL)
        }
    }

    /**
     * Whether the page's picture is final: its image is showing, or its error is. A page being
     * Ready isn't enough: two pages are then still being joined into one image, which takes a
     * moment, and a picture taken meanwhile would stay blank.
     */
    private fun isLoaded(view: View): Boolean {
        val holder = view as? PagerPageHolder ?: return true
        if (holder.page.status is Page.State.Error) return true
        return holder.isImageShown
    }

    private fun viewAt(position: Int): View? {
        val item = itemAt(position) ?: return null
        return pager.children.firstOrNull {
            val shown = (it as? ViewPagerAdapter.PositionableView)?.item
            shown == item || shown == item.first
        }
    }

    /**
     * The page as it would be on screen, over the reader's background. Recorded as a picture and
     * rendered by the GPU, since pages are hardware bitmaps that a software canvas can't draw.
     */
    private fun snapshot(view: View): Bitmap {
        val picture = Picture()
        val canvas = picture.beginRecording(pager.width, pager.height)
        canvas.drawColor(paper)
        view.draw(canvas)
        picture.endRecording()
        return Bitmap.createBitmap(picture)
    }

    /**
     * Where the page's image is drawn, as a fraction of the pager, so the sheet that turns is the
     * page itself rather than the screen around it. Null for anything that isn't a ready image.
     */
    private fun imageBounds(holder: View): FloatArray? {
        val image = findImage(holder) ?: return null
        if (!image.isReady || image.sWidth <= 0 || image.sHeight <= 0) return null
        val topLeft = image.sourceToViewCoord(0f, 0f) ?: return null
        val bottomRight = image.sourceToViewCoord(image.sWidth.toFloat(), image.sHeight.toFloat()) ?: return null
        // From the image view's own corner to the holder's
        var dx = 0f
        var dy = 0f
        var view: View = image
        while (view !== holder) {
            dx += view.left - view.scrollX
            dy += view.top - view.scrollY
            view = view.parent as? View ?: return null
        }
        val width = pager.width.toFloat()
        val height = pager.height.toFloat()
        var left = ((min(topLeft.x, bottomRight.x) + dx) / width).coerceIn(0f, 1f)
        var right = ((max(topLeft.x, bottomRight.x) + dx) / width).coerceIn(0f, 1f)
        val top = ((min(topLeft.y, bottomRight.y) + dy) / height).coerceIn(0f, 1f)
        val bottom = ((max(topLeft.y, bottomRight.y) + dy) / height).coerceIn(0f, 1f)
        if (right - left < 0.05f || bottom - top < 0.05f) return null
        if (mirror) {
            // Into the curl's frame, where the hinge is on the left
            left = 1f - right.also { right = 1f - left }
        }
        return floatArrayOf(left, top, right, bottom)
    }

    private fun findImage(view: View): SubsamplingScaleImageView? {
        if (view is SubsamplingScaleImageView) return view
        if (view !is ViewGroup) return null
        return view.children.firstNotNullOfOrNull(::findImage)
    }

    /** The colour behind the pager: the reader's theme background. */
    private fun background(): Int {
        var view: View? = pager
        while (view != null) {
            val color = (view.background as? ColorDrawable)?.color
            if (color != null && Color.alpha(color) == 0xFF) return color
            view = view.parent as? View
        }
        return Color.BLACK
    }

    /** How far the earlier page has turned away, 0 lying flat to 1 turned over. */
    private fun turned() = if (mirror) 1f - offset else offset

    private fun fingerDy(): Float {
        val height = pager.height.takeIf { it > 0 } ?: return 0f
        val aspect = height.toFloat() / pager.width
        return (lastY - downY) / height * aspect
    }

    override fun draw(canvas: Canvas) {
        val renderer = renderer ?: return
        val shotLeft = shotLeft ?: return
        val shotRight = shotRight ?: return
        val width = pager.width
        val height = pager.height
        if (width == 0 || height == 0) return
        val aspect = height.toFloat() / width
        val t = turned()
        val sheet = pageBounds.let { CurlGeometry.sheet(dual, it[0], it[1], it[2], it[3]) }
        val grabbed = animator == null
        val dy = CurlGeometry.cornerDy(
            sheet = sheet,
            aspect = aspect,
            t = t,
            grabbed = grabbed,
            held = held,
            fingerDy = if (held) fingerDy() else releaseDy,
            releaseT = releaseT,
        )
        val fold = CurlGeometry.fold(
            sheet = sheet,
            aspect = aspect,
            t = t,
            grabY = if (grabbed) downY / height else null,
            dy = dy,
        )
        // In the curl's frame the earlier page turns away: the left one reading left to right
        val pageA = if (mirror) shotRight else shotLeft
        val pageB = if (mirror) shotLeft else shotRight
        try {
            renderer.draw(canvas, width, height, pageA, pageB, sheet, fold, t, mirror, paper)
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e) { "Page curl draw" }
        }
    }

    fun destroy() {
        animator?.removeAllListeners()
        animator?.cancel()
        animator = null
        hide()
    }

    private companion object {
        const val TURN_DURATION = 450L
        const val REFRESH_INTERVAL = 80L
        val FULL = floatArrayOf(0f, 0f, 1f, 1f)
    }
}
