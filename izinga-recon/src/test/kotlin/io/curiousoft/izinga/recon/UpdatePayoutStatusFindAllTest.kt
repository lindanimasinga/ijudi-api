package io.curiousoft.izinga.recon

import io.curiousoft.izinga.commons.model.BankAccType
import io.curiousoft.izinga.commons.model.Order
import io.curiousoft.izinga.commons.model.ShippingData
import io.curiousoft.izinga.commons.payout.events.OrderPayoutEvent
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

/**
 * HOTFIX-1.23.1 — REQ-06 / AC-07 and REQ-07 / AC-08.
 *
 * AC-07 / REQ-06: When findAllByToIdAndPayoutStage returns 2 PROCESSING payouts for the
 *   same toId (duplicate), updatePayoutStatus updates BOTH, logs a WARN, and does NOT
 *   throw IncorrectResultSizeDataAccessException (the old findByToIdAndPayoutStage behaviour).
 *
 * AC-08 / REQ-07: When one result row in a 10-row upload triggers a save exception,
 *   the remaining 9 rows are still processed and their completion events are still fired.
 */
class UpdatePayoutStatusFindAllTest {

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
    private val applicationEventPublisher = mockk<ApplicationEventPublisher>()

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

    // ── AC-07 / REQ-06: Duplicate PROCESSING payouts — both updated, no exception ──

    @Test
    fun `AC-07 - two PROCESSING messenger payouts for same toId are both updated without exception`() {
        val toId = "messenger-dup-01"
        val order1 = makeOrder("ord-dup-01", toId)
        val order2 = makeOrder("ord-dup-02", toId)
        val payout1 = makeMessengerPayout("PAY-DUP-01", toId, mutableSetOf(order1))
        val payout2 = makeMessengerPayout("PAY-DUP-02", toId, mutableSetOf(order2))
        val bundleResponse = PayoutBundleResults(
            bundleId = "BNDL-DUP-M",
            payoutItemResults = listOf(
                PayoutItemResults(toId = toId, paid = true, type = PayoutType.MESSENGER)
            )
        )

        every { messengerPayoutRepository.findAllByToIdAndPayoutStage(toId, PayoutStage.PROCESSING) } returns listOf(payout1, payout2)
        every { messengerPayoutRepository.save(any()) } returnsArgument 0
        every { shopPayoutRepository.findAllByToIdAndPayoutStage(any(), any()) } returns emptyList()
        every { ambassadorPayoutRepository.findAllByToIdAndPayoutStage(any(), any()) } returns emptyList()
        every { referralPartnerPayoutRepository.findAllByToIdAndPayoutStage(any(), any()) } returns emptyList()
        every { applicationEventPublisher.publishEvent(any<ApplicationEvent>()) } just runs

        // Must NOT throw
        assertDoesNotThrow { sut.updatePayoutStatus(bundleResponse) }

        // Both payouts must be saved
        verify(exactly = 2) { messengerPayoutRepository.save(any()) }
        // Both orders must produce OrderPayoutEvents
        verify(exactly = 2) {
            applicationEventPublisher.publishEvent(match { it is OrderPayoutEvent && it.isMessengerPaid })
        }
    }

    @Test
    fun `AC-07 - two PROCESSING shop payouts for same toId are both updated without exception`() {
        val toId = "shop-dup-01"
        val order1 = makeOrder("ord-shop-dup-01", null)
        val order2 = makeOrder("ord-shop-dup-02", null)
        val payout1 = makeShopPayout("SPAY-DUP-01", toId, mutableSetOf(order1))
        val payout2 = makeShopPayout("SPAY-DUP-02", toId, mutableSetOf(order2))
        val bundleResponse = PayoutBundleResults(
            bundleId = "BNDL-DUP-S",
            payoutItemResults = listOf(
                PayoutItemResults(toId = toId, paid = true, type = PayoutType.SHOP)
            )
        )

        every { shopPayoutRepository.findAllByToIdAndPayoutStage(toId, PayoutStage.PROCESSING) } returns listOf(payout1, payout2)
        every { shopPayoutRepository.save(any()) } returnsArgument 0
        every { messengerPayoutRepository.findAllByToIdAndPayoutStage(any(), any()) } returns emptyList()
        every { ambassadorPayoutRepository.findAllByToIdAndPayoutStage(any(), any()) } returns emptyList()
        every { referralPartnerPayoutRepository.findAllByToIdAndPayoutStage(any(), any()) } returns emptyList()
        every { applicationEventPublisher.publishEvent(any<ApplicationEvent>()) } just runs

        assertDoesNotThrow { sut.updatePayoutStatus(bundleResponse) }

        verify(exactly = 2) { shopPayoutRepository.save(any()) }
        verify(exactly = 2) {
            applicationEventPublisher.publishEvent(match { it is OrderPayoutEvent && it.isStorePaid })
        }
    }

    // ── AC-08 / REQ-07: Per-row save exception — remaining rows still processed ──

    @Test
    fun `AC-08 - save exception on one messenger row does not abort remaining 9 rows`() {
        // 10 distinct toIds; row for "bad-driver-05" will throw on save
        val results = (1..10).map { i ->
            val toId = if (i == 5) "bad-driver-05" else "messenger-$i"
            toId to makeMessengerPayout("PAY-$i", toId, mutableSetOf(makeOrder("ord-$i", toId)))
        }
        val bundleResponse = PayoutBundleResults(
            bundleId = "BNDL-ISO-10",
            payoutItemResults = results.map { (toId, _) ->
                PayoutItemResults(toId = toId, paid = true, type = PayoutType.MESSENGER)
            }
        )

        for ((toId, payout) in results) {
            every { messengerPayoutRepository.findAllByToIdAndPayoutStage(toId, PayoutStage.PROCESSING) } returns listOf(payout)
        }
        every { messengerPayoutRepository.save(match { it.toId == "bad-driver-05" }) } throws RuntimeException("DB timeout simulated")
        every { messengerPayoutRepository.save(match { it.toId != "bad-driver-05" }) } returnsArgument 0
        every { shopPayoutRepository.findAllByToIdAndPayoutStage(any(), any()) } returns emptyList()
        every { ambassadorPayoutRepository.findAllByToIdAndPayoutStage(any(), any()) } returns emptyList()
        every { referralPartnerPayoutRepository.findAllByToIdAndPayoutStage(any(), any()) } returns emptyList()
        every { applicationEventPublisher.publishEvent(any<ApplicationEvent>()) } just runs

        // Must NOT propagate the exception — per-row isolation
        assertDoesNotThrow { sut.updatePayoutStatus(bundleResponse) }

        // 9 successful saves (1 failed) — save was called 10 times total (1 throws + 9 succeed)
        verify(exactly = 10) { messengerPayoutRepository.save(any()) }
        // Events fired for the 9 successful rows only
        verify(exactly = 9) {
            applicationEventPublisher.publishEvent(match { it is OrderPayoutEvent && it.isMessengerPaid })
        }
    }

    @Test
    fun `AC-08 - save exception on one shop row does not abort remaining 9 rows`() {
        val results = (1..10).map { i ->
            val toId = if (i == 3) "bad-shop-03" else "shop-$i"
            toId to makeShopPayout("SPAY-$i", toId, mutableSetOf(makeOrder("sord-$i", null)))
        }
        val bundleResponse = PayoutBundleResults(
            bundleId = "BNDL-ISO-S-10",
            payoutItemResults = results.map { (toId, _) ->
                PayoutItemResults(toId = toId, paid = true, type = PayoutType.SHOP)
            }
        )

        for ((toId, payout) in results) {
            every { shopPayoutRepository.findAllByToIdAndPayoutStage(toId, PayoutStage.PROCESSING) } returns listOf(payout)
        }
        every { shopPayoutRepository.save(match { it.toId == "bad-shop-03" }) } throws RuntimeException("Mongo write concern timeout")
        every { shopPayoutRepository.save(match { it.toId != "bad-shop-03" }) } returnsArgument 0
        every { messengerPayoutRepository.findAllByToIdAndPayoutStage(any(), any()) } returns emptyList()
        every { ambassadorPayoutRepository.findAllByToIdAndPayoutStage(any(), any()) } returns emptyList()
        every { referralPartnerPayoutRepository.findAllByToIdAndPayoutStage(any(), any()) } returns emptyList()
        every { applicationEventPublisher.publishEvent(any<ApplicationEvent>()) } just runs

        assertDoesNotThrow { sut.updatePayoutStatus(bundleResponse) }

        verify(exactly = 10) { shopPayoutRepository.save(any()) }
        verify(exactly = 9) {
            applicationEventPublisher.publishEvent(match { it is OrderPayoutEvent && it.isStorePaid })
        }
    }

    @Test
    fun `AC-08 - findAll exception on one toId does not abort remaining rows`() {
        // findAll itself throws for one toId — the outer try/catch must catch it
        val goodIds = (1..9).map { "messenger-$it" }
        val badId = "messenger-bad-lookup"
        val allIds = goodIds + badId
        val payoutsMap = goodIds.associateWith { toId ->
            makeMessengerPayout("PAY-$toId", toId, mutableSetOf(makeOrder("ord-$toId", toId)))
        }
        val bundleResponse = PayoutBundleResults(
            bundleId = "BNDL-FINDALL-EXC",
            payoutItemResults = allIds.map { toId ->
                PayoutItemResults(toId = toId, paid = true, type = PayoutType.MESSENGER)
            }
        )

        for ((toId, payout) in payoutsMap) {
            every { messengerPayoutRepository.findAllByToIdAndPayoutStage(toId, PayoutStage.PROCESSING) } returns listOf(payout)
        }
        every { messengerPayoutRepository.findAllByToIdAndPayoutStage(badId, PayoutStage.PROCESSING) } throws RuntimeException("DB unavailable")
        every { messengerPayoutRepository.save(any()) } returnsArgument 0
        every { shopPayoutRepository.findAllByToIdAndPayoutStage(any(), any()) } returns emptyList()
        every { ambassadorPayoutRepository.findAllByToIdAndPayoutStage(any(), any()) } returns emptyList()
        every { referralPartnerPayoutRepository.findAllByToIdAndPayoutStage(any(), any()) } returns emptyList()
        every { applicationEventPublisher.publishEvent(any<ApplicationEvent>()) } just runs

        assertDoesNotThrow { sut.updatePayoutStatus(bundleResponse) }

        // 9 good rows still saved
        verify(exactly = 9) { messengerPayoutRepository.save(any()) }
        // 9 completion events still fired
        verify(exactly = 9) {
            applicationEventPublisher.publishEvent(match { it is OrderPayoutEvent && it.isMessengerPaid })
        }
    }

    // ── Helpers ──────────────────────────────────────────────────────────────

    private fun makeMessengerPayout(id: String, toId: String, orders: MutableSet<Order>) =
        MessengerPayout(
            toId = toId, toName = "Driver $toId", toBankName = "FNB",
            toType = BankAccType.CHEQUE, toAccountNumber = "1234567890", toBranchCode = "250655",
            fromReference = "ref", toReference = "ref",
            emailNotify = null, emailAddress = null, emailSubject = null,
            orders = orders, payoutStage = PayoutStage.PROCESSING
        ).also { it.id = id }

    private fun makeShopPayout(id: String, toId: String, orders: MutableSet<Order>) =
        ShopPayout(
            toId = toId, toName = "Store $toId", toBankName = "FNB",
            toType = BankAccType.CHEQUE, toAccountNumber = "9876543210", toBranchCode = "250655",
            fromReference = "ref", toReference = "ref",
            emailNotify = null, emailAddress = null, emailSubject = null,
            orders = orders, payoutStage = PayoutStage.PROCESSING
        ).also { it.id = id }

    private fun makeOrder(orderId: String, messengerId: String?): Order =
        Order().also {
            it.id = orderId
            it.shippingData = ShippingData().apply {
                this.messengerId = messengerId
                deliveryFee = 50.0
            }
        }
}
