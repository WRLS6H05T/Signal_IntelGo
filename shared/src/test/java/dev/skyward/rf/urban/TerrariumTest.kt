package dev.skyward.rf.urban

import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TerrariumTest {
    private fun png(): ByteArray {
        val img = BufferedImage(256, 256, BufferedImage.TYPE_INT_RGB)
        for (y in 0 until 256) {
            for (x in 0 until 256) {
                val r = (x + y) and 0xFF
                val g = (x * 3) and 0xFF
                val b = (y * 5) and 0xFF
                img.setRGB(x, y, (r shl 16) or (g shl 8) or b)
            }
        }
        val out = ByteArrayOutputStream()
        ImageIO.write(img, "png", out)
        return out.toByteArray()
    }

    @Test
    fun `decodes RGB pixels from a terrarium PNG`() {
        val bytes = png()
        val rgb = decodePngPixel(bytes, 10, 20)
        assertEquals(30, rgb!![0])
        assertEquals(30, rgb[1])
        assertEquals(100, rgb[2])
        val corner = decodePngPixel(bytes, 255, 255)!!
        assertArrayEquals(intArrayOf((510) and 0xFF, (765) and 0xFF, (1275) and 0xFF), corner)
    }

    @Test
    fun `converts terrarium RGB to metres`() {
        // 0 m is encoded as R=128, G=0, B=0: 128 * 256 - 32768 = 0.
        assertEquals(0.0, terrariumMetres(intArrayOf(128, 0, 0)), 0.001)
        // 100.5 m: 128 * 256 + 100 + 128 / 256 = 32868.5 -> 100.5 m.
        assertEquals(100.5, terrariumMetres(intArrayOf(128, 100, 128)), 0.001)
    }

    @Test
    fun `rejects data that is not a PNG`() {
        assertNull(decodePngPixel(byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8), 0, 0))
    }
}
