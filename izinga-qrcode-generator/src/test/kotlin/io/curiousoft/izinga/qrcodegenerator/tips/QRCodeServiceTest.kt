package io.curiousoft.izinga.qrcodegenerator.tips

import com.google.zxing.BinaryBitmap
import com.google.zxing.MultiFormatReader
import com.google.zxing.client.j2se.BufferedImageLuminanceSource
import com.google.zxing.common.HybridBinarizer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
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
 * Service tests for QRCodeService D1/D5 brand theme rendering and default heading.
 *
 * QR-SVC-01: D1 card is 638×1011 with background pixel #141414 at (0,0)
 * QR-SVC-02: D5 card is 638×1011 with background pixel #FFFFFF at (0,0)
 * QR-SVC-03: D5 card contains text pixels of colour #212121 (heading and code)
 * QR-SVC-04: QR in DARK theme decodes to the original URL
 * QR-SVC-05: QR in LIGHT theme decodes to the original URL
 * QR-SVC-06: DEFAULT_CARD_HEADING constant equals "SCAN TO PAY"
 * QR-SVC-07: null heading renders pixel-identically to explicit "SCAN TO PAY" heading
 * QR-SVC-08: "SCAN TO TIP" heading renders differently from null-heading card
 * QR-SVC-09: D1 bottom stripe row contains coral / teal / gold segments
 * QR-SVC-10: D5 bottom stripe row contains coral / teal / gold segments
 * QR-SVC-11: D1 QR tile contains a white (#FFFFFF) pixel
 * QR-SVC-12: D5 QR tile has a coral (#D66247) border pixel
 * QR-SVC-13: D5 code box region contains a #FDF3F0 pixel (coral-tinted fill)
 * QR-SVC-14: 16-char heading "SCAN HERE TO PAY" fits within the safe margin at base font size
 * QR-SVC-15: font resources load at startup — companion object exposes non-null fonts
 * QR-SVC-16: white logo resource is the official 904×352 file (byte-identical to onboarding assets)
 * QR-SVC-17: full-colour logo resource is the official 1125×512 file
 * QR-SVC-18: D1 logo area contains the orange brand colour from the official white wordmark
 * QR-SVC-19: D1 has more #888888 pixels than D5 in lower region (trust line + www vs. www only)
 */
@ExtendWith(MockitoExtension::class)
class QRCodeServiceTest {

    @Mock
    private lateinit var linkCodeUserRepository: LinkCodeUserRepository

    @InjectMocks
    private lateinit var qrCodeService: QRCodeService

    // ── Helpers ───────────────────────────────────────────────────────────────────

    private fun generateAndRead(theme: CardTheme, heading: String? = null): BufferedImage {
        val bytes = qrCodeService.generateQRCodeImage(
            heading, "https://tips.izinga.co.za/tip?linkCode=ABCDE", "ABCDE", 450, 450, theme
        )
        return ImageIO.read(ByteArrayInputStream(bytes))
    }

    /** Scan the whole card image for a QR code and return the decoded text. */
    private fun decodeQrFromImage(image: BufferedImage): String {
        val source = BufferedImageLuminanceSource(image)
        val bitmap = BinaryBitmap(HybridBinarizer(source))
        return MultiFormatReader().decode(bitmap).text
    }

    private fun rgb(img: BufferedImage, x: Int, y: Int) = img.getRGB(x, y) and 0xFFFFFF

    // ── QR-SVC-01/02 Dimension + background colour ───────────────────────────────

    @Test
    fun `QR-SVC-01 D1 card is 638x1011 with background colour #141414 at top-left`() {
        val img = generateAndRead(CardTheme.DARK)
        assertEquals(638, img.width)
        assertEquals(1011, img.height)
        // D1 background is #141414 (not pure black — that was the old design)
        assertEquals(0x141414, rgb(img, 0, 0), "D1 top-left pixel must be brand background #141414")
    }

    @Test
    fun `QR-SVC-02 D5 card is 638x1011 with white background at top-left`() {
        val img = generateAndRead(CardTheme.LIGHT)
        assertEquals(638, img.width)
        assertEquals(1011, img.height)
        assertEquals(0xFFFFFF, rgb(img, 0, 0), "D5 top-left pixel must be white #FFFFFF")
    }

    // ── QR-SVC-03 Foreground colour on D5 ────────────────────────────────────────

    @Test
    fun `QR-SVC-03 D5 card contains text pixels of colour #212121 in heading and code regions`() {
        val img = generateAndRead(CardTheme.LIGHT)
        var found = false
        outer@ for (y in 0 until img.height) {
            for (x in 0 until img.width) {
                if (rgb(img, x, y) == 0x212121) { found = true; break@outer }
            }
        }
        assertTrue(found, "D5 card must contain at least one pixel with colour #212121 (foreground text)")
    }

    // ── QR-SVC-04/05 QR decode ───────────────────────────────────────────────────

    @Test
    fun `QR-SVC-04 QR in DARK theme decodes to the original URL`() {
        val url = "https://tips.izinga.co.za/tip?linkCode=ABCDE"
        val img = ImageIO.read(ByteArrayInputStream(
            qrCodeService.generateQRCodeImage(null, url, "ABCDE", 450, 450, CardTheme.DARK)))
        assertEquals(url, decodeQrFromImage(img))
    }

    @Test
    fun `QR-SVC-05 QR in LIGHT theme decodes to the original URL`() {
        val url = "https://tips.izinga.co.za/tip?linkCode=XYZQR"
        val img = ImageIO.read(ByteArrayInputStream(
            qrCodeService.generateQRCodeImage(null, url, "XYZQR", 450, 450, CardTheme.LIGHT)))
        assertEquals(url, decodeQrFromImage(img))
    }

    // ── QR-SVC-06/07/08 Default heading ──────────────────────────────────────────

    @Test
    fun `QR-SVC-06 DEFAULT_CARD_HEADING constant equals SCAN TO PAY`() {
        assertEquals("SCAN TO PAY", QRCodeService.DEFAULT_CARD_HEADING)
    }

    @Test
    fun `QR-SVC-07 null heading renders pixel-identically to explicit SCAN TO PAY heading`() {
        val url = "https://tips.izinga.co.za/tip?linkCode=DEFLT"
        val imgNull     = ImageIO.read(ByteArrayInputStream(
            qrCodeService.generateQRCodeImage(null, url, "DEFLT", 450, 450, CardTheme.DARK)))
        val imgExplicit = ImageIO.read(ByteArrayInputStream(
            qrCodeService.generateQRCodeImage("SCAN TO PAY", url, "DEFLT", 450, 450, CardTheme.DARK)))
        assertEquals(imgNull.width, imgExplicit.width)
        assertEquals(imgNull.height, imgExplicit.height)
        var allMatch = true
        outer@ for (y in 0 until imgNull.height) {
            for (x in 0 until imgNull.width) {
                if (imgNull.getRGB(x, y) != imgExplicit.getRGB(x, y)) { allMatch = false; break@outer }
            }
        }
        assertTrue(allMatch, "null heading must render identically to heading=\"SCAN TO PAY\"")
    }

    @Test
    fun `QR-SVC-08 SCAN TO TIP heading renders differently from null-heading card`() {
        val url = "https://tips.izinga.co.za/tip?linkCode=OLDTX"
        val imgNull = ImageIO.read(ByteArrayInputStream(
            qrCodeService.generateQRCodeImage(null, url, "OLDTX", 450, 450, CardTheme.DARK)))
        val imgOld  = ImageIO.read(ByteArrayInputStream(
            qrCodeService.generateQRCodeImage("SCAN TO TIP", url, "OLDTX", 450, 450, CardTheme.DARK)))
        var anyDiff = false
        outer@ for (y in 0 until imgNull.height) {
            for (x in 0 until imgNull.width) {
                if (imgNull.getRGB(x, y) != imgOld.getRGB(x, y)) { anyDiff = true; break@outer }
            }
        }
        assertTrue(anyDiff, "\"SCAN TO TIP\" must differ from the default null-heading card")
    }

    // ── QR-SVC-09/10 Bottom stripe colours ───────────────────────────────────────

    @Test
    fun `QR-SVC-09 D1 bottom stripe row contains coral teal and gold segments`() {
        assertStripeRow(generateAndRead(CardTheme.DARK))
    }

    @Test
    fun `QR-SVC-10 D5 bottom stripe row contains coral teal and gold segments`() {
        assertStripeRow(generateAndRead(CardTheme.LIGHT))
    }

    private fun assertStripeRow(img: BufferedImage) {
        // Sample the last row (inside the stripe band)
        val stripeY = img.height - 2   // one pixel above the very last row to avoid rounding
        assertEquals(0xD66247, rgb(img, img.width / 6, stripeY),
            "Left stripe third must be coral #D66247")
        assertEquals(0x00A9A1, rgb(img, img.width / 2, stripeY),
            "Middle stripe third must be teal #00A9A1")
        assertEquals(0xBE833D, rgb(img, img.width * 5 / 6, stripeY),
            "Right stripe third must be gold #BE833D")
    }

    // ── QR-SVC-11/12 QR tile colours ─────────────────────────────────────────────

    @Test
    fun `QR-SVC-11 D1 QR tile contains a white pixel`() {
        val img = generateAndRead(CardTheme.DARK)
        // The white tile occupies a band roughly between y=230 and y=668 (tile top + size).
        // Scan that band for a white pixel (not in a QR module, so safe between modules).
        var found = false
        outer@ for (y in 220 until 680) {
            for (x in 100 until 540) {
                if (rgb(img, x, y) == 0xFFFFFF) { found = true; break@outer }
            }
        }
        assertTrue(found, "D1 card must have white pixels in the QR tile area")
    }

    @Test
    fun `QR-SVC-12 D5 QR tile has a coral border pixel`() {
        val img = generateAndRead(CardTheme.LIGHT)
        // The coral border is 3 px wide around the QR tile. The tile left edge is around
        // x = (638 - 432) / 2 = 103 px; the border extends slightly outside.
        var found = false
        outer@ for (y in 200 until 680) {
            for (x in 90 until 160) {
                if (rgb(img, x, y) == 0xD66247) { found = true; break@outer }
            }
        }
        assertTrue(found, "D5 card must have coral #D66247 border pixels around the QR tile")
    }

    // ── QR-SVC-13 D5 code box fill colour ────────────────────────────────────────

    @Test
    fun `QR-SVC-13 D5 code box region contains coral-tinted fill colour #FDF3F0`() {
        val img = generateAndRead(CardTheme.LIGHT)
        // Code box is in the lower portion of the card, above the domain text.
        // Scan the lower half for the specific coral-tinted fill colour.
        var found = false
        outer@ for (y in 700 until img.height - 60) {
            for (x in 50 until img.width - 50) {
                if (rgb(img, x, y) == 0xFDF3F0) { found = true; break@outer }
            }
        }
        assertTrue(found, "D5 code box must contain fill colour #FDF3F0 (coral-tinted)")
    }

    // ── QR-SVC-14 Heading fit ─────────────────────────────────────────────────────

    @Test
    fun `QR-SVC-14 sixteen-char heading SCAN HERE TO PAY fits within safe margin at base font size`() {
        val heading16 = "SCAN HERE TO PAY"
        val baseFS = QRCodeService.sc(32).toFloat()   // = 47 px
        val font = QRCodeService.catamaranExtraBold.deriveFont(baseFS)
        val tmpImg = BufferedImage(1, 1, BufferedImage.TYPE_INT_RGB)
        val g = tmpImg.createGraphics()
        val fm = g.getFontMetrics(font)
        val safeW = QRCodeService.CARD_W - 2 * QRCodeService.SIDE_MARGIN
        g.dispose()
        assertTrue(fm.stringWidth(heading16) <= safeW,
            "16-char heading '$heading16' (${fm.stringWidth(heading16)} px) must fit within " +
            "safe margin ($safeW px) at the base heading font size ($baseFS px)")
    }

    // ── QR-SVC-15 Font resource loading ──────────────────────────────────────────

    @Test
    fun `QR-SVC-15 font resources load at startup and companion object exposes non-null fonts`() {
        // If the companion object init threw, this test class would not load.
        // Asserting non-null confirms all three font resources were found on the classpath.
        assertNotNull(QRCodeService.catamaranExtraBold, "Catamaran ExtraBold must be loaded")
        assertNotNull(QRCodeService.catamaranRegular,   "Catamaran Regular must be loaded")
        assertNotNull(QRCodeService.jetbrainsMonoBold,  "JetBrains Mono Bold must be loaded")
    }

    // ── QR-SVC-16 Official logo file dimensions ───────────────────────────────────

    @Test
    fun `QR-SVC-16 white logo resource is the official file 904x352`() {
        // The white logo MUST be byte-identical to the official brand file from the
        // onboarding assets. We verify by checking dimensions: the official file is
        // 904×352 px. The derived mono wordmark (395×134) that was incorrectly used
        // previously will fail this check.
        val img = ImageIO.read(
            QRCodeService::class.java.getResourceAsStream("/izinga-logo-white.png")!!)
        assertEquals(904, img.width,  "White logo must be the official 904-wide file")
        assertEquals(352, img.height, "White logo must be the official 352-tall file")
    }

    @Test
    fun `QR-SVC-17 full-colour logo resource is the official file 1125x512`() {
        val img = ImageIO.read(
            QRCodeService::class.java.getResourceAsStream("/izinga-logo.png")!!)
        assertEquals(1125, img.width,  "Full-colour logo must be the official 1125-wide file")
        assertEquals(512,  img.height, "Full-colour logo must be the official 512-tall file")
    }

    // ── QR-SVC-19 Trust line present on D1, absent on D5 ─────────────────────────

    @Test
    fun `QR-SVC-19 D1 dark card has more grey text than D5 in lower region because D1 has trust line plus www`() {
        val dark  = generateAndRead(CardTheme.DARK)
        val light = generateAndRead(CardTheme.LIGHT)

        // D1 renders two #888888 text lines in the lower card region:
        //   1. "Secure card payment via iZinga Pay" (trust line, Catamaran Regular 30 output px)
        //   2. "www.izinga.co.za" (footer, same style)
        // D5 renders only one #888888 text line:
        //   1. "www.izinga.co.za" (footer, Catamaran Regular 25 output px)
        //
        // Therefore D1 must have MORE #888888 pixels than D5 in the lower region (y=800..990),
        // which is robust regardless of exact font-metric-dependent Y positions.
        var darkCount = 0
        var lightCount = 0
        for (y in 800 until 990) {
            for (x in 50 until dark.width - 50) {
                if (rgb(dark, x, y) == 0x888888) darkCount++
                if (rgb(light, x, y) == 0x888888) lightCount++
            }
        }
        assertTrue(darkCount > 0,
            "D1 dark card must have #888888 trust/footer pixels in y=800..990 (darkCount=$darkCount)")
        assertTrue(lightCount > 0,
            "D5 light card must have #888888 footer pixels in y=800..990 (lightCount=$lightCount)")
        assertTrue(darkCount > lightCount,
            "D1 (darkCount=$darkCount) must have more #888888 pixels than D5 (lightCount=$lightCount) " +
            "because D1 has both trust line and www, while D5 has only www")
    }

    @Test
    fun `QR-SVC-18 D1 logo area on dark card contains the orange brand colour from the official wordmark`() {
        val img = generateAndRead(CardTheme.DARK)
        // The official white logo (904x352) contains the orange bar (#BE833D/amber area) at
        // the top of the "i" letterform. At ~163 px wide drawn on a #141414 background,
        // the orange pixels are visible in the top region of the card.
        // Scan the logo area (roughly y=41..105, x=170..480) for any warm orange/amber pixel
        // (R > 160, G > 80, B < 60 — the brand amber bar in the "i" mark).
        var found = false
        outer@ for (y in 41 until 110) {
            for (x in 160 until 490) {
                val argb = img.getRGB(x, y)
                val r = (argb shr 16) and 0xFF
                val g = (argb shr 8) and 0xFF
                val b = argb and 0xFF
                if (r > 160 && g in 80..160 && b < 60) { found = true; break@outer }
            }
        }
        assertTrue(found,
            "D1 card must show the orange amber bar from the official white logo in the logo area")
    }
}
