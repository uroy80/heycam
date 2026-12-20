package heycam.core.imaging

import heycam.core.model.Adjustments
import heycam.core.model.PageFilter
import javax.inject.Inject
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * The page filters on ARGB_8888 pixels, in place. Integer arithmetic wherever it matters, so the same input gives the
 * same output on every device and on the JVM.
 *
 * All but ORIGINAL start by taking the light off the page: [PaperMap] estimates the paper's colour everywhere, and
 * every pixel is divided by it, channel by channel. Shadows, yellow lamps and tinted paper become white, and what is
 * printed keeps its own colour. A tone curve then finishes the look:
 *
 * - ORIGINAL: identity.
 * - AUTO: white paper, dense ink, fuller colours, sharper edges.
 * - LIGHTEN: the same clean light, but soft: no sharpening and no added ink, for pencil, photos and faint print.
 * - GRAYSCALE: AUTO's light and ink without colour.
 * - BLACK_WHITE: Sauvola thresholding from block integral images.
 * - WHITEBOARD: the strongest white and marker colours.
 *
 * A picture is not a page: when the bright area is clearly coloured, dark, or only a small part of the image
 * ([PaperMap.weight]), the result fades to a plain global stretch that keeps hues and does not amplify noise
 * ([MIN_SPAN]).
 */
class DocumentPixelFilters @Inject constructor() : PixelFilters {

    override fun apply(argb: IntArray, width: Int, height: Int, filter: PageFilter, adjust: Adjustments) {
        require(width > 0 && height > 0) { "empty image" }
        require(argb.size == width * height) { "pixel count does not match the size" }
        when (filter) {
            PageFilter.ORIGINAL -> Unit
            PageFilter.AUTO -> enhance(argb, width, height, AUTO)
            PageFilter.LIGHTEN -> enhance(argb, width, height, LIGHTEN)
            PageFilter.GRAYSCALE -> enhance(argb, width, height, GREY)
            PageFilter.BLACK_WHITE -> blackWhite(argb, width, height)
            PageFilter.WHITEBOARD -> enhance(argb, width, height, WHITEBOARD)
        }
        if (adjust != Adjustments.NONE) adjust(argb, adjust)
    }

    /**
     * One colour look. Tones are 0..255 after the paper has become 255.
     *
     * @param white everything from here up is paper: hides its grain, folds and print showing through.
     * @param maxBlack the darkest ink is pulled down to black from at most this tone.
     * @param bite 0..256, how much of an S-curve deepens ink and cleans light tones.
     * @param saturation in 1/256.
     * @param sharpen 0..256, strength of the edge boost.
     */
    private class Look(
        val white: Int,
        val maxBlack: Int,
        val bite: Int,
        val saturation: Int,
        val sharpen: Int,
        val grey: Boolean = false,
        val alwaysPage: Boolean = false,
    )

    private fun enhance(px: IntArray, width: Int, height: Int, look: Look) {
        val paper = PaperMap.estimate(px, width, height)
        val weight = if (look.alwaysPage) 256 else paper.weight
        val page = pageCurve(px, width, height, paper, look)
        val photo = if (weight < 256) photoCurves(px) else null

        val bg = Array(3) { IntArray(width) }
        // Luminance of the rows above, at and below the current one, before any of them is written.
        var above = IntArray(width)
        var here = IntArray(width)
        var below = IntArray(width)
        lumaRow(px, width, 0, here)
        here.copyInto(above)
        for (y in 0 until height) {
            if (y + 1 < height) lumaRow(px, width, y + 1, below) else here.copyInto(below)
            paper.row(y, bg[0], bg[1], bg[2])
            val base = y * width
            for (x in 0 until width) {
                val c = px[base + x]
                val r = red(c)
                val g = green(c)
                val b = blue(c)
                var or = 0
                var og = 0
                var ob = 0
                if (weight > 0) {
                    val edge = if (look.sharpen == 0) 0 else {
                        val left = here[max(0, x - 1)]
                        val right = here[min(width - 1, x + 1)]
                        edge(4 * here[x] - left - right - above[x] - below[x], look.sharpen)
                    }
                    or = page[(max(0, r + edge) * 255 / bg[0][x]).coerceAtMost(255)]
                    og = page[(max(0, g + edge) * 255 / bg[1][x]).coerceAtMost(255)]
                    ob = page[(max(0, b + edge) * 255 / bg[2][x]).coerceAtMost(255)]
                }
                val out = if (weight > 0) colour(alpha(c), or, og, ob, look.saturation) else 0
                px[base + x] = if (photo == null) {
                    out
                } else {
                    val p = saturate(alpha(c), photo[0][r], photo[1][g], photo[2][b], SATURATION_PHOTO)
                    if (weight == 0) p else mix(p, out, weight)
                }
                if (look.grey) px[base + x] = (c and ALPHA_MASK) or (luma(px[base + x]) * 0x010101)
            }
            val recycled = above
            above = here
            here = below
            below = recycled
        }
    }

    private fun lumaRow(px: IntArray, width: Int, y: Int, out: IntArray) {
        val base = y * width
        for (x in 0 until width) out[x] = luma(px[base + x])
    }

    /** The edge boost for a Laplacian of [d]: nothing for grain, and bounded so that print gets no halo. */
    private fun edge(d: Int, strength: Int): Int =
        if (abs(d) <= GRAIN) 0 else ((d * strength) shr 10).coerceIn(-MAX_EDGE, MAX_EDGE)

    /** The tone curve for pixels already divided by the paper. */
    private fun pageCurve(px: IntArray, width: Int, height: Int, paper: PaperMap, look: Look): IntArray {
        val hist = IntArray(256)
        var count = 0L
        val bg = Array(3) { IntArray(width) }
        for (y in 0 until height step SAMPLE) {
            paper.row(y, bg[0], bg[1], bg[2])
            for (x in 0 until width step SAMPLE) {
                val level = max(1, luma(bg[0][x], bg[1][x], bg[2][x]))
                hist[min(255, luma(px[y * width + x]) * 255 / level)]++
                count++
            }
        }
        val black = min(look.maxBlack, percentile(hist, count, LOW))
        return IntArray(256) { v ->
            val t = ((v - black) * 256 / (look.white - black)).coerceIn(0, 256)
            // Smoothstep 3t^2 - 2t^3, in 1/256.
            val s = t * t * (768 - 2 * t) / 65536
            ((t * (256 - look.bite) + s * look.bite) / 256 * 255 / 256.0).roundToInt().coerceIn(0, 255)
        }
    }

    /**
     * For pictures: one stretch per channel, white-balanced on the brightest area. Toward a clearly coloured
     * brightest area (a yellow sky, a coloured card) every channel moves to the same points, which stretches contrast
     * but keeps each colour's hue.
     */
    private fun photoCurves(px: IntArray): Array<IntArray> {
        val hr = IntArray(256)
        val hg = IntArray(256)
        val hb = IntArray(256)
        for (c in px) {
            hr[red(c)]++
            hg[green(c)]++
            hb[blue(c)]++
        }
        val n = px.size.toLong()
        val white = PaperMap.brightest(px)
        val black = intArrayOf(percentile(hr, n, LOW), percentile(hg, n, LOW), percentile(hb, n, LOW))
        val strength = castCorrection(white.min(), white.max())
        val sharedWhite = white.max()
        val sharedBlack = black.min()
        return Array(3) { ch ->
            stretch(
                sharedBlack + ((black[ch] - sharedBlack) * strength shr 8),
                sharedWhite - ((sharedWhite - white[ch]) * strength shr 8),
            )
        }
    }

    private fun blackWhite(px: IntArray, width: Int, height: Int) {
        val paper = PaperMap.estimate(px, width, height)
        val bg = Array(3) { IntArray(width) }
        for (y in 0 until height) {
            paper.row(y, bg[0], bg[1], bg[2])
            val base = y * width
            for (x in 0 until width) {
                px[base + x] = gray(min(255, luma(px[base + x]) * 255 / max(1, luma(bg[0][x], bg[1][x], bg[2][x]))))
            }
        }
        Sauvola.binarize(px, width, height)
    }

    private fun adjust(px: IntArray, adjust: Adjustments) {
        val factor = 1f + adjust.contrast.coerceIn(-1f, 1f)
        val offset = adjust.brightness.coerceIn(-1f, 1f) * 128f
        val lut = IntArray(256) { v -> ((v - 128) * factor + 128f + offset).roundToInt().coerceIn(0, 255) }
        for (i in px.indices) {
            val c = px[i]
            px[i] = (c and ALPHA_MASK) or (lut[red(c)] shl 16) or (lut[green(c)] shl 8) or lut[blue(c)]
        }
    }

    internal companion object {
        private val AUTO = Look(white = 232, maxBlack = 96, bite = 112, saturation = 302, sharpen = 160)
        private val LIGHTEN = Look(white = 240, maxBlack = 32, bite = 0, saturation = 272, sharpen = 0)
        private val GREY = Look(white = 232, maxBlack = 96, bite = 112, saturation = 256, sharpen = 160, grey = true)
        private val WHITEBOARD = Look(white = 222, maxBlack = 80, bite = 144, saturation = 346, sharpen = 96, alwaysPage = true)

        const val LOW = 0.01

        /** Every n-th pixel in both directions is enough to find the ink's tone. */
        const val SAMPLE = 3

        /** Laplacian values up to this are sensor grain, not an edge. */
        const val GRAIN = 24
        const val MAX_EDGE = 40

        /** Smallest input span a stretch maps onto 0..255: at most x2 gain. */
        const val MIN_SPAN = 128

        /**
         * Neutrality of the brightest area, in 1/256: its weakest channel mean over its strongest. Tinted paper scores
         * about 0.85 (the test page's 236/228/205), a yellow sky or a coloured card 0.5 and below.
         */
        const val NEUTRAL_FULL = 192
        const val NEUTRAL_NONE = 128

        /**
         * How far the brightest area can be taken for paper, in 1/256, from its [weakest] and [strongest] channel
         * means: fully at [NEUTRAL_FULL] neutrality and above, not at all at [NEUTRAL_NONE] and below, and a linear
         * share in between so similar pages get similar results.
         */
        fun castCorrection(weakest: Int, strongest: Int): Int {
            if (strongest <= 0) return 256
            val neutral = weakest * 256 / strongest
            return ((neutral - NEUTRAL_NONE) * 256 / (NEUTRAL_FULL - NEUTRAL_NONE)).coerceIn(0, 256)
        }

        /** Saturation of pictures: 1.1 in 1/256 units. */
        const val SATURATION_PHOTO = 282

        /** A channel spread up to the first is grey ink with a colour fringe; from the second on it is a real colour. */
        const val FRINGE = 10
        const val COLOURED = 42

        const val ALPHA_MASK = -0x1000000

        /** Smallest v whose cumulative count reaches [share] of [total]. */
        fun percentile(histogram: IntArray, total: Long, share: Double): Int {
            val target = max(1L, kotlin.math.ceil(share * total).toLong())
            var cumulative = 0L
            for (v in 0..255) {
                cumulative += histogram[v]
                if (cumulative >= target) return v
            }
            return 255
        }

        /** Maps [low]..[high] onto 0..255, with the span widened (downwards) to at least [MIN_SPAN]. */
        fun stretch(low: Int, high: Int): IntArray {
            val top = max(high, MIN_SPAN)
            val bottom = max(0, min(low, top - MIN_SPAN))
            val span = top - bottom
            return IntArray(256) { v -> (((v - bottom) * 255 + span / 2) / span).coerceIn(0, 255) }
        }

        fun saturate(a: Int, r: Int, g: Int, b: Int, factor256: Int): Int {
            val y = luma(r, g, b)
            val rs = (y + (((r - y) * factor256) shr 8)).coerceIn(0, 255)
            val gs = (y + (((g - y) * factor256) shr 8)).coerceIn(0, 255)
            val bs = (y + (((b - y) * factor256) shr 8)).coerceIn(0, 255)
            return (a shl 24) or (rs shl 16) or (gs shl 8) or bs
        }

        /** [saturate], but black ink stays black: its faint colour fringe is taken out instead of boosted. */
        fun colour(a: Int, r: Int, g: Int, b: Int, factor256: Int): Int {
            val spread = max(r, max(g, b)) - min(r, min(g, b))
            val share = ((spread - FRINGE) * 256 / (COLOURED - FRINGE)).coerceIn(0, 256)
            return saturate(a, r, g, b, factor256 * share shr 8)
        }

        /** [weight]/256 of [b] over [a]; alpha from [a]. */
        fun mix(a: Int, b: Int, weight: Int): Int {
            fun ch(x: Int, y: Int) = x + ((y - x) * weight shr 8)
            return (a and ALPHA_MASK) or (ch(red(a), red(b)) shl 16) or (ch(green(a), green(b)) shl 8) or ch(blue(a), blue(b))
        }
    }
}

internal fun alpha(c: Int) = c ushr 24
internal fun red(c: Int) = (c shr 16) and 0xFF
internal fun green(c: Int) = (c shr 8) and 0xFF
internal fun blue(c: Int) = c and 0xFF

/** Rec.709 luminance in integer weights that sum to 256. */
internal fun luma(r: Int, g: Int, b: Int) = (54 * r + 183 * g + 19 * b + 128) shr 8
internal fun luma(c: Int) = luma(red(c), green(c), blue(c))

/** Opaque grey; its [luma] is [v] again. */
internal fun gray(v: Int) = -0x1000000 or (v shl 16) or (v shl 8) or v

/**
 * The paper's colour across the page. Each cell of a coarse grid offers its brightest tenth (text is a minority of a
 * cell's pixels). A cell counts as paper when it has the page's paper hue and either is nearly as bright, or is joined
 * to paper by a gradual fall in light (a shadow). Photos, dark bars and coloured boxes fail that test, so they are not
 * bleached: their light is filled in from the paper around them. The grid is blurred, then read back bilinearly.
 */
internal class PaperMap private constructor(
    private val channels: Array<IntArray>,
    private val cols: Int,
    private val rows: Int,
    private val cell: Int,
    width: Int,
    /** How surely this is a page and not a picture, 0..256. */
    val weight: Int,
) {
    private val c0 = IntArray(width)
    private val c1 = IntArray(width)
    private val wx = IntArray(width)

    init {
        for (x in 0 until width) {
            val (i0, i1, t) = axis(x, cols)
            c0[x] = i0
            c1[x] = i1
            wx[x] = t
        }
    }

    /** The paper under pixel row [y], per channel; never 0. */
    fun row(y: Int, r: IntArray, g: IntArray, b: IntArray) {
        val (r0, r1, wy) = axis(y, rows)
        val top = r0 * cols
        val bottom = r1 * cols
        for ((values, out) in arrayOf(channels[0] to r, channels[1] to g, channels[2] to b)) {
            for (x in out.indices) {
                val w = wx[x]
                val upper = values[top + c0[x]] * (256 - w) + values[top + c1[x]] * w
                val lower = values[bottom + c0[x]] * (256 - w) + values[bottom + c1[x]] * w
                out[x] = max(1, (upper * (256 - wy) + lower * wy + (1 shl 15)) shr 16)
            }
        }
    }

    /** Neighbouring cell indices and the weight (0..255) of the second, for a pixel centre on one axis. */
    private fun axis(p: Int, count: Int): Triple<Int, Int, Int> {
        val pos = (2 * p + 1) * 128 / cell - 128
        if (pos <= 0) return Triple(0, 0, 0)
        val i0 = pos shr 8
        if (i0 >= count - 1) return Triple(count - 1, count - 1, 0)
        return Triple(i0, i0 + 1, pos and 0xFF)
    }

    companion object {
        private const val GRID = 64
        private const val MIN_CELL = 8
        private const val SHARE = 0.90

        /** Largest difference, in 1/256, between a cell's hue and the paper's. */
        private const val HUE = 34

        /** A cell this bright against the page's paper (1/256) is paper on its own. */
        private const val BRIGHT = 184

        /** Light may fall by this share (1/256) from one cell to the next and still be a shadow on the same paper. */
        private const val FALL = 208

        /** Below this share (1/256) of the page's paper nothing is taken for paper. */
        private const val DARKEST = 51

        fun estimate(px: IntArray, width: Int, height: Int): PaperMap {
            val cell = max(MIN_CELL, (max(width, height) + GRID - 1) / GRID)
            val cols = (width + cell - 1) / cell
            val rows = (height + cell - 1) / cell
            val (r, g, b) = cells(px, width, height, cell, cols, rows)
            val page = brightest(px)
            val paper = paperCells(r, g, b, page, cols, rows)
            val share = paper.count { it } * 256 / paper.size
            val weight = minOf(
                DocumentPixelFilters.castCorrection(page.min(), page.max()),
                ramp(share, 51, 115),                 // a fifth to under half of the image
                ramp(luma(page[0], page[1], page[2]), 70, 110),
            )
            val channels = arrayOf(r, g, b)
            for (ch in channels.indices) {
                if (!paper.any { it }) channels[ch].fill(max(1, page[ch])) else fill(channels[ch], paper, cols, rows)
                channels[ch] = blur(blur(channels[ch], cols, rows), cols, rows)
            }
            return PaperMap(channels, cols, rows, cell, width, weight)
        }

        private fun ramp(v: Int, from: Int, to: Int) = ((v - from) * 256 / (to - from)).coerceIn(0, 256)

        /** Mean colour of the brightest twentieth of the image. */
        fun brightest(px: IntArray): IntArray {
            val hist = IntArray(256)
            for (c in px) hist[luma(c)]++
            val from = DocumentPixelFilters.percentile(hist, px.size.toLong(), 0.95)
            val sum = LongArray(3)
            var count = 0L
            for (c in px) {
                if (luma(c) < from) continue
                sum[0] += red(c)
                sum[1] += green(c)
                sum[2] += blue(c)
                count++
            }
            return IntArray(3) { (sum[it] / count).toInt() }
        }

        /** Mean colour of each cell's pixels from its 90th-percentile luminance up. */
        private fun cells(px: IntArray, width: Int, height: Int, cell: Int, cols: Int, rows: Int): Array<IntArray> {
            val out = Array(3) { IntArray(cols * rows) }
            val hist = IntArray(256)
            for (row in 0 until rows) {
                val y0 = row * cell
                val y1 = min(height, y0 + cell)
                for (col in 0 until cols) {
                    val x0 = col * cell
                    val x1 = min(width, x0 + cell)
                    hist.fill(0)
                    for (y in y0 until y1) for (x in x0 until x1) hist[luma(px[y * width + x])]++
                    val from = DocumentPixelFilters.percentile(hist, (x1 - x0).toLong() * (y1 - y0), SHARE)
                    var r = 0L
                    var g = 0L
                    var b = 0L
                    var n = 0
                    for (y in y0 until y1) {
                        for (x in x0 until x1) {
                            val c = px[y * width + x]
                            // A little below the percentile too, so the level is the paper's middle, not its grain.
                            if (luma(c) < from - 6) continue
                            r += red(c)
                            g += green(c)
                            b += blue(c)
                            n++
                        }
                    }
                    val i = row * cols + col
                    out[0][i] = (r / n).toInt()
                    out[1][i] = (g / n).toInt()
                    out[2][i] = (b / n).toInt()
                }
            }
            return out
        }

        private fun paperCells(r: IntArray, g: IntArray, b: IntArray, page: IntArray, cols: Int, rows: Int): BooleanArray {
            val level = max(1, luma(page[0], page[1], page[2]))
            val lumas = IntArray(r.size) { luma(r[it], g[it], b[it]) }
            fun hueFits(i: Int): Boolean {
                val top = max(1, max(r[i], max(g[i], b[i])))
                val pageTop = max(1, page.max())
                return abs(r[i] * 256 / top - page[0] * 256 / pageTop) <= HUE &&
                    abs(g[i] * 256 / top - page[1] * 256 / pageTop) <= HUE &&
                    abs(b[i] * 256 / top - page[2] * 256 / pageTop) <= HUE
            }
            val fits = BooleanArray(r.size) { lumas[it] * 256 >= level * DARKEST && hueFits(it) }
            val paper = BooleanArray(r.size) { fits[it] && lumas[it] * 256 >= level * BRIGHT }
            val queue = ArrayDeque(paper.indices.filter { paper[it] })
            while (queue.isNotEmpty()) {
                val i = queue.removeFirst()
                val col = i % cols
                val row = i / cols
                fun visit(c: Int, w: Int) {
                    if (c !in 0 until cols || w !in 0 until rows) return
                    val j = w * cols + c
                    if (paper[j] || !fits[j] || lumas[j] * 256 < lumas[i] * FALL) return
                    paper[j] = true
                    queue.addLast(j)
                }
                visit(col - 1, row)
                visit(col + 1, row)
                visit(col, row - 1)
                visit(col, row + 1)
            }
            return paper
        }

        /** Gives every cell that is not paper the mean of its known neighbours, ring by ring from the paper inwards. */
        private fun fill(v: IntArray, paper: BooleanArray, cols: Int, rows: Int) {
            val known = paper.copyOf()
            var open = known.indices.filter { !known[it] }
            while (open.isNotEmpty()) {
                val found = open.mapNotNull { i ->
                    var sum = 0
                    var n = 0
                    around(i, cols, rows) { j -> if (known[j]) { sum += v[j]; n++ } }
                    if (n == 0) null else i to (sum + n / 2) / n
                }
                for ((i, value) in found) {
                    v[i] = value
                    known[i] = true
                }
                open = open.filter { !known[it] }
            }
        }

        private fun blur(v: IntArray, cols: Int, rows: Int) = IntArray(v.size) { i ->
            var sum = 0
            var n = 0
            around(i, cols, rows) { j -> sum += v[j]; n++ }
            (sum + n / 2) / n
        }

        /** The 3x3 neighbourhood of cell [i], itself included, clipped at the edges. */
        private inline fun around(i: Int, cols: Int, rows: Int, visit: (Int) -> Unit) {
            val col = i % cols
            val row = i / cols
            for (w in max(0, row - 1)..min(rows - 1, row + 1)) {
                for (c in max(0, col - 1)..min(cols - 1, col + 1)) visit(w * cols + c)
            }
        }
    }
}

/**
 * Sauvola thresholding, T = m * (1 + k * (s / R - 1)), with local mean m and deviation s taken over a window about a
 * twentieth of the short edge. Statistics come from integral images over small blocks, so memory stays a few MB
 * even at 16 MP. Expects opaque grey pixels; writes pure black and white.
 */
internal object Sauvola {
    private const val K = 0.2
    private const val R = 128.0
    private const val MIN_WINDOW = 15
    private const val WINDOW_DIVISOR = 20
    private const val BLOCK_DIVISOR = 512

    /** Normalised pixels darker than this are ink even inside a large uniform dark area, where Sauvola alone says paper. */
    private const val INK = 128

    private const val BLACK = -0x1000000
    private const val WHITE = -0x1

    fun binarize(px: IntArray, width: Int, height: Int) {
        val shortEdge = min(width, height)
        val block = max(1, shortEdge / BLOCK_DIVISOR)
        val gw = (width + block - 1) / block
        val gh = (height + block - 1) / block
        val stride = gw + 1
        val sum = LongArray(stride * (gh + 1))
        val sumSq = LongArray(stride * (gh + 1))
        val blockSum = LongArray(gw)
        val blockSq = LongArray(gw)
        for (by in 0 until gh) {
            blockSum.fill(0)
            blockSq.fill(0)
            for (y in by * block until min(height, (by + 1) * block)) {
                val base = y * width
                for (x in 0 until width) {
                    val v = (px[base + x] and 0xFF).toLong()
                    blockSum[x / block] += v
                    blockSq[x / block] += v * v
                }
            }
            var rowSum = 0L
            var rowSq = 0L
            for (bx in 0 until gw) {
                rowSum += blockSum[bx]
                rowSq += blockSq[bx]
                val i = (by + 1) * stride + bx + 1
                sum[i] = sum[i - stride] + rowSum
                sumSq[i] = sumSq[i - stride] + rowSq
            }
        }
        val radius = max(1, max(MIN_WINDOW, shortEdge / WINDOW_DIVISOR) / 2 / block)
        val threshold = FloatArray(gw * gh)
        for (by in 0 until gh) {
            val y0 = max(0, by - radius)
            val y1 = min(gh, by + radius + 1)
            val pixelRows = (min(height, y1 * block) - y0 * block).toLong()
            for (bx in 0 until gw) {
                val x0 = max(0, bx - radius)
                val x1 = min(gw, bx + radius + 1)
                val count = (min(width, x1 * block) - x0 * block) * pixelRows
                val s1 = sum[y1 * stride + x1] - sum[y0 * stride + x1] - sum[y1 * stride + x0] + sum[y0 * stride + x0]
                val s2 = sumSq[y1 * stride + x1] - sumSq[y0 * stride + x1] - sumSq[y1 * stride + x0] + sumSq[y0 * stride + x0]
                val mean = s1.toDouble() / count
                val deviation = sqrt(max(0.0, s2.toDouble() / count - mean * mean))
                threshold[by * gw + bx] = (mean * (1 + K * (deviation / R - 1))).toFloat()
            }
        }
        for (y in 0 until height) {
            val base = y * width
            val rowBase = (y / block) * gw
            for (x in 0 until width) {
                val v = px[base + x] and 0xFF
                px[base + x] = if (v < INK || v <= threshold[rowBase + x / block]) BLACK else WHITE
            }
        }
    }
}
