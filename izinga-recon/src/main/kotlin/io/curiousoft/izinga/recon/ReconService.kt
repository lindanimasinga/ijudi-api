package io.curiousoft.izinga.recon

import io.curiousoft.izinga.commons.model.Order
import io.curiousoft.izinga.commons.model.UserProfile
import io.curiousoft.izinga.commons.profile.events.ProfileUpdatedEvent
import io.curiousoft.izinga.commons.referral.ReferralCommissionType
import io.curiousoft.izinga.recon.payout.*
import io.curiousoft.izinga.recon.payout.PayoutGenerationOutcome
import java.math.BigDecimal
import java.util.*

/**
 * ADR-039: Summary result returned by [ReconService.mergePendingPayouts].
 *
 * @param messengerPayoutsExamined Total PENDING messenger payout documents scanned.
 * @param messengerMergesPerformed Number of messenger payout groups where extras were merged.
 * @param shopPayoutsExamined      Total PENDING shop payout documents scanned.
 * @param shopMergesPerformed      Number of shop payout groups where extras were merged.
 * @param mergedEntries            One entry per toId where a merge was performed.
 * @param messengerRepairsPerformed Number of messenger survivors that had missing orders/tips re-attached.
 * @param shopRepairsPerformed      Number of shop survivors that had missing orders re-attached.
 * @param orphanedMergedEntries     MERGED payouts whose survivor is no longer PENDING — listed for manual review.
 */
data class MergePendingPayoutsResult(
    val messengerPayoutsExamined: Int,
    val messengerMergesPerformed: Int,
    val shopPayoutsExamined: Int,
    val shopMergesPerformed: Int,
    val mergedEntries: List<MergeEntry>,
    val messengerRepairsPerformed: Int = 0,
    val shopRepairsPerformed: Int = 0,
    val orphanedMergedEntries: List<OrphanedMergeEntry> = emptyList()
)

/**
 * ADR-039: Describes a MERGED payout whose [mergedIntoId] points to a payout that is no longer PENDING.
 * Listed in [MergePendingPayoutsResult.orphanedMergedEntries] for Lindani to review.
 * Not modified by the cleanup endpoint — only surfaced.
 *
 * @param survivorStage "NOT_FOUND" when the survivor document is missing; otherwise the stage name
 *                      (e.g. "PROCESSING", "COMPLETED", "VOIDED").
 */
data class OrphanedMergeEntry(
    val toId: String,
    val payoutType: String,
    val mergedPayoutId: String,
    val mergedIntoId: String,
    val survivorStage: String
)

/**
 * ADR-039: Describes one merge operation performed by the cleanup endpoint.
 *
 * @param toId       The recipient id (messenger or shop) whose payouts were merged.
 * @param payoutType "MESSENGER" or "SHOP".
 * @param survivorId The id of the newest PENDING payout that absorbed the others.
 * @param absorbedIds The ids of the payouts now set to MERGED.
 */
data class MergeEntry(
    val toId: String,
    val payoutType: String,
    val survivorId: String,
    val absorbedIds: List<String>
)

interface ReconService {

    /**
     * INTERNAL — batch and event use only. MUST NEVER be annotated @Tool or registered
     * in McpConfig / reachable from caller-facing MCP/HTTP paths.
     * Caller-facing payout lookups must use the caller-identity-gated getAllPayouts().
     *
     * Returns one of three sealed outcomes (ADR-028):
     * - [PayoutGenerationOutcome.Created]      — payout saved; order qualifies.
     * - [PayoutGenerationOutcome.NotApplicable] — order does not qualify (wrong stage, no
     *                                            payment agreement, already included).
     * - [PayoutGenerationOutcome.Deferred]     — missing bank details; will retry next run.
     *
     * MUST NEVER be annotated @Tool — see [PayoutGenerationOutcome] KDoc.
     */
    fun generatePayoutForShopAndOrder(order: Order): PayoutGenerationOutcome<ShopPayout>

    /**
     * INTERNAL — batch and event use only. MUST NEVER be annotated @Tool or registered
     * in McpConfig / reachable from caller-facing MCP/HTTP paths.
     * Caller-facing payout lookups must use the caller-identity-gated getAllPayouts().
     *
     * Returns one of three sealed outcomes (ADR-028):
     * - [PayoutGenerationOutcome.Created]      — payout saved; order qualifies.
     * - [PayoutGenerationOutcome.NotApplicable] — order does not qualify (perm-employed zero-tip,
     *                                            messenger not found, already included).
     * - [PayoutGenerationOutcome.Deferred]     — missing bank details; will retry next run.
     *
     * MUST NEVER be annotated @Tool — see [PayoutGenerationOutcome] KDoc.
     */
    fun generatePayoutForMessengerAndOrder(order: Order): PayoutGenerationOutcome<MessengerPayout>

    fun generatePayoutForAmbassadorAndApproval(driver: UserProfile, ambassador: UserProfile): AmbassadorPayout?

    fun updatePayoutStatus(bundleResponse: PayoutBundleResults)

    fun getAllPayoutBundles(payoutType: PayoutType, from: Date, toDate: Date): List<Payout>

    fun getCurrentPayoutBundleForShops(): PayoutBundle

    fun getCurrentPayoutBundleForMessenger(): PayoutBundle

    fun getCurrentPayoutBundleForAmbassadors(): PayoutBundle

    fun getCurrentPayoutBundleForReferralPartners(): PayoutBundle

    fun getAllPayouts(payoutType: PayoutType, from: Date, toDate: Date, toId: String): List<Payout>

    fun getAllPayoutsForMessengerAdmin(from: Date, toDate: Date, messengerAdminId: String, messengerId: String? = null): List<Payout>

    fun findPayout(bundleId: String, payoutId: String): Payout?
    fun updateBundle(bundle: PayoutBundle)

    fun handleProfileUpdated(event: ProfileUpdatedEvent)

    /**
     * RP-009: Creates a ReferralPartnerPayout for the given partner, amount, and commission type.
     * Performs a dedup check via (commissionType, triggerReferenceId). Returns null (with WARN log)
     * if a payout already exists for the same trigger, or if the partner has no bank details set.
     *
     * @param partnerId          The REFERRAL_PARTNER UserProfile id.
     * @param amount             The commission amount (e.g. 15.00, 100.00, 150.00).
     * @param commissionType     Discriminates RP-006 / RP-007 / RP-008.
     * @param triggerReferenceId customerId (RP-006) or storeId (RP-007/RP-008) — unique per commission type.
     */
    fun generatePayoutForReferralPartner(
        partnerId: String,
        amount: BigDecimal,
        commissionType: ReferralCommissionType,
        triggerReferenceId: String
    ): ReferralPartnerPayout?

    /**
     * RP-009 fallback reconciliation: scans PENDING commission records from all three
     * collections that do not yet have a linked ReferralPartnerPayout and creates payouts
     * for them. Partners without bank details are skipped (WARN log) — they will be picked
     * up on the next reconciliation pass once bank details are set.
     *
     * Safe to call repeatedly — the dedup index prevents duplicates even if called concurrently.
     */
    fun reconcilePendingReferralCommissions()

    /**
     * ADR-039: One-off production cleanup endpoint. Scans all PENDING messenger and shop payouts
     * grouped by [toId]. For any [toId] with two or more PENDING payouts, merges the older ones
     * into the NEWEST PENDING payout (highest [createdDate]) using the same logic as
     * [updatePayoutStatus]. Idempotent: a second call with no duplicate PENDING payouts returns
     * zero merges.
     *
     * ADMIN-only — secured at the controller layer with @PreAuthorize("hasRole('ADMIN')").
     */
    fun mergePendingPayouts(): MergePendingPayoutsResult
}