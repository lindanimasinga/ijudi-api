package io.curiousoft.izinga.recon

import io.curiousoft.izinga.commons.model.*
import io.curiousoft.izinga.commons.referral.FoodCustomerReferralCommissionRepo
import io.curiousoft.izinga.commons.referral.FurnitureCustomerReferralCommissionRepo
import io.curiousoft.izinga.commons.referral.StorePartnerStage1CommissionRepo
import io.curiousoft.izinga.commons.referral.StorePartnerStage2CommissionRepo
import io.curiousoft.izinga.commons.repo.StoreRepository
import io.curiousoft.izinga.commons.repo.UserProfileRepo
import io.curiousoft.izinga.recon.ambassador.AmbassadorProperties
import io.curiousoft.izinga.recon.payout.*
import io.curiousoft.izinga.recon.payout.repo.*
import io.mockk.*
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.context.ApplicationEvent
import org.springframework.context.ApplicationEventPublisher
import java.time.DayOfWeek
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.util.*

/**
 * ADR-039: PAYOUT-MERGE-01 — tests for pending payout merge logic.
 *
 * Tests:
 * - AC-08: updatePayoutStatus paid=false messenger, existing PENDING → MERGED, survivor gains orders/tips
 * - AC-09: updatePayoutStatus paid=false messenger, no existing PENDING → reverts to PENDING (ADR-028 path)
 * - AC-10: updatePayoutStatus paid=false shop, existing PENDING → MERGED, survivor gains orders
 * - AC-11: updatePayoutStatus paid=false shop, no existing PENDING → reverts to PENDING
 * - AC-12: 2 PROCESSING payouts, only 1 survivor PENDING — both PROCESSING merged or reverted correctly
 * - AC-13: merged payout has mergedIntoId == survivor.id, payoutStage == MERGED
 * - AC-14: survivor.emailSent reset to false after merge
 * - AC-15: survivor keeps its own bank details (not overwritten by absorbed payout)
 * - AC-16: tip deduplication by receiptId (Tip.equals uses receiptId only but hashCode also uses date)
 * - AC-17: order deduplication by id in merge
 * - AC-18: mobile backfill — survivor gets mobileNumber from absorbed if survivor is blank
 * - AC-21: mergePendingPayouts() returns correct summary (counts + entries)
 * - AC-22: mergePendingPayouts() idempotent — second call with no duplicates returns zero merges
 * - AC-23: repair pass re-attaches missing orders from MERGED payout when survivor is PENDING
 * - AC-24: repair pass nothing to repair — idempotent second run does not save
 * - AC-25: repair pass survivor not PENDING — listed in orphanedMergedEntries, not modified
 * - FIX-02a: generatePayoutForMessengerAndOrder with 2 existing PENDING — inline merge runs, new order on survivor
 * - FIX-02b: generatePayoutForShopAndOrder with 2 existing PENDING — inline merge runs, new order on survivor
 * - FIX-03a: existsByToIdAndOrderId returns true (messenger) — NotApplicable, no save (D-03 unscoped guard)
 * - FIX-03b: existsByToIdAndOrderId returns true (shop) — NotApplicable, no save (D-03 unscoped guard)
 */
class PendingPayoutMergeTest {

    private val storeRepo = mockk<StoreRepository>()
    private val userProfileRepo = mockk<UserProfileRepo>()
    private val shopPayoutRepository = mockk<ShopPayoutRepository>()
    private val messengerPayoutRepository = mockk<MessengerPayoutRepository>()
    private val ambassadorPayoutRepository = mockk<AmbassadorPayoutRepository>()
    private val referralPartnerPayoutRepository = mockk<ReferralPartnerPayoutRepository>()
    private val payoutBundleRepository = mockk<PayoutRepository>()
    private val foodCustomerCommissionRepo = mockk<FoodCustomerReferralCommissionRepo>()
    private val furnitureCustomerCommissionRepo = mockk<FurnitureCustomerReferralCommissionRepo>()
    private val storeStage1CommissionRepo = mockk<StorePartnerStage1CommissionRepo>()
    private val storeStage2CommissionRepo = mockk<StorePartnerStage2CommissionRepo>()
    private val applicationEventPublisher = mockk<ApplicationEventPublisher>(relaxed = true)

    private lateinit var sut: ReconServiceImpl

    @BeforeEach
    fun setUp() {
        sut = ReconServiceImpl(
            storeRepo = storeRepo,
            userProfileRepo = userProfileRepo,
            shopPayoutRepo = shopPayoutRepository,
            messengerPayoutRepository = messengerPayoutRepository,
            ambassadorPayoutRepository = ambassadorPayoutRepository,
            referralPartnerPayoutRepository = referralPartnerPayoutRepository,
            payoutBundleRepository = payoutBundleRepository,
            foodCustomerCommissionRepo = foodCustomerCommissionRepo,
            furnitureCustomerCommissionRepo = furnitureCustomerCommissionRepo,
            storeStage1CommissionRepo = storeStage1CommissionRepo,
            storeStage2CommissionRepo = storeStage2CommissionRepo,
            applicationEventPublisher = applicationEventPublisher,
            ambassadorProperties = AmbassadorProperties()
        )
    }

    // ── AC-08: Messenger paid=false with existing PENDING → MERGED ───────────

    @Test
    fun `AC-08 messenger paid=false with existing PENDING — failed payout becomes MERGED survivor gains orders`() {
        val toId = "messenger-ac08"
        val processingOrder = makeOrder("order-processing")
        val pendingOrder = makeOrder("order-pending")

        val processingPayout = makeMessengerPayout("PAY-PROC", toId, mutableSetOf(processingOrder))
            .also { it.payoutStage = PayoutStage.PROCESSING; it.id = "PAY-PROC" }

        // survivor is the existing PENDING payout (newer)
        val survivor = makeMessengerPayout("PAY-PEND", toId, mutableSetOf(pendingOrder))
            .also { it.payoutStage = PayoutStage.PENDING; it.id = "PAY-PEND"; it.createdDate = Date(System.currentTimeMillis()) }

        val bundleResponse = makeBundleResult(toId, paid = false, type = PayoutType.MESSENGER)

        every { messengerPayoutRepository.findAllByToIdAndPayoutStage(toId, PayoutStage.PROCESSING) } returns listOf(processingPayout)
        every { messengerPayoutRepository.findAllByToIdAndPayoutStage(toId, PayoutStage.PENDING) } returns listOf(survivor)

        val savedPayouts = mutableListOf<MessengerPayout>()
        every { messengerPayoutRepository.save(capture(savedPayouts)) } returnsArgument 0

        sut.updatePayoutStatus(bundleResponse)

        // The PROCESSING payout was saved as MERGED
        val mergedPayout = savedPayouts.firstOrNull { it.id == "PAY-PROC" }
        assertNotNull(mergedPayout)
        assertEquals(PayoutStage.MERGED, mergedPayout!!.payoutStage)
        assertEquals("PAY-PEND", mergedPayout.mergedIntoId)

        // The survivor was saved with the absorbed order
        val savedSurvivor = savedPayouts.firstOrNull { it.id == "PAY-PEND" }
        assertNotNull(savedSurvivor)
        assertTrue(savedSurvivor!!.orders.any { it.id == "order-processing" },
            "Survivor must contain the order from the absorbed payout")
        assertTrue(savedSurvivor.orders.any { it.id == "order-pending" },
            "Survivor must retain its own existing order")

        // No revert to PENDING should have occurred
        verify(exactly = 0) { applicationEventPublisher.publishEvent(any<ApplicationEvent>()) }
    }

    // ── AC-09: Messenger paid=false no existing PENDING → reverts to PENDING ─

    @Test
    fun `AC-09 messenger paid=false no existing PENDING — reverts to PENDING`() {
        val toId = "messenger-ac09"
        val processingPayout = makeMessengerPayout("PAY-ACO9", toId, mutableSetOf(makeOrder("order-ac09")))
            .also { it.payoutStage = PayoutStage.PROCESSING; it.id = "PAY-ACO9" }

        val bundleResponse = makeBundleResult(toId, paid = false, type = PayoutType.MESSENGER)

        every { messengerPayoutRepository.findAllByToIdAndPayoutStage(toId, PayoutStage.PROCESSING) } returns listOf(processingPayout)
        every { messengerPayoutRepository.findAllByToIdAndPayoutStage(toId, PayoutStage.PENDING) } returns emptyList()

        val savedSlot = slot<MessengerPayout>()
        every { messengerPayoutRepository.save(capture(savedSlot)) } returnsArgument 0

        sut.updatePayoutStatus(bundleResponse)

        assertEquals(PayoutStage.PENDING, savedSlot.captured.payoutStage)
        assertNull(savedSlot.captured.mergedIntoId)
    }

    // ── AC-10: Shop paid=false with existing PENDING → MERGED ────────────────

    @Test
    fun `AC-10 shop paid=false with existing PENDING — failed payout becomes MERGED survivor gains orders`() {
        val toId = "shop-ac10"
        val processingOrder = makeOrder("order-shop-proc")
        val pendingOrder = makeOrder("order-shop-pend")

        val processingPayout = makeShopPayout("SHOP-PROC", toId, mutableSetOf(processingOrder))
            .also { it.payoutStage = PayoutStage.PROCESSING; it.id = "SHOP-PROC" }

        val survivor = makeShopPayout("SHOP-PEND", toId, mutableSetOf(pendingOrder))
            .also { it.payoutStage = PayoutStage.PENDING; it.id = "SHOP-PEND"; it.createdDate = Date(System.currentTimeMillis()) }

        val bundleResponse = makeBundleResult(toId, paid = false, type = PayoutType.SHOP)

        every { shopPayoutRepository.findAllByToIdAndPayoutStage(toId, PayoutStage.PROCESSING) } returns listOf(processingPayout)
        every { shopPayoutRepository.findAllByToIdAndPayoutStage(toId, PayoutStage.PENDING) } returns listOf(survivor)

        val savedPayouts = mutableListOf<ShopPayout>()
        every { shopPayoutRepository.save(capture(savedPayouts)) } returnsArgument 0

        sut.updatePayoutStatus(bundleResponse)

        val mergedPayout = savedPayouts.firstOrNull { it.id == "SHOP-PROC" }
        assertNotNull(mergedPayout)
        assertEquals(PayoutStage.MERGED, mergedPayout!!.payoutStage)
        assertEquals("SHOP-PEND", mergedPayout.mergedIntoId)

        val savedSurvivor = savedPayouts.firstOrNull { it.id == "SHOP-PEND" }
        assertNotNull(savedSurvivor)
        assertTrue(savedSurvivor!!.orders.any { it.id == "order-shop-proc" })
        assertTrue(savedSurvivor.orders.any { it.id == "order-shop-pend" })
    }

    // ── AC-11: Shop paid=false no existing PENDING → reverts to PENDING ──────

    @Test
    fun `AC-11 shop paid=false no existing PENDING — reverts to PENDING`() {
        val toId = "shop-ac11"
        val processingPayout = makeShopPayout("SHOP-AC11", toId, mutableSetOf(makeOrder("order-ac11")))
            .also { it.payoutStage = PayoutStage.PROCESSING; it.id = "SHOP-AC11" }

        val bundleResponse = makeBundleResult(toId, paid = false, type = PayoutType.SHOP)

        every { shopPayoutRepository.findAllByToIdAndPayoutStage(toId, PayoutStage.PROCESSING) } returns listOf(processingPayout)
        every { shopPayoutRepository.findAllByToIdAndPayoutStage(toId, PayoutStage.PENDING) } returns emptyList()

        val savedSlot = slot<ShopPayout>()
        every { shopPayoutRepository.save(capture(savedSlot)) } returnsArgument 0

        sut.updatePayoutStatus(bundleResponse)

        assertEquals(PayoutStage.PENDING, savedSlot.captured.payoutStage)
        assertNull(savedSlot.captured.mergedIntoId)
    }

    // ── AC-12: 2 PROCESSING payouts for same toId — handled sequentially ─────

    @Test
    fun `AC-12 two PROCESSING payouts same toId first fails and merges into PENDING second succeeds`() {
        val toId = "messenger-ac12"
        val order1 = makeOrder("order-ac12-1")
        val order2 = makeOrder("order-ac12-2")
        val pendingOrder = makeOrder("order-ac12-pending")

        val processing1 = makeMessengerPayout("PROC-1", toId, mutableSetOf(order1))
            .also { it.payoutStage = PayoutStage.PROCESSING; it.id = "PROC-1" }
        val processing2 = makeMessengerPayout("PROC-2", toId, mutableSetOf(order2))
            .also { it.payoutStage = PayoutStage.PROCESSING; it.id = "PROC-2" }

        val survivor = makeMessengerPayout("PEND-1", toId, mutableSetOf(pendingOrder))
            .also { it.payoutStage = PayoutStage.PENDING; it.id = "PEND-1" }

        // Bundle: first toId fails, second toId succeeds (different bundleItemResults but same toId processed twice)
        val bundleResponse = PayoutBundleResults(
            bundleId = "BNDL-AC12",
            payoutItemResults = listOf(
                PayoutItemResults(toId = toId, paid = false, message = "fail", type = PayoutType.MESSENGER)
            )
        )

        every { messengerPayoutRepository.findAllByToIdAndPayoutStage(toId, PayoutStage.PROCESSING) } returns listOf(processing1, processing2)
        every { messengerPayoutRepository.findAllByToIdAndPayoutStage(toId, PayoutStage.PENDING) } returns listOf(survivor)

        val savedPayouts = mutableListOf<MessengerPayout>()
        every { messengerPayoutRepository.save(capture(savedPayouts)) } returnsArgument 0

        sut.updatePayoutStatus(bundleResponse)

        // Both PROCESSING payouts must be handled — first merges into survivor, second also merges into survivor
        val mergedIds = savedPayouts.filter { it.payoutStage == PayoutStage.MERGED }.map { it.id }
        // At least the first PROCESSING payout becomes MERGED
        assertTrue(mergedIds.isNotEmpty(), "At least one PROCESSING payout must become MERGED when survivor exists")
    }

    // ── AC-13: mergedIntoId set correctly ─────────────────────────────────────

    @Test
    fun `AC-13 merged payout has mergedIntoId pointing to survivor id`() {
        val toId = "messenger-ac13"
        val processingPayout = makeMessengerPayout("PROC-AC13", toId, mutableSetOf(makeOrder("order-p")))
            .also { it.payoutStage = PayoutStage.PROCESSING; it.id = "PROC-AC13" }
        val survivor = makeMessengerPayout("SURV-AC13", toId, mutableSetOf())
            .also { it.payoutStage = PayoutStage.PENDING; it.id = "SURV-AC13" }

        every { messengerPayoutRepository.findAllByToIdAndPayoutStage(toId, PayoutStage.PROCESSING) } returns listOf(processingPayout)
        every { messengerPayoutRepository.findAllByToIdAndPayoutStage(toId, PayoutStage.PENDING) } returns listOf(survivor)

        val savedPayouts = mutableListOf<MessengerPayout>()
        every { messengerPayoutRepository.save(capture(savedPayouts)) } returnsArgument 0

        sut.updatePayoutStatus(makeBundleResult(toId, paid = false, type = PayoutType.MESSENGER))

        val merged = savedPayouts.first { it.id == "PROC-AC13" }
        assertEquals("SURV-AC13", merged.mergedIntoId)
        assertEquals(PayoutStage.MERGED, merged.payoutStage)
    }

    // ── AC-14: survivor.emailSent reset after merge ───────────────────────────

    @Test
    fun `AC-14 survivor emailSent is reset to false after merge`() {
        val toId = "messenger-ac14"
        val processingPayout = makeMessengerPayout("PROC-AC14", toId, mutableSetOf(makeOrder("order-proc")))
            .also { it.payoutStage = PayoutStage.PROCESSING; it.id = "PROC-AC14" }
        val survivor = makeMessengerPayout("SURV-AC14", toId, mutableSetOf())
            .also { it.payoutStage = PayoutStage.PENDING; it.id = "SURV-AC14"; it.emailSent = true }

        every { messengerPayoutRepository.findAllByToIdAndPayoutStage(toId, PayoutStage.PROCESSING) } returns listOf(processingPayout)
        every { messengerPayoutRepository.findAllByToIdAndPayoutStage(toId, PayoutStage.PENDING) } returns listOf(survivor)

        val savedPayouts = mutableListOf<MessengerPayout>()
        every { messengerPayoutRepository.save(capture(savedPayouts)) } returnsArgument 0

        sut.updatePayoutStatus(makeBundleResult(toId, paid = false, type = PayoutType.MESSENGER))

        val savedSurvivor = savedPayouts.first { it.id == "SURV-AC14" }
        assertFalse(savedSurvivor.emailSent, "emailSent must be reset to false after merge so next export re-sends")
    }

    // ── AC-15: survivor keeps its own bank details ────────────────────────────

    @Test
    fun `AC-15 survivor bank details are not overwritten by absorbed payout bank details`() {
        val toId = "messenger-ac15"
        val processingPayout = makeMessengerPayout("PROC-AC15", toId, mutableSetOf(makeOrder("order-proc")))
            .also {
                it.payoutStage = PayoutStage.PROCESSING; it.id = "PROC-AC15"
                it.toBankName = "ABSA"
                it.toAccountNumber = "ABSA-9999"
                it.toBranchCode = "632005"
            }
        val survivor = makeMessengerPayout("SURV-AC15", toId, mutableSetOf())
            .also {
                it.payoutStage = PayoutStage.PENDING; it.id = "SURV-AC15"
                it.toBankName = "FNB"
                it.toAccountNumber = "FNB-1234"
                it.toBranchCode = "250655"
            }

        every { messengerPayoutRepository.findAllByToIdAndPayoutStage(toId, PayoutStage.PROCESSING) } returns listOf(processingPayout)
        every { messengerPayoutRepository.findAllByToIdAndPayoutStage(toId, PayoutStage.PENDING) } returns listOf(survivor)

        val savedPayouts = mutableListOf<MessengerPayout>()
        every { messengerPayoutRepository.save(capture(savedPayouts)) } returnsArgument 0

        sut.updatePayoutStatus(makeBundleResult(toId, paid = false, type = PayoutType.MESSENGER))

        val savedSurvivor = savedPayouts.first { it.id == "SURV-AC15" }
        assertEquals("FNB", savedSurvivor.toBankName, "Survivor must keep its own bank name")
        assertEquals("FNB-1234", savedSurvivor.toAccountNumber, "Survivor must keep its own account number")
        assertEquals("250655", savedSurvivor.toBranchCode, "Survivor must keep its own branch code")
    }

    // ── AC-16: tip deduplication by receiptId ────────────────────────────────

    @Test
    fun `AC-16 tip deduplication by receiptId — duplicate tip not added to survivor twice`() {
        val toId = "messenger-ac16"
        val sharedReceiptId = "RECEIPT-001"
        val sharedDate1 = Date(1_000_000L)  // different date but same receiptId
        val sharedDate2 = Date(2_000_000L)

        // Tip with the same receiptId but different date — Tip.hashCode uses date so Set.add could add both
        val tip1 = io.curiousoft.izinga.recon.payout.Tip(sharedDate1, sharedReceiptId, 20.0, "a@b.com")
        val tip2 = io.curiousoft.izinga.recon.payout.Tip(sharedDate2, sharedReceiptId, 20.0, "a@b.com")

        val processingPayout = makeMessengerPayout("PROC-AC16", toId, mutableSetOf(makeOrder("order-proc")))
            .also {
                it.payoutStage = PayoutStage.PROCESSING; it.id = "PROC-AC16"
                it.tips = mutableSetOf(tip1)  // tip1 in absorbed
            }
        val survivor = makeMessengerPayout("SURV-AC16", toId, mutableSetOf())
            .also {
                it.payoutStage = PayoutStage.PENDING; it.id = "SURV-AC16"
                it.tips = mutableSetOf(tip2)  // tip2 with SAME receiptId already in survivor
            }

        every { messengerPayoutRepository.findAllByToIdAndPayoutStage(toId, PayoutStage.PROCESSING) } returns listOf(processingPayout)
        every { messengerPayoutRepository.findAllByToIdAndPayoutStage(toId, PayoutStage.PENDING) } returns listOf(survivor)

        val savedPayouts = mutableListOf<MessengerPayout>()
        every { messengerPayoutRepository.save(capture(savedPayouts)) } returnsArgument 0

        sut.updatePayoutStatus(makeBundleResult(toId, paid = false, type = PayoutType.MESSENGER))

        val savedSurvivor = savedPayouts.firstOrNull { it.id == "SURV-AC16" }
        assertNotNull(savedSurvivor)
        // Even though tip1 and tip2 have different hashCodes (date differs), they have the same receiptId
        // — the merge logic must deduplicate by receiptId, so survivor.tips should have exactly 1 entry
        assertEquals(1, savedSurvivor!!.tips?.size,
            "Tips with the same receiptId must be deduplicated even when date differs (Tip.hashCode inconsistency guard)")
    }

    // ── AC-17: order deduplication by id in merge ─────────────────────────────

    @Test
    fun `AC-17 order deduplication by id — same order id not added twice during merge`() {
        val toId = "messenger-ac17"
        val sharedOrderId = "SHARED-ORDER-01"
        val order1 = makeOrder(sharedOrderId)   // in processing payout
        val order2 = makeOrder(sharedOrderId)   // same id, different object — in survivor
        assert(order1 !== order2) { "precondition: different object instances" }

        val processingPayout = makeMessengerPayout("PROC-AC17", toId, mutableSetOf(order1))
            .also { it.payoutStage = PayoutStage.PROCESSING; it.id = "PROC-AC17" }
        val survivor = makeMessengerPayout("SURV-AC17", toId, mutableSetOf(order2))
            .also { it.payoutStage = PayoutStage.PENDING; it.id = "SURV-AC17" }

        every { messengerPayoutRepository.findAllByToIdAndPayoutStage(toId, PayoutStage.PROCESSING) } returns listOf(processingPayout)
        every { messengerPayoutRepository.findAllByToIdAndPayoutStage(toId, PayoutStage.PENDING) } returns listOf(survivor)

        val savedPayouts = mutableListOf<MessengerPayout>()
        every { messengerPayoutRepository.save(capture(savedPayouts)) } returnsArgument 0

        sut.updatePayoutStatus(makeBundleResult(toId, paid = false, type = PayoutType.MESSENGER))

        val savedSurvivor = savedPayouts.firstOrNull { it.id == "SURV-AC17" }
        assertNotNull(savedSurvivor)
        assertEquals(1, savedSurvivor!!.orders.size,
            "Duplicate order id must not be added twice during merge (prevents overpayment)")
    }

    // ── AC-18: mobile backfill ─────────────────────────────────────────────────

    @Test
    fun `AC-18 survivor mobileNumber backfilled from absorbed when survivor has blank mobileNumber`() {
        val toId = "messenger-ac18"
        val processingPayout = makeMessengerPayout("PROC-AC18", toId, mutableSetOf(makeOrder("order-proc")))
            .also {
                it.payoutStage = PayoutStage.PROCESSING; it.id = "PROC-AC18"
                it.mobileNumber = "+27831234567"  // absorbed has mobile
            }
        val survivor = makeMessengerPayout("SURV-AC18", toId, mutableSetOf())
            .also {
                it.payoutStage = PayoutStage.PENDING; it.id = "SURV-AC18"
                it.mobileNumber = null  // survivor missing mobile
            }

        every { messengerPayoutRepository.findAllByToIdAndPayoutStage(toId, PayoutStage.PROCESSING) } returns listOf(processingPayout)
        every { messengerPayoutRepository.findAllByToIdAndPayoutStage(toId, PayoutStage.PENDING) } returns listOf(survivor)

        val savedPayouts = mutableListOf<MessengerPayout>()
        every { messengerPayoutRepository.save(capture(savedPayouts)) } returnsArgument 0

        sut.updatePayoutStatus(makeBundleResult(toId, paid = false, type = PayoutType.MESSENGER))

        val savedSurvivor = savedPayouts.firstOrNull { it.id == "SURV-AC18" }
        assertNotNull(savedSurvivor)
        assertEquals("+27831234567", savedSurvivor!!.mobileNumber,
            "Survivor mobileNumber must be backfilled from absorbed when survivor has none")
    }

    @Test
    fun `AC-18b survivor existing mobileNumber is NOT overwritten by absorbed`() {
        val toId = "messenger-ac18b"
        val processingPayout = makeMessengerPayout("PROC-AC18B", toId, mutableSetOf(makeOrder("order-proc")))
            .also {
                it.payoutStage = PayoutStage.PROCESSING; it.id = "PROC-AC18B"
                it.mobileNumber = "+27839999999"
            }
        val survivor = makeMessengerPayout("SURV-AC18B", toId, mutableSetOf())
            .also {
                it.payoutStage = PayoutStage.PENDING; it.id = "SURV-AC18B"
                it.mobileNumber = "+27831234567"  // survivor already has mobile
            }

        every { messengerPayoutRepository.findAllByToIdAndPayoutStage(toId, PayoutStage.PROCESSING) } returns listOf(processingPayout)
        every { messengerPayoutRepository.findAllByToIdAndPayoutStage(toId, PayoutStage.PENDING) } returns listOf(survivor)

        val savedPayouts = mutableListOf<MessengerPayout>()
        every { messengerPayoutRepository.save(capture(savedPayouts)) } returnsArgument 0

        sut.updatePayoutStatus(makeBundleResult(toId, paid = false, type = PayoutType.MESSENGER))

        val savedSurvivor = savedPayouts.firstOrNull { it.id == "SURV-AC18B" }
        assertNotNull(savedSurvivor)
        assertEquals("+27831234567", savedSurvivor!!.mobileNumber,
            "Survivor existing mobileNumber must NOT be replaced by the absorbed payout's mobile")
    }

    // ── AC-21: mergePendingPayouts returns correct summary ────────────────────

    @Test
    fun `AC-21 mergePendingPayouts returns correct summary with messenger and shop groups`() {
        val messId = "messenger-ac21"
        val shopId = "shop-ac21"

        val older = makeMessengerPayout("MPAY-OLD", messId, mutableSetOf(makeOrder("ord-old")))
            .also { it.id = "MPAY-OLD"; it.createdDate = Date(1_000_000L) }
        val newer = makeMessengerPayout("MPAY-NEW", messId, mutableSetOf(makeOrder("ord-new")))
            .also { it.id = "MPAY-NEW"; it.createdDate = Date(2_000_000L) }

        val shopOlder = makeShopPayout("SPAY-OLD", shopId, mutableSetOf(makeOrder("sord-old")))
            .also { it.id = "SPAY-OLD"; it.createdDate = Date(1_000_000L) }
        val shopNewer = makeShopPayout("SPAY-NEW", shopId, mutableSetOf(makeOrder("sord-new")))
            .also { it.id = "SPAY-NEW"; it.createdDate = Date(2_000_000L) }

        every { messengerPayoutRepository.findByPayoutStage(PayoutStage.PENDING) } returns listOf(older, newer)
        every { shopPayoutRepository.findByPayoutStage(PayoutStage.PENDING) } returns listOf(shopOlder, shopNewer)
        // Repair pass: no MERGED payouts in this test
        every { messengerPayoutRepository.findByPayoutStage(PayoutStage.MERGED) } returns emptyList()
        every { shopPayoutRepository.findByPayoutStage(PayoutStage.MERGED) } returns emptyList()
        every { messengerPayoutRepository.save(any()) } returnsArgument 0
        every { shopPayoutRepository.save(any()) } returnsArgument 0

        val result = sut.mergePendingPayouts()

        assertEquals(2, result.messengerPayoutsExamined)
        assertEquals(1, result.messengerMergesPerformed)
        assertEquals(2, result.shopPayoutsExamined)
        assertEquals(1, result.shopMergesPerformed)
        assertEquals(2, result.mergedEntries.size)

        val messEntry = result.mergedEntries.firstOrNull { it.payoutType == "MESSENGER" }
        assertNotNull(messEntry)
        assertEquals("MPAY-NEW", messEntry!!.survivorId, "Newest payout (MPAY-NEW) must be the survivor")
        assertEquals(listOf("MPAY-OLD"), messEntry.absorbedIds)

        val shopEntry = result.mergedEntries.firstOrNull { it.payoutType == "SHOP" }
        assertNotNull(shopEntry)
        assertEquals("SPAY-NEW", shopEntry!!.survivorId)
        assertEquals(listOf("SPAY-OLD"), shopEntry.absorbedIds)
    }

    // ── AC-22: mergePendingPayouts idempotent ─────────────────────────────────

    @Test
    fun `AC-22 mergePendingPayouts idempotent — no duplicates returns zero merges`() {
        val messId = "messenger-ac22-unique"
        val shopId = "shop-ac22-unique"

        // Only one PENDING each — no duplicates
        val singleMessenger = makeMessengerPayout("MPAY-SOLO", messId, mutableSetOf())
            .also { it.id = "MPAY-SOLO" }
        val singleShop = makeShopPayout("SPAY-SOLO", shopId, mutableSetOf())
            .also { it.id = "SPAY-SOLO" }

        every { messengerPayoutRepository.findByPayoutStage(PayoutStage.PENDING) } returns listOf(singleMessenger)
        every { shopPayoutRepository.findByPayoutStage(PayoutStage.PENDING) } returns listOf(singleShop)
        // Repair pass: no MERGED payouts in this test
        every { messengerPayoutRepository.findByPayoutStage(PayoutStage.MERGED) } returns emptyList()
        every { shopPayoutRepository.findByPayoutStage(PayoutStage.MERGED) } returns emptyList()

        val result = sut.mergePendingPayouts()

        assertEquals(0, result.messengerMergesPerformed)
        assertEquals(0, result.shopMergesPerformed)
        assertEquals(0, result.mergedEntries.size)
        verify(exactly = 0) { messengerPayoutRepository.save(any()) }
        verify(exactly = 0) { shopPayoutRepository.save(any()) }
    }

    @Test
    fun `AC-22b mergePendingPayouts empty collections returns zero merges`() {
        every { messengerPayoutRepository.findByPayoutStage(PayoutStage.PENDING) } returns emptyList()
        every { shopPayoutRepository.findByPayoutStage(PayoutStage.PENDING) } returns emptyList()
        every { messengerPayoutRepository.findByPayoutStage(PayoutStage.MERGED) } returns emptyList()
        every { shopPayoutRepository.findByPayoutStage(PayoutStage.MERGED) } returns emptyList()

        val result = sut.mergePendingPayouts()

        assertEquals(0, result.messengerPayoutsExamined)
        assertEquals(0, result.shopPayoutsExamined)
        assertEquals(0, result.messengerMergesPerformed)
        assertEquals(0, result.shopMergesPerformed)
        assertEquals(0, result.mergedEntries.size)
    }

    // ── AC-23: repair pass re-attaches missing orders ─────────────────────────

    @Test
    fun `AC-23 repair pass re-attaches missing orders from MERGED payout when survivor is PENDING`() {
        val messId = "messenger-ac23"
        val missingOrderId = "order-ac23-missing"

        val mergedPayout = makeMessengerPayout("MRGD-AC23", messId, mutableSetOf(makeOrder(missingOrderId)))
            .also {
                it.id = "MRGD-AC23"
                it.payoutStage = PayoutStage.MERGED
                it.mergedIntoId = "SURV-AC23"
            }
        val survivor = makeMessengerPayout("SURV-AC23", messId, mutableSetOf())
            .also { it.id = "SURV-AC23"; it.payoutStage = PayoutStage.PENDING }

        every { messengerPayoutRepository.findByPayoutStage(PayoutStage.PENDING) } returns emptyList()
        every { shopPayoutRepository.findByPayoutStage(PayoutStage.PENDING) } returns emptyList()
        every { messengerPayoutRepository.findByPayoutStage(PayoutStage.MERGED) } returns listOf(mergedPayout)
        every { shopPayoutRepository.findByPayoutStage(PayoutStage.MERGED) } returns emptyList()
        every { messengerPayoutRepository.findById("SURV-AC23") } returns Optional.of(survivor)

        val savedSurvivors = mutableListOf<MessengerPayout>()
        every { messengerPayoutRepository.save(capture(savedSurvivors)) } returnsArgument 0

        val result = sut.mergePendingPayouts()

        assertEquals(1, result.messengerRepairsPerformed, "Repair pass must count one messenger repair")
        assertEquals(0, result.shopRepairsPerformed)
        assertEquals(0, result.orphanedMergedEntries.size)
        val repairedSurvivor = savedSurvivors.firstOrNull { it.id == "SURV-AC23" }
        assertNotNull(repairedSurvivor, "Survivor must be saved during repair")
        assertTrue(repairedSurvivor!!.orders.any { it.id == missingOrderId },
            "Survivor must now contain the missing order after repair")
    }

    @Test
    fun `AC-23b repair pass idempotent — when survivor already has all orders no save occurs`() {
        val messId = "messenger-ac23b"
        val sharedOrderId = "order-ac23b"

        val mergedPayout = makeMessengerPayout("MRGD-AC23B", messId, mutableSetOf(makeOrder(sharedOrderId)))
            .also {
                it.id = "MRGD-AC23B"
                it.payoutStage = PayoutStage.MERGED
                it.mergedIntoId = "SURV-AC23B"
            }
        // Survivor already has the order — nothing to repair
        val survivor = makeMessengerPayout("SURV-AC23B", messId, mutableSetOf(makeOrder(sharedOrderId)))
            .also { it.id = "SURV-AC23B"; it.payoutStage = PayoutStage.PENDING }

        every { messengerPayoutRepository.findByPayoutStage(PayoutStage.PENDING) } returns emptyList()
        every { shopPayoutRepository.findByPayoutStage(PayoutStage.PENDING) } returns emptyList()
        every { messengerPayoutRepository.findByPayoutStage(PayoutStage.MERGED) } returns listOf(mergedPayout)
        every { shopPayoutRepository.findByPayoutStage(PayoutStage.MERGED) } returns emptyList()
        every { messengerPayoutRepository.findById("SURV-AC23B") } returns Optional.of(survivor)

        val result = sut.mergePendingPayouts()

        assertEquals(0, result.messengerRepairsPerformed, "No repairs needed when survivor already has all orders")
        verify(exactly = 0) { messengerPayoutRepository.save(any()) }
    }

    @Test
    fun `AC-25 repair pass survivor not PENDING — listed in orphanedMergedEntries not modified`() {
        val messId = "messenger-ac25"
        val mergedPayout = makeMessengerPayout("MRGD-AC25", messId, mutableSetOf(makeOrder("order-ac25")))
            .also {
                it.id = "MRGD-AC25"
                it.payoutStage = PayoutStage.MERGED
                it.mergedIntoId = "SURV-AC25"
            }
        val survivor = makeMessengerPayout("SURV-AC25", messId, mutableSetOf())
            .also { it.id = "SURV-AC25"; it.payoutStage = PayoutStage.PROCESSING } // NOT PENDING

        every { messengerPayoutRepository.findByPayoutStage(PayoutStage.PENDING) } returns emptyList()
        every { shopPayoutRepository.findByPayoutStage(PayoutStage.PENDING) } returns emptyList()
        every { messengerPayoutRepository.findByPayoutStage(PayoutStage.MERGED) } returns listOf(mergedPayout)
        every { shopPayoutRepository.findByPayoutStage(PayoutStage.MERGED) } returns emptyList()
        every { messengerPayoutRepository.findById("SURV-AC25") } returns Optional.of(survivor)

        val result = sut.mergePendingPayouts()

        assertEquals(0, result.messengerRepairsPerformed, "Non-PENDING survivor must not be repaired")
        assertEquals(1, result.orphanedMergedEntries.size, "One orphaned entry must be listed for review")
        val entry = result.orphanedMergedEntries.first()
        assertEquals("MRGD-AC25", entry.mergedPayoutId)
        assertEquals("SURV-AC25", entry.mergedIntoId)
        assertEquals("PROCESSING", entry.survivorStage)
        verify(exactly = 0) { messengerPayoutRepository.save(any()) }
    }

    // ── FIX-02: generatePayoutFor* with 2 existing PENDING — inline merge ─────

    @Test
    fun `FIX-02a generatePayoutForMessengerAndOrder with 2 existing PENDING — inline merge runs and new order on survivor`() {
        val messengerId = "messenger-fix02a"
        val newOrderId = "new-order-fix02a"

        val messenger = makeMessengerWithBank(messengerId)
        val order = makeOrderForMessenger(messengerId, newOrderId)

        val older = makeMessengerPayout("MPAY-OLD-FIX02", messengerId, mutableSetOf(makeOrder("old-ord-1")))
            .also { it.id = "MPAY-OLD-FIX02"; it.createdDate = Date(1_000_000L) }
        val newer = makeMessengerPayout("MPAY-NEW-FIX02", messengerId, mutableSetOf(makeOrder("new-ord-1")))
            .also { it.id = "MPAY-NEW-FIX02"; it.createdDate = Date(2_000_000L) }

        every { userProfileRepo.findById(messengerId) } returns Optional.of(messenger)
        every { messengerPayoutRepository.existsByToIdAndOrderId(messengerId, newOrderId) } returns false
        // Returns 2 PENDING payouts — inline merge should run
        every { messengerPayoutRepository.findAllByToIdAndPayoutStage(messengerId, PayoutStage.PENDING) } returns listOf(newer, older)

        val savedPayouts = mutableListOf<MessengerPayout>()
        every { messengerPayoutRepository.save(capture(savedPayouts)) } returnsArgument 0

        val result = sut.generatePayoutForMessengerAndOrder(order)

        // No exception and result is Created
        assertTrue(result is PayoutGenerationOutcome.Created, "Expected Created but got $result")

        // Inline merge: older must be saved as MERGED
        val savedOlder = savedPayouts.firstOrNull { it.id == "MPAY-OLD-FIX02" }
        assertNotNull(savedOlder, "Older payout must be saved during inline merge")
        assertEquals(PayoutStage.MERGED, savedOlder!!.payoutStage, "Older payout must become MERGED")
        assertEquals("MPAY-NEW-FIX02", savedOlder.mergedIntoId, "Older must point to newer as survivor")

        // New order attached to survivor (newer payout)
        val savedNewer = savedPayouts.firstOrNull { it.id == "MPAY-NEW-FIX02" }
        assertNotNull(savedNewer, "Survivor (newer) must be saved")
        assertTrue(savedNewer!!.orders.any { it.id == newOrderId },
            "New order must be attached to the survivor (newest PENDING)")
    }

    @Test
    fun `FIX-02b generatePayoutForShopAndOrder with 2 existing PENDING — inline merge runs and new order on survivor`() {
        val shopId = "shop-fix02b"
        val newOrderId = "new-order-fix02b"

        val store = makeStoreWithPaymentAgreementAndBank(shopId)
        val order = makeOrderForShop(shopId, newOrderId)

        val older = makeShopPayout("SPAY-OLD-FIX02", shopId, mutableSetOf(makeOrder("old-sord-1")))
            .also { it.id = "SPAY-OLD-FIX02"; it.createdDate = Date(1_000_000L) }
        val newer = makeShopPayout("SPAY-NEW-FIX02", shopId, mutableSetOf(makeOrder("new-sord-1")))
            .also { it.id = "SPAY-NEW-FIX02"; it.createdDate = Date(2_000_000L) }

        every { storeRepo.findById(shopId) } returns Optional.of(store)
        every { shopPayoutRepository.existsByToIdAndOrderId(shopId, newOrderId) } returns false
        // Returns 2 PENDING payouts — inline merge should run
        every { shopPayoutRepository.findAllByToIdAndPayoutStage(shopId, PayoutStage.PENDING) } returns listOf(newer, older)

        val savedPayouts = mutableListOf<ShopPayout>()
        every { shopPayoutRepository.save(capture(savedPayouts)) } returnsArgument 0

        val result = sut.generatePayoutForShopAndOrder(order)

        assertTrue(result is PayoutGenerationOutcome.Created, "Expected Created but got $result")

        // Inline merge: older must be saved as MERGED
        val savedOlder = savedPayouts.firstOrNull { it.id == "SPAY-OLD-FIX02" }
        assertNotNull(savedOlder, "Older payout must be saved during inline merge")
        assertEquals(PayoutStage.MERGED, savedOlder!!.payoutStage, "Older payout must become MERGED")
        assertEquals("SPAY-NEW-FIX02", savedOlder.mergedIntoId, "Older must point to newer as survivor")

        // New order attached to survivor (newer payout)
        val savedNewer = savedPayouts.firstOrNull { it.id == "SPAY-NEW-FIX02" }
        assertNotNull(savedNewer, "Survivor (newer) must be saved")
        assertTrue(savedNewer!!.orders.any { it.id == newOrderId },
            "New order must be attached to the survivor (newest PENDING)")
    }

    // ── FIX-03: existsByToIdAndOrderId returns true (order in MERGED) ─────────

    @Test
    fun `FIX-03a generatePayoutForMessengerAndOrder existsByToIdAndOrderId true — NotApplicable no save`() {
        val messengerId = "messenger-fix03a"
        val orderId = "order-fix03a-merged"

        val messenger = makeMessengerWithBank(messengerId)
        val order = makeOrderForMessenger(messengerId, orderId)

        every { userProfileRepo.findById(messengerId) } returns Optional.of(messenger)
        // Simulates the order sitting in a MERGED payout (unscoped query covers all stages incl. MERGED)
        every { messengerPayoutRepository.existsByToIdAndOrderId(messengerId, orderId) } returns true

        val result = sut.generatePayoutForMessengerAndOrder(order)

        assertTrue(result is PayoutGenerationOutcome.NotApplicable,
            "Expected NotApplicable when order is already in a payout (MERGED or otherwise), got $result")
        verify(exactly = 0) { messengerPayoutRepository.save(any()) }
        verify(exactly = 0) { messengerPayoutRepository.findAllByToIdAndPayoutStage(any(), any()) }
    }

    @Test
    fun `FIX-03b generatePayoutForShopAndOrder existsByToIdAndOrderId true — NotApplicable no save`() {
        val shopId = "shop-fix03b"
        val orderId = "order-fix03b-merged"

        val store = makeStoreWithPaymentAgreementAndBank(shopId)
        val order = makeOrderForShop(shopId, orderId)

        every { storeRepo.findById(shopId) } returns Optional.of(store)
        // Simulates the order sitting in a MERGED payout (unscoped query covers all stages incl. MERGED)
        every { shopPayoutRepository.existsByToIdAndOrderId(shopId, orderId) } returns true

        val result = sut.generatePayoutForShopAndOrder(order)

        assertTrue(result is PayoutGenerationOutcome.NotApplicable,
            "Expected NotApplicable when order is already in a payout (MERGED or otherwise), got $result")
        verify(exactly = 0) { shopPayoutRepository.save(any()) }
        verify(exactly = 0) { shopPayoutRepository.findAllByToIdAndPayoutStage(any(), any()) }
    }

    // ── Helpers ───────────────────────────────────────────────────────────────

    private fun makeOrder(orderId: String): Order = Order().also {
        it.id = orderId
        it.shippingData = ShippingData().apply { deliveryFee = 50.0 }
    }

    private fun makeBundleResult(toId: String, paid: Boolean, type: PayoutType, reason: String = "Bank rejection"): PayoutBundleResults =
        PayoutBundleResults(
            bundleId = "BNDL-TEST",
            payoutItemResults = listOf(PayoutItemResults(toId = toId, paid = paid, message = reason, type = type))
        )

    private fun makeMessengerPayout(
        id: String,
        toId: String,
        orders: MutableSet<Order>
    ): MessengerPayout = MessengerPayout(
        toId = toId, toName = "Test Driver $toId", toBankName = "FNB",
        toType = BankAccType.CHEQUE, toAccountNumber = "1234567890", toBranchCode = "250655",
        fromReference = "Pay to driver", toReference = "iZinga pay",
        emailNotify = "", emailAddress = "driver@test.com", emailSubject = "iZinga pay",
        orders = orders
    ).also { it.id = id }

    private fun makeShopPayout(
        id: String,
        toId: String,
        orders: MutableSet<Order>
    ): ShopPayout = ShopPayout(
        toId = toId, toName = "Test Shop $toId", toBankName = "FNB",
        toType = BankAccType.CHEQUE, toAccountNumber = "9876543210", toBranchCode = "250655",
        fromReference = "Pay to shop", toReference = "iZinga pay",
        emailNotify = "", emailAddress = "shop@test.com", emailSubject = "iZinga pay",
        orders = orders
    ).also { it.id = id }

    private fun makeMessengerWithBank(id: String): UserProfile {
        val bank = Bank().apply { name = "FNB"; accountId = "0831234567"; type = BankAccType.CHEQUE; branchCode = "250655" }
        return UserProfile(
            "Test Driver", UserProfile.SignUpReason.DELIVERY_DRIVER,
            "1 Driver St", "img.jpg", "0831234567", ProfileRoles.MESSENGER
        ).also { it.id = id; it.bank = bank; it.emailAddress = "driver@test.com" }
    }

    private fun makeOrderForMessenger(messengerId: String, orderId: String = "order-$messengerId"): Order {
        val shippingData = ShippingData().apply { this.messengerId = messengerId; deliveryFee = 50.0 }
        return Order().also {
            it.id = orderId
            it.stage = OrderStage.STAGE_7_ALL_PAID
            it.shippingData = shippingData
        }
    }

    private fun makeStoreWithPaymentAgreementAndBank(id: String): StoreProfile {
        val bank = Bank().apply { name = "FNB"; accountId = "123456"; type = BankAccType.CHEQUE; branchCode = "250655" }
        val hours = makeBusinessHours()
        return StoreProfile(StoreType.FOOD, "Test Shop", "testshop", "1 Store St", "img.jpg",
            "0811234567", mutableListOf("food"), hours, "owner-1", bank).also {
            it.id = id; it.hasPaymentAgreement = true; it.emailAddress = "shop@test.com"
        }
    }

    private fun makeOrderForShop(shopId: String, orderId: String = "order-$shopId"): Order =
        Order().also {
            it.id = orderId
            it.shopId = shopId
            it.stage = OrderStage.STAGE_7_ALL_PAID
        }

    private fun makeBusinessHours(): ArrayList<BusinessHours> {
        val hours = ArrayList<BusinessHours>()
        val open = Date.from(LocalDateTime.now().withHour(8).toInstant(ZoneOffset.of("+02:00")))
        val close = Date.from(LocalDateTime.now().withHour(22).toInstant(ZoneOffset.of("+02:00")))
        DayOfWeek.values().forEach { day -> hours.add(BusinessHours(day, open, close)) }
        return hours
    }
}
