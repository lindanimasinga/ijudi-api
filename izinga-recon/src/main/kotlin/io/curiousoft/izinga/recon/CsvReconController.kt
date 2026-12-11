package io.curiousoft.izinga.recon

import io.curiousoft.izinga.recon.payout.Payout
import io.curiousoft.izinga.recon.payout.PayoutBundle
import io.curiousoft.izinga.recon.payout.PayoutStage
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import org.springframework.security.access.prepost.PreAuthorize
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import jakarta.servlet.http.HttpServletResponse

@RestController
@RequestMapping("/reconcsv")
class CsvReconController(val reconService: ReconService) {

    private val logger = LoggerFactory.getLogger(CsvReconController::class.java)

    @PreAuthorize("hasRole('ADMIN')")
    @GetMapping(value = ["/shop-payout-bundle"] , produces = ["application/csv"])
    fun shopPayoutBundle(response: HttpServletResponse) {
        response.apply {
            contentType = "application/csv"
            addHeader("Content-Disposition", "attachment; filename=\"shop-payout-bundle.csv\"")
        }
        val bundle = reconService.getCurrentPayoutBundleForShops()
        val included = partitionWritable(bundle.payouts, "shop-payout-bundle", logger)
        val filteredBundle = PayoutBundle(type = bundle.type, payouts = included, createdBy = "izinga-system")
        payoutBundleToCsv(response.writer, filteredBundle)
        included.forEach { it.payoutStage = PayoutStage.PROCESSING }
        reconService.updateBundle(filteredBundle)
    }

    @PreAuthorize("hasRole('ADMIN')")
    @GetMapping(value = ["/messenger-payout-bundle"], produces = ["application/csv"])
    fun messengerPayoutBundle(response: HttpServletResponse) {
        val bundle = reconService.getCurrentPayoutBundleForMessenger()
        response.contentType = "application/csv"
        val fileName = "messenger-payout-bundle-${bundle.createdDate}.csv"
        response.addHeader("Content-Disposition", "attachment; filename=\"${fileName}\"")
        val included = partitionWritable(bundle.payouts, "messenger-payout-bundle", logger)
        val filteredBundle = PayoutBundle(type = bundle.type, payouts = included, createdBy = "izinga-system")
        payoutBundleToCsv(response.writer, filteredBundle)
        included.forEach { it.payoutStage = PayoutStage.PROCESSING }
        reconService.updateBundle(filteredBundle)
    }

    @PreAuthorize("hasRole('ADMIN')")
    @GetMapping(value = ["/ambassador-payout-bundle"], produces = ["application/csv"])
    fun ambassadorPayoutBundle(response: HttpServletResponse) {
        val bundle = reconService.getCurrentPayoutBundleForAmbassadors()
        response.contentType = "application/csv"
        val fileName = "ambassador-payout-bundle-${bundle.createdDate}.csv"
        response.addHeader("Content-Disposition", "attachment; filename=\"${fileName}\"")
        val included = partitionWritable(bundle.payouts, "ambassador-payout-bundle", logger)
        val filteredBundle = PayoutBundle(type = bundle.type, payouts = included, createdBy = "izinga-system")
        payoutBundleToCsv(response.writer, filteredBundle)
        included.forEach { it.payoutStage = PayoutStage.PROCESSING }
        reconService.updateBundle(filteredBundle)
    }

    @PreAuthorize("hasRole('ADMIN')")
    @GetMapping(value = ["/referral-partner-payout-bundle"], produces = ["application/csv"])
    fun referralPartnerPayoutBundle(response: HttpServletResponse) {
        val bundle = reconService.getCurrentPayoutBundleForReferralPartners()
        response.contentType = "application/csv"
        val fileName = "referral-partner-payout-bundle-${bundle.createdDate}.csv"
        response.addHeader("Content-Disposition", "attachment; filename=\"${fileName}\"")
        val included = partitionWritable(bundle.payouts, "referral-partner-payout-bundle", logger)
        val filteredBundle = PayoutBundle(type = bundle.type, payouts = included, createdBy = "izinga-system")
        payoutBundleToCsv(response.writer, filteredBundle)
        included.forEach { it.payoutStage = PayoutStage.PROCESSING }
        reconService.updateBundle(filteredBundle)
    }
}

/**
 * REQ-03 / REQ-account / REQ-branch: shared partition helper used by all 4 CSV export endpoints.
 *
 * Returns the list of payouts that are safe to write to the FNB CSV file and flip to
 * PROCESSING. A payout is excluded (stays PENDING) when any of the following is true:
 *   - total <= 0  (zero/negative total — will be retried next cycle)
 *   - toAccountNumber is blank or whitespace (FNB would reject the row)
 *   - toBranchCode is blank or whitespace, AND account type is not eWallet (S) or Send Money (D).
 *     For type S/D rows, a blank or wrong branch is overridden to 250655 at write time
 *     (FNB Universal Branch Code), so the row is still valid and must NOT be excluded.
 *
 * Logging:
 *   - One INFO per call summarising excluded counts (by reason).
 *   - One WARN per invalid-account/branch payout containing the payout id only.
 *     Account numbers and phone numbers are NEVER logged.
 */
internal fun partitionWritable(payouts: List<Payout>, bundleType: String, logger: Logger): List<Payout> {
    val (posTotal, zeroOrNeg) = payouts.partition { it.total.signum() > 0 }
    val (valid, invalidAcct) = posTotal.partition {
        val isEwallet = it.toType.code == "S" || it.toType.code == "D"
        it.toAccountNumber.isNotBlank() && (isEwallet || it.toBranchCode.isNotBlank())
    }
    if (zeroOrNeg.isNotEmpty()) {
        logger.info("{}: {} payout(s) with zero or negative total excluded — stay PENDING", bundleType, zeroOrNeg.size)
    }
    invalidAcct.forEach { p ->
        logger.warn("{}: excluding payout {} — blank account number or branch code, stays PENDING", bundleType, p.id)
    }
    if (invalidAcct.isNotEmpty()) {
        logger.info("{}: {} payout(s) excluded due to missing account or branch code — stay PENDING", bundleType, invalidAcct.size)
    }
    return valid
}
