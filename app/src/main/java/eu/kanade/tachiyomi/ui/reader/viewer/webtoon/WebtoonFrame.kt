package eu.kanade.tachiyomi.ui.reader.viewer.webtoon

import android.content.Context
import android.graphics.Canvas
import android.graphics.PointF
import android.graphics.Rect
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.widget.FrameLayout
import androidx.core.graphics.withClip

/**
 * Frame layout which contains a [WebtoonRecyclerView]. It's needed to handle touch events,
 * because the recyclerview is scaled and its touch events are translated, which breaks the
 * detectors.
 *
 * TODO consider integrating this class into [WebtoonViewer].
 */
class WebtoonFrame(context: Context) : FrameLayout(context) {

    /**
     * Scale detector, either with pinch or quick scale.
     */
    private val scaleDetector = ScaleGestureDetector(context, ScaleListener())

    /**
     * Fling detector.
     */
    private val flingDetector = GestureDetector(context, FlingListener())

    var doubleTapZoom = true
        set(value) {
            field = value
            // Tegaki: no zoom while the strip is in two columns
            recycler?.doubleTapZoom = value && !twoColumns
            scaleDetector.isQuickScaleEnabled = value && !twoColumns
        }

    // KMK -->
    var pinchToZoom = true
        set(value) {
            field = value
            recycler?.pinchToZoom = value
        }
    // KMK <--

    var zoomOutDisabled = false
        set(value) {
            field = value
            recycler?.zoomOutDisabled = value
        }

    /**
     * Recycler view added in this frame.
     */
    private val recycler: WebtoonRecyclerView?
        get() = getChildAt(0) as? WebtoonRecyclerView

    // Tegaki -->
    /** Whether the user wants two columns. They're only used while the screen is wide enough. */
    var twoColumnsEnabled = false
        set(value) {
            if (field == value) return
            field = value
            requestLayout()
        }

    /**
     * Whether the strip is shown in two columns right now. The recycler is then one column wide
     * and twice the screen's height: its top half is drawn on the left, its bottom half on the right.
     */
    var twoColumns = false
        private set

    /** Called (posted) after [twoColumns] changes. */
    var twoColumnsChangedListener: ((Boolean) -> Unit)? = null

    private val columnGap = (16 * resources.displayMetrics.density).toInt()
    private var columnWidth = 0
    private var touchInRightColumn = false

    private fun wantsTwoColumns(width: Int, height: Int): Boolean {
        return twoColumnsEnabled &&
            resources.configuration.smallestScreenWidthDp >= 600 &&
            width * 4 >= height * 3
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val recycler = recycler
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val height = MeasureSpec.getSize(heightMeasureSpec)
        if (recycler != null && width > 0 && height > 0) {
            val columns = wantsTwoColumns(width, height)
            if (columns != twoColumns) {
                twoColumns = columns
                recycler.resetForColumns()
                recycler.doubleTapZoom = doubleTapZoom && !columns
                scaleDetector.isQuickScaleEnabled = doubleTapZoom && !columns
                post { twoColumnsChangedListener?.invoke(columns) }
            }
        }
        if (!twoColumns || recycler == null) {
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            return
        }
        columnWidth = (width - columnGap) / 2
        recycler.measure(
            MeasureSpec.makeMeasureSpec(columnWidth, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(height * 2, MeasureSpec.EXACTLY),
        )
        setMeasuredDimension(width, height)
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        val recycler = recycler
        if (!twoColumns || recycler == null) {
            super.onLayout(changed, left, top, right, bottom)
            return
        }
        recycler.layout(0, 0, recycler.measuredWidth, recycler.measuredHeight)
    }

    override fun dispatchDraw(canvas: Canvas) {
        val recycler = recycler
        if (!twoColumns || recycler == null) {
            super.dispatchDraw(canvas)
            return
        }
        val time = drawingTime
        canvas.withClip(0, 0, columnWidth, height) {
            drawChild(this, recycler, time)
        }
        val rightColumn = width - columnWidth
        canvas.withClip(rightColumn, 0, width, height) {
            translate(rightColumn.toFloat(), -height.toFloat())
            drawChild(this, recycler, time)
        }
    }

    /**
     * Where a point on the strip (in the recycler's own coordinates) is on screen, as fractions
     * of the frame's width and height. Only meaningful in two columns.
     */
    fun screenFraction(x: Float, y: Float): PointF {
        return if (y >= height) {
            PointF((x + width - columnWidth) / width, (y - height) / height)
        } else {
            PointF(x / width, y / height)
        }
    }
    // Tegaki <--

    /**
     * Dispatches a touch event to the detectors.
     */
    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        scaleDetector.onTouchEvent(ev)
        flingDetector.onTouchEvent(ev)

        // Tegaki: a gesture that starts in the right column goes to the strip's bottom half
        if (twoColumns) {
            if (ev.actionMasked == MotionEvent.ACTION_DOWN) touchInRightColumn = ev.x >= width / 2f
            if (touchInRightColumn) ev.offsetLocation(-(width - columnWidth).toFloat(), height.toFloat())
        }

        // Get the bounding box of the recyclerview and translate any motion events to be within it.
        // Used to allow scrolling outside the recyclerview.
        val recyclerRect = Rect()
        recycler?.getHitRect(recyclerRect) ?: return super.dispatchTouchEvent(ev)
        // Shrink the box to account for any rounding issues.
        recyclerRect.inset(1, 1)

        if (recyclerRect.right < recyclerRect.left || recyclerRect.bottom < recyclerRect.top) {
            return super.dispatchTouchEvent(ev)
        }

        ev.setLocation(
            ev.x.coerceIn(recyclerRect.left.toFloat(), recyclerRect.right.toFloat()),
            ev.y.coerceIn(recyclerRect.top.toFloat(), recyclerRect.bottom.toFloat()),
        )
        return super.dispatchTouchEvent(ev)
    }

    /**
     * Scale listener used to delegate events to the recycler view.
     */
    inner class ScaleListener : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScaleBegin(detector: ScaleGestureDetector): Boolean {
            // Tegaki: no zoom while the strip is in two columns
            if (twoColumns) return false
            recycler?.onScaleBegin()
            return true
        }

        override fun onScale(detector: ScaleGestureDetector): Boolean {
            recycler?.onScale(detector.scaleFactor)
            return true
        }

        override fun onScaleEnd(detector: ScaleGestureDetector) {
            recycler?.onScaleEnd()
        }
    }

    /**
     * Fling listener used to delegate events to the recycler view.
     */
    inner class FlingListener : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent): Boolean {
            return true
        }

        override fun onFling(
            e1: MotionEvent?,
            e2: MotionEvent,
            velocityX: Float,
            velocityY: Float,
        ): Boolean {
            recycler?.onManualScroll()
            return recycler?.zoomFling(velocityX.toInt(), velocityY.toInt()) ?: false
        }
    }
}
