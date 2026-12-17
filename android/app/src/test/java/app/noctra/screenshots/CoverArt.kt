package app.noctra.screenshots

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Shader
import android.graphics.Typeface
import java.io.ByteArrayOutputStream
import kotlin.random.Random

/**
 * Made-up cover art for the sample series: a night sky, a big moon or sun, layered hills
 * and the title. Drawn with Android's canvas, so it needs Robolectric's native graphics.
 */
object CoverArt {
    private const val W = 480
    private const val H = 720

    private class Palette(val top: Int, val bottom: Int, val glow: Int, val hills: List<Int>)

    private val palettes = listOf(
        Palette(0xFF1B1446.toInt(), 0xFF6A4FD8.toInt(), 0xFFF3E9FF.toInt(), listOf(0xFF3B2A8C.toInt(), 0xFF22184F.toInt(), 0xFF0F0D1A.toInt())),
        Palette(0xFF2A0A0A.toInt(), 0xFFE5482F.toInt(), 0xFFFFD27A.toInt(), listOf(0xFF8A1E12.toInt(), 0xFF4A0E0A.toInt(), 0xFF170404.toInt())),
        Palette(0xFF0B1D3A.toInt(), 0xFF3DD8E0.toInt(), 0xFFFFFFFF.toInt(), listOf(0xFF1F5C8C.toInt(), 0xFF123A5E.toInt(), 0xFF06172B.toInt())),
        Palette(0xFF2B2012.toInt(), 0xFFD9A441.toInt(), 0xFFFFF3C4.toInt(), listOf(0xFF7A5A26.toInt(), 0xFF4A3516.toInt(), 0xFF1E150A.toInt())),
        Palette(0xFF062A2E.toInt(), 0xFF2FB3A0.toInt(), 0xFFE8FFF8.toInt(), listOf(0xFF136B66.toInt(), 0xFF0A4442.toInt(), 0xFF021A1C.toInt())),
        Palette(0xFF14052B.toInt(), 0xFFFF3D9A.toInt(), 0xFF7DF9FF.toInt(), listOf(0xFF5B1677.toInt(), 0xFF2E0B45.toInt(), 0xFF0C0217.toInt())),
        Palette(0xFF3A1730.toInt(), 0xFFFF9E7A.toInt(), 0xFFFFF1D6.toInt(), listOf(0xFFB0506A.toInt(), 0xFF6E2A48.toInt(), 0xFF2A0D1E.toInt())),
        Palette(0xFFF4E9D8.toInt(), 0xFFE7C9A0.toInt(), 0xFFE5482F.toInt(), listOf(0xFFC9A27A.toInt(), 0xFF8C6A4A.toInt(), 0xFF3A2A1E.toInt())),
        Palette(0xFF07160F.toInt(), 0xFF3E7D5A.toInt(), 0xFFDDF7E6.toInt(), listOf(0xFF1F4A33.toInt(), 0xFF12301F.toInt(), 0xFF050F09.toInt())),
    )

    private val cache = mutableMapOf<String, ByteArray>()

    /** The cover's accent, as the core's cover colors would pick it. */
    fun accent(url: String): Int {
        val id = url.substringAfterLast('/').toLongOrNull() ?: 1L
        return palettes[((id - 1) % palettes.size).toInt()].bottom
    }

    /** PNG bytes for a `sample://cover/<id>` address. */
    @Synchronized
    fun png(url: String): ByteArray = cache.getOrPut(url) {
        val id = url.substringAfterLast('/').toLongOrNull() ?: 1L
        val title = Sample.series.firstOrNull { it.id == id }?.title ?: "Noctra"
        val bitmap = draw(id, title)
        ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
    }

    private fun draw(id: Long, title: String): Bitmap {
        val p = palettes[((id - 1) % palettes.size).toInt()]
        val random = Random(id * 7919)
        val bitmap = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)

        // Sky.
        paint.shader = LinearGradient(0f, 0f, 0f, H.toFloat(), p.top, p.bottom, Shader.TileMode.CLAMP)
        canvas.drawRect(0f, 0f, W.toFloat(), H.toFloat(), paint)
        paint.shader = null

        // Stars.
        paint.color = Color.WHITE
        repeat(60) {
            paint.alpha = 60 + random.nextInt(160)
            canvas.drawCircle(random.nextFloat() * W, random.nextFloat() * H * 0.55f, 1f + random.nextFloat() * 2.2f, paint)
        }
        paint.alpha = 255

        // Moon with a glow.
        val cx = W * (0.25f + random.nextFloat() * 0.5f)
        val cy = H * (0.2f + random.nextFloat() * 0.12f)
        val r = 70f + random.nextFloat() * 40f
        paint.shader = RadialGradient(cx, cy, r * 2.6f, (p.glow and 0x00FFFFFF) or 0x66000000, p.glow and 0x00FFFFFF, Shader.TileMode.CLAMP)
        canvas.drawCircle(cx, cy, r * 2.6f, paint)
        paint.shader = null
        paint.color = p.glow
        canvas.drawCircle(cx, cy, r, paint)

        // Hills, back to front.
        p.hills.forEachIndexed { layer, color ->
            val base = H * (0.52f + layer * 0.1f)
            val path = Path().apply {
                moveTo(0f, H.toFloat())
                lineTo(0f, base)
                var x = 0f
                while (x <= W) {
                    val y = base - (20f + random.nextFloat() * 90f) * (1f - layer * 0.25f)
                    lineTo(x, y)
                    x += 40f + random.nextFloat() * 60f
                }
                lineTo(W.toFloat(), base)
                lineTo(W.toFloat(), H.toFloat())
                close()
            }
            paint.color = color
            canvas.drawPath(path, paint)
        }

        // Title, bottom left, in up to three lines.
        paint.shader = LinearGradient(0f, H * 0.62f, 0f, H.toFloat(), 0x00000000, 0xCC000000.toInt(), Shader.TileMode.CLAMP)
        canvas.drawRect(0f, H * 0.62f, W.toFloat(), H.toFloat(), paint)
        paint.shader = null
        paint.color = Color.WHITE
        paint.typeface = Typeface.create(Typeface.SERIF, Typeface.BOLD)
        paint.textSize = 54f
        paint.setShadowLayer(8f, 0f, 2f, 0xAA000000.toInt())
        val lines = wrap(title.uppercase(), paint, W - 64f)
        lines.forEachIndexed { i, line ->
            canvas.drawText(line, 32f, H - 48f - (lines.size - 1 - i) * 60f, paint)
        }
        return bitmap
    }

    private fun wrap(text: String, paint: Paint, width: Float): List<String> {
        val lines = mutableListOf<String>()
        var line = ""
        for (word in text.split(' ')) {
            val next = if (line.isEmpty()) word else "$line $word"
            if (paint.measureText(next) <= width || line.isEmpty()) line = next else {
                lines += line
                line = word
            }
        }
        if (line.isNotEmpty()) lines += line
        return lines
    }
}
