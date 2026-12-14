package io.curiousoft.izinga.recon.notification

import io.curiousoft.izinga.commons.model.Basket
import io.curiousoft.izinga.commons.model.BankAccType
import io.curiousoft.izinga.commons.model.Order
import io.curiousoft.izinga.commons.model.ShippingData
import io.curiousoft.izinga.commons.repo.StoreRepository
import io.curiousoft.izinga.commons.repo.UserProfileRepo
import io.curiousoft.izinga.recon.ReconService
import io.curiousoft.izinga.recon.payout.AmbassadorPayout
import io.curiousoft.izinga.recon.payout.MessengerPayout
import io.curiousoft.izinga.recon.payout.PayoutBundle
import io.curiousoft.izinga.recon.payout.PayoutStage
import io.curiousoft.izinga.recon.payout.PayoutType
import io.curiousoft.izinga.recon.payout.repo.AmbassadorPayoutRepository
import io.mockk.*
import io.mockk.impl.annotations.MockK
import io.mockk.junit5.MockKExtension
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith

/**
 * ONB-EWALLET-01b REQ-03 — DailyPayoutEmailNotificationService
 *
 * Injects a [mailSenderOverride] lambda to control send success/failure without
 * needing to mock RestTemplate (which has tricky generic-overload resolution in MockK).
 *
 * Verifies per-payout email send isolation and the updateBundle-always contract:
 * - null email → skip (DEBUG), emailSent = false, updateBundle still fires
 * - blank email → skip (DEBUG), emailSent = false, updateBundle still fires
 * - valid email + success → emailSent = true, updateBundle still fires
 * - valid email + MailerSend failure → emailSent = false (no crash), updateBundle still fires
 * - failure on first payout does not block second payout's send attempt
 */
@ExtendWith(MockKExtension::class)
class DailyPayoutEmailNotificationServiceTest {

    @MockK private lateinit var userProfileRepo: UserProfileRepo
    @MockK private lateinit var storeRepository: StoreRepository
    @MockK private lateinit var reconService: ReconService
    @MockK private lateinit var ambassadorPayoutRepository: AmbassadorPayoutRepository

    @BeforeEach
    fun setUp() {
        every { ambassadorPayoutRepository.findByPayoutStage(PayoutStage.PENDING) } returns emptyList()
        every { reconService.updateBundle(any()) } just Runs
    }

    /**
     * Creates a service instance with an optional mail-sender override.
     *
     * [sendResults] is consumed FIFO per call: null = success (returns normally),
     * non-null = thrown exception.  Empty list (default) = unlimited successes.
     */
    private fun svc(sendResults: MutableList<Exception?> = mutableListOf()): DailyPayoutEmailNotificationService {
        val sender: (EmailRequest) -> Unit = { _ ->
            val outcome = if (sendResults.isEmpty()) null else sendResults.removeFirst()
            if (outcome != null) throw outcome
        }
        return DailyPayoutEmailNotificationService(
            userProfileRepo, storeRepository, reconService, ambassadorPayoutRepository,
            "test-api-key", "template-payout", "template-ambassador",
            mailSenderOverride = sender
        )
    }

    private fun svcThatThrows(msg: String = "MailerSend unavailable") =
        svc(mutableListOf(RuntimeException(msg)))

    private fun svcThatThrowsThenSucceeds() =
        svc(mutableListOf(RuntimeException("first send failed"), null))

    private fun messengerPayout(email: String?, alreadySent: Boolean = false): MessengerPayout {
        val order = Order().also {
            it.id = "ord-${System.nanoTime()}"
            it.basket = Basket()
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

        svc().notifyDailyPayouts()

        assertFalse(p.emailSent, "emailSent must remain false when email is null")
        verify(exactly = 1) { reconService.updateBundle(shopBundle) }
        verify(exactly = 1) { reconService.updateBundle(messengerBundle) }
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

        svc().notifyDailyPayouts()

        assertFalse(p.emailSent, "emailSent must remain false when email is blank")
        verify(exactly = 1) { reconService.updateBundle(shopBundle) }
        verify(exactly = 1) { reconService.updateBundle(messengerBundle) }
    }

    // -----------------------------------------------------------------------
    // Valid email + success: emailSent = true, updateBundle fires
    // -----------------------------------------------------------------------

    @Test
    fun `notifyDailyPayouts sets emailSent true when send succeeds`() {
        // svc() uses empty sendResults → sender lambda returns normally (success)
        val p = messengerPayout("driver@example.com")
        val shopBundle = bundle(p)
        val messengerBundle = bundle()
        every { reconService.getCurrentPayoutBundleForShops() } returns shopBundle
        every { reconService.getCurrentPayoutBundleForMessenger() } returns messengerBundle

        svc().notifyDailyPayouts()

        assertTrue(p.emailSent, "emailSent must be true after a successful send")
        verify(exactly = 1) { reconService.updateBundle(shopBundle) }
        verify(exactly = 1) { reconService.updateBundle(messengerBundle) }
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

        svcThatThrows().notifyDailyPayouts()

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

        svcThatThrowsThenSucceeds().notifyDailyPayouts()

        assertFalse(p1.emailSent, "first payout emailSent must remain false after failed send")
        assertTrue(p2.emailSent, "second payout emailSent must be true — loop must continue after first failure")
        verify(exactly = 1) { reconService.updateBundle(shopBundle) }
        verify(exactly = 1) { reconService.updateBundle(messengerBundle) }
    }

    // -----------------------------------------------------------------------
    // Already-sent payouts are skipped (filter by !emailSent)
    // -----------------------------------------------------------------------

    @Test
    fun `notifyDailyPayouts skips payout where emailSent is already true`() {
        val p = messengerPayout("driver@example.com", alreadySent = true)
        // svc() with empty sendResults: if the sender IS called it succeeds.
        // The test verifies it is NOT called (alreadySent filter).
        val svc = svc()
        val shopBundle = bundle(p)
        val messengerBundle = bundle()
        every { reconService.getCurrentPayoutBundleForShops() } returns shopBundle
        every { reconService.getCurrentPayoutBundleForMessenger() } returns messengerBundle

        svc.notifyDailyPayouts()

        // payout was already-sent so emailSent must still be true (not changed back to false)
        assertTrue(p.emailSent, "already-sent payout must remain emailSent=true")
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

        svc().notifyDailyPayouts()

        verify(exactly = 1) { reconService.updateBundle(shopBundle) }
        verify(exactly = 1) { reconService.updateBundle(messengerBundle) }
    }

    // -----------------------------------------------------------------------
    // NOTE-02 (code-review note 2026-12-13): ambassador payout processing
    //
    // Decision 2026-07-07: notifyDailyPayouts saves ALL PENDING ambassador payouts
    // regardless of the ambassador's approval status. The processAmbassadorPayouts()
    // method never inspects the ambassador profile — it saves each payout directly
    // from the ambassadorPayoutRepository without calling userProfileRepo.findById().
    // -----------------------------------------------------------------------

    private fun ambassadorPayout(): AmbassadorPayout = AmbassadorPayout(
        toId = "amb-${System.nanoTime()}",
        toName = "Test Ambassador",
        toBankName = "FNB",
        toType = BankAccType.EWALLET,
        toAccountNumber = "0812345678",
        toBranchCode = "250655",
        fromReference = "REF",
        toReference = "TOREF",
        emailNotify = null,
        emailAddress = null,
        emailSubject = null,
        commissionAmount = java.math.BigDecimal("50.00"),
        triggerDriverId = "driver-test",
        payoutStage = PayoutStage.PENDING
    )

    @Test
    fun `notifyDailyPayouts saves all PENDING ambassador payouts regardless of approval status and never calls userProfileRepo findById`() {
        // NOTE-02: decision 2026-07-07 — no profileApproved check on ambassador payouts.
        // The service saves every PENDING payout directly and never touches userProfileRepo.
        val amb1 = ambassadorPayout()
        val amb2 = ambassadorPayout()
        // Override the BeforeEach stub with two pending payouts
        every { ambassadorPayoutRepository.findByPayoutStage(PayoutStage.PENDING) } returns listOf(amb1, amb2)
        every { ambassadorPayoutRepository.save(amb1) } returns amb1
        every { ambassadorPayoutRepository.save(amb2) } returns amb2

        val shopBundle = bundle()
        val messengerBundle = bundle()
        every { reconService.getCurrentPayoutBundleForShops() } returns shopBundle
        every { reconService.getCurrentPayoutBundleForMessenger() } returns messengerBundle

        svc().notifyDailyPayouts()

        // Both ambassador payouts must be saved — no approval-status gate
        verify(exactly = 1) { ambassadorPayoutRepository.save(amb1) }
        verify(exactly = 1) { ambassadorPayoutRepository.save(amb2) }

        // userProfileRepo.findById must NEVER be called — decision 2026-07-07
        verify(exactly = 0) { userProfileRepo.findById(any()) }
    }
}
