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
import java.time.OffsetDateTime
import java.time.format.DateTimeFormatter


class WriteCsvToResponse

    private val LOGGER = LoggerFactory.getLogger(WriteCsvToResponse::class.java)

    /** Pattern: +27 or 27 followed by exactly 9 digits (international cellphone format). */
    private val CELLPHONE_INTL = Regex("^(\\+27|27)(\\d{9})$")

    /** FNB BInSol field-width limit for Recipient Name, Own Reference, Recipient Reference (AN20). */
    private const val MAX_REF_LENGTH = 20

    fun payoutBundleToCsv(writer: PrintWriter, payoutBundle: PayoutBundle) {
        try {
            getStatefulBean(writer, payoutBundle.payouts)
        } catch (ex: CsvException) {
            LOGGER.error("Error mapping Bean to CSV", ex)
        }
    }

    private fun getStatefulBean(writer: PrintWriter, payouts: List<Payout>): StatefulBeanToCsv<Payout> {
        //add headers for fnb
        writer.append("BInSol - U ver 1.00,,,,,,,,,,,,,,,,,,,,,,,,,,,,,,,,,,,\n")
        writer.append("${OffsetDateTime.now().format(DateTimeFormatter.ofPattern("dd-MM-YYYY"))},,,,,,,,,,,,,,,,,,,,,,,,,,,,,,,,,,,\n")
        writer.append("62900076119,,,,,,,,,,,,,,,,,,,,,,,,,,,,,,,,,,,\n")
        val mapStrategy: ColumnPositionMappingStrategy<Payout> = ColumnPositionMappingStrategy<Payout>()
        mapStrategy.type = Payout::class.java
        writer.csvAppend("RECIPIENT NAME","RECIPIENT ACCOUNT","RECIPIENT ACCOUNT TYPE","BRANCHCODE","AMOUNT","OWN REFERENCE","RECIPIENT REFERENCE","EMAIL 1 NOTIFY","EMAIL 1 ADDRESS","EMAIL 1 SUBJECT","EMAIL 2 NOTIFY","EMAIL 2 ADDRESS","EMAIL 2 SUBJECT","EMAIL 3 NOTIFY","EMAIL 3 ADDRESS","EMAIL 3 SUBJECT","EMAIL 4 NOTIFY","EMAIL 4 ADDRESS","EMAIL 4 SUBJECT","EMAIL 5 NOTIFY","EMAIL 5 ADDRESS","EMAIL 5 SUBJECT","FAX 1 NOTIFY","FAX 1 CODE","FAX 1 NUMBER","FAX 1 SUBJECT","FAX 2 NOTIFY","FAX 2 CODE","FAX 2 NUMBER","FAX 2 SUBJECT","SMS 1 NOTIFY","SMS 1 CODE","SMS 1 NUMBER","SMS 2 NOTIFY","SMS 2 CODE","SMS 2 NUMBER")
        writer.append("\n")
        payouts.forEach {
            // REQ-02: format total as exactly 2 decimal places, HALF_UP, period separator, no thousands separator.
            val amount = it.total.setScale(2, RoundingMode.HALF_UP).toPlainString()
            // REQ-04: truncate name and reference fields to 20 characters (FNB AN20 field-width limit).
            val name = it.toName.take(MAX_REF_LENGTH)
            val ownRef = it.fromReference.take(MAX_REF_LENGTH)
            val recipRef = it.toReference.take(MAX_REF_LENGTH)
            // REQ-05: normalise account number for Send Money (S) and eWallet Pro (D) types.
            val account = resolveAccountNumber(it)
            writer.csvAppend(name, account, it.toType.code, "${it.toBranchCode}", amount, ownRef, recipRef, "yes", it.emailAddress ?: "", it.emailSubject ?: "", "", "", "", "", "", "", "", "", "", "", "", "", "", "", "", "", "", "", "", "", "", "", "", "", "")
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
 * Embedded commas, double-quote characters, and CR/LF characters are stripped from
 * each value before writing, then the value is trimmed of leading/trailing whitespace.
 *
 * Trade-off (see CHANGELOG [1.23.1]): a field value that contained a comma (e.g. a
 * store name "Food & Co, Durban") will have its comma stripped rather than quoted.
 * This is acceptable for FNB payout exports where field values are identifiers, amounts,
 * account numbers, and branch codes — not arbitrary free-form text.
 */
fun PrintWriter.csvAppend(vararg value: String) {
    value.forEach {
        val sanitised = it
            .replace(",", "")
            .replace("\"", "")
            .replace("\r", "")
            .replace("\n", "")
            .trim()
        this.append("$sanitised,")
    }
}
