package io.curiousoft.izinga.qrcodegenerator.tips.controller

import io.curiousoft.izinga.commons.repo.UserProfileRepo
import io.curiousoft.izinga.qrcodegenerator.tips.CardTheme
import io.curiousoft.izinga.qrcodegenerator.tips.QRCodeService
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mockito
import org.mockito.Mockito.verifyNoInteractions
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.stubbing.Answer
import org.springframework.http.HttpStatus
import org.springframework.web.server.ResponseStatusException
import java.util.zip.ZipInputStream
import org.junit.jupiter.api.assertThrows
import javax.imageio.ImageIO
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream

/**
 * Controller unit tests for QRCodeController — batch-size validation and theme routing.
 *
 * Uses a global Mockito Answer (all calls return minimalPng) rather than
 * when().thenReturn() / doReturn().when() to avoid the NPE that Kotlin 2.0's K2
 * compiler introduces by adding call-site null checks for Java platform-typed return
 * values (eq(), anyString(), isNull() etc.) when they are passed to Kotlin non-null
 * parameters. With a global Answer there are no argument matchers in setup at all.
 *
 * QR-CTL-01: batchSize 0 → 400 with exact reason
 * QR-CTL-02: batchSize -1 → 400 with exact reason
 * QR-CTL-03: batchSize 101 → 400 with exact reason
 * QR-CTL-04: batchSize 100 → 200 and zip has 100 entries
 * QR-CTL-05: theme=light, batchSize=1 → entry named QRCode_1_light.png
 * QR-CTL-06: theme=DARK → entry named QRCode_1_dark.png
 * QR-CTL-07: no theme → entry named QRCode_1.png (backward-compatible)
 * QR-CTL-08: theme=PURPLE → 400 with exact reason
 * QR-CTL-09: service is NOT invoked on any 400
 */
@ExtendWith(MockitoExtension::class)
class QRCodeControllerTest {

    // Not annotated — created manually in setup() to use the global Answer.
    private lateinit var qrCodeService: QRCodeService
    private lateinit var userProfileRepo: UserProfileRepo
    private lateinit var controller: QRCodeController
    private lateinit var minimalPng: ByteArray

    @BeforeEach
    fun setup() {
        // Build a minimal 1×1 white PNG so generateQRCodeImage has a non-null ByteArray to return.
        val baos = ByteArrayOutputStream()
        ImageIO.write(BufferedImage(1, 1, BufferedImage.TYPE_INT_RGB), "png", baos)
        minimalPng = baos.toByteArray()

        // Create a mock where EVERY method returns minimalPng.
        // No argument matchers → no Kotlin 2.0 K2 call-site null-check NPEs.
        // generateQRCodeImage returns ByteArray, so returning minimalPng is type-safe;
        // other methods on this class are not exercised in these tests.
        qrCodeService = Mockito.mock(QRCodeService::class.java, Answer { minimalPng })
        // userProfileRepo is required by QRCodeController since SEC-LC-01 added the
        // profile-existence check in linkCodeToUser(). These unit tests only exercise
        // generateQRCodes(), so this mock is never called — it only satisfies the constructor.
        userProfileRepo = Mockito.mock(UserProfileRepo::class.java)
        controller = QRCodeController(qrCodeService, userProfileRepo)
    }

    // ── Batch-size validation ─────────────────────────────────────────────────────

    @Test
    fun `QR-CTL-01 batchSize 0 returns 400 with exact reason`() {
        val ex = assertThrows<ResponseStatusException> {
            controller.generateQRCodes(0, null, null, null)
        }
        assertEquals(HttpStatus.BAD_REQUEST, ex.statusCode)
        assertEquals("batchSize must be between 1 and 100", ex.reason)
    }

    @Test
    fun `QR-CTL-02 batchSize -1 returns 400 with exact reason`() {
        val ex = assertThrows<ResponseStatusException> {
            controller.generateQRCodes(-1, null, null, null)
        }
        assertEquals(HttpStatus.BAD_REQUEST, ex.statusCode)
        assertEquals("batchSize must be between 1 and 100", ex.reason)
    }

    @Test
    fun `QR-CTL-03 batchSize 101 returns 400 with exact reason`() {
        val ex = assertThrows<ResponseStatusException> {
            controller.generateQRCodes(101, null, null, null)
        }
        assertEquals(HttpStatus.BAD_REQUEST, ex.statusCode)
        assertEquals("batchSize must be between 1 and 100", ex.reason)
    }

    @Test
    fun `QR-CTL-04 batchSize 100 returns 200 and zip has 100 entries`() {
        val response = controller.generateQRCodes(100, null, null, null)

        assertEquals(HttpStatus.OK, response.statusCode)

        val zis = ZipInputStream(response.body!!.inputStream)
        var count = 0
        while (zis.nextEntry != null) count++
        assertEquals(100, count)
    }

    // ── Theme routing ─────────────────────────────────────────────────────────────

    @Test
    fun `QR-CTL-05 theme=light batchSize=1 produces entry named QRCode_1_light_png`() {
        val response = controller.generateQRCodes(1, null, null, "light")

        assertEquals(HttpStatus.OK, response.statusCode)
        val entry = ZipInputStream(response.body!!.inputStream).nextEntry
        assertEquals("QRCode_1_light.png", entry?.name)
    }

    @Test
    fun `QR-CTL-06 theme=DARK produces entry named QRCode_1_dark_png`() {
        val response = controller.generateQRCodes(1, null, null, "DARK")

        assertEquals(HttpStatus.OK, response.statusCode)
        val entry = ZipInputStream(response.body!!.inputStream).nextEntry
        assertEquals("QRCode_1_dark.png", entry?.name)
    }

    @Test
    fun `QR-CTL-07 no theme produces entry named QRCode_1_png (backward-compatible)`() {
        val response = controller.generateQRCodes(1, null, null, null)

        assertEquals(HttpStatus.OK, response.statusCode)
        val entry = ZipInputStream(response.body!!.inputStream).nextEntry
        assertEquals("QRCode_1.png", entry?.name)
    }

    @Test
    fun `QR-CTL-08 theme=PURPLE returns 400 with exact reason`() {
        val ex = assertThrows<ResponseStatusException> {
            controller.generateQRCodes(1, null, null, "PURPLE")
        }
        assertEquals(HttpStatus.BAD_REQUEST, ex.statusCode)
        assertEquals("theme must be DARK or LIGHT", ex.reason)
    }

    // ── Service not called on any 400 ─────────────────────────────────────────────

    @Test
    fun `QR-CTL-09a service is not invoked when batchSize is invalid`() {
        try { controller.generateQRCodes(0, null, null, null) } catch (ignored: ResponseStatusException) {}
        verifyNoInteractions(qrCodeService)
    }

    @Test
    fun `QR-CTL-09b service is not invoked when theme is invalid`() {
        try { controller.generateQRCodes(1, null, null, "PURPLE") } catch (ignored: ResponseStatusException) {}
        verifyNoInteractions(qrCodeService)
    }
}
