package io.curiousoft.izinga.recon

import io.curiousoft.izinga.recon.payout.PayoutBundle
import io.curiousoft.izinga.recon.payout.PayoutStage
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
        // REQ-03: exclude zero/negative-total payouts — they remain PENDING for the next cycle.
        val (included, excluded) = bundle.payouts.partition { it.total.signum() > 0 }
        if (excluded.isNotEmpty()) {
            logger.info("shop-payout-bundle: excluding {} payout(s) with zero or negative total — they remain PENDING", excluded.size)
        }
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
        // REQ-03: exclude zero/negative-total payouts — they remain PENDING for the next cycle.
        val (included, excluded) = bundle.payouts.partition { it.total.signum() > 0 }
        if (excluded.isNotEmpty()) {
            logger.info("messenger-payout-bundle: excluding {} payout(s) with zero or negative total — they remain PENDING", excluded.size)
        }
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
        // REQ-03: exclude zero/negative-total payouts — they remain PENDING for the next cycle.
        val (included, excluded) = bundle.payouts.partition { it.total.signum() > 0 }
        if (excluded.isNotEmpty()) {
            logger.info("ambassador-payout-bundle: excluding {} payout(s) with zero or negative total — they remain PENDING", excluded.size)
        }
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
        // REQ-03: exclude zero/negative-total payouts — they remain PENDING for the next cycle.
        val (included, excluded) = bundle.payouts.partition { it.total.signum() > 0 }
        if (excluded.isNotEmpty()) {
            logger.info("referral-partner-payout-bundle: excluding {} payout(s) with zero or negative total — they remain PENDING", excluded.size)
        }
        val filteredBundle = PayoutBundle(type = bundle.type, payouts = included, createdBy = "izinga-system")
        payoutBundleToCsv(response.writer, filteredBundle)
        included.forEach { it.payoutStage = PayoutStage.PROCESSING }
        reconService.updateBundle(filteredBundle)
    }
}
