package io.curiousoft.izinga.recon

import io.curiousoft.izinga.commons.model.*
import io.curiousoft.izinga.commons.notification.PayoutNotificationPort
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
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.springframework.context.ApplicationEventPublisher
import java.math.BigDecimal
import java.time.DayOfWeek
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.util.*

/**
 * FEAT-001: Verifies that a WhatsApp payout-completion notification is fired when a
 * [MessengerPayout] transitions to COMPLETED with paid=true, and that it is NOT fired
 * in any other scenario (failed payout, missing mobileNumber, non-messenger payout).
 *
 * Also verifies that [ReconServiceImpl.generatePayoutForMessengerAndOrder] correctly snapshots
 * the messenger's mobileNumber onto a new [MessengerPayout] at creation time.
 */
class PayoutCompletionNotificationTest {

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
    private val payoutNotificationPort = mockk<PayoutNotificationPort>(relaxed = true)

    private lateinit var sut: ReconServiceImpl

    @Before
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
            ambassadorProperties = AmbassadorProperties(),
            payoutNotificationPort = payoutNotificationPort
        )
    }

    // ── updatePayoutStatus: notification trigger ─────────────────────────────

    /**
     * FEAT-001-01: When a MESSENGER payout completes (paid=true) and mobileNumber is set,
     * notifyDriverPayoutCompleted must be called once with correct args.
     */
    @Test
    fun `FEAT-001 messenger payout completed with mobileNumber fires notification with correct args`() {
        val messengerId = "messenger-001"
        val payoutId = "PAYID1"
        val mobile = "+27831111111"

        val order = makeMessengerOrder("order-001", messengerId)
        val payout = makeMessengerPayout(payoutId, messengerId, "Sipho Dlamini", mobile, mutableSetOf(order))
        payout.payoutStage = PayoutStage.PROCESSING

        every { messengerPayoutRepository.findAllByToIdAndPayoutStage(messengerId, PayoutStage.PROCESSING) } returns listOf(payout)
        every { messengerPayoutRepository.save(any()) } returnsArgument 0
        every { shopPayoutRepository.findAllByToIdAndPayoutStage(any(), any()) } returns emptyList()
        every { ambassadorPayoutRepository.findAllByToIdAndPayoutStage(any(), any()) } returns emptyList()
        every { referralPartnerPayoutRepository.findAllByToIdAndPayoutStage(any(), any()) } returns emptyList()

        val bundleResults = PayoutBundleResults(
            bundleId = "bundle-001",
            payoutItemResults = listOf(
                PayoutItemResults(toId = messengerId, paid = true, type = PayoutType.MESSENGER)
            )
        )
        sut.updatePayoutStatus(bundleResults)

        verify(exactly = 1) {
            payoutNotificationPort.notifyDriverPayoutCompleted(
                mobileNumber = mobile,
                driverName = "Sipho Dlamini",
                amountPaid = any(),
                recipientId = payoutId,
                bankAccType = BankAccType.CHEQUE
            )
        }
    }

    /**
     * FEAT-001-02: When a MESSENGER payout FAILS (paid=false, reverted to PENDING),
     * notifyDriverPayoutCompleted must NOT be called.
     */
    @Test
    fun `FEAT-001 messenger payout failed does not fire completion notification`() {
        val messengerId = "messenger-002"
        val payoutId = "PAYID2"
        val mobile = "+27831111222"

        val order = makeMessengerOrder("order-002", messengerId)
        val payout = makeMessengerPayout(payoutId, messengerId, "Thabo Nkosi", mobile, mutableSetOf(order))
        payout.payoutStage = PayoutStage.PROCESSING

        every { messengerPayoutRepository.findAllByToIdAndPayoutStage(messengerId, PayoutStage.PROCESSING) } returns listOf(payout)
        every { messengerPayoutRepository.findAllByToIdAndPayoutStage(messengerId, PayoutStage.PENDING) } returns emptyList()
        every { messengerPayoutRepository.save(any()) } returnsArgument 0
        every { shopPayoutRepository.findAllByToIdAndPayoutStage(any(), any()) } returns emptyList()
        every { ambassadorPayoutRepository.findAllByToIdAndPayoutStage(any(), any()) } returns emptyList()
        every { referralPartnerPayoutRepository.findAllByToIdAndPayoutStage(any(), any()) } returns emptyList()

        val bundleResults = PayoutBundleResults(
            bundleId = "bundle-002",
            payoutItemResults = listOf(
                PayoutItemResults(toId = messengerId, paid = false, message = "Insufficient funds", type = PayoutType.MESSENGER)
            )
        )
        sut.updatePayoutStatus(bundleResults)

        verify(exactly = 0) { payoutNotificationPort.notifyDriverPayoutCompleted(any(), any(), any(), any(), any()) }
    }

    /**
     * FEAT-001-03: When a MESSENGER payout completes but mobileNumber is null/blank,
     * notifyDriverPayoutCompleted must NOT be called (warning is logged instead).
     */
    @Test
    fun `FEAT-001 messenger payout completed with null mobileNumber skips notification`() {
        val messengerId = "messenger-003"
        val payoutId = "PAYID3"

        val order = makeMessengerOrder("order-003", messengerId)
        // mobileNumber is null — simulates a payout created before FEAT-001 was deployed
        val payout = makeMessengerPayout(payoutId, messengerId, "Lungelo Mthembu", null, mutableSetOf(order))
        payout.payoutStage = PayoutStage.PROCESSING

        every { messengerPayoutRepository.findAllByToIdAndPayoutStage(messengerId, PayoutStage.PROCESSING) } returns listOf(payout)
        every { messengerPayoutRepository.save(any()) } returnsArgument 0
        every { shopPayoutRepository.findAllByToIdAndPayoutStage(any(), any()) } returns emptyList()
        every { ambassadorPayoutRepository.findAllByToIdAndPayoutStage(any(), any()) } returns emptyList()
        every { referralPartnerPayoutRepository.findAllByToIdAndPayoutStage(any(), any()) } returns emptyList()

        val bundleResults = PayoutBundleResults(
            bundleId = "bundle-003",
            payoutItemResults = listOf(
                PayoutItemResults(toId = messengerId, paid = true, type = PayoutType.MESSENGER)
            )
        )
        sut.updatePayoutStatus(bundleResults)

        verify(exactly = 0) { payoutNotificationPort.notifyDriverPayoutCompleted(any(), any(), any(), any(), any()) }
    }

    /**
     * FEAT-001-04: SHOP payout completion must NOT trigger a driver notification.
     */
    @Test
    fun `FEAT-001 shop payout completed does not fire driver notification`() {
        val shopId = "shop-004"
        val payoutId = "PAYID4"

        val order = makeShopOrder("order-004", shopId)
        val payout = makeShopPayout(payoutId, shopId, mutableSetOf(order))
        payout.payoutStage = PayoutStage.PROCESSING

        every { shopPayoutRepository.findAllByToIdAndPayoutStage(shopId, PayoutStage.PROCESSING) } returns listOf(payout)
        every { shopPayoutRepository.save(any()) } returnsArgument 0
        every { messengerPayoutRepository.findAllByToIdAndPayoutStage(any(), any()) } returns emptyList()
        every { ambassadorPayoutRepository.findAllByToIdAndPayoutStage(any(), any()) } returns emptyList()
        every { referralPartnerPayoutRepository.findAllByToIdAndPayoutStage(any(), any()) } returns emptyList()

        val bundleResults = PayoutBundleResults(
            bundleId = "bundle-004",
            payoutItemResults = listOf(
                PayoutItemResults(toId = shopId, paid = true, type = PayoutType.SHOP)
            )
        )
        sut.updatePayoutStatus(bundleResults)

        verify(exactly = 0) { payoutNotificationPort.notifyDriverPayoutCompleted(any(), any(), any(), any(), any()) }
    }

    /**
     * FEAT-001-05: notifyDriverPayoutCompleted is called with the PAYOUT ID as recipientId
     * (per-payout cooldown key — not the driver/toId).
     */
    @Test
    fun `FEAT-001 recipientId passed to notification port is payout id not driver id`() {
        val messengerId = "messenger-005"
        val payoutId = "PAYID5"
        val mobile = "0831234567"

        val order = makeMessengerOrder("order-005", messengerId)
        val payout = makeMessengerPayout(payoutId, messengerId, "Driver Name", mobile, mutableSetOf(order))
        payout.payoutStage = PayoutStage.PROCESSING

        every { messengerPayoutRepository.findAllByToIdAndPayoutStage(messengerId, PayoutStage.PROCESSING) } returns listOf(payout)
        every { messengerPayoutRepository.save(any()) } returnsArgument 0
        every { shopPayoutRepository.findAllByToIdAndPayoutStage(any(), any()) } returns emptyList()
        every { ambassadorPayoutRepository.findAllByToIdAndPayoutStage(any(), any()) } returns emptyList()
        every { referralPartnerPayoutRepository.findAllByToIdAndPayoutStage(any(), any()) } returns emptyList()

        val bundleResults = PayoutBundleResults(
            bundleId = "bundle-005",
            payoutItemResults = listOf(
                PayoutItemResults(toId = messengerId, paid = true, type = PayoutType.MESSENGER)
            )
        )

        val recipientIdSlot = slot<String>()
        every {
            payoutNotificationPort.notifyDriverPayoutCompleted(any(), any(), any(), capture(recipientIdSlot), any())
        } just runs

        sut.updatePayoutStatus(bundleResults)

        // Must be the PAYOUT id, not the messenger/driver id
        assertEquals(payoutId, recipientIdSlot.captured)
    }

    // ── generatePayoutForMessengerAndOrder: mobileNumber snapshot ────────────

    /**
     * FEAT-001-06: When a NEW MessengerPayout is created, mobileNumber is snapshotted
     * from the messenger's UserProfile.mobileNumber.
     */
    @Test
    fun `FEAT-001 new messenger payout snapshots mobileNumber from profile`() {
        val messengerId = "messenger-006"
        val mobile = "0831111999"

        val order = makeMessengerOrder("order-006", messengerId)
        val messenger = makeMessengerWithBank(messengerId, mobile)

        every { userProfileRepo.findById(messengerId) } returns Optional.of(messenger)
        every { messengerPayoutRepository.existsByToIdAndOrderId(messengerId, "order-006") } returns false
        every { messengerPayoutRepository.findAllByToIdAndPayoutStage(messengerId, PayoutStage.PENDING) } returns emptyList()
        val savedSlot = slot<MessengerPayout>()
        every { messengerPayoutRepository.save(capture(savedSlot)) } returnsArgument 0

        sut.generatePayoutForMessengerAndOrder(order)

        assertEquals(mobile, savedSlot.captured.mobileNumber)
    }

    /**
     * FEAT-001-07: When an EXISTING MessengerPayout (already in PENDING stage) already has
     * a mobileNumber snapshot, it is NOT overwritten.
     */
    @Test
    fun `FEAT-001 existing messenger payout with mobileNumber snapshot is not overwritten`() {
        val messengerId = "messenger-007"
        val originalMobile = "+27831111888"
        val updatedMobile = "0829999999"  // profile updated — should NOT overwrite snapshot

        val order = makeMessengerOrder("order-007", messengerId)
        val messenger = makeMessengerWithBank(messengerId, updatedMobile)

        val existingPayout = makeMessengerPayout("PAYID7", messengerId, "Driver", originalMobile, mutableSetOf())
        existingPayout.payoutStage = PayoutStage.PENDING

        every { userProfileRepo.findById(messengerId) } returns Optional.of(messenger)
        every { messengerPayoutRepository.existsByToIdAndOrderId(messengerId, "order-007") } returns false
        every { messengerPayoutRepository.findAllByToIdAndPayoutStage(messengerId, PayoutStage.PENDING) } returns listOf(existingPayout)
        val savedSlot = slot<MessengerPayout>()
        every { messengerPayoutRepository.save(capture(savedSlot)) } returnsArgument 0

        sut.generatePayoutForMessengerAndOrder(order)

        // The original mobile must be preserved — not replaced by the profile's current value
        assertEquals(originalMobile, savedSlot.captured.mobileNumber)
    }

    /**
     * FEAT-001-08: When an EXISTING MessengerPayout has a null mobileNumber (pre-FEAT-001 record),
     * it IS backfilled from the profile.
     */
    @Test
    fun `FEAT-001 existing messenger payout with null mobileNumber is backfilled from profile`() {
        val messengerId = "messenger-008"
        val profileMobile = "0821234444"

        val order = makeMessengerOrder("order-008", messengerId)
        val messenger = makeMessengerWithBank(messengerId, profileMobile)

        val existingPayout = makeMessengerPayout("PAYID8", messengerId, "Driver", null, mutableSetOf())
        existingPayout.payoutStage = PayoutStage.PENDING

        every { userProfileRepo.findById(messengerId) } returns Optional.of(messenger)
        every { messengerPayoutRepository.existsByToIdAndOrderId(messengerId, "order-008") } returns false
        every { messengerPayoutRepository.findAllByToIdAndPayoutStage(messengerId, PayoutStage.PENDING) } returns listOf(existingPayout)
        val savedSlot = slot<MessengerPayout>()
        every { messengerPayoutRepository.save(capture(savedSlot)) } returnsArgument 0

        sut.generatePayoutForMessengerAndOrder(order)

        // Pre-FEAT-001 payout is backfilled with the profile's mobileNumber
        assertEquals(profileMobile, savedSlot.captured.mobileNumber)
    }

    // ── ADR-038 / EWALLET-HELP-01: bankAccType routing ───────────────────────

    /**
     * ADR-038: When a MESSENGER payout has toType=EWALLET, bankAccType=EWALLET is passed to
     * notifyDriverPayoutCompleted so the eWallet template is dispatched.
     */
    @Test
    fun `ADR-038 ewallet payout passes BankAccType EWALLET to notification port`() {
        val messengerId = "messenger-ew01"
        val payoutId = "PAYID-EW01"
        val mobile = "+27831112222"

        val order = makeMessengerOrder("order-ew01", messengerId)
        val payout = makeMessengerPayoutWithBankType(payoutId, messengerId, "Sipho Dlamini", mobile, BankAccType.EWALLET, mutableSetOf(order))
        payout.payoutStage = PayoutStage.PROCESSING

        every { messengerPayoutRepository.findAllByToIdAndPayoutStage(messengerId, PayoutStage.PROCESSING) } returns listOf(payout)
        every { messengerPayoutRepository.save(any()) } returnsArgument 0
        every { shopPayoutRepository.findAllByToIdAndPayoutStage(any(), any()) } returns emptyList()
        every { ambassadorPayoutRepository.findAllByToIdAndPayoutStage(any(), any()) } returns emptyList()
        every { referralPartnerPayoutRepository.findAllByToIdAndPayoutStage(any(), any()) } returns emptyList()

        val bundleResults = PayoutBundleResults(
            bundleId = "bundle-ew01",
            payoutItemResults = listOf(
                PayoutItemResults(toId = messengerId, paid = true, type = PayoutType.MESSENGER)
            )
        )
        sut.updatePayoutStatus(bundleResults)

        verify(exactly = 1) {
            payoutNotificationPort.notifyDriverPayoutCompleted(
                mobileNumber = mobile,
                driverName = "Sipho Dlamini",
                amountPaid = any(),
                recipientId = payoutId,
                bankAccType = BankAccType.EWALLET
            )
        }
    }

    /**
     * ADR-038: When a MESSENGER payout has toType=CHEQUE, bankAccType=CHEQUE is passed — v2 path.
     */
    @Test
    fun `ADR-038 cheque payout passes BankAccType CHEQUE to notification port`() {
        val messengerId = "messenger-ew02"
        val payoutId = "PAYID-EW02"
        val mobile = "+27831113333"

        val order = makeMessengerOrder("order-ew02", messengerId)
        val payout = makeMessengerPayoutWithBankType(payoutId, messengerId, "Thabo Nkosi", mobile, BankAccType.CHEQUE, mutableSetOf(order))
        payout.payoutStage = PayoutStage.PROCESSING

        every { messengerPayoutRepository.findAllByToIdAndPayoutStage(messengerId, PayoutStage.PROCESSING) } returns listOf(payout)
        every { messengerPayoutRepository.save(any()) } returnsArgument 0
        every { shopPayoutRepository.findAllByToIdAndPayoutStage(any(), any()) } returns emptyList()
        every { ambassadorPayoutRepository.findAllByToIdAndPayoutStage(any(), any()) } returns emptyList()
        every { referralPartnerPayoutRepository.findAllByToIdAndPayoutStage(any(), any()) } returns emptyList()

        val bundleResults = PayoutBundleResults(
            bundleId = "bundle-ew02",
            payoutItemResults = listOf(
                PayoutItemResults(toId = messengerId, paid = true, type = PayoutType.MESSENGER)
            )
        )
        sut.updatePayoutStatus(bundleResults)

        verify(exactly = 1) {
            payoutNotificationPort.notifyDriverPayoutCompleted(
                mobileNumber = mobile,
                driverName = "Thabo Nkosi",
                amountPaid = any(),
                recipientId = payoutId,
                bankAccType = BankAccType.CHEQUE
            )
        }
    }

    /**
     * ADR-038 null-rule: When payout.toType is null (legacy Mongo document deserialized before the
     * BankAccType field existed), the call site must fall back to BankAccType.CHEQUE.
     * This keeps legacy payouts routing to the v2 template, never the eWallet template.
     */
    @Test
    fun `ADR-038 null toType falls back to BankAccType CHEQUE for notification port`() {
        val messengerId = "messenger-ew03"
        val payoutId = "PAYID-EW03"
        val mobile = "+27831114444"

        val order = makeMessengerOrder("order-ew03", messengerId)
        // toType = null — simulates a legacy Mongo document
        val payout = makeMessengerPayoutWithBankType(payoutId, messengerId, "Lungelo Mthembu", mobile, null, mutableSetOf(order))
        payout.payoutStage = PayoutStage.PROCESSING

        every { messengerPayoutRepository.findAllByToIdAndPayoutStage(messengerId, PayoutStage.PROCESSING) } returns listOf(payout)
        every { messengerPayoutRepository.save(any()) } returnsArgument 0
        every { shopPayoutRepository.findAllByToIdAndPayoutStage(any(), any()) } returns emptyList()
        every { ambassadorPayoutRepository.findAllByToIdAndPayoutStage(any(), any()) } returns emptyList()
        every { referralPartnerPayoutRepository.findAllByToIdAndPayoutStage(any(), any()) } returns emptyList()

        val bundleResults = PayoutBundleResults(
            bundleId = "bundle-ew03",
            payoutItemResults = listOf(
                PayoutItemResults(toId = messengerId, paid = true, type = PayoutType.MESSENGER)
            )
        )

        val bankAccTypeSlot = slot<BankAccType>()
        every {
            payoutNotificationPort.notifyDriverPayoutCompleted(any(), any(), any(), any(), capture(bankAccTypeSlot))
        } just runs

        sut.updatePayoutStatus(bundleResults)

        // null toType → CHEQUE fallback (not EWALLET)
        assertEquals(BankAccType.CHEQUE, bankAccTypeSlot.captured)
    }

    // ── Helpers ──────────────────────────────────────────────────────────────

    private fun makeMessengerOrder(orderId: String, messengerId: String): Order {
        val sd = ShippingData().apply {
            this.messengerId = messengerId
            deliveryFee = 60.0
        }
        return Order().also {
            it.id = orderId
            it.stage = OrderStage.STAGE_7_ALL_PAID
            it.shippingData = sd
        }
    }

    private fun makeShopOrder(orderId: String, shopId: String): Order =
        Order().also {
            it.id = orderId
            it.shopId = shopId
            it.stage = OrderStage.STAGE_7_ALL_PAID
        }

    private fun makeMessengerPayout(
        payoutId: String,
        messengerId: String,
        name: String,
        mobile: String?,
        orders: MutableSet<Order>
    ): MessengerPayout {
        val bank = Bank().apply { this.name = "FNB"; accountId = "9876543210"; type = BankAccType.CHEQUE; branchCode = "250655" }
        val shippingData = ShippingData().apply { deliveryFee = 60.0 }
        orders.forEach { it.shippingData = shippingData }
        return MessengerPayout(
            toId = messengerId,
            toName = name,
            toBankName = bank.name!!,
            toType = bank.type!!,
            toAccountNumber = bank.accountId!!,
            orders = orders,
            toBranchCode = bank.branchCode!!,
            fromReference = "fromRef",
            toReference = "toRef",
            emailNotify = "",
            emailAddress = "driver@test.com",
            emailSubject = "iZinga pay"
        ).also {
            it.id = payoutId
            it.mobileNumber = mobile
        }
    }

    private fun makeShopPayout(payoutId: String, shopId: String, orders: MutableSet<Order>): ShopPayout {
        return ShopPayout(
            toId = shopId,
            toName = "Test Shop",
            toBankName = "FNB",
            toType = BankAccType.CHEQUE,
            toAccountNumber = "123456",
            orders = orders,
            toBranchCode = "250655",
            fromReference = "fromRef",
            toReference = "toRef",
            emailNotify = "",
            emailAddress = "shop@test.com",
            emailSubject = "iZinga pay"
        ).also { it.id = payoutId }
    }

    private fun makeMessengerWithBank(id: String, mobile: String): UserProfile {
        val bank = Bank().apply { name = "FNB"; accountId = "9876543210"; type = BankAccType.CHEQUE; branchCode = "250655" }
        return UserProfile("Test Messenger", UserProfile.SignUpReason.DELIVERY_DRIVER, "1 Driver St",
            "img.jpg", mobile, ProfileRoles.MESSENGER).also {
            it.id = id
            it.bank = bank
            it.emailAddress = "messenger@test.com"
        }
    }

    /**
     * Like [makeMessengerPayout] but accepts a nullable [bankAccType] to simulate legacy Mongo
     * documents where toType may not be present. When null is passed the field is forced to null
     * via reflection to replicate what a Mongo deserialization of a legacy document would produce
     * (the field is `BankAccType` non-null in the data class but Mongo can still deserialize null).
     */
    private fun makeMessengerPayoutWithBankType(
        payoutId: String,
        messengerId: String,
        name: String,
        mobile: String?,
        bankAccType: BankAccType?,
        orders: MutableSet<Order>
    ): MessengerPayout {
        val shippingData = ShippingData().apply { deliveryFee = 60.0 }
        orders.forEach { it.shippingData = shippingData }
        // Construct with a valid non-null type first; null will be forced via reflection below.
        val constructionType = bankAccType ?: BankAccType.CHEQUE
        val payout = MessengerPayout(
            toId = messengerId,
            toName = name,
            toBankName = "FNB",
            toType = constructionType,
            toAccountNumber = "9876543210",
            orders = orders,
            toBranchCode = "250655",
            fromReference = "fromRef",
            toReference = "toRef",
            emailNotify = "",
            emailAddress = "driver@test.com",
            emailSubject = "iZinga pay"
        ).also {
            it.id = payoutId
            it.mobileNumber = mobile
        }
        // Force toType null to simulate legacy Mongo document (non-null field absent in BSON).
        if (bankAccType == null) {
            val field = payout.javaClass.superclass.getDeclaredField("toType")
            field.isAccessible = true
            field.set(payout, null)
        }
        return payout
    }

    private fun makeBusinessHours(): ArrayList<BusinessHours> {
        val hours = ArrayList<BusinessHours>()
        val open = Date.from(LocalDateTime.now().withHour(8).toInstant(ZoneOffset.of("+02:00")))
        val close = Date.from(LocalDateTime.now().withHour(22).toInstant(ZoneOffset.of("+02:00")))
        DayOfWeek.values().forEach { day -> hours.add(BusinessHours(day, open, close)) }
        return hours
    }
}
