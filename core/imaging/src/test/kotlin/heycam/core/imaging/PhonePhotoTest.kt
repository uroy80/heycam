package heycam.core.imaging

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Shader
import android.graphics.Typeface
import com.google.common.truth.Truth.assertWithMessage
import heycam.core.model.Adjustments
import heycam.core.model.PageFilter
import java.io.File
import java.util.Random
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The filters on a page as a phone takes it: warm light, the photographer's shadow, grain, and on the page a photo, a
 * highlighter, a stamp, a signature and pale print. Writes build/filters/sheet.png to look at.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36])
class PhonePhotoTest {
    private val w = 900
    private val h = 1240
    private val filters = DocumentPixelFilters()

    private fun apply(filter: PageFilter) = photo.copyOf().also { filters.apply(it, w, h, filter, Adjustments.NONE) }

    @Test
    fun everyFilterCleansAPhonePhoto() {
        val sheet = Bitmap.createBitmap(w * 3, h * 2, Bitmap.Config.ARGB_8888)
        PageFilter.entries.forEachIndexed { i, filter ->
            sheet.setPixels(apply(filter), 0, w, (i % 3) * w, (i / 3) * h, w, h)
        }
        File("build/filters").mkdirs()
        sheet.writeTo(File("build/filters/sheet.png"), Bitmap.CompressFormat.PNG)

        // Blank paper in the light, in the half shadow and in the darkest corner.
        val blanks = listOf(820 to 60, 450 to 830, 40 to 1200)
        for (filter in PageFilter.entries - PageFilter.ORIGINAL) {
            val px = apply(filter)
            for ((x, y) in blanks) {
                val area = (-12..12).flatMap { dy -> (-12..12).map { dx -> px[(y + dy) * w + x + dx] } }
                assertWithMessage("$filter paper at $x,$y").that(area.map { luma(it) }.average()).isAtLeast(246.0)
                assertWithMessage("$filter tint at $x,$y").that(area.map { kotlin.math.abs(red(it) - blue(it)) }.average()).isAtMost(8.0)
            }
        }
        val auto = apply(PageFilter.AUTO)
        fun mean(x: Int, y: Int) = IntArray(3).also { sum ->
            for (dy in -4..4) for (dx in -4..4) auto[(y + dy) * w + x + dx].let { sum[0] += red(it); sum[1] += green(it); sum[2] += blue(it) }
        }.map { it / 81 }
        val (hr, _, hb) = mean(700, 392)
        assertWithMessage("highlighter stays yellow").that(hr - hb).isAtLeast(90)
        val (sky, _, skyBlue) = mean(650, 560)
        assertWithMessage("the photo's sky stays blue").that(skyBlue - sky).isAtLeast(40)
    }

    private val photo: IntArray by lazy {
        val page = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(page)
        c.drawColor(Color.rgb(250, 249, 246))
        val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(28, 28, 34); textSize = 46f; typeface = Typeface.DEFAULT_BOLD }
        c.drawText("Rent receipt", 70f, 130f, ink)
        ink.apply { textSize = 24f; typeface = Typeface.DEFAULT }
        val lines = listOf("Received from the tenant the sum stated below", "for the month of November, flat 4B.", "Electricity and water are included.", "Payment by bank transfer.", "Total: 4,250.00")
        lines.forEachIndexed { i, s -> c.drawText(s, 70f, 210f + i * 46, ink) }
        c.drawRect(620f, 370f, 830f, 414f, Paint().apply { color = Color.rgb(255, 236, 90) })
        c.drawText("Due 5 Dec", 635f, 376f + 26, ink)
        c.drawText("Faint pencil: keep the original", 70f, 480f, Paint(ink).apply { color = Color.rgb(150, 150, 152) })
        // A photo: sky, hill, sun.
        c.drawRect(520f, 520f, 830f, 740f, Paint().apply { shader = LinearGradient(0f, 520f, 0f, 740f, Color.rgb(70, 130, 205), Color.rgb(190, 215, 235), Shader.TileMode.CLAMP) })
        c.drawPath(Path().apply { moveTo(520f, 740f); lineTo(520f, 690f); lineTo(620f, 630f); lineTo(720f, 690f); lineTo(830f, 650f); lineTo(830f, 740f); close() }, Paint().apply { color = Color.rgb(60, 110, 60) })
        c.drawCircle(770f, 570f, 22f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(250, 190, 70) })
        c.drawRect(70f, 540f, 460f, 590f, Paint().apply { color = Color.rgb(40, 44, 60) })
        c.drawText("Item              Amount", 85f, 574f, Paint(ink).apply { color = Color.WHITE })
        c.drawText("Rent              4,000.00", 85f, 630f, ink)
        c.drawText("Water               250.00", 85f, 680f, ink)
        val stamp = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(200, 40, 45); style = Paint.Style.STROKE; strokeWidth = 7f }
        c.drawCircle(220f, 960f, 95f, stamp)
        c.drawText("PAID", 163f, 978f, Paint(stamp).apply { style = Paint.Style.FILL; textSize = 48f; typeface = Typeface.DEFAULT_BOLD })
        c.drawPath(Path().apply { moveTo(540f, 1000f); cubicTo(600f, 860f, 620f, 1080f, 680f, 950f); cubicTo(710f, 900f, 730f, 1040f, 830f, 940f) }, Paint(stamp).apply { color = Color.rgb(35, 60, 160); strokeWidth = 5f })

        val px = IntArray(w * h)
        page.getPixels(px, 0, w, 0, 0, w, h)
        // The light: warm, falling off to the lower left, with the soft edge of a hand's shadow.
        val light = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        Canvas(light).apply {
            drawPaint(Paint().apply { shader = LinearGradient(w.toFloat(), 0f, 0f, h.toFloat(), Color.rgb(226, 214, 190), Color.rgb(158, 146, 124), Shader.TileMode.CLAMP) })
            drawPaint(Paint().apply { shader = RadialGradient(60f, 1150f, 620f, Color.argb(120, 30, 28, 34), Color.TRANSPARENT, Shader.TileMode.CLAMP) })
        }
        val lit = IntArray(w * h)
        light.getPixels(lit, 0, w, 0, 0, w, h)
        val random = Random(7)
        IntArray(w * h) { i ->
            fun ch(a: Int, b: Int) = (a * b / 255 + random.nextGaussian() * 3).toInt().coerceIn(0, 255)
            rgb(ch(red(px[i]), red(lit[i])), ch(green(px[i]), green(lit[i])), ch(blue(px[i]), blue(lit[i])))
        }
    }
}
