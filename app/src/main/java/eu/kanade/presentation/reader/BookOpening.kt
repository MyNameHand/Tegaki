package eu.kanade.presentation.reader

import android.app.Activity
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import android.graphics.Paint
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.BlurredEdgeTreatment
import androidx.compose.ui.draw.blur
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toComposeRect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.window.layout.FoldingFeature
import androidx.window.layout.WindowInfoTracker
import coil3.imageLoader
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.toBitmap
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.asMangaCover
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Tegaki: a spread as the reader shows it once a foldable is unfolded, for [BookOpening].
 *
 * @param picture the page view as drawn, to blur; null where Android can't take one.
 * @param view where [picture] is, in the window.
 * @param book where the two pages are, in the window: the spine runs down its middle.
 * @param coverOnLeft whether the book's cover lies on the left page, as in right-to-left reading.
 */
class OpenSpread(
    val picture: ImageBitmap?,
    val view: Rect,
    val book: Rect,
    val coverOnLeft: Boolean,
) {
    companion object {
        /** The reader doesn't show a spread (long strip, one page at a time): nothing to open. */
        val None = OpenSpread(null, Rect.Zero, Rect.Zero, false)
    }
}

/**
 * Tegaki: "Opening animation". Played once when a foldable is unfolded mid-chapter: the reader comes
 * back with two pages, and opens like a book. If the cover was showing ("Show cover when folded"),
 * it lies over its page and swings up off it about the spine. The page underneath starts in shadow
 * and out of focus; light spreads over it from the spine as it sharpens. A tap skips it.
 *
 * @param spread the spread once it shows, or null while it loads.
 */
@Composable
fun BookOpening(
    withCover: Boolean,
    manga: Manga?,
    spread: () -> OpenSpread?,
    onDone: () -> Unit,
) {
    val context = LocalContext.current
    val done by rememberUpdatedState(onDone)
    var origin by remember { mutableStateOf(Offset.Zero) }
    var shown by remember { mutableStateOf<OpenSpread?>(null) }
    var cover by remember { mutableStateOf<Bitmap?>(null) }
    val progress = remember { Animatable(0f) }

    LaunchedEffect(Unit) {
        val coverLoad = if (withCover && manga != null) async { loadCover(context, manga) } else null
        // The pages are read again after the reader is recreated; it stays dark meanwhile
        val found = withTimeoutOrNull(MAX_WAIT) {
            var found = spread()
            while (found == null) {
                delay(FRAME)
                found = spread()
            }
            found
        }
        if (found == null || found.book.isEmpty) {
            coverLoad?.cancel()
            done()
            return@LaunchedEffect
        }
        cover = coverLoad?.let { withTimeoutOrNull(COVER_WAIT) { it.await() } }
        shown = found
        progress.animateTo(1f, tween(DURATION, easing = LinearEasing))
        done()
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .onGloballyPositioned { origin = it.positionInWindow() }
            .pointerInput(Unit) { detectTapGestures { done() } },
    ) {
        val spreadShown = shown
        if (spreadShown == null) {
            Canvas(Modifier.fillMaxSize()) { drawRect(Color.Black) }
            return@Box
        }
        val t = progress.value
        val book = spreadShown.book.translate(-origin)
        val page = book.page(spreadShown.coverOnLeft)

        // The page under the cover, out of focus at first
        val picture = spreadShown.picture
        if (picture != null) {
            val view = spreadShown.view.translate(-origin)
            val focus = LinearOutSlowInEasing.transform(t)
            Canvas(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer { alpha = 1f - smoothstep(0.7f, 1f, t) }
                    .blur(MAX_BLUR * (1f - focus), BlurredEdgeTreatment.Rectangle),
            ) {
                val sx = picture.width / view.width
                val sy = picture.height / view.height
                drawImage(
                    image = picture,
                    srcOffset = IntOffset(((page.left - view.left) * sx).roundToInt(), ((page.top - view.top) * sy).roundToInt()),
                    srcSize = IntSize((page.width * sx).roundToInt(), (page.height * sy).roundToInt()),
                    dstOffset = IntOffset(page.left.roundToInt(), page.top.roundToInt()),
                    dstSize = IntSize(page.width.roundToInt(), page.height.roundToInt()),
                )
            }
        }

        Canvas(Modifier.fillMaxSize()) {
            // The rest of the screen wakes at once
            clipRect(page.left, page.top, page.right, page.bottom, ClipOp.Difference) {
                drawRect(Color.Black.copy(alpha = 1f - smoothstep(0f, 0.2f, t)))
            }
            drawShade(page, spreadShown.coverOnLeft, t)
            cover?.let { drawCover(it, page, spreadShown.coverOnLeft, t) }
        }
    }
}

/** The half of the book the cover lies on. */
private fun Rect.page(coverOnLeft: Boolean): Rect =
    if (coverOnLeft) copy(right = center.x) else copy(left = center.x)

/** Shadow over the page, falling back from the spine to the outer edge as the cover lifts. */
private fun DrawScope.drawShade(page: Rect, coverOnLeft: Boolean, t: Float) {
    val depth = MAX_SHADE * (1f - smoothstep(0.85f, 1f, t))
    if (depth <= 0f) return
    // Where the light has reached: the spine is 0, the outer edge 1
    val front = -0.3f + 1.6f * FastOutSlowInEasing.transform(t)
    val stops = Array(SHADE_STOPS + 1) { i ->
        val u = i.toFloat() / SHADE_STOPS
        u to Color.Black.copy(alpha = depth * smoothstep(front - 0.35f, front, u))
    }
    val spine = if (coverOnLeft) page.right else page.left
    val outer = if (coverOnLeft) page.left else page.right
    drawRect(
        brush = Brush.horizontalGradient(*stops, startX = spine, endX = outer),
        topLeft = page.topLeft,
        size = page.size,
    )
}

/** The cover swinging up off its page about the spine, toward the reader, and fading as it goes. */
private fun DrawScope.drawCover(cover: Bitmap, page: Rect, coverOnLeft: Boolean, t: Float) {
    val alpha = 1f - smoothstep(0.4f, 0.62f, t)
    if (alpha <= 0f) return
    val angle = (PI / 2 * FastOutSlowInEasing.transform((t / 0.62f).coerceAtMost(1f))).toFloat()
    val spine = if (coverOnLeft) page.right else page.left
    val outer = if (coverOnLeft) page.left else page.right
    // The free edge rises toward the reader, so it grows in perspective
    val depth = 3f * maxOf(size.width, size.height)
    val lift = page.width * sin(angle)
    val scale = depth / (depth - lift)
    val center = this.center
    val edgeX = center.x + (spine + (outer - spine) * cos(angle) - center.x) * scale
    val edgeTop = center.y + (page.top - center.y) * scale
    val edgeBottom = center.y + (page.bottom - center.y) * scale
    val quad = if (coverOnLeft) {
        floatArrayOf(edgeX, edgeTop, spine, page.top, spine, page.bottom, edgeX, edgeBottom)
    } else {
        floatArrayOf(spine, page.top, edgeX, edgeTop, edgeX, edgeBottom, spine, page.bottom)
    }
    val w = page.width
    val h = page.height
    val matrix = Matrix().apply { setPolyToPoly(floatArrayOf(0f, 0f, w, 0f, w, h, 0f, h), 0, quad, 0, 4) }

    // Cropped to the page's shape, like a book's cover
    val crop = min(cover.width / w, cover.height / h)
    val cw = w * crop
    val ch = h * crop
    val src = android.graphics.Rect(
        ((cover.width - cw) / 2).roundToInt(),
        ((cover.height - ch) / 2).roundToInt(),
        ((cover.width + cw) / 2).roundToInt(),
        ((cover.height + ch) / 2).roundToInt(),
    )
    drawIntoCanvas { canvas ->
        val native = canvas.nativeCanvas
        val save = native.save()
        native.concat(matrix)
        val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG).apply { this.alpha = (alpha * 255).roundToInt() }
        native.drawBitmap(cover, src, android.graphics.RectF(0f, 0f, w, h), paint)
        // Less light falls on it as it turns away from the screen
        paint.color = android.graphics.Color.BLACK
        paint.alpha = (alpha * 0.35f * sin(angle) * 255).roundToInt()
        native.drawRect(0f, 0f, w, h, paint)
        native.restoreToCount(save)
    }
}

private suspend fun loadCover(context: Context, manga: Manga): Bitmap? {
    val request = ImageRequest.Builder(context).data(manga.asMangaCover()).build()
    return (context.imageLoader.execute(request) as? SuccessResult)?.image?.toBitmap()
}

/**
 * Tegaki: a soft shadow down the spine of a spread while a foldable is partly open, deepest half
 * open and gone once it lies flat, like the fold of a book held open. Part of "Opening animation".
 */
@Composable
fun SpineShadow(twoPages: Boolean) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R || !twoPages) return
    val activity = LocalContext.current as? Activity ?: return
    val hinge by produceState<Rect?>(null, activity) {
        WindowInfoTracker.getOrCreate(activity).windowLayoutInfo(activity).collect { info ->
            value = info.displayFeatures
                .filterIsInstance<FoldingFeature>()
                .firstOrNull { it.orientation == FoldingFeature.Orientation.VERTICAL }
                ?.bounds
                ?.toComposeRect()
        }
    }
    val angle by hingeAngle(activity)
    val strength by animateFloatAsState(((FLAT_ANGLE - angle) / OPEN_RANGE).coerceIn(0f, 1f), label = "spine")
    val fold = hinge ?: return
    var origin by remember { mutableStateOf(Offset.Zero) }
    Canvas(
        Modifier
            .fillMaxSize()
            .onGloballyPositioned { origin = it.positionInWindow() },
    ) {
        if (strength < 0.01f) return@Canvas
        val x = fold.center.x - origin.x
        val half = size.width * SPINE_WIDTH
        drawRect(
            brush = Brush.horizontalGradient(
                0f to Color.Transparent,
                0.5f to Color.Black.copy(alpha = 0.4f * strength),
                1f to Color.Transparent,
                startX = x - half,
                endX = x + half,
            ),
            topLeft = Offset(x - half, 0f),
            size = Size(half * 2, size.height),
        )
        drawLine(
            color = Color.Black.copy(alpha = 0.35f * strength),
            start = Offset(x, 0f),
            end = Offset(x, size.height),
            strokeWidth = 1.5.dp.toPx(),
        )
    }
}

/** How far open the hinge is, in degrees: 180 is flat. */
@RequiresApi(Build.VERSION_CODES.R)
@Composable
private fun hingeAngle(activity: Activity) = produceState(FLAT, activity) {
    val sensors = activity.getSystemService(SensorManager::class.java)
    val sensor = sensors?.getDefaultSensor(Sensor.TYPE_HINGE_ANGLE)
    if (sensors == null || sensor == null) return@produceState
    val listener = object : SensorEventListener {
        override fun onSensorChanged(event: SensorEvent) {
            value = event.values[0]
        }

        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
    }
    sensors.registerListener(listener, sensor, SensorManager.SENSOR_DELAY_UI)
    awaitDispose { sensors.unregisterListener(listener) }
}

private fun smoothstep(from: Float, to: Float, x: Float): Float {
    val t = ((x - from) / (to - from)).coerceIn(0f, 1f)
    return t * t * (3 - 2 * t)
}

private const val MAX_WAIT = 1500L
private const val COVER_WAIT = 300L
private const val FRAME = 32L
private const val DURATION = 800
private val MAX_BLUR = 24.dp
private const val MAX_SHADE = 0.92f
private const val SHADE_STOPS = 12

private const val FLAT = 180f

/** Below this angle the spine shows, fully by [OPEN_RANGE] degrees less. */
private const val FLAT_ANGLE = 172f
private const val OPEN_RANGE = 50f

/** Half the shadow's width, as a share of the screen's. */
private const val SPINE_WIDTH = 0.05f
