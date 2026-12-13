package io.curiousoft.izinga.recon.notification

import io.curiousoft.izinga.commons.model.BankAccType
import io.curiousoft.izinga.commons.model.Order
import io.curiousoft.izinga.commons.model.ShippingData
import io.curiousoft.izinga.commons.repo.StoreRepository
import io.curiousoft.izinga.commons.repo.UserProfileRepo
import io.curiousoft.izinga.recon.ReconService
import io.curiousoft.izinga.recon.payout.MessengerPayout
import io.curiousoft.izinga.recon.payout.PayoutBundle
import io.curiousoft.izinga.recon.payout.PayoutStage
import io.curiousoft.izinga.recon.payout.PayoutType
import io.curiousoft.izinga.recon.payout.repo.AmbassadorPayoutRepository
import io.mockk.*
import io.mockk.impl.annotations.MockK
import io.mockk.junit5.MockKExtension
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.springframework.http.ResponseEntity
import org.springframework.web.client.RestTemplate

/**
 * ONB-EWALLET-01b REQ-03 — DailyPayoutEmailNotificationService
 *
 * Verifies per-payout email send isolation and the updateBundle-always contract:
 * - null email → skip (DEBUG), emailSent = false, updateBundle still fires
 * - blank email → skip (DEBUG), emailSent = false, updateBundle still fires
 * - valid email + success → emailSent = true, updateBundle still fires
 * - valid email + MailerSend failure → emailSent = false (no crash), updateBundle still fires
 * - failure on first payout does not block second payout's send attempt
 *
 * postEmail() is private — the HTTP call is intercepted via mockkConstructor(RestTemplate) so
 * production code is left unchanged.  mockkConstructor applies globally to this test class and
 * is torn down in @AfterEach via unmockkConstructor.
 */
@ExtendWith(MockKExtension::class)
class DailyPayoutEmailNotificationServiceTest {

    @MockK private lateinit var userProfileRepo: UserProfileRepo
    @MockK private lateinit var storeRepository: StoreRepository
    @MockK private lateinit var reconService: ReconService
    @MockK private lateinit var ambassadorPayoutRepository: AmbassadorPayoutRepository

    private lateinit var svc: DailyPayoutEmailNotificationService

    @BeforeEach
    fun setUp() {
        mockkConstructor(RestTemplate::class)
        svc = DailyPayoutEmailNotificationService(
            userProfileRepo,
            storeRepository,
            reconService,
            ambassadorPayoutRepository,
            "test-api-key",
            "template-payout",
            "template-ambassador"
        )
        every { ambassadorPayoutRepository.findByPayoutStage(PayoutStage.PENDING) } returns emptyList()
        every { reconService.updateBundle(any()) } just Runs
    }

    @AfterEach
    fun tearDown() {
        unmockkConstructor(RestTemplate::class)
    }

    private fun stubRestTemplateSuccess() {
        every {
            anyConstructed<RestTemplate>().postForEntity(any<String>(), any(), String::class.java)
        } returns ResponseEntity.ok("OK")
    }

    private fun stubRestTemplateThrows(msg: String = "MailerSend unavailable") {
        every {
            anyConstructed<RestTemplate>().postForEntity(any<String>(), any(), String::class.java)
        } throws RuntimeException(msg)
    }

    private fun stubRestTemplateThrowsThenSucceeds() {
        every {
            anyConstructed<RestTemplate>().postForEntity(any<String>(), any(), String::class.java)
        } throws RuntimeException("first send failed") andThen ResponseEntity.ok("OK")
    }

    private fun verifyRestTemplateCalled(exactly: Int) {
        verify(exactly = exactly) {
            anyConstructed<RestTemplate>().postForEntity(any<String>(), any(), String::class.java)
        }
    }

    private fun messengerPayout(email: String?, alreadySent: Boolean = false): MessengerPayout {
        val order = Order().also {
            it.id = "ord-${System.nanoTime()}"
            it.shippingData = ShippingData().apply { deliveryFee = 50.0 }
        }
        return MessengerPayout(
            toId = "driver-test",
            toName = "Test Driver",
            toBankName = "FNB",
            toType = BankAccType.EWALLET,
            toAccountNumber = "0812345678",
            toBranchCode = "250655",
            fromReference = "REF",
            toReference = "TOREF",
            emailNotify = if (email != null) "Yes" else null,
            orders = mutableSetOf(order),
            emailAddress = email,
            emailSubject = "Payout",
            payoutStage = PayoutStage.PENDING
        ).also {
            it.id = "pay-${System.nanoTime()}"
            it.emailSent = alreadySent
        }
    }

    private fun bundle(vararg payouts: MessengerPayout): PayoutBundle =
        PayoutBundle(type = PayoutType.MESSENGER, payouts = payouts.toList(), createdBy = "test")

    // -----------------------------------------------------------------------
    // Null email: skip silently, emailSent stays false, updateBundle fires
    // -----------------------------------------------------------------------

    @Test
    fun `notifyDailyPayouts skips payout with null email and still calls updateBundle`() {
        val p = messengerPayout(null)
        val shopBundle = bundle(p)
        val messengerBundle = bundle()
        every { reconService.getCurrentPayoutBundleForShops() } returns shopBundle
        every { reconService.getCurrentPayoutBundleForMessenger() } returns messengerBundle

        svc.notifyDailyPayouts()

        assertFalse(p.emailSent, "emailSent must remain false when email is null")
        verify(exactly = 1) { reconService.updateBundle(shopBundle) }
        verify(exactly = 1) { reconService.updateBundle(messengerBundle) }
        verifyRestTemplateCalled(0)
    }

    // -----------------------------------------------------------------------
    // Blank email: skip silently, emailSent stays false, updateBundle fires
    // -----------------------------------------------------------------------

    @Test
    fun `notifyDailyPayouts skips payout with blank email and still calls updateBundle`() {
        val p = messengerPayout("   ")
        val shopBundle = bundle(p)
        val messengerBundle = bundle()
        every { reconService.getCurrentPayoutBundleForShops() } returns shopBundle
        every { reconService.getCurrentPayoutBundleForMessenger() } returns messengerBundle

        svc.notifyDailyPayouts()

        assertFalse(p.emailSent, "emailSent must remain false when email is blank")
        verify(exactly = 1) { reconService.updateBundle(shopBundle) }
        verify(exactly = 1) { reconService.updateBundle(messengerBundle) }
        verifyRestTemplateCalled(0)
    }

    // -----------------------------------------------------------------------
    // Valid email + success: emailSent = true, updateBundle fires
    // -----------------------------------------------------------------------

    @Test
    fun `notifyDailyPayouts sets emailSent true when send succeeds`() {
        val p = messengerPayout("driver@example.com")
        val shopBundle = bundle(p)
        val messengerBundle = bundle()
        every { reconService.getCurrentPayoutBundleForShops() } returns shopBundle
        every { reconService.getCurrentPayoutBundleForMessenger() } returns messengerBundle
        stubRestTemplateSuccess()

        svc.notifyDailyPayouts()

        assertTrue(p.emailSent, "emailSent must be true after a successful send")
        verify(exactly = 1) { reconService.updateBundle(shopBundle) }
        verify(exactly = 1) { reconService.updateBundle(messengerBundle) }
        verifyRestTemplateCalled(1)
    }

    // -----------------------------------------------------------------------
    // MailerSend failure: emailSent stays false, loop continues, updateBundle fires
    // -----------------------------------------------------------------------

    @Test
    fun `notifyDailyPayouts leaves emailSent false when send throws and still calls updateBundle`() {
        val p = messengerPayout("driver@example.com")
        val shopBundle = bundle(p)
        val messengerBundle = bundle()
        every { reconService.getCurrentPayoutBundleForShops() } returns shopBundle
        every { reconService.getCurrentPayoutBundleForMessenger() } returns messengerBundle
        stubRestTemplateThrows()

        svc.notifyDailyPayouts()

        assertFalse(p.emailSent, "emailSent must remain false after a failed send")
        verify(exactly = 1) { reconService.updateBundle(shopBundle) }
        verify(exactly = 1) { reconService.updateBundle(messengerBundle) }
    }

    // -----------------------------------------------------------------------
    // Per-send isolation: failure on p1 does not block p2
    // -----------------------------------------------------------------------

    @Test
    fun `notifyDailyPayouts continues to second payout after first payout send fails`() {
        val p1 = messengerPayout("first@example.com")
        val p2 = messengerPayout("second@example.com")
        val shopBundle = bundle(p1, p2)
        val messengerBundle = bundle()
        every { reconService.getCurrentPayoutBundleForShops() } returns shopBundle
        every { reconService.getCurrentPayoutBundleForMessenger() } returns messengerBundle
        stubRestTemplateThrowsThenSucceeds()

        svc.notifyDailyPayouts()

        assertFalse(p1.emailSent, "first payout emailSent must remain false after failed send")
        assertTrue(p2.emailSent, "second payout emailSent must be true — loop must continue after first failure")
        verify(exactly = 1) { reconService.updateBundle(shopBundle) }
        verify(exactly = 1) { reconService.updateBundle(messengerBundle) }
        verifyRestTemplateCalled(2)
    }

    // -----------------------------------------------------------------------
    // Already-sent payouts are skipped (filter by !emailSent)
    // -----------------------------------------------------------------------

    @Test
    fun `notifyDailyPayouts skips payout where emailSent is already true`() {
        val p = messengerPayout("driver@example.com", alreadySent = true)
        val shopBundle = bundle(p)
        val messengerBundle = bundle()
        every { reconService.getCurrentPayoutBundleForShops() } returns shopBundle
        every { reconService.getCurrentPayoutBundleForMessenger() } returns messengerBundle

        svc.notifyDailyPayouts()

        // postEmail is never called for already-sent payouts
        verifyRestTemplateCalled(0)
        verify(exactly = 1) { reconService.updateBundle(shopBundle) }
        verify(exactly = 1) { reconService.updateBundle(messengerBundle) }
    }

    // -----------------------------------------------------------------------
    // updateBundle fires for BOTH bundles even when both are empty
    // -----------------------------------------------------------------------

    @Test
    fun `notifyDailyPayouts calls updateBundle for both bundles even when both are empty`() {
        val shopBundle = bundle()
        val messengerBundle = bundle()
        every { reconService.getCurrentPayoutBundleForShops() } returns shopBundle
        every { reconService.getCurrentPayoutBundleForMessenger() } returns messengerBundle

        svc.notifyDailyPayouts()

        verify(exactly = 1) { reconService.updateBundle(shopBundle) }
        verify(exactly = 1) { reconService.updateBundle(messengerBundle) }
    }
}
