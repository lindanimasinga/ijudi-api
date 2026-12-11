package io.curiousoft.izinga.recon

import io.curiousoft.izinga.commons.model.BankAccType
import io.curiousoft.izinga.commons.model.Order
import io.curiousoft.izinga.commons.model.ShippingData
import io.curiousoft.izinga.recon.payout.*
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import java.io.PrintWriter
import java.io.StringWriter
import java.time.Clock
import java.time.Instant
import java.time.ZoneId

/**
 * HOTFIX-1.23.1 supplemental — REQ-date, REQ-email, REQ-char-safety.
 *
 * Covers:
 *   AC-date-01: Fixed clock 2026-12-28 10:00 UTC (12:00 SAST) → header row contains "28-12-2026".
 *   AC-date-02: 2026-12-11T21:30:00Z (23:30 SAST same day) → "11-12-2026".
 *   AC-date-03: 2026-12-11T22:30:00Z (00:30 SAST next day, 12-Dec) → "12-12-2026".
 *   AC-date-04: YYYY week-based year regression guard — 2026-12-28 must NOT produce "2027".
 *   AC-email-01: Null/blank emailAddress → all three email columns (Notify/Address/Subject) blank.
 *   AC-email-02: Non-blank emailAddress → "Yes" + address + subject written.
 *   AC-email-03: emailAddress longer than 100 chars is truncated to 100.
 *   AC-email-04: emailSubject longer than 25 chars is truncated to 25.
 *   AC-char-01: "Zoë Ndlovu" (ë = U+00EB) → "Zoe Ndlovu" after NFD + ASCII filter.
 *   AC-char-02: Emoji in a field value is stripped entirely.
 *
 * Note: JUnit 5 assertion argument order is assertTrue/assertFalse(condition, message).
 */
class CsvWriterDateEmailCharTest {

    // ── Helper builders ──────────────────────────────────────────────────────

    private fun makeBundle(
        emailAddress: String? = null,
        emailSubject: String? = null,
        toName: String = "Test Driver",
        deliveryFee: Double = 50.0
    ): PayoutBundle {
        val order = Order().also {
            it.id = "ord-test"
            it.shippingData = ShippingData().apply { this.deliveryFee = deliveryFee }
        }
        val payout = MessengerPayout(
            toId = "driver-test", toName = toName, toBankName = "FNB",
            toType = BankAccType.CHEQUE, toAccountNumber = "1234567890",
            toBranchCode = "250655", fromReference = "ref", toReference = "ref",
            emailNotify = if (emailAddress != null) "Yes" else null,
            emailAddress = emailAddress,
            emailSubject = emailSubject,
            orders = mutableSetOf(order), payoutStage = PayoutStage.PENDING
        ).also { it.id = "PAY-test" }
        return PayoutBundle(type = PayoutType.MESSENGER, payouts = listOf(payout), createdBy = "test")
    }

    private fun csvLines(bundle: PayoutBundle, clock: Clock): List<String> {
        val sw = StringWriter()
        payoutBundleToCsv(PrintWriter(sw), bundle, clock)
        return sw.toString().lines().filter { it.isNotBlank() }
    }

    // ── AC-date: Payment Action Date uses SAST, not UTC ─────────────────────

    @Test
    fun `AC-date-01 — fixed clock 10 00 UTC (12 00 SAST) on 2026-12-28 produces 28-12-2026`() {
        val clock = Clock.fixed(Instant.parse("2026-12-28T10:00:00Z"), ZoneId.of("UTC"))
        val lines = csvLines(makeBundle(), clock)
        // Row 2 (index 1) holds the action date
        assertTrue(lines[1].startsWith("28-12-2026"), "Action date row must start with 28-12-2026, got: ${lines[1]}")
    }

    @Test
    fun `AC-date-02 — 21 30 UTC (23 30 SAST same day 2026-12-11) produces 11-12-2026`() {
        val clock = Clock.fixed(Instant.parse("2026-12-11T21:30:00Z"), ZoneId.of("UTC"))
        val lines = csvLines(makeBundle(), clock)
        assertTrue(lines[1].startsWith("11-12-2026"), "Action date must be 11-12-2026 (still 11 Dec in SAST), got: ${lines[1]}")
    }

    @Test
    fun `AC-date-03 — 22 30 UTC (00 30 SAST next day 2026-12-12) produces 12-12-2026`() {
        val clock = Clock.fixed(Instant.parse("2026-12-11T22:30:00Z"), ZoneId.of("UTC"))
        val lines = csvLines(makeBundle(), clock)
        assertTrue(lines[1].startsWith("12-12-2026"), "Action date must be 12-12-2026 (past midnight SAST), got: ${lines[1]}")
    }

    @Test
    fun `AC-date-04 — YYYY regression guard — 2026-12-28 must not produce 2027`() {
        // YYYY (ISO week-based year) gives 2027 for dates in week 53 of 2026 (27–31 Dec 2026).
        // yyyy (calendar year) must give 2026.
        val clock = Clock.fixed(Instant.parse("2026-12-28T10:00:00Z"), ZoneId.of("UTC"))
        val lines = csvLines(makeBundle(), clock)
        assertFalse(lines[1].contains("2027"), "Week-based year YYYY must not appear — use yyyy; got: ${lines[1]}")
        assertTrue(lines[1].contains("2026"), "Calendar year 2026 must appear; got: ${lines[1]}")
    }

    // ── AC-email: Email notification columns ─────────────────────────────────

    @Test
    fun `AC-email-01 — null emailAddress writes three blank email columns`() {
        val clock = Clock.fixed(Instant.parse("2026-12-11T10:00:00Z"), ZoneId.of("UTC"))
        val lines = csvLines(makeBundle(emailAddress = null), clock)
        // Data row: columns are name,account,type,branch,amount,ownRef,recipRef,notify,addr,subject,...
        // "Yes" must not appear; all email columns must be blank (,,)
        assertFalse(lines[4].contains("Yes"), "Email Notify must be blank when no address is provided")
        // The three email-1 columns must all be empty: ,,,  appears at positions 7-9 (0-indexed)
        val parts = lines[4].split(",")
        // Index 7 = EMAIL 1 NOTIFY, 8 = EMAIL 1 ADDRESS, 9 = EMAIL 1 SUBJECT
        assertEquals("", parts[7].trim(), "EMAIL 1 NOTIFY must be blank when emailAddress is null")
        assertEquals("", parts[8].trim(), "EMAIL 1 ADDRESS must be blank when emailAddress is null")
        assertEquals("", parts[9].trim(), "EMAIL 1 SUBJECT must be blank when emailAddress is null")
    }

    @Test
    fun `AC-email-01 — empty-string emailAddress writes three blank email columns`() {
        val clock = Clock.fixed(Instant.parse("2026-12-11T10:00:00Z"), ZoneId.of("UTC"))
        val lines = csvLines(makeBundle(emailAddress = ""), clock)
        assertFalse(lines[4].contains("Yes"), "Email Notify must be blank when emailAddress is empty")
        val parts = lines[4].split(",")
        assertEquals("", parts[7].trim(), "EMAIL 1 NOTIFY must be blank for empty emailAddress")
    }

    @Test
    fun `AC-email-02 — non-blank emailAddress writes Yes + address + subject`() {
        val clock = Clock.fixed(Instant.parse("2026-12-11T10:00:00Z"), ZoneId.of("UTC"))
        val lines = csvLines(makeBundle(emailAddress = "driver@test.com", emailSubject = "iZinga payout"), clock)
        val parts = lines[4].split(",")
        assertEquals("Yes", parts[7].trim(), "EMAIL 1 NOTIFY must be Yes when emailAddress is provided")
        assertEquals("driver@test.com", parts[8].trim(), "EMAIL 1 ADDRESS must contain the email address")
        assertEquals("iZinga payout", parts[9].trim(), "EMAIL 1 SUBJECT must contain the subject")
    }

    @Test
    fun `AC-email-03 — emailAddress over 100 chars is truncated to 100`() {
        val longAddr = "a".repeat(110) + "@test.com"
        val clock = Clock.fixed(Instant.parse("2026-12-11T10:00:00Z"), ZoneId.of("UTC"))
        val lines = csvLines(makeBundle(emailAddress = longAddr, emailSubject = "sub"), clock)
        val parts = lines[4].split(",")
        // The email address field (index 8) must be exactly 100 chars (take(100) of longAddr)
        val writtenAddr = parts[8].trim()
        assertEquals(100, writtenAddr.length, "Email address must be truncated to 100 chars; got ${writtenAddr.length}")
        assertFalse(lines[4].contains(longAddr), "Full 119-char address must not appear in CSV")
    }

    @Test
    fun `AC-email-04 — emailSubject over 25 chars is truncated to 25`() {
        // "Subject that is definitely longer than twenty-five" → take(25) = "Subject that is definitel"
        val longSubj = "Subject that is definitely longer than twenty-five"
        assertEquals(50, longSubj.length)
        val clock = Clock.fixed(Instant.parse("2026-12-11T10:00:00Z"), ZoneId.of("UTC"))
        val lines = csvLines(makeBundle(emailAddress = "driver@test.com", emailSubject = longSubj), clock)
        val parts = lines[4].split(",")
        val writtenSubj = parts[9].trim()
        assertEquals(25, writtenSubj.length, "Subject must be truncated to 25 chars; got ${writtenSubj.length}")
        assertEquals("Subject that is definitel", writtenSubj, "First 25 chars must match")
    }

    // ── AC-char: NFD + ASCII filter ───────────────────────────────────────────

    @Test
    fun `AC-char-01 — Zoe Ndlovu with umlaut-e becomes Zoe Ndlovu`() {
        val sw = StringWriter()
        PrintWriter(sw).csvAppend("Zoë Ndlovu")
        // ë (U+00EB) → NFD → e + combining diaeresis (U+0308); filter removes U+0308
        assertEquals("Zoe Ndlovu,", sw.toString())
    }

    @Test
    fun `AC-char-02 — emoji in field value is stripped entirely`() {
        val sw = StringWriter()
        PrintWriter(sw).csvAppend("Driver 😀")
        // 😀 (U+1F600) stored as surrogate pair in JVM — both surrogates > U+007E, both filtered out
        // "Driver " → trim → "Driver"
        assertEquals("Driver,", sw.toString())
    }

    @Test
    fun `AC-char-03 — control character (tab) in field value is stripped`() {
        val sw = StringWriter()
        PrintWriter(sw).csvAppend("Driver\tName")
        // TAB = 0x09, outside 0x20..0x7E, filtered out
        assertEquals("DriverName,", sw.toString())
    }
}
