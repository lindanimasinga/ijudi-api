package io.curiousoft.izinga.commons.notification

import io.curiousoft.izinga.commons.model.BankAccType
import java.math.BigDecimal

/**
 * Port for notifying users when payout generation cannot proceed due to missing profile data,
 * and for notifying drivers when their payout completes.
 *
 * Defined in izinga-commons so that izinga-recon can accept it via constructor injection
 * without a compile-time coupling to izinga-messaging.
 *
 * Live implementation: [io.curiousoft.izinga.messaging.whatsapp.WhatsappNotificationService]
 * in izinga-messaging, registered as a Spring bean and wired at runtime by izinga-ordermanager.
 */
interface PayoutNotificationPort {

    /**
     * Notifies a driver/messenger that their bank details are missing and payout generation
     * was skipped for their account.
     *
     * Template: `driver_missing_bank_details` — LIVE (Meta returned HTTP 200 in UAT).
     * Implementations MUST absorb all exceptions internally (log-and-swallow) so that any
     * transient WhatsApp API failure never propagates to the payout generation path.
     *
     * Implementations SHOULD throttle repeated notifications per [recipientId] to avoid
     * spamming the driver on every scheduler run (ADR-028: 24-hour cooldown window).
     *
     * @param mobileNumber normalised or raw mobile number of the driver (normalisation applied internally).
     * @param driverName   display name of the driver (or a fallback like "Driver").
     * @param recipientId  the driver's UserProfile id — used for throttle key; must not be a phone number.
     */
    fun notifyDriverMissingBankDetails(mobileNumber: String, driverName: String, recipientId: String)

    /**
     * Notifies a store owner that their store has no bank details on file and payout generation
     * was skipped for the store.
     *
     * Template: `store_missing_bank_details`
     * IMPORTANT: This template is pending Meta Business approval (the Meta API returned HTTP 400
     * in UAT). Until the template is approved, the WhatsApp API call will fail with a "template
     * not found" error — implementations MUST absorb all exceptions internally (log-and-swallow)
     * so that a missing template never propagates to the payout generation path.
     *
     * Implementations SHOULD throttle repeated notifications per [recipientId] (ADR-028).
     *
     * Suggested template body (UTILITY category, en, single BODY TEXT parameter + URL button):
     *   "Hi {{1}}, your iZinga store payout is ready but we could not send it because your bank
     *    details are missing. Please log in to izinga.co.za to add your bank details."
     *   Button: "Update Profile" -> https://izinga.co.za
     *
     * @param mobileNumber normalised or raw mobile number of the store owner.
     * @param storeName    display name of the store (or a fallback like "Store").
     * @param recipientId  the store's id — used for throttle key; must not be a phone number.
     */
    fun notifyStoreMissingBankDetails(mobileNumber: String, storeName: String, recipientId: String)

    /**
     * FEAT-001 / EWALLET-HELP-01: Notifies a driver/messenger that their payout has been completed.
     *
     * Dispatch rules (ADR-038):
     *   - [bankAccType] == [BankAccType.EWALLET] → dispatch template `driver_payout_completed_ewallet`
     *     (UTILITY, en, BODY-only, two TEXT params: {{1}} = driver name, {{2}} = amount).
     *     If Meta returns a non-2xx response, log the status + error body and fall back to `driver_payout_completed_v2`.
     *     If [IOException] is thrown (ambiguous — Meta may have accepted), log and return; do NOT fall back.
     *   - All other types → dispatch `driver_payout_completed_v2` unchanged.
     *
     * Template: `driver_payout_completed_v2` — UTILITY category, en, two BODY TEXT parameters:
     *   {{1}} = driver name, {{2}} = amount paid (formatted as plain decimal, e.g. "103.00")
     * Template body: "Hi {{1}}, your iZinga payout of R{{2}} has been processed and is on its way
     *   to your bank account."
     * Note: `driver_payout_completed` (v1) was deactivated on Meta due to a Cloud API rejection
     *   bug (Meta error #132001 "template does not exist in translation") despite showing "Active"
     *   in Business Manager. This v2 template replaces it with identical body text and parameters.
     *
     * Implementations MUST absorb all exceptions internally (log-and-swallow) so that any
     * transient WhatsApp API failure never propagates to the payout status update path.
     *
     * Cooldown key is scoped per payout ([recipientId] = payout ID, not driver ID), so a driver
     * completing two payouts within 24 hours receives both notifications. This is an intentional
     * design decision (FEAT-001 ADR-032) — using the payout ID avoids the per-driver suppression
     * tradeoff noted in the architect's review.
     *
     * Go-live gate (ADR-038): `driver_payout_completed_ewallet` MUST be Active in Meta Business
     * Manager before this change is released to production. Until then the fallback safely sends v2.
     *
     * @param mobileNumber normalised or raw mobile number of the driver.
     * @param driverName   display name of the driver (or fallback "Driver").
     * @param amountPaid   the total amount paid out in this payout.
     * @param recipientId  the payout's id — used as the throttle key (per-payout, not per-driver).
     * @param bankAccType  the bank account type of the payout recipient. Callers MUST pass this
     *                     explicitly (no default). Legacy Mongo docs that deserialize with a null
     *                     [MessengerPayout.toType] should be passed [BankAccType.CHEQUE] as the fallback.
     */
    fun notifyDriverPayoutCompleted(
        mobileNumber: String,
        driverName: String,
        amountPaid: BigDecimal,
        recipientId: String,
        bankAccType: BankAccType
    )
}