/*
 * Tegaki: the page curl's geometry and shading, adapted from TransitionCurl in webgpuviewer
 * (https://github.com/mpreg-ca/webgpuviewer, tag 49), as carried by Foldchiyomi
 * (https://github.com/GarrettKK/Foldchiyomi). Ported from Kotlin + WGSL on WebGPU to Kotlin + AGSL
 * on Android's own renderer, so no native library or GPU stack is added.
 *
 * MIT License
 *
 * Copyright (c) 2026 w
 *
 * Permission is hereby granted, free of charge, to any person obtaining a copy
 * of this software and associated documentation files (the "Software"), to deal
 * in the Software without restriction, including without limitation the rights
 * to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
 * copies of the Software, and to permit persons to whom the Software is
 * furnished to do so, subject to the following conditions:
 *
 * The above copyright notice and this permission notice shall be included in all
 * copies or substantial portions of the Software.
 *
 * THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
 * IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
 * FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
 * AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
 * LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
 * OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
 * SOFTWARE.
 */
package eu.kanade.tachiyomi.ui.reader.viewer.pager

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.os.Build
import androidx.annotation.RequiresApi
import kotlin.math.PI
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * A page curl in the manner of Google Play Books: the page is taken by its edge or corner and
 * rolls over after the finger, showing its back, casting a shadow on the page it uncovers.
 *
 * Worked in a canonical frame where the turning sheet is hinged on its left and turns leftward;
 * right-to-left reading mirrors x in and out of it. Page A, the earlier page, is the one that turns
 * away and page B lies under it, so a backward turn is a forward one played in reverse.
 *
 * Distances are in surface widths, y scaled by height over width, so the roll stays round.
 */
internal object CurlGeometry {

    /** Curl radius at its largest, as a fraction of the sheet's width. */
    private const val RADIUS = 0.085f

    /** How close to the top or bottom a grab counts as taking the corner itself. */
    private const val CORNER_SNAP = 0.14f

    /** How far a tap-driven turn lifts its corner, as a fraction of the sheet's height. */
    private const val AUTO_LIFT = 0.16f

    /** The turning sheet, in canonical normalised coordinates (y not yet scaled). */
    class Sheet(
        val y1: Float,
        val x2: Float,
        val y2: Float,
        /** Where it is hinged: its own left edge. */
        val hinge: Float,
        /** A book spread: the back of the leaf is page B's other half, not A seen through. */
        val dual: Boolean,
    )

    /** The fold for one frame, in canonical metric coordinates. */
    class Fold(
        val axisX: Float,
        val axisY: Float,
        /** Unit normal of the fold, pointing into the part that has lifted. */
        val nx: Float,
        val ny: Float,
        val radius: Float,
        /** How much the lifted sheet shades what is under it, 0 lying flat either way. */
        val lift: Float,
    )

    /**
     * The sheet for a page shown at [left], [top], [right], [bottom] (canonical, normalised). A
     * single page turns whole, hinged on its inner edge; a spread turns its outer leaf, hinged on
     * the spine, which is the middle of the two pages Tegaki joins into one picture.
     */
    fun sheet(
        dual: Boolean,
        left: Float = 0f,
        top: Float = 0f,
        right: Float = 1f,
        bottom: Float = 1f,
    ): Sheet {
        if (dual) {
            val spine = (left + right) * 0.5f
            return Sheet(y1 = top, x2 = max(right, spine + 1e-3f), y2 = bottom, hinge = spine, dual = true)
        }
        return Sheet(y1 = top, x2 = max(right, left + 1e-3f), y2 = bottom, hinge = left, dual = false)
    }

    fun smoothstep(x: Float): Float {
        val e = x.coerceIn(0f, 1f)
        return e * e * (3f - 2f * e)
    }

    /**
     * How far the grabbed corner is moved up or down: lifted a little on a tap-driven turn
     * ([grabbed] false), following the finger while it is held, and easing back out after it lets
     * go at [releaseT] so the page lands flat.
     *
     * @param fingerDy the finger's vertical travel, metric.
     */
    fun cornerDy(
        sheet: Sheet,
        aspect: Float,
        t: Float,
        grabbed: Boolean,
        held: Boolean,
        fingerDy: Float,
        releaseT: Float?,
    ): Float = when {
        !grabbed -> -AUTO_LIFT * (sheet.y2 - sheet.y1) * aspect * sin(PI * t).toFloat()
        // Eased in, so the curl never starts already lifted
        held -> fingerDy * smoothstep(t / 0.06f)
        releaseT == null -> 0f
        else -> {
            val envelope = when {
                t <= releaseT -> if (releaseT > 1e-4f) t / releaseT else 0f
                else -> if (releaseT < 1f - 1e-4f) (1f - t) / (1f - releaseT) else 0f
            }
            fingerDy * smoothstep(releaseT / 0.06f) * envelope
        }
    }

    /**
     * Where the fold lies when page A has turned [t] of the way (0 flat, 1 turned over). The
     * grabbed point of the outer edge, at height [grabY] (0 top, 1 bottom; null for the bottom
     * corner), travels across with the turn and [dy] up or down; the fold lies between it and where
     * it started, rolled round a cylinder set back half its circumference so the corner still lands
     * there. Nothing on the hinge moves: the corner is held within reach of both ends of it.
     */
    fun fold(sheet: Sheet, aspect: Float, t: Float, grabY: Float?, dy: Float): Fold {
        val sx1 = sheet.hinge
        val sx2 = sheet.x2
        val sy1 = sheet.y1 * aspect
        val sy2 = sheet.y2 * aspect
        val width = sx2 - sx1

        // Turned over is the outer edge mirrored across the hinge, two sheet widths off. A leaf of a
        // spread is about half the surface, so that is the finger's own travel; a single page needs
        // twice it, so the corner starts at the finger's pace and gains toward the end.
        val travel = 2f * width
        val pace = min(1f, 1f / travel)
        val eased = pace * t + (1f - pace) * t * t
        val px = sx2 - travel * eased

        val height = sheet.y2 - sheet.y1
        var grab = (grabY ?: sheet.y2).coerceIn(sheet.y1, sheet.y2)
        if (grab - sheet.y1 < CORNER_SNAP * height) grab = sheet.y1
        if (sheet.y2 - grab < CORNER_SNAP * height) grab = sheet.y2
        val gy = grab * aspect

        val p0x = sx2
        val p0y = gy
        var cx = px
        var cy = gy + dy
        repeat(3) {
            for (hy in floatArrayOf(sy1, sy2)) {
                val reach = hypot(p0x - sx1, p0y - hy)
                val vx = cx - sx1
                val vy = cy - hy
                val l = hypot(vx, vy)
                if (l > reach && l > 0f) {
                    cx = sx1 + vx * reach / l
                    cy = hy + vy * reach / l
                }
            }
        }

        val lift = smoothstep(t / 0.05f) * (1f - smoothstep((t - 0.9f) / 0.1f))
        val dx = p0x - cx
        val dyc = p0y - cy
        val dist = hypot(dx, dyc)
        if (dist < 1e-5f) {
            // Lying flat: a fold past the far edge leaves the whole sheet where it is
            return Fold(sx2 + 10f, 0f, 1f, 0f, 1e-4f, 0f)
        }
        val nx = dx / dist
        val ny = dyc / dist
        // Rolled tightest never: large enough to read as paper, small enough to land flat
        val radius = max(
            min(RADIUS * max(width, 0.3f), dist * 0.2f) * (1f - smoothstep((t - 0.8f) / 0.2f)),
            1e-4f,
        )
        val mx = (p0x + cx) * 0.5f
        val my = (p0y + cy) * 0.5f
        val back = PI.toFloat() * radius * 0.5f
        return Fold(mx - nx * back, my - ny * back, nx, ny, radius, lift)
    }

    private fun hypot(x: Float, y: Float) = sqrt(x * x + y * y)
}

/**
 * Draws one frame of the curl over a whole surface from pictures of the two pages, [CurlGeometry]
 * placing the fold. Android 13's runtime shaders run it in the normal view drawing, so the pages can
 * be hardware bitmaps.
 */
@RequiresApi(Build.VERSION_CODES.TIRAMISU)
internal class PageCurlRenderer {
    private val shader = RuntimeShader(AGSL)
    private val paint = Paint().apply { shader = this@PageCurlRenderer.shader }

    private var boundA: Bitmap? = null
    private var boundB: Bitmap? = null

    /**
     * @param pageA the earlier page, which turns away. [pageB] lies under it.
     * @param paper what the sheet is made of where nothing is printed.
     */
    fun draw(
        canvas: Canvas,
        width: Int,
        height: Int,
        pageA: Bitmap,
        pageB: Bitmap,
        sheet: CurlGeometry.Sheet,
        fold: CurlGeometry.Fold,
        t: Float,
        mirror: Boolean,
        paper: Int,
    ) {
        if (pageA !== boundA) {
            shader.setInputShader("texA", bitmapShader(pageA))
            boundA = pageA
        }
        if (pageB !== boundB) {
            shader.setInputShader("texB", bitmapShader(pageB))
            boundB = pageB
        }
        val aspect = height.toFloat() / width
        shader.setFloatUniform("size", width.toFloat(), height.toFloat())
        shader.setFloatUniform("sheet", sheet.hinge, sheet.y1 * aspect, sheet.x2, sheet.y2 * aspect)
        shader.setFloatUniform("axis", fold.axisX, fold.axisY, fold.nx, fold.ny)
        shader.setFloatUniform(
            "geom",
            fold.radius,
            aspect,
            if (mirror) 1f else 0f,
            if (sheet.dual) 1f else 0f,
        )
        shader.setFloatUniform("state", t, fold.lift, sheet.hinge, 0f)
        val alpha = ((paper ushr 24) and 0xFF) / 255f
        shader.setFloatUniform(
            "paper",
            ((paper shr 16) and 0xFF) / 255f * alpha,
            ((paper shr 8) and 0xFF) / 255f * alpha,
            (paper and 0xFF) / 255f * alpha,
            alpha,
        )
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), paint)
    }

    /** Lets go of the pages, so their bitmaps can be freed. */
    fun release() {
        val empty = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
        shader.setInputShader("texA", bitmapShader(empty))
        shader.setInputShader("texB", bitmapShader(empty))
        boundA = null
        boundB = null
    }

    private fun bitmapShader(bitmap: Bitmap) =
        BitmapShader(bitmap, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
            filterMode = BitmapShader.FILTER_MODE_LINEAR
        }

    companion object {
        /**
         * One full-surface pass: for each pixel, the topmost layer of the rolled sheet over it (the
         * back lying flat, the back or front of the roll, the front still flat), else what is under
         * the sheet, with the shadows the lifted paper throws on it. Colours are premultiplied.
         */
        private const val AGSL = """
uniform shader texA;
uniform shader texB;
// Surface size in pixels.
uniform float2 size;
// The turning sheet, metric: hinge x, top, outer x, bottom.
uniform float4 sheet;
// A point on the roll's axis, and the unit normal into the lifted part.
uniform float4 axis;
// Roll radius, height over width, mirrored, book spread.
uniform float4 geom;
// Turn progress, shadow strength, hinge x, unused.
uniform float4 state;
// Paper, premultiplied.
uniform float4 paper;

const float PI = 3.14159265;
// What the back of a single page is printed on.
const float4 SHEET_BACK = float4(0.98, 0.98, 0.969, 1.0);

bool mirrored() { return geom.z > 0.5; }

// A canonical metric point back to a pixel on the surface.
float2 surfacePx(float2 m) {
    float x = mirrored() ? 1.0 - m.x : m.x;
    return float2(x, m.y / geom.y) * size;
}

float4 pageA(float2 m) { return float4(texA.eval(surfacePx(m))); }
float4 pageB(float2 m) { return float4(texB.eval(surfacePx(m))); }

// The page as printed on its sheet.
float4 onPaper(float4 c) { return c + paper * (1.0 - c.a); }

// Signed distance from p to the sheet's edge, negative inside.
float sheetDistance(float2 p) {
    float2 c = (sheet.xy + sheet.zw) * 0.5;
    float2 halfSize = (sheet.zw - sheet.xy) * 0.5;
    float2 q = abs(p - c) - halfSize;
    return length(max(q, float2(0.0))) + min(max(q.x, q.y), 0.0);
}

bool inSheet(float2 p) { return sheetDistance(p) <= 0.0; }

// Black of strength a laid over c.
float4 shadeOver(float4 c, float a) {
    return float4(c.rgb * (1.0 - a), c.a + a * (1.0 - c.a));
}

float4 frontColor(float2 src) { return onPaper(pageA(src)); }

// In a book, the next spread's other half landing there; on a single page, its own print showing
// faintly through the paper.
float4 backColor(float2 src) {
    if (geom.w > 0.5) {
        return onPaper(pageB(float2(2.0 * state.z - src.x, src.y)));
    }
    return mix(onPaper(pageA(src)), SHEET_BACK, 0.86);
}

// What lies under the sheet: page B where A has lifted off it; around the sheet, A giving way to B
// over the turn; for a spread, A's own other half until the leaf lands on it.
float4 underlay(float2 q, float2 p) {
    float t = state.x;
    if (geom.w > 0.5 && q.x < state.z) {
        return mix(pageA(p), pageB(p), smoothstep(0.85, 1.0, t));
    }
    if (inSheet(p)) { return pageB(p); }
    return mix(pageA(p), pageB(p), t);
}

half4 main(float2 fragCoord) {
    float2 uv = fragCoord / size;
    float2 q = float2(mirrored() ? 1.0 - uv.x : uv.x, uv.y);
    float2 p = float2(q.x, q.y * geom.y);

    float2 n = axis.zw;
    float r = geom.x;
    float lift = state.y;
    float d = dot(p - axis.xy, n);

    // Which layer of the sheet is on top here, and the point of the flat sheet it came from.
    // 0 nothing, 1 front lying flat, 2 front on the roll, 3 back on the roll, 4 back lying flat.
    int layer = 0;
    float2 src = p;
    float theta = 0.0;
    // A single page turns away out of the screen: past its hinge it is not drawn, else its back
    // shows in the margin there. A spread's leaf lands on the other page, so it is.
    bool showBack = geom.w > 0.5 || p.x >= sheet.x;
    if (d < 0.0) {
        float2 flap = p + n * (PI * r - 2.0 * d);
        if (showBack && inSheet(flap)) {
            layer = 4;
            src = flap;
            theta = PI;
        } else if (inSheet(p)) {
            layer = 1;
        }
    } else if (d <= r) {
        float a1 = asin(clamp(d / r, 0.0, 1.0));
        float2 upper = p + n * (r * (PI - a1) - d);
        float2 lower = p + n * (r * a1 - d);
        if (showBack && inSheet(upper)) {
            layer = 3;
            src = upper;
            theta = PI - a1;
        } else if (inSheet(lower)) {
            layer = 2;
            src = lower;
            theta = a1;
        }
    }

    // Paper darkens into the fold, on both faces, easing off as the sheet lies flat again.
    float crease = 1.0 - 0.14 * lift * exp(min(d, 0.0) / (0.5 * r + 0.01));

    if (layer == 2) {
        float lit = 0.62 + 0.38 * cos(theta);
        float4 c = frontColor(src);
        return half4(float4(c.rgb * lit * crease, c.a));
    }
    if (layer == 3 || layer == 4) {
        float lit = 0.62 + 0.38 * max(-cos(theta), 0.0);
        float g = (theta - 0.72 * PI) / 0.12;
        float gloss = 0.1 * lift * exp(-g * g);
        float4 c = backColor(src);
        return half4(float4(min(c.rgb * lit * crease + gloss * c.a, float3(c.a)), c.a));
    }

    float4 base;
    if (layer == 1) {
        float4 c = frontColor(p);
        base = float4(c.rgb * crease, c.a);
    } else {
        base = underlay(q, p);
    }

    // The flap's shadow: soft, just past the edges of the part lying folded over.
    float shadow = 0.0;
    if (d < 0.0 && showBack) {
        float edge = sheetDistance(p + n * (PI * r - 2.0 * d));
        shadow = 0.32 * lift * (1.0 - smoothstep(0.0, 0.035, edge));
    }
    // The roll's shadow on the page it uncovers, falling away from the curl and ending with it at
    // the sheet's top and bottom.
    if (layer == 0 && d > 0.0) {
        float2 foot = p - n * d + n * (0.5 * PI * r);
        float ends = 1.0 - smoothstep(0.0, 0.03, sheetDistance(foot));
        float thrown = 0.5 * lift * ends * exp(-max(d - 0.5 * r, 0.0) / (0.02 + 0.6 * r));
        shadow = 1.0 - (1.0 - shadow) * (1.0 - thrown);
    }
    return half4(shadeOver(base, shadow));
}
"""
    }
}
