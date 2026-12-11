package io.curiousoft.izinga.qrcodegenerator.tips

import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.client.j2se.MatrixToImageWriter
import com.google.zxing.qrcode.QRCodeWriter
import io.curiousoft.izinga.qrcodegenerator.tips.controller.LinkCodeUserRequest
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.stereotype.Service
import java.awt.*
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.*
import java.util.Map
import java.util.stream.IntStream
import javax.imageio.ImageIO

@Service
class QRCodeService(@Autowired val linkCodeUserRepo: LinkCodeUserRepository) {

    companion object {
        const val DEFAULT_CARD_HEADING = "SCAN TO PAY"

        private val log = LoggerFactory.getLogger(QRCodeService::class.java)

        // ── Fonts (loaded once at startup) ──────────────────────────────────────────
        val catamaranExtraBold: Font
        val catamaranRegular: Font
        val jetbrainsMonoBold: Font

        init {
            catamaranExtraBold = loadFont("/fonts/Catamaran-ExtraBold.ttf", "Catamaran ExtraBold")
            catamaranRegular   = loadFont("/fonts/Catamaran-Regular.ttf",   "Catamaran Regular")
            jetbrainsMonoBold  = loadFont("/fonts/JetBrainsMono-Bold.ttf",  "JetBrains Mono Bold")
            val ge = GraphicsEnvironment.getLocalGraphicsEnvironment()
            ge.registerFont(catamaranExtraBold)
            ge.registerFont(catamaranRegular)
            ge.registerFont(jetbrainsMonoBold)
        }

        private fun loadFont(resource: String, label: String): Font {
            val stream = QRCodeService::class.java.getResourceAsStream(resource)
                ?: throw IllegalStateException(
                    "QRCodeService: font resource '$resource' missing from classpath — " +
                    "the service cannot render QR cards without all required fonts. " +
                    "Add $label to src/main/resources/fonts/"
                )
            return Font.createFont(Font.TRUETYPE_FONT, stream).also {
                log.info("QRCodeService: loaded font '{}' ({})", label, resource)
            }
        }

        // ── Brand colour palette ─────────────────────────────────────────────────────
        val CORAL      = Color(0xD6, 0x62, 0x47)
        val TEAL       = Color(0x00, 0xA9, 0xA1)
        val GOLD       = Color(0xBE, 0x83, 0x3D)
        val GREY       = Color(0x88, 0x88, 0x88)
        val NEAR_BLACK = Color(0x21, 0x21, 0x21)

        // D1 dark palette
        val D1_BG      = Color(0x14, 0x14, 0x14)
        val D1_CODE_BG = Color(0x2E, 0x2E, 0x2E)

        // D5 light palette
        val D5_CODE_BG     = Color(0xFD, 0xF3, 0xF0)
        val D5_CODE_BORDER = Color(0xEF, 0xCF, 0xC4)

        // ── Scale factor ─────────────────────────────────────────────────────────────
        // Artboard: 432 × 685 px  →  output: 638 × 1011 px
        const val SCALE = 638.0 / 432.0

        /** Scale an artboard pixel value to output pixels (rounded). */
        fun sc(artboard: Int): Int = Math.round(artboard * SCALE).toInt()

        // ── Card geometry (output pixels) ────────────────────────────────────────────
        const val CARD_W = 638
        const val CARD_H = 1011

        /** Minimum safe margin on each side — the printer die-cuts rounded corners here. */
        val SIDE_MARGIN = sc(24)   // = 35 px

        val TOP_PAD    = sc(28)    // = 41 px  (flex container top padding)
        val BOTTOM_PAD = sc(36)    // = 53 px  (flex container bottom padding)
        val STRIPE_H   = sc(8)     // = 12 px  (three-colour bottom stripe)
        val QR_PAD     = sc(12)    // = 18 px  (tile inner padding / quiet zone)
    }

    // ── Public API (unchanged signatures) ────────────────────────────────────────

    @Throws(Exception::class)
    fun generateQRCodeImage(heading: String?, text: String?, label: String, width: Int, height: Int): ByteArray =
        generateQRCodeImage(heading, text, label, width, height, CardTheme.DARK)

    @Throws(Exception::class)
    fun generateQRCodeImage(heading: String?, text: String?, label: String, width: Int, height: Int, theme: CardTheme): ByteArray {
        val qrCodeWriter = QRCodeWriter()
        val hints = Map.of(EncodeHintType.CHARACTER_SET, "UTF-8")
        val bitMatrix = qrCodeWriter.encode(text, BarcodeFormat.QR_CODE, width, height, hints)
        val qrImage = MatrixToImageWriter.toBufferedImage(bitMatrix)
        return addTemplateToQRCode(qrImage, label, heading, theme)
    }

    @Throws(IOException::class)
    private fun addTemplateToQRCode(
        qrImage: BufferedImage,
        label: String,
        heading: String?,
        theme: CardTheme = CardTheme.DARK
    ): ByteArray = when (theme) {
        CardTheme.DARK  -> renderD1(qrImage, label, heading ?: DEFAULT_CARD_HEADING)
        CardTheme.LIGHT -> renderD5(qrImage, label, heading ?: DEFAULT_CARD_HEADING)
    }

    // ── D1 — Dark Brand ──────────────────────────────────────────────────────────

    private fun renderD1(qrImage: BufferedImage, code: String, headingText: String): ByteArray {
        val template = BufferedImage(CARD_W, CARD_H, BufferedImage.TYPE_INT_RGB)
        val g = template.createGraphics()
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
        g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY)

        // ── Background: full-bleed #141414 ───────────────────────────────────────
        g.color = D1_BG
        g.fillRect(0, 0, CARD_W, CARD_H)

        // ── Bottom stripe (absolute, flush to card bottom) ───────────────────────
        val stripeY = CARD_H - STRIPE_H
        drawStripe(g, stripeY)

        // ── Logo: official white wordmark 904×352 (orange bar + teal wheel) ────────
        // Draw at ~163 output px wide; compute height from actual image aspect ratio
        // so the logo is never squashed or stretched regardless of source file dimensions.
        val logoImg = ImageIO.read(javaClass.getResourceAsStream("/izinga-logo-white.png")!!)
        val logoW = sc(110)   // = 163 output px
        val logoH = Math.round(logoW.toFloat() * logoImg.height / logoImg.width).toInt()
        val logoX = (CARD_W - logoW) / 2
        val logoY = TOP_PAD
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC)
        g.drawImage(logoImg, logoX, logoY, logoW, logoH, null)
        val logoBottomY = logoY + logoH

        // ── Heading: Catamaran ExtraBold, 32px artboard → 47px output ────────────
        val headingFS = sc(32).toFloat()   // = 47
        val safeW = CARD_W - 2 * SIDE_MARGIN
        val headingFont = fitFont(headingText, catamaranExtraBold.deriveFont(headingFS), safeW, g)
        val hMetrics = g.getFontMetrics(headingFont)
        val headingTopY = logoBottomY + sc(16)   // logo margin-bottom (reduced from 20 to keep spacing balanced)
        val headingBaseline = headingTopY + hMetrics.ascent
        g.color = Color.WHITE
        g.font = headingFont
        g.drawString(headingText, (CARD_W - hMetrics.stringWidth(headingText)) / 2, headingBaseline)
        val headingBottomY = headingTopY + hMetrics.ascent + hMetrics.descent

        // ── Accent rule: teal, 36 × 3 artboard → 53 × 4 output ──────────────────
        val ruleW = sc(36); val ruleH = sc(3).coerceAtLeast(2)
        val ruleTopY = headingBottomY + sc(12)
        g.color = TEAL
        g.fillRoundRect((CARD_W - ruleW) / 2, ruleTopY, ruleW, ruleH, 2, 2)
        val ruleBottomY = ruleTopY + ruleH

        // ── QR tile: white rounded rect (8px artboard radius) ────────────────────
        val qrModuleSize = sc(272)   // = 402 — render QR at this exact size
        val tileSz = qrModuleSize + 2 * QR_PAD   // = 438
        val tileRadius = sc(8) * 2   // arc diameter = 24
        val tileTopY = ruleBottomY + sc(24)
        val tileX = (CARD_W - tileSz) / 2
        g.color = Color.WHITE
        g.fillRoundRect(tileX, tileTopY, tileSz, tileSz, tileRadius, tileRadius)
        // QR code inside tile (nearest-neighbour — no blur on modules)
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_NEAREST_NEIGHBOR)
        g.drawImage(qrImage, tileX + QR_PAD, tileTopY + QR_PAD, qrModuleSize, qrModuleSize, null)
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC)

        // ── Bottom group: positioned from the bottom, above stripe + padding ──────
        // Both text lines are Catamaran Regular, 20px artboard → 30px output, #888888.
        val footerFS = sc(20).toFloat()   // = 30
        val footerFont = catamaranRegular.deriveFont(footerFS)
        val fMetrics = g.getFontMetrics(footerFont)
        val footerTextH = fMetrics.ascent + fMetrics.descent

        // www.izinga.co.za — lowest secondary text line
        val footerBottom = stripeY - BOTTOM_PAD   // bottom of www bbox
        val footerBaseline = footerBottom - fMetrics.descent
        g.color = GREY
        g.font = footerFont
        g.drawString("www.izinga.co.za", (CARD_W - fMetrics.stringWidth("www.izinga.co.za")) / 2, footerBaseline)
        val footerTop = footerBottom - footerTextH   // top of www bbox

        // Trust line: "Secure card payment via iZinga Pay" (D1 only, same style as www line)
        val trustGap = sc(6)   // 6px artboard gap between trust bottom and www top
        val trustBottom = footerTop - trustGap   // bottom of trust text bbox
        val trustBaseline = trustBottom - fMetrics.descent
        val trustText = "Secure card payment via iZinga Pay"
        g.drawString(trustText, (CARD_W - fMetrics.stringWidth(trustText)) / 2, trustBaseline)
        val trustTop = trustBottom - footerTextH   // top of trust line bbox

        // code box: dark pill, full safe width — anchored above trust line
        val codeVPad = sc(12)   // = 18
        val codeFontSz = sc(32).toFloat()   // = 47
        val codeFont = jetbrainsMonoBold.deriveFont(codeFontSz)
        val cMetrics = g.getFontMetrics(codeFont)
        val codeTextH = cMetrics.ascent + cMetrics.descent
        val codeBoxH = codeVPad + codeTextH + codeVPad
        val codeBoxW = CARD_W - 2 * SIDE_MARGIN
        val codeBoxMB = sc(10)   // = 15 — gap between code box bottom and trust line top
        val codeBoxBottom = trustTop - codeBoxMB
        val codeBoxTop = codeBoxBottom - codeBoxH
        val codeBoxRadius = sc(6) * 2   // arc diameter = 18
        g.color = D1_CODE_BG
        g.fillRoundRect(SIDE_MARGIN, codeBoxTop, codeBoxW, codeBoxH, codeBoxRadius, codeBoxRadius)
        g.color = Color.WHITE
        drawLetterSpaced(g, code, codeFont, 0.24, CARD_W / 2, codeBoxTop + codeVPad + cMetrics.ascent)

        g.dispose()
        return toBytes(template)
    }

    // ── D5 — Friendly ────────────────────────────────────────────────────────────

    private fun renderD5(qrImage: BufferedImage, code: String, headingText: String): ByteArray {
        val template = BufferedImage(CARD_W, CARD_H, BufferedImage.TYPE_INT_RGB)
        val g = template.createGraphics()
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
        g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY)

        // ── Background: full-bleed #FFFFFF ───────────────────────────────────────
        g.color = Color.WHITE
        g.fillRect(0, 0, CARD_W, CARD_H)

        // ── Bottom stripe (absolute, flush to card bottom) ───────────────────────
        val stripeY = CARD_H - STRIPE_H
        drawStripe(g, stripeY)

        // ── Logo: official full-colour wordmark 1125×512 ─────────────────────────
        // Draw at ~142 output px wide; compute height from actual image aspect ratio.
        val logoImg = ImageIO.read(javaClass.getResourceAsStream("/izinga-logo.png")!!)
        val logoW = sc(96)   // = 142 output px
        val logoH = Math.round(logoW.toFloat() * logoImg.height / logoImg.width).toInt()
        val logoX = (CARD_W - logoW) / 2
        val logoY = TOP_PAD
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC)
        g.drawImage(logoImg, logoX, logoY, logoW, logoH, null)
        val logoBottomY = logoY + logoH

        // ── Heading: Catamaran ExtraBold, 32px artboard → 47px output ────────────
        val headingFS = sc(32).toFloat()
        val safeW = CARD_W - 2 * SIDE_MARGIN
        val headingFont = fitFont(headingText, catamaranExtraBold.deriveFont(headingFS), safeW, g)
        val hMetrics = g.getFontMetrics(headingFont)
        val headingTopY = logoBottomY + sc(16)   // logo margin-bottom
        val headingBaseline = headingTopY + hMetrics.ascent
        g.color = NEAR_BLACK
        g.font = headingFont
        g.drawString(headingText, (CARD_W - hMetrics.stringWidth(headingText)) / 2, headingBaseline)
        val headingBottomY = headingTopY + hMetrics.ascent + hMetrics.descent

        // ── Accent rule: coral, 32 × 3 artboard → 47 × 4 output ─────────────────
        val ruleW = sc(32); val ruleH = sc(3).coerceAtLeast(2)
        val ruleTopY = headingBottomY + sc(10)
        g.color = CORAL
        g.fillRoundRect((CARD_W - ruleW) / 2, ruleTopY, ruleW, ruleH, 4, 4)
        val ruleBottomY = ruleTopY + ruleH

        // ── QR tile: white rect with coral border (10px artboard radius) ─────────
        val qrModuleSize = sc(268)   // = 396
        val tileSz = qrModuleSize + 2 * QR_PAD   // = 432
        val tileRadius = sc(10) * 2   // arc diameter = 30
        val borderPx = sc(2).coerceAtLeast(3)   // = 3 px
        val tileTopY = ruleBottomY + sc(20)
        val tileX = (CARD_W - tileSz) / 2
        // Coral border layer (slightly larger rect behind the white)
        g.color = CORAL
        g.fillRoundRect(tileX - borderPx, tileTopY - borderPx,
            tileSz + 2 * borderPx, tileSz + 2 * borderPx,
            tileRadius + borderPx * 2, tileRadius + borderPx * 2)
        // White fill
        g.color = Color.WHITE
        g.fillRoundRect(tileX, tileTopY, tileSz, tileSz, tileRadius, tileRadius)
        // QR code inside tile
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_NEAREST_NEIGHBOR)
        g.drawImage(qrImage, tileX + QR_PAD, tileTopY + QR_PAD, qrModuleSize, qrModuleSize, null)
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC)

        // ── Bottom group: code box anchored sc(24) below QR tile, footer below code box ──
        // Both D1 and D5 use the same ~24 artboard px gap between QR tile and code box.
        // D5 has no trust line so the footer sits below the code box; remaining space
        // above the stripe is intentional whitespace (as in the D5-friendly reference).
        val tileBottomY = tileTopY + tileSz

        val codeVPad = sc(12)
        val codeFontSz = sc(32).toFloat()
        val codeFont = jetbrainsMonoBold.deriveFont(codeFontSz)
        val cMetrics = g.getFontMetrics(codeFont)
        val codeTextH = cMetrics.ascent + cMetrics.descent
        val codeBoxH = codeVPad + codeTextH + codeVPad
        val codeBoxW = CARD_W - 2 * SIDE_MARGIN
        val codeBoxTop = tileBottomY + sc(24)   // = tileBottomY + 35 — matches D1 visual gap
        val codeBoxBottom = codeBoxTop + codeBoxH
        val codeBoxRadius = sc(8) * 2   // arc diameter = 24
        // Code box: coral-tinted fill with thin coral border
        val cbBorder = 1
        g.color = D5_CODE_BORDER
        g.fillRoundRect(SIDE_MARGIN - cbBorder, codeBoxTop - cbBorder,
            codeBoxW + 2 * cbBorder, codeBoxH + 2 * cbBorder,
            codeBoxRadius + 2, codeBoxRadius + 2)
        g.color = D5_CODE_BG
        g.fillRoundRect(SIDE_MARGIN, codeBoxTop, codeBoxW, codeBoxH, codeBoxRadius, codeBoxRadius)
        g.color = NEAR_BLACK
        drawLetterSpaced(g, code, codeFont, 0.24, CARD_W / 2, codeBoxTop + codeVPad + cMetrics.ascent)

        // Footer: www.izinga.co.za anchored sc(10) below the code box
        val footerFS = sc(17).toFloat()   // = 25
        val footerFont = catamaranRegular.deriveFont(footerFS)
        val fMetrics = g.getFontMetrics(footerFont)
        val footerMT = sc(10)   // = 15 — gap between code box bottom and footer top
        val footerBaseline = codeBoxBottom + footerMT + fMetrics.ascent
        g.color = GREY
        g.font = footerFont
        g.drawString("www.izinga.co.za", (CARD_W - fMetrics.stringWidth("www.izinga.co.za")) / 2, footerBaseline)

        g.dispose()
        return toBytes(template)
    }

    // ── Shared helpers ────────────────────────────────────────────────────────────

    /**
     * Draw the three-colour bottom stripe (coral | teal | gold) at [stripeY].
     * Full card width, [STRIPE_H] tall. Segments are equal-width; the gold segment
     * absorbs any rounding remainder.
     */
    private fun drawStripe(g: Graphics2D, stripeY: Int) {
        val segW = CARD_W / 3
        g.color = CORAL; g.fillRect(0, stripeY, segW, STRIPE_H)
        g.color = TEAL;  g.fillRect(segW, stripeY, segW, STRIPE_H)
        g.color = GOLD;  g.fillRect(segW * 2, stripeY, CARD_W - segW * 2, STRIPE_H)
    }

    /**
     * Draw [text] centred at [centreX] on baseline [baselineY] with 0.24 em of letter-
     * spacing between adjacent characters. Matches CSS letter-spacing: 0.24em.
     *
     * Shrink-to-fit rule: headings are pre-fitted via [fitFont]; this method is for the
     * code label which always fits at the base code font size.
     */
    private fun drawLetterSpaced(
        g: Graphics2D, text: String, font: Font,
        trackingEm: Double, centreX: Int, baselineY: Int
    ) {
        g.font = font
        val fm = g.getFontMetrics(font)
        val spacing = (font.size2D * trackingEm).toInt()
        val totalW = text.sumOf { fm.charWidth(it) } + spacing * (text.length - 1)
        var x = centreX - totalW / 2
        for (ch in text) {
            g.drawString(ch.toString(), x, baselineY)
            x += fm.charWidth(ch) + spacing
        }
    }

    /**
     * Return [font] shrunk to the largest point size at which [text] fits within [maxWidth]
     * pixels. Minimum 10 px. Preserves the font file (only the size changes).
     *
     * Shrink-to-fit rule applied to headings: when a heading exceeds 16 characters or
     * is unusually wide (e.g. all-W), the font is reduced 1 px at a time until the
     * string fits within the safe-margin width (638 − 2 × 35 = 568 px). The 16-char
     * "SCAN HERE TO PAY" probe fits at the base 47 px size; shrinking is only triggered
     * for wider-than-expected strings sent directly to the API.
     */
    private fun fitFont(text: String, font: Font, maxWidth: Int, g: Graphics2D): Font {
        var f = font
        while (f.size2D > 10f && g.getFontMetrics(f).stringWidth(text) > maxWidth) {
            f = f.deriveFont(f.size2D - 1f)
        }
        return f
    }

    private fun toBytes(image: BufferedImage): ByteArray {
        val baos = ByteArrayOutputStream()
        ImageIO.write(image, "png", baos)
        return baos.toByteArray()
    }

    // ── Existing unchanged methods ────────────────────────────────────────────────

    fun generateRandomText(length: Int): String {
        val characters = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789"
        val random = Random()
        val sb = StringBuilder(length)
        IntStream.range(0, length).forEach { _: Int -> sb.append(characters[random.nextInt(characters.length)]) }
        return sb.toString()
    }

    fun getLinkedUser(linkCode: String): LinkCodeUser? = linkCodeUserRepo.findByLinkCode(linkCode)

    fun linkUser(linkRequest: LinkCodeUserRequest): LinkCodeUser =
        linkCodeUserRepo.save(linkRequest.let { LinkCodeUser(it.userId, it.linkCode) })
}
