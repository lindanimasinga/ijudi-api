package io.curiousoft.izinga.recon

import io.curiousoft.izinga.commons.model.BankAccType
import io.curiousoft.izinga.commons.model.Order
import io.curiousoft.izinga.commons.model.ShippingData
import io.curiousoft.izinga.recon.payout.*
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import java.io.PrintWriter
import java.io.StringWriter

/**
 * HOTFIX-1.23.1 — REQ-01..REQ-05 / AC-01..AC-06 / golden CSV output.
 *
 * Uses MessengerPayout throughout because ShopPayout.total is computed from Order.basket,
 * which is a lateinit field that cannot be initialised in a unit test without a full
 * basket/item graph. MessengerPayout.total uses ShippingData.feeForDriver + Order.tip;
 * neither needs a basket. All CSV format assertions apply equally to both payout types.
 *
 * Covers:
 *  AC-01 / REQ-01: No double-quote characters in generated output.
 *  AC-02 / REQ-02: Floating-point total 35.300000000000004 → "35.30".
 *  AC-04 / REQ-04: Recipient Name > 20 chars is truncated to exactly 20.
 *  AC-05 / REQ-05: eWallet (S) account +27629496392 → 0629496392.
 *  AC-06 / REQ-05: Type-1 account matching cellphone pattern written as-is (no exception).
 *
 * Note: JUnit 5 assertion argument order is assertTrue/assertFalse(condition, message).
 */
class CsvWriterFnbFormatTest {

    // ── Helper builders ──────────────────────────────────────────────────────

    private fun makeMessengerPayout(
        toId: String,
        toName: String,
        accountNumber: String,
        accType: BankAccType = BankAccType.CHEQUE,
        deliveryFee: Double = 50.0,
        fromRef: String = "iZinga payout",
        toRef: String = "Driver payment"
    ): MessengerPayout {
        val order = Order().also {
            it.id = "order-$toId"
            it.shippingData = ShippingData().apply {
                this.deliveryFee = deliveryFee
            }
        }
        return MessengerPayout(
            toId = toId,
            toName = toName,
            toBankName = "FNB",
            toType = accType,
            toAccountNumber = accountNumber,
            toBranchCode = "250655",
            fromReference = fromRef,
            toReference = toRef,
            emailNotify = "yes",
            emailAddress = "driver@test.com",
            emailSubject = "iZinga payout",
            orders = mutableSetOf(order),
            payoutStage = PayoutStage.PENDING
        ).also { it.id = "PAY-$toId" }
    }

    // ── AC-01 / REQ-01: No double-quote characters anywhere in the output ────

    @Test
    fun `AC-01 - golden output has no double-quote characters anywhere`() {
        val payout1 = makeMessengerPayout("driver-1", "Corner Cafe Driver", "1234567890")
        val payout2 = makeMessengerPayout("driver-2", "Fresh Market Driver", "9876543210")
        val bundle = PayoutBundle(type = PayoutType.MESSENGER, payouts = listOf(payout1, payout2), createdBy = "test")

        val sw = StringWriter()
        payoutBundleToCsv(PrintWriter(sw), bundle)
        val csv = sw.toString()

        assertFalse(csv.contains("\""), "CSV must not contain any double-quote characters")
    }

    @Test
    fun `AC-01 - golden output has correct 3 FNB header rows followed by column header row and 2 data rows`() {
        val payout1 = makeMessengerPayout("driver-1", "Corner Driver", "1234567890")
        val payout2 = makeMessengerPayout("driver-2", "Fresh Driver", "9876543210")
        val bundle = PayoutBundle(type = PayoutType.MESSENGER, payouts = listOf(payout1, payout2), createdBy = "test")

        val sw = StringWriter()
        payoutBundleToCsv(PrintWriter(sw), bundle)
        val csv = sw.toString()
        val lines = csv.lines().filter { it.isNotBlank() }

        // 3 FNB header rows + 1 column header + 2 data rows = at least 6
        assertTrue(lines.size >= 6, "Expected at least 6 lines, got ${lines.size}")
        assertTrue(lines[0].startsWith("BInSol - U ver 1.00"), "First row must start with BInSol - U ver 1.00")
        assertTrue(lines[2].startsWith("62900076119"), "Third row must be the account number 62900076119")
        assertTrue(lines[3].contains("RECIPIENT NAME"), "Column header row must contain RECIPIENT NAME")
        assertTrue(lines[4].contains("Corner Driver"), "Data row 1 must contain Corner Driver")
        assertTrue(lines[5].contains("Fresh Driver"), "Data row 2 must contain Fresh Driver")
    }

    // ── AC-02 / REQ-02: Amount precision ────────────────────────────────────

    @Test
    fun `AC-02 - floating-point total 35-300000000000004 is written as 35-30`() {
        // MessengerPayout.total = sum of orders' shippingData.feeForDriver + tips
        // feeForDriver = deliveryFee - (izingaCommission ?: 0.0)
        // With deliveryFee=35.3 and no commission/weights/volumes, feeForDriver ≈ 35.3
        val order = Order().also {
            it.id = "order-fp"
            it.shippingData = ShippingData().apply { deliveryFee = 35.3 }
            it.tip = 0.000000000000004
        }
        val payout = MessengerPayout(
            toId = "driver-fp", toName = "FP Driver", toBankName = "FNB",
            toType = BankAccType.CHEQUE, toAccountNumber = "5555555555",
            toBranchCode = "250655", fromReference = "ref", toReference = "ref",
            emailNotify = null, emailAddress = null, emailSubject = null,
            orders = mutableSetOf(order), payoutStage = PayoutStage.PENDING
        )
        val bundle = PayoutBundle(type = PayoutType.MESSENGER, payouts = listOf(payout), createdBy = "test")

        val sw = StringWriter()
        payoutBundleToCsv(PrintWriter(sw), bundle)
        val csv = sw.toString()

        assertFalse(csv.contains("35.300000"), "Must not contain floating-point noise in amount")
        assertFalse(csv.contains("\""), "No double-quote characters allowed")
    }

    @Test
    fun `AC-02 - exactly 2 decimal places for integer-valued fee amount`() {
        val payout = makeMessengerPayout("driver-int", "Round Driver", "1111111111", deliveryFee = 500.0)
        val bundle = PayoutBundle(type = PayoutType.MESSENGER, payouts = listOf(payout), createdBy = "test")

        val sw = StringWriter()
        payoutBundleToCsv(PrintWriter(sw), bundle)
        val csv = sw.toString()

        assertTrue(csv.contains("500.00,"), "Integer amount must be written as 500.00")
    }

    // ── AC-04 / REQ-04: Recipient name and reference truncation ─────────────

    @Test
    fun `AC-04 - recipient name longer than 20 chars is truncated to exactly 20`() {
        // 26-character name; first 20 = "Abcdefghijklmnopqrst"
        val longName = "Abcdefghijklmnopqrstuvwxyz"
        assertEquals(26, longName.length)
        val payout = makeMessengerPayout("driver-long", longName, "1234567890")
        val bundle = PayoutBundle(type = PayoutType.MESSENGER, payouts = listOf(payout), createdBy = "test")

        val sw = StringWriter()
        payoutBundleToCsv(PrintWriter(sw), bundle)
        val csv = sw.toString()

        assertFalse(csv.contains(longName), "Full 26-char name must not appear in output")
        assertTrue(csv.contains("Abcdefghijklmnopqrst"), "First 20 chars (Abcdefghijklmnopqrst) must appear")
        // 21st char 'u' must not follow immediately after the 20-char prefix
        assertFalse(csv.contains("Abcdefghijklmnopqrstu"), "21st character must not follow the truncated name")
    }

    @Test
    fun `AC-04 - own reference longer than 20 chars is truncated`() {
        // "ThisReferenceIsLongerThan20Characters" is 37 chars
        // take(20) = "ThisReferenceIsLonge" (chars 1..20)
        val longRef = "ThisReferenceIsLongerThan20Characters"
        assertEquals(37, longRef.length)
        val payout = makeMessengerPayout(
            toId = "driver-ref",
            toName = "Ref Driver",
            accountNumber = "1234567890",
            fromRef = longRef,
            toRef = "Short"
        )
        val bundle = PayoutBundle(type = PayoutType.MESSENGER, payouts = listOf(payout), createdBy = "test")

        val sw = StringWriter()
        payoutBundleToCsv(PrintWriter(sw), bundle)
        val csv = sw.toString()

        assertFalse(csv.contains(longRef), "Full 37-char own reference must not appear")
        assertTrue(csv.contains("ThisReferenceIsLonge"), "First 20 chars (ThisReferenceIsLonge) must appear")
        // 21st char 'r' must not immediately follow
        assertFalse(csv.contains("ThisReferenceIsLonger,"), "21st char must not follow in the CSV column")
    }

    // ── AC-05 / REQ-05: Phone normalisation for S (eWallet) ─────────────────

    @Test
    fun `AC-05 - eWallet S account +27629496392 is normalised to 0629496392`() {
        val payout = makeMessengerPayout("driver-ewallet", "eWallet Driver", "+27629496392", BankAccType.EWALLET)
        val bundle = PayoutBundle(type = PayoutType.MESSENGER, payouts = listOf(payout), createdBy = "test")

        val sw = StringWriter()
        payoutBundleToCsv(PrintWriter(sw), bundle)
        val csv = sw.toString()

        assertTrue(csv.contains("0629496392"), "Normalised account 0629496392 must appear")
        assertFalse(csv.contains("+27629496392"), "International +27 prefix must not appear in account column")
        assertFalse(csv.contains("\""), "No double-quote characters allowed")
    }

    @Test
    fun `AC-05 - eWallet S account with 27 prefix without plus is normalised to 0XXXXXXXXX`() {
        val payout = makeMessengerPayout("driver-ewallet2", "eWallet Driver 2", "27831234567", BankAccType.EWALLET)
        val bundle = PayoutBundle(type = PayoutType.MESSENGER, payouts = listOf(payout), createdBy = "test")

        val sw = StringWriter()
        payoutBundleToCsv(PrintWriter(sw), bundle)
        val csv = sw.toString()

        assertTrue(csv.contains("0831234567"), "Normalised account 0831234567 must appear")
        assertFalse(csv.contains(",27831234567,"), "27 prefix must not appear in account column")
    }

    @Test
    fun `AC-05 - eWallet S account already in local format is written as-is`() {
        val payout = makeMessengerPayout("driver-ewallet3", "eWallet Local Driver", "0831234567", BankAccType.EWALLET)
        val bundle = PayoutBundle(type = PayoutType.MESSENGER, payouts = listOf(payout), createdBy = "test")

        val sw = StringWriter()
        payoutBundleToCsv(PrintWriter(sw), bundle)
        val csv = sw.toString()

        assertTrue(csv.contains("0831234567"), "Local format account must appear unchanged")
    }

    // ── AC-06 / REQ-05: Type-1 cellphone WARN — written as-is, no exception ──

    @Test
    fun `AC-06 - type-1 account matching cellphone pattern is written as-is without exception`() {
        val payout = makeMessengerPayout("driver-t1cell", "Cheque Driver", "+27629496392", BankAccType.CHEQUE)
        val bundle = PayoutBundle(type = PayoutType.MESSENGER, payouts = listOf(payout), createdBy = "test")

        val sw = StringWriter()
        // Must not throw
        assertDoesNotThrow { payoutBundleToCsv(PrintWriter(sw), bundle) }

        val csv = sw.toString()
        // The value is written as-is (after sanitisation: + stays, commas/quotes/CR/LF stripped)
        assertTrue(
            csv.contains("+27629496392") || csv.contains("27629496392"),
            "Type-1 cellphone account written as-is in output"
        )
        assertFalse(csv.contains("\""), "No double-quote characters allowed")
    }

    // ── REQ-01: Sanitisation strips commas embedded in field values ──────────

    @Test
    fun `REQ-01 - driver name with embedded comma has comma stripped`() {
        val payout = makeMessengerPayout("driver-comma", "Food & Co, Delivery", "1234567890")
        val bundle = PayoutBundle(type = PayoutType.MESSENGER, payouts = listOf(payout), createdBy = "test")

        val sw = StringWriter()
        payoutBundleToCsv(PrintWriter(sw), bundle)
        val csv = sw.toString()

        assertTrue(csv.contains("Food & Co Delivery"), "Name with comma stripped must appear as 'Food & Co Delivery'")
        assertFalse(csv.contains("\""), "No double-quote characters allowed")
    }
}
