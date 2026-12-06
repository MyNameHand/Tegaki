package mihon.feature.migration.list.cover

import io.kotest.matchers.doubles.shouldBeBetween
import io.kotest.matchers.doubles.shouldBeGreaterThan
import io.kotest.matchers.doubles.shouldBeLessThan
import io.kotest.matchers.ints.shouldBeInRange
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import kotlin.random.Random

class CoverQualityTest {

    /** Fine random texture: detail down to single pixels, like a sharp scan. */
    private fun texture(width: Int, height: Int, seed: Int = 1): GrayImage {
        val r = Random(seed)
        return GrayImage(width, height, FloatArray(width * height) { 64f + r.nextFloat() * 128f })
    }

    private fun enlarged(width: Int, height: Int, factor: Double) =
        CoverQuality.resize(texture((width * factor).toInt(), (height * factor).toInt()), width, height)

    @Test
    fun `an untouched image is all real detail`() {
        CoverQuality.nativeness(texture(300, 420)) shouldBeGreaterThan 0.48
        CoverQuality.detailScale(texture(300, 420)) shouldBe 1.0
    }

    @Test
    fun `an enlarged image shows how much of it is real`() {
        CoverQuality.nativeness(enlarged(300, 420, 0.5)) shouldBeLessThan 0.3
        // Enlarged with Lanczos, the sharpest common method, so the estimate errs high; bicubic
        // enlargements of real covers measured 0.42 to 0.5 for 2x. Either way it is flagged.
        CoverQuality.detailScale(enlarged(300, 420, 0.5)).shouldBeBetween(0.42, 0.7, 0.0)
        CoverQuality.detailScale(enlarged(400, 560, 0.3)).shouldBeBetween(0.25, 0.42, 0.0)
    }

    @Test
    fun `resize keeps flat areas flat`() {
        val flat = GrayImage(50, 70, FloatArray(50 * 70) { 100f })
        CoverQuality.resize(flat, 20, 28).px.all { it in 99.9f..100.1f } shouldBe true
        CoverQuality.resize(flat, 120, 168).px.all { it in 99.9f..100.1f } shouldBe true
    }

    private val standardLuma = intArrayOf(
        16, 11, 10, 16, 24, 40, 51, 61, 12, 12, 14, 19, 26, 58, 60, 55,
        14, 13, 16, 24, 40, 57, 69, 56, 14, 17, 22, 29, 51, 87, 80, 62,
        18, 22, 37, 56, 68, 109, 103, 77, 24, 35, 55, 64, 81, 104, 113, 92,
        49, 64, 78, 87, 103, 121, 120, 101, 72, 92, 95, 98, 112, 100, 103, 99,
    )

    /** The start of a JPEG saved at [quality], with its tables scaled as libjpeg scales them. */
    private fun jpeg(quality: Int): ByteArray {
        val scale = if (quality < 50) 5000 / quality else 200 - quality * 2
        val table = standardLuma.map { ((it * scale + 50) / 100).coerceIn(1, 255).toByte() }
        val app0 = byteArrayOf(0xFF.toByte(), 0xE0.toByte(), 0, 4, 0, 0)
        val dqt = byteArrayOf(0xFF.toByte(), 0xDB.toByte(), 0, 67, 0) + table
        val sos = byteArrayOf(0xFF.toByte(), 0xDA.toByte(), 0, 2)
        return byteArrayOf(0xFF.toByte(), 0xD8.toByte()) + app0 + dqt + sos
    }

    @Test
    fun `JPEG quality is read from the file`() {
        CoverQuality.jpegQuality(jpeg(90))!! shouldBeInRange 88..92
        CoverQuality.jpegQuality(jpeg(54))!! shouldBeInRange 52..56
        CoverQuality.jpegQuality(jpeg(30))!! shouldBeInRange 28..32
        CoverQuality.jpegQuality(byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte())) shouldBe null
    }

    @Test
    fun `greyscale scores low on colourfulness, a coloured cover high`() {
        val r = Random(5)
        val grey = IntArray(1000) {
            val v = r.nextInt(256)
            (0xFF shl 24) or (v shl 16) or (v shl 8) or v
        }
        val colour = IntArray(1000) { (0xFF shl 24) or r.nextInt(0xFFFFFF) }
        CoverQuality.colourfulness(grey) shouldBeLessThan 1.0
        CoverQuality.colourfulness(colour) shouldBeGreaterThan 25.0
    }

    @Test
    fun `the same picture hashes alike at another size, a different one does not`() {
        val a = CoverQuality.resize(texture(40, 56, seed = 9), 300, 420)
        val aSmall = CoverQuality.resize(a, 150, 210)
        val b = CoverQuality.resize(texture(40, 56, seed = 10), 300, 420)
        val ha = CoverQuality.differenceHash(a)
        CoverQuality.hashDistance(ha, CoverQuality.differenceHash(aSmall)) shouldBeLessThan CoverQuality.SAME_PICTURE
        CoverQuality.hashDistance(ha, CoverQuality.differenceHash(b)) shouldBeGreaterThan CoverQuality.SAME_PICTURE
    }
}
