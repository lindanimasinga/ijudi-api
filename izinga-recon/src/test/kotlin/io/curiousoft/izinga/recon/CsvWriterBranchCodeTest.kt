package io.curiousoft.izinga.recon

import io.curiousoft.izinga.commons.model.BankAccType
import io.curiousoft.izinga.commons.model.Order
import io.curiousoft.izinga.commons.model.ShippingData
import io.curiousoft.izinga.recon.payout.*
import io.mockk.every
import io.mockk.mockk
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import java.io.PrintWriter
import java.io.StringWriter

/**
 * HOTFIX-1.23.1 — REQ-branch: eWallet and Send Money branch code override.
 *
 * FNB SA CSV Import Guide: "For Payments to eWallet or Send Money recipients,
 * please use the FNB Universal Branch Code: 250655".
 *
 * Tests:
 *  AC-branch-01: Type S (eWallet) with stored branch 226022 → CSV branch field is 250655.
 *                This exercises the WARN log path (stored value differs from 250655).
 *  AC-branch-02: Type D (Send Money) with blank stored branch → CSV branch field is 250655.
 *                BankAccType has no "D" enum value; a mockk proxy is used to supply code "D".
 *  AC-branch-03: Type 2 (savings) with stored branch 470010 → CSV branch field is 470010 unchanged.
 *
 * Data-row column layout (0-indexed):
 *   0=RECIPIENT NAME, 1=RECIPIENT ACCOUNT, 2=RECIPIENT ACCOUNT TYPE, 3=BRANCHCODE,
 *   4=AMOUNT, 5=OWN REFERENCE, 6=RECIPIENT REFERENCE, ...
 *
 * Note: JUnit 5 assertion argument order is assertEquals/assertTrue/assertFalse(expected, actual, message)
 * or assertEquals(expected, actual) — not JUnit 4 order.
 */
class CsvWriterBranchCodeTest {

    private fun makeMessengerPayout(
        id: String,
        accType: BankAccType,
        accountNumber: String,
        branchCode: String,
        deliveryFee: Double = 50.0
    ): MessengerPayout {
        val order = Order().also {
            it.id = "ord-$id"
            it.shippingData = ShippingData().apply { this.deliveryFee = deliveryFee }
        }
        return MessengerPayout(
            toId = id, toName = "Driver $id", toBankName = "FNB",
            toType = accType, toAccountNumber = accountNumber,
            toBranchCode = branchCode, fromReference = "ref", toReference = "ref",
            emailNotify = null, emailAddress = null, emailSubject = null,
            orders = mutableSetOf(order), payoutStage = PayoutStage.PENDING
        ).also { it.id = id }
    }

    /**
     * Generate CSV from a list of payouts and return the first data row (index 4,
     * after 3 FNB header rows + 1 column-header row), or empty string if fewer rows exist.
     */
    private fun firstDataRow(payouts: List<MessengerPayout>): String {
        val bundle = PayoutBundle(type = PayoutType.MESSENGER, payouts = payouts, createdBy = "test")
        val sw = StringWriter()
        payoutBundleToCsv(PrintWriter(sw), bundle)
        val rows = sw.toString().lines().filter { it.isNotBlank() }
        return if (rows.size >= 5) rows[4] else ""
    }

    // ── AC-branch-01: S type with stored branch 226022 → 250655 ─────────────

    @Test
    fun `AC-branch-01 - type S eWallet with stored branch 226022 is overridden to 250655 in CSV`() {
        // Stored branch 226022 differs from 250655 → resolveBranchCode emits WARN and returns 250655.
        val payout = makeMessengerPayout("ewallet-1", BankAccType.EWALLET, "0831234567", "226022")
        val row = firstDataRow(listOf(payout))
        val fields = row.split(",")

        // Column 3 (0-indexed) is BRANCHCODE.
        assertEquals("250655", fields[3], "Branch code for type-S must be overridden to 250655")
        assertFalse(row.contains(",226022,"), "Stored branch 226022 must not appear in CSV")
    }

    @Test
    fun `AC-branch-01 - type S eWallet already storing 250655 is written as-is without WARN`() {
        // Stored branch already matches 250655 → no WARN, 250655 written.
        val payout = makeMessengerPayout("ewallet-2", BankAccType.EWALLET, "0831234567", "250655")
        val row = firstDataRow(listOf(payout))
        val fields = row.split(",")

        assertEquals("250655", fields[3], "Branch code 250655 must be written as-is for type-S")
    }

    // ── AC-branch-02: D type with blank branch → 250655 ─────────────────────

    @Test
    fun `AC-branch-02 - type D Send Money with blank stored branch is overridden to 250655 in CSV`() {
        // BankAccType has no D enum value; use a mockk proxy to supply code "D".
        val dType = mockk<BankAccType>()
        every { dType.code } returns "D"
        val payout = makeMessengerPayout("sendmoney-1", dType, "0729876543", "")
        val row = firstDataRow(listOf(payout))
        val fields = row.split(",")

        assertEquals("250655", fields[3], "Branch code for type-D with blank stored branch must be 250655")
    }

    // ── AC-branch-03: Type 2 savings branch is unchanged ────────────────────

    @Test
    fun `AC-branch-03 - type 2 savings with stored branch 470010 is written unchanged`() {
        val payout = makeMessengerPayout("savings-1", BankAccType.SAVINGS, "9876543210", "470010")
        val row = firstDataRow(listOf(payout))
        val fields = row.split(",")

        assertEquals("470010", fields[3], "Branch code for type-2 savings must be written unchanged")
        assertFalse(row.contains(",250655,"), "FNB universal branch must not appear for type-2 savings")
    }
}
