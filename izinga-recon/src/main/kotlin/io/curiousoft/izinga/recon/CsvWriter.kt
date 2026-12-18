package io.curiousoft.izinga.recon

import com.opencsv.CSVWriter
import com.opencsv.bean.ColumnPositionMappingStrategy
import com.opencsv.bean.StatefulBeanToCsv
import com.opencsv.bean.StatefulBeanToCsvBuilder
import com.opencsv.exceptions.CsvException
import io.curiousoft.izinga.recon.payout.Payout
import io.curiousoft.izinga.recon.payout.PayoutBundle
import org.slf4j.LoggerFactory
import java.io.PrintWriter
import java.math.RoundingMode
import java.text.Normalizer
import java.time.Clock
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter


class WriteCsvToResponse

    private val LOGGER = LoggerFactory.getLogger(WriteCsvToResponse::class.java)

    /** Pattern: +27 or 27 followed by exactly 9 digits (international cellphone format). */
    private val CELLPHONE_INTL = Regex("^(\\+27|27)(\\d{9})$")

    /** FNB BInSol field-width limit for Recipient Name, Own Reference, Recipient Reference (AN20). */
    private const val MAX_REF_LENGTH = 20

    /** FNB BInSol field-width limit for Email Address (AN100). */
    private const val MAX_EMAIL_ADDR_LENGTH = 100

    /** FNB BInSol field-width limit for Email Subject (AN25). */
    private const val MAX_EMAIL_SUBJ_LENGTH = 25

    /**
     * FNB Universal Branch Code for eWallet (type code `S`) and Send Money (type code `D`)
     * recipients. FNB SA CSV Import Guide: "For Payments to eWallet or Send Money recipients,
     * please use the FNB Universal Branch Code: 250655". Any other branch code stored on a
     * type-S or type-D payout is overridden to this value at write time.
     */
    private const val FNB_EWALLET_BRANCH = "250655"

    /**
     * FNB Payment Action Date must be in SA local time (Africa/Johannesburg = UTC+2).
     * Server runs UTC; without an explicit zone the date would roll over at midnight UTC
     * (22:00 SAST) instead of midnight SAST, causing a one-day error for two hours each
     * night.
     */
    private val SA_ZONE: ZoneId = ZoneId.of("Africa/Johannesburg")

    /**
     * FNB accepted date format: DD-MM-CCYY.
     * IMPORTANT: lowercase yyyy = calendar year (2026). Uppercase YYYY = ISO week-based
     * year — on 2026-12-27..31 it would emit 2027, scheduling every payment a year late.
     */
    private val DATE_FORMATTER: DateTimeFormatter = DateTimeFormatter.ofPattern("dd-MM-yyyy")

    /**
     * Write payout bundle to CSV in FNB BInSol format.
     *
     * @param clock Injected clock for action date — defaults to system clock.
     *              Pass a fixed clock in tests to verify SAST date rollover behaviour.
     */
    fun payoutBundleToCsv(writer: PrintWriter, payoutBundle: PayoutBundle, clock: Clock = Clock.systemDefaultZone()) {
        try {
            getStatefulBean(writer, payoutBundle.payouts, clock)
        } catch (ex: CsvException) {
            LOGGER.error("Error mapping Bean to CSV", ex)
        }
    }

    private fun getStatefulBean(writer: PrintWriter, payouts: List<Payout>, clock: Clock): StatefulBeanToCsv<Payout> {
        // REQ-date: Use SA local date, not UTC, for the FNB Payment Action Date.
        val dateStr = LocalDate.now(clock.withZone(SA_ZONE)).format(DATE_FORMATTER)
        //add headers for fnb
        writer.append("BInSol - U ver 1.00,,,,,,,,,,,,,,,,,,,,,,,,,,,,,,,,,,,\n")
        writer.append("$dateStr,,,,,,,,,,,,,,,,,,,,,,,,,,,,,,,,,,,\n")
        writer.append("62900076119,,,,,,,,,,,,,,,,,,,,,,,,,,,,,,,,,,,\n")
        val mapStrategy: ColumnPositionMappingStrategy<Payout> = ColumnPositionMappingStrategy<Payout>()
        mapStrategy.type = Payout::class.java
        writer.csvAppend("RECIPIENT NAME","RECIPIENT ACCOUNT","RECIPIENT ACCOUNT TYPE","BRANCHCODE","AMOUNT","OWN REFERENCE","RECIPIENT REFERENCE","EMAIL 1 NOTIFY","EMAIL 1 ADDRESS","EMAIL 1 SUBJECT","EMAIL 2 NOTIFY","EMAIL 2 ADDRESS","EMAIL 2 SUBJECT","EMAIL 3 NOTIFY","EMAIL 3 ADDRESS","EMAIL 3 SUBJECT","EMAIL 4 NOTIFY","EMAIL 4 ADDRESS","EMAIL 4 SUBJECT","EMAIL 5 NOTIFY","EMAIL 5 ADDRESS","EMAIL 5 SUBJECT","FAX 1 NOTIFY","FAX 1 CODE","FAX 1 NUMBER","FAX 1 SUBJECT","FAX 2 NOTIFY","FAX 2 CODE","FAX 2 NUMBER","FAX 2 SUBJECT","SMS 1 NOTIFY","SMS 1 CODE","SMS 1 NUMBER","SMS 2 NOTIFY","SMS 2 CODE","SMS 2 NUMBER")
        writer.append("\n")
        payouts.forEach { payout ->
            // REQ-02: format total as exactly 2 decimal places, HALF_UP, period separator, no thousands separator.
            val amount = payout.total.setScale(2, RoundingMode.HALF_UP).toPlainString()
            // REQ-04: truncate name and reference fields to 20 characters (FNB AN20 field-width limit).
            val name = payout.toName.take(MAX_REF_LENGTH)
            val ownRef = payout.fromReference.take(MAX_REF_LENGTH)
            val recipRef = payout.toReference.take(MAX_REF_LENGTH)
            // REQ-05: normalise account number for Send Money (S) and eWallet Pro (D) types.
            val account = resolveAccountNumber(payout)
            // REQ-email: write email notification columns only when an address is supplied.
            // FNB guide: Email Notify "Yes" (AN3), Email Address (AN100), Email Subject (AN25).
            // Fees are charged per notification — always blank when no address is present.
            val (emailNotify, emailAddr, emailSubj) = if (!payout.emailAddress.isNullOrBlank()) {
                Triple(
                    "Yes",
                    payout.emailAddress!!.take(MAX_EMAIL_ADDR_LENGTH),
                    (payout.emailSubject ?: "").take(MAX_EMAIL_SUBJ_LENGTH)
                )
            } else {
                Triple("", "", "")
            }
            writer.csvAppend(name, account, payout.toType.code, resolveBranchCode(payout), amount, ownRef, recipRef,
                emailNotify, emailAddr, emailSubj,
                "", "", "", "", "", "", "", "", "", "", "", "",   // EMAIL 2-5 (3 cols × 4 = 12)
                "", "", "", "", "", "", "", "",                    // FAX 1-2  (4 cols × 2 = 8)
                "", "", "", "", "", ""                             // SMS 1-2  (3 cols × 2 = 6)
            )
            writer.append("\n")
        }
        return StatefulBeanToCsvBuilder<Payout>(writer)
            .withQuotechar(CSVWriter.DEFAULT_QUOTE_CHARACTER)
            //.withMappingStrategy(mapStrategy)
            .withSeparator(',')
            .build()
    }

    /**
     * REQ-05: Normalise account number for Send Money (S) and eWallet Pro (D) account types.
     * Converts +27XXXXXXXXX or 27XXXXXXXXX (international cellphone format) to 0XXXXXXXXX.
     * For type-1 (current/cheque) accounts that look like a cellphone: logs a WARN with the
     * payout ID only (no phone number) and writes the value as-is — do not error or skip the row.
     * All other account types are written as-is.
     */
    /**
     * REQ-branch: For eWallet (type code `S`) and Send Money (type code `D`) recipients,
     * always write FNB Universal Branch Code 250655, regardless of the stored value.
     * When the stored branch differs, logs a WARN with the payout id only — no account
     * or branch values are logged.
     * All other account types use the stored branch code unchanged.
     */
    private fun resolveBranchCode(payout: Payout): String {
        val code = payout.toType.code
        if (code == "S" || code == "D") {
            if (payout.toBranchCode != FNB_EWALLET_BRANCH) {
                LOGGER.warn("payout {} branch overridden to 250655 for eWallet/Send Money", payout.id)
            }
            return FNB_EWALLET_BRANCH
        }
        return payout.toBranchCode
    }

    private fun resolveAccountNumber(payout: Payout): String {
        val acc = payout.toAccountNumber
        val code = payout.toType.code
        if (code == "S" || code == "D") {
            val match = CELLPHONE_INTL.find(acc)
            if (match != null) {
                return "0${match.groupValues[2]}"
            }
        } else if (code == "1") {
            if (CELLPHONE_INTL.matches(acc)) {
                LOGGER.warn(
                    "payout {} has type-1 (cheque/current) account matching cellphone pattern — written as-is; correct account type manually",
                    payout.id
                )
            }
        }
        return acc
    }

/**
 * REQ-01: Revert BUG-7 (commit 2bca9bb4) RFC 4180 quoting — FNB BInSol rejects
 * double-quoted fields with error 1506 "Invalid Item Amount".
 *
 * Fields are written unquoted with a plain `,` separator and no trailing space.
 * Sanitisation pipeline per field (applied in order):
 *   1. Strip embedded commas, double-quotes, CR, LF.
 *   2. Unicode NFD normalisation: decomposes accented characters into base + combining marks
 *      (e.g. é → e + U+0301). This enables step 3 to recover the base letter.
 *   3. Filter to printable ASCII only (code points 0x20–0x7E). Combining marks, non-ASCII
 *      characters, control characters (0x00–0x1F, 0x7F), and characters outside Basic Latin
 *      are all removed. Examples: é→e, ë→e, 😀→(dropped).
 *   4. Trim leading/trailing whitespace.
 *
 * Trade-off (see CHANGELOG [1.23.1]): a field value that contained a comma (e.g. a store
 * name "Food & Co, Durban") will have its comma stripped rather than quoted. This is
 * acceptable for FNB payout exports where field values are identifiers, amounts, account
 * numbers, and branch codes.
 */
fun PrintWriter.csvAppend(vararg value: String) {
    value.forEach { field ->
        val stripped = field
            .replace(",", "")
            .replace("\"", "")
            .replace("\r", "")
            .replace("\n", "")
        val normalized = Normalizer.normalize(stripped, Normalizer.Form.NFD)
        val sanitised = normalized.filter { c -> c.code in 0x20..0x7E }.trim()
        this.append("$sanitised,")
    }
}
