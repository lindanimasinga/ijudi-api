package io.curiousoft.izinga.recon.notification;

import io.curiousoft.izinga.commons.repo.StoreRepository
import io.curiousoft.izinga.commons.repo.UserProfileRepo
import io.curiousoft.izinga.recon.ReconService
import io.curiousoft.izinga.recon.payout.AmbassadorPayout
import io.curiousoft.izinga.recon.payout.Payout
import io.curiousoft.izinga.recon.payout.PayoutStage
import io.curiousoft.izinga.recon.payout.repo.AmbassadorPayoutRepository
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.http.HttpEntity
import org.springframework.http.HttpHeaders
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Service
import org.springframework.web.client.RestTemplate

@Service
internal class DailyPayoutEmailNotificationService(
        val userProfileRepo: UserProfileRepo,
        val storeRepository: StoreRepository,
        val reconService: ReconService,
        val ambassadorPayoutRepository: AmbassadorPayoutRepository,
        @Value("\${mailersend.apikey}") val apiKey: String,
        @Value("\${mailersend.template.daily-payout}") val dailyPayoutTemplate: String,
        @Value("\${mailersend.template.ambassador-payout}") val ambassadorPayoutTemplate: String,
        // ONB-EWALLET-01b REQ-03: private lambda injected for testability; null → production HTTP sender.
        // private visibility can safely reference the internal EmailRequest type.
        private val mailSenderOverride: ((EmailRequest) -> Unit)? = null) {

    private val logger = LoggerFactory.getLogger(DailyPayoutEmailNotificationService::class.java)
    private val restTemplate = RestTemplate()

    @Scheduled(cron = "0 0 17 1/1 * ?") // every day at 5pm
    fun notifyDailyPayouts() {
        val shopPayouts = reconService.getCurrentPayoutBundleForShops()
        val messagerPayouts = reconService.getCurrentPayoutBundleForMessenger()

        // ONB-EWALLET-01b REQ-03: process each payout individually with per-send isolation.
        // updateBundle is always called for both bundles regardless of send outcome.
        shopPayouts.payouts
            .filter { !it.emailSent }
            .forEach { sendPayoutEmail(it) }

        messagerPayouts.payouts
            .filter { !it.emailSent }
            .forEach { sendPayoutEmail(it) }

        reconService.updateBundle(shopPayouts)
        reconService.updateBundle(messagerPayouts)

        processAmbassadorPayouts()
    }

    private fun processAmbassadorPayouts() {
        // Ambassador payouts are included in the daily payout bundle but email notification is
        // intentionally disabled pending MailerSend template creation (PLACEHOLDER_AMBASSADOR_PAYOUT_TEMPLATE).
        // Enable sendAmbassadorPayoutEmail() here once the template ID is live.
        val pendingAmbassadorPayouts = ambassadorPayoutRepository.findByPayoutStage(PayoutStage.PENDING)
        pendingAmbassadorPayouts.forEach { payout ->
            ambassadorPayoutRepository.save(payout)
        }
    }

    /**
     * ONB-EWALLET-01b REQ-03: Sends a payout notification email for a single payout.
     *
     * - If the payout has no email address (null or blank), skips silently at DEBUG level.
     *   emailSent is left as false (default) so the payout is still processed for disbursement.
     * - Each individual send attempt is wrapped in try/catch so a MailerSend failure on one
     *   payout does not abort the loop for the remaining payouts.
     * - emailSent is set to true only when the send call returns successfully.
     * - PII: only payout ID (not email address or phone) is logged at WARN/ERROR level.
     */
    private fun sendPayoutEmail(payout: Payout) {
        val emailAddress = payout.emailAddress?.takeIf { it.isNotBlank() }
        if (emailAddress == null) {
            logger.debug("Skipping payout email for payoutId={} — no email address on file", payout.id)
            // emailSent remains false; payout disbursement is unaffected
            return
        }
        try {
            val emailMessage = EmailRequest()
            emailMessage.template_id = dailyPayoutTemplate
            emailMessage.to = listOf(To(emailAddress))
            emailMessage.personalization = listOf(Personalization(emailAddress, Data(payout)))
            postEmail(emailMessage)
            payout.emailSent = true
        } catch (e: Exception) {
            logger.error("Failed to send payout email for payoutId={}", payout.id, e)
            // emailSent remains false; loop continues to next payout
        }
    }

    private fun postEmail(emailMessage: EmailRequest) {
        val sender = mailSenderOverride ?: { req ->
            val headers = HttpHeaders()
            headers["Content-Type"] = "application/json"
            headers["Authorization"] = "Bearer $apiKey"
            val entity: HttpEntity<EmailRequest> = HttpEntity(req, headers)
            val uri = java.net.URI("https://api.mailersend.com/v1/email")
            restTemplate.postForEntity(uri, entity, String::class.java)
        }
        sender(emailMessage)
    }
}
