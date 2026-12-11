package eu.kanade.tachiyomi.ui.reader.viewer.pager

import android.content.Context
import android.graphics.Canvas
import android.os.Parcelable
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.ViewConfiguration
import androidx.viewpager.widget.DirectionalViewPager
import eu.kanade.tachiyomi.ui.reader.viewer.GestureDetectorWithLongTap
import kotlin.math.abs

/**
 * Pager implementation that listens for tap and long tap and allows temporarily disabling touch
 * events in order to work with child views that need to disable touch events on this parent. The
 * pager can also be declared to be vertical by creating it with [isHorizontal] to false.
 */
open class Pager(
    context: Context,
    isHorizontal: Boolean = true,
) : DirectionalViewPager(context, isHorizontal) {

    /**
     * Tap listener function to execute when a tap is detected.
     */
    var tapListener: ((MotionEvent) -> Unit)? = null

    /**
     * Long tap listener function to execute when a long tap is detected.
     */
    var longTapListener: ((MotionEvent) -> Boolean)? = null

    // SY -->
    var isRestoring = false

    override fun onRestoreInstanceState(state: Parcelable?) {
        isRestoring = true
        val currentItem = currentItem
        super.onRestoreInstanceState(state)
        setCurrentItem(currentItem, false)
        isRestoring = false
    }
    // SY <--

    // KMK -->
    /** Tegaki: pages turn sideways (left-to-right or right-to-left). */
    val isSideways = isHorizontal

    /** Tegaki: drawn in place of the pages while it is active, see [PagerCurl]. */
    interface Overlay {
        val isActive: Boolean
        fun onTouch(ev: MotionEvent)
        fun draw(canvas: Canvas)
    }

    var overlay: Overlay? = null

    /** Tegaki: drawn over the pages, with first pick of touches, see [BubbleZoom]. */
    interface TopLayer {
        /** Whether a touch is this layer's; once it goes down as such, the pages see none of it. */
        fun onTouch(ev: MotionEvent): Boolean
        fun draw(canvas: Canvas)
    }

    var topLayer: TopLayer? = null

    /**
     * Tegaki: whether the page at a position may be turned to now; a swipe toward one that may not
     * doesn't move the pager at all. Null when every page may.
     */
    var canTurnTo: ((Int) -> Boolean)? = null

    private val turnSlop = ViewConfiguration.get(context).scaledTouchSlop
    private var downX = 0f
    private var swipeChecked = false
    private var swipeBlocked = false

    /** Decides, once a swipe has picked a direction, whether it may turn the page that way. */
    private fun checkSwipe(ev: MotionEvent) {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = ev.x
                swipeChecked = false
                swipeBlocked = false
            }
            MotionEvent.ACTION_MOVE -> {
                val canTurnTo = canTurnTo ?: return
                if (swipeChecked || !isSideways) return
                val dx = ev.x - downX
                if (abs(dx) <= turnSlop) return
                swipeChecked = true
                // A finger moving left brings in the page on the right
                swipeBlocked = !canTurnTo(currentItem + if (dx < 0) 1 else -1)
            }
        }
    }

    override fun dispatchDraw(canvas: Canvas) {
        val overlay = overlay?.takeIf { it.isActive }
        if (overlay == null) super.dispatchDraw(canvas)
        // The canvas scrolls with the pages; these stay put
        val save = canvas.save()
        canvas.translate(scrollX.toFloat(), scrollY.toFloat())
        overlay?.draw(canvas)
        topLayer?.draw(canvas)
        canvas.restoreToCount(save)
    }
    // KMK <--

    /**
     * Gesture listener that implements tap and long tap events.
     */
    private val gestureListener = object : GestureDetectorWithLongTap.Listener() {
        override fun onSingleTapConfirmed(ev: MotionEvent): Boolean {
            tapListener?.invoke(ev)
            return true
        }

        override fun onLongTapConfirmed(ev: MotionEvent) {
            val listener = longTapListener
            if (listener != null && listener.invoke(ev)) {
                performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            }
        }
    }

    /**
     * Gesture detector which handles motion events.
     */
    private val gestureDetector = GestureDetectorWithLongTap(context, gestureListener)

    /**
     * Whether the gesture detector is currently enabled.
     */
    private var isGestureDetectorEnabled = true

    /**
     * Dispatches a touch event.
     */
    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        // KMK -->
        if (topLayer?.onTouch(ev) == true) {
            // Drop the first tap of a double tap, or it would still turn the page
            if (ev.actionMasked == MotionEvent.ACTION_DOWN) {
                val cancel = MotionEvent.obtain(ev).apply { action = MotionEvent.ACTION_CANCEL }
                gestureDetector.onTouchEvent(cancel)
                cancel.recycle()
            }
            return true
        }
        overlay?.onTouch(ev)
        checkSwipe(ev)
        // KMK <--
        val handled = super.dispatchTouchEvent(ev)
        if (isGestureDetectorEnabled) {
            gestureDetector.onTouchEvent(ev)
        }
        return handled
    }

    /**
     * Whether the given [ev] should be intercepted. Only used to prevent crashes when child
     * views manipulate [requestDisallowInterceptTouchEvent].
     */
    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        // KMK -->
        if (swipeBlocked) return false
        // KMK <--
        return try {
            super.onInterceptTouchEvent(ev)
        } catch (e: IllegalArgumentException) {
            false
        }
    }

    /**
     * Handles a touch event. Only used to prevent crashes when child views manipulate
     * [requestDisallowInterceptTouchEvent].
     */
    override fun onTouchEvent(ev: MotionEvent): Boolean {
        // KMK -->
        if (swipeBlocked) {
            when (ev.actionMasked) {
                // Lifting the finger mustn't fling to the page; a turn already under way finishes
                MotionEvent.ACTION_UP -> {
                    val cancel = MotionEvent.obtain(ev).apply { action = MotionEvent.ACTION_CANCEL }
                    try {
                        super.onTouchEvent(cancel)
                    } catch (_: RuntimeException) {
                    } finally {
                        cancel.recycle()
                    }
                }
                MotionEvent.ACTION_CANCEL -> try {
                    super.onTouchEvent(ev)
                } catch (_: RuntimeException) {
                }
            }
            return true
        }
        // KMK <--
        return try {
            super.onTouchEvent(ev)
        } catch (e: NullPointerException) {
            false
        } catch (e: IndexOutOfBoundsException) {
            false
        } catch (e: IllegalArgumentException) {
            false
        }
    }

    /**
     * Executes the given key event when this pager has focus. Just do nothing because the reader
     * already dispatches key events to the viewer and has more control than this method.
     */
    override fun executeKeyEvent(event: KeyEvent): Boolean {
        // Disable viewpager's default key event handling
        return false
    }

    /**
     * Enables or disables the gesture detector.
     */
    fun setGestureDetectorEnabled(enabled: Boolean) {
        isGestureDetectorEnabled = enabled
    }
}
