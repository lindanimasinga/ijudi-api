package io.curiousoft.izinga.qrcodegenerator.tips

import com.google.zxing.BinaryBitmap
import com.google.zxing.MultiFormatReader
import com.google.zxing.client.j2se.BufferedImageLuminanceSource
import com.google.zxing.common.HybridBinarizer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.InjectMocks
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import javax.imageio.ImageIO

/**
 * Service tests for QRCodeService theme support.
 *
 * QR-SVC-01: dark image is 638x1011 with pixel (0,0) == #000000
 * QR-SVC-02: light image is 638x1011 with pixel (0,0) == #FFFFFF
 * QR-SVC-03: light image has text pixels of colour #212121 in heading/code regions
 * QR-SVC-04: QR in DARK theme decodes to the original URL
 * QR-SVC-05: QR in LIGHT theme decodes to the original URL
 */
@ExtendWith(MockitoExtension::class)
class QRCodeServiceTest {

    @Mock
    private lateinit var linkCodeUserRepository: LinkCodeUserRepository

    @InjectMocks
    private lateinit var qrCodeService: QRCodeService

    // ── Helpers ──────────────────────────────────────────────────────────────────

    private fun generateAndRead(theme: CardTheme): BufferedImage {
        val bytes = qrCodeService.generateQRCodeImage(
            null, "https://tips.izinga.co.za/tip?linkCode=ABCDE", "ABCDE", 450, 450, theme
        )
        return ImageIO.read(ByteArrayInputStream(bytes))
    }

    /** Scan the whole image for a QR code and return the decoded text. */
    private fun decodeQrFromImage(image: BufferedImage): String {
        val source = BufferedImageLuminanceSource(image)
        val bitmap = BinaryBitmap(HybridBinarizer(source))
        return MultiFormatReader().decode(bitmap).text
    }

    // ── Dimension checks ─────────────────────────────────────────────────────────

    @Test
    fun `QR-SVC-01 dark image is 638x1011 with top-left pixel black`() {
        val img = generateAndRead(CardTheme.DARK)
        assertEquals(638, img.width)
        assertEquals(1011, img.height)
        // 0xFF000000 is fully-opaque black in TYPE_INT_RGB
        assertEquals(0xFF000000.toInt(), img.getRGB(0, 0) or 0xFF000000.toInt())
        val r = (img.getRGB(0, 0) shr 16) and 0xFF
        val g = (img.getRGB(0, 0) shr 8) and 0xFF
        val b = img.getRGB(0, 0) and 0xFF
        assertEquals(0, r, "red channel of (0,0) must be 0")
        assertEquals(0, g, "green channel of (0,0) must be 0")
        assertEquals(0, b, "blue channel of (0,0) must be 0")
    }

    @Test
    fun `QR-SVC-02 light image is 638x1011 with top-left pixel white`() {
        val img = generateAndRead(CardTheme.LIGHT)
        assertEquals(638, img.width)
        assertEquals(1011, img.height)
        val r = (img.getRGB(0, 0) shr 16) and 0xFF
        val g = (img.getRGB(0, 0) shr 8) and 0xFF
        val b = img.getRGB(0, 0) and 0xFF
        assertEquals(255, r, "red channel of (0,0) must be 255")
        assertEquals(255, g, "green channel of (0,0) must be 255")
        assertEquals(255, b, "blue channel of (0,0) must be 255")
    }

    @Test
    fun `QR-SVC-03 light image contains text pixels of colour #212121 in heading and code regions`() {
        val img = generateAndRead(CardTheme.LIGHT)

        // Scan the full image for any pixel with RGB value exactly 0x212121.
        // The heading and code text are drawn in this colour on the light card.
        var found = false
        outer@ for (y in 0 until img.height) {
            for (x in 0 until img.width) {
                val rgb = img.getRGB(x, y) and 0xFFFFFF
                if (rgb == 0x212121) {
                    found = true
                    break@outer
                }
            }
        }
        assertTrue(found, "Light card must contain at least one pixel with colour #212121 (foreground text)")
    }

    // ── QR decode checks ─────────────────────────────────────────────────────────

    @Test
    fun `QR-SVC-04 QR in DARK theme decodes to the original URL`() {
        val url = "https://tips.izinga.co.za/tip?linkCode=ABCDE"
        val bytes = qrCodeService.generateQRCodeImage(null, url, "ABCDE", 450, 450, CardTheme.DARK)
        val img = ImageIO.read(ByteArrayInputStream(bytes))
        assertEquals(url, decodeQrFromImage(img))
    }

    @Test
    fun `QR-SVC-05 QR in LIGHT theme decodes to the original URL`() {
        val url = "https://tips.izinga.co.za/tip?linkCode=XYZQR"
        val bytes = qrCodeService.generateQRCodeImage(null, url, "XYZQR", 450, 450, CardTheme.LIGHT)
        val img = ImageIO.read(ByteArrayInputStream(bytes))
        assertEquals(url, decodeQrFromImage(img))
    }
}
