package io.curiousoft.izinga.recon

import io.curiousoft.izinga.commons.model.BankAccType
import io.curiousoft.izinga.commons.model.Order
import io.curiousoft.izinga.commons.model.ShippingData
import io.curiousoft.izinga.recon.payout.*
import io.mockk.mockk
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.slf4j.Logger

/**
 * HOTFIX-1.23.1 — REQ-account / REQ-03: shared partition helper.
 *
 * Tests for partitionWritable() — the internal top-level function called by all 4 CSV export
 * endpoints in CsvReconController. Verifies that:
 *   - Positive-total payouts with valid account and branch are included.
 *   - Zero-total payouts are excluded (stay PENDING).
 *   - Negative-total payouts are excluded (stay PENDING).
 *   - Blank account number payouts are excluded (stay PENDING).
 *   - Whitespace-only account number payouts are excluded (stay PENDING).
 *   - Blank branch code payouts are excluded (stay PENDING).
 *   - A mix of valid and invalid payouts correctly partitions — only valid rows included.
 */
class PartitionWritableTest {

    private val logger = mockk<Logger>(relaxed = true)

    private fun makeMessengerPayout(
        id: String,
        deliveryFee: Double = 50.0,
        accountNumber: String = "1234567890",
        branchCode: String = "250655"
    ): MessengerPayout {
        val order = Order().also {
            it.id = "ord-$id"
            it.shippingData = ShippingData().apply { this.deliveryFee = deliveryFee }
        }
        return MessengerPayout(
            toId = id, toName = "Driver $id", toBankName = "FNB",
            toType = BankAccType.CHEQUE, toAccountNumber = accountNumber,
            toBranchCode = branchCode, fromReference = "ref", toReference = "ref",
            emailNotify = null, emailAddress = null, emailSubject = null,
            orders = mutableSetOf(order), payoutStage = PayoutStage.PENDING
        ).also { it.id = id }
    }

    @Test
    fun `positive total with valid account and branch is included`() {
        val payout = makeMessengerPayout("p1")
        val result = partitionWritable(listOf(payout), "test", logger)
        assertEquals(1, result.size, "One valid payout must be included")
        assertEquals("p1", result[0].id)
    }

    @Test
    fun `zero total payout is excluded`() {
        val payout = makeMessengerPayout("zero", deliveryFee = 0.0)
        val result = partitionWritable(listOf(payout), "test", logger)
        assertEquals(0, result.size, "Zero-total payout must be excluded")
    }

    @Test
    fun `negative total payout is excluded`() {
        val payout = makeMessengerPayout("neg", deliveryFee = -10.0)
        val result = partitionWritable(listOf(payout), "test", logger)
        assertEquals(0, result.size, "Negative-total payout must be excluded")
    }

    @Test
    fun `blank account number is excluded`() {
        val payout = makeMessengerPayout("blank-acc", deliveryFee = 50.0, accountNumber = "")
        val result = partitionWritable(listOf(payout), "test", logger)
        assertEquals(0, result.size, "Payout with blank account number must be excluded")
    }

    @Test
    fun `whitespace-only account number is excluded`() {
        val payout = makeMessengerPayout("ws-acc", deliveryFee = 50.0, accountNumber = "   ")
        val result = partitionWritable(listOf(payout), "test", logger)
        assertEquals(0, result.size, "Payout with whitespace-only account number must be excluded")
    }

    @Test
    fun `blank branch code is excluded`() {
        val payout = makeMessengerPayout("blank-branch", deliveryFee = 50.0, branchCode = "")
        val result = partitionWritable(listOf(payout), "test", logger)
        assertEquals(0, result.size, "Payout with blank branch code must be excluded")
    }

    @Test
    fun `mix of valid and invalid payouts — only valid rows are included`() {
        val good1 = makeMessengerPayout("good-1", deliveryFee = 100.0)
        val good2 = makeMessengerPayout("good-2", deliveryFee = 75.0)
        val zeroTotal = makeMessengerPayout("zero", deliveryFee = 0.0)
        val badAcc = makeMessengerPayout("bad-acc", deliveryFee = 50.0, accountNumber = "")
        val badBranch = makeMessengerPayout("bad-branch", deliveryFee = 50.0, branchCode = "")

        val result = partitionWritable(listOf(good1, good2, zeroTotal, badAcc, badBranch), "test", logger)

        assertEquals(2, result.size, "Only 2 valid payouts must be included")
        assertTrue(result.any { it.id == "good-1" }, "good-1 must be included")
        assertTrue(result.any { it.id == "good-2" }, "good-2 must be included")
        assertFalse(result.any { it.id == "zero" }, "zero-total must be excluded")
        assertFalse(result.any { it.id == "bad-acc" }, "blank-account must be excluded")
        assertFalse(result.any { it.id == "bad-branch" }, "blank-branch must be excluded")
    }
}
