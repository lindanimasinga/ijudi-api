# ADR-039: PAYOUT-MERGE-01 — Merge Duplicate PENDING Payouts on Failed FNB Result

**Status:** Accepted
**Date:** 2026-12-14
**Deciders:** Lindani Masinga (CEO), Backend Developer
**Supersedes:** ADR-028 (extends, does not supersede)

---

## Context

FNB rejects the payout CSV if any row contains an invalid or mismatched account number. When FNB's result is uploaded via `PATCH /recon/messengerPayoutBundle` or `PATCH /recon/shopPayoutBundle`, each PROCESSING payout with `paid=false` is currently reverted to PENDING (ADR-028). A subsequent payout generation (from the next delivered order) creates a NEW PENDING payout, leaving the driver/shop with two PENDING payouts.

This causes two separate rows in the next FNB CSV, fragmenting the payout amount across two transfers. It also makes the CSV harder to audit, and in past cycles has caused FNB to reject the second row when the driver's daily limit was already reached by the first.

CEO verbal instruction: "the logic should merge pending payouts into one. The failed payout is merged to a newly created payout if exist."

---

## Decisions

### D-01: Survivor = Newest PENDING by createdDate

When merging, the newest PENDING payout (highest `createdDate`) is the survivor. The older ones are absorbed. Rationale: the newest payout is most likely to have the freshest bank details (updated via `refreshPendingPayoutBankDetails`).

### D-02: Absorbed payout stage = MERGED, mergedIntoId set

The absorbed payout is set to `PayoutStage.MERGED` with `mergedIntoId` pointing to the survivor's id. This is a terminal stage — it will never be retried or included in a CSV again. The existing `existsByToIdAndOrderId` cross-stage guard already covers MERGED payouts because the query is unscoped (confirmed: no stage filter in the `@Query` annotation).

### D-03: existsByToIdAndOrderId remains unscoped

The `@Query(value = "{ 'toId': ?0, 'orders._id': ?1 }")` in both `MessengerPayoutRepository` and `ShopPayoutRepository` is intentionally unscoped — it covers all payout stages including MERGED. No change required.

### D-04: Merge trigger — updatePayoutStatus paid=false path

When `updatePayoutStatus` processes a PROCESSING payout with `paid=false`:

1. Query `findAllByToIdAndPayoutStage(toId, PENDING)` for the same toId.
2. Sort by `createdDate` descending to find the newest.
3. If non-empty: `mergeIntoSurvivor(absorbed, survivor)`, set `absorbed.payoutStage = MERGED`, `absorbed.mergedIntoId = survivor.id`, save absorbed, save survivor.
4. If empty: revert absorbed payout to PENDING (ADR-028 path, unchanged).

If the merge itself throws, catch and revert absorbed to PENDING (safe fallback).

### D-05: Mobile number backfill in merge

If the survivor's `mobileNumber` is null/blank and the absorbed payout has one, copy it to the survivor. If the survivor already has a mobile number, it is never overwritten.

### D-06: Bank details not overwritten

The survivor always keeps its own bank details. The absorbed payout's bank details are discarded. The survivor's bank details were refreshed at generation time by the existing `refreshPendingPayoutBankDetails` logic.

### D-07: Order deduplication by explicit id comparison

Orders are merged using `survivor.orders.none { s -> s.id == a.id }` — not `Set.add()` — because `Order.hashCode()` is identity-based despite `Order.equals()` being id-based. This is consistent with the existing idempotency guard.

### D-08: Tip deduplication by receiptId

Tips are merged using `survivor.tips?.none { s -> s.receiptId == a.receiptId } != false`. This guards against `Tip.hashCode()` inconsistency: `Tip.equals()` uses `receiptId` only but `Tip.hashCode()` includes `date`, meaning two `Tip` instances with the same `receiptId` but different `date` are NOT deduplicated by `Set.add()`. Explicit `receiptId` comparison is required.

### D-09: generatePayoutForMessengerAndOrder and generatePayoutForShopAndOrder hardened

Both generate methods replace `findByToIdAndPayoutStage(id, PENDING)` (single result, throws `IncorrectResultSizeDataAccessException` when duplicates exist) with `findAllByToIdAndPayoutStage(id, PENDING)`. The first result (newest by createdDate) becomes the target payout. If multiple exist (possible during the transition period before cleanup), extras are inline-merged using the same logic as the fail path.

### D-10: One-off cleanup endpoint

`POST /recon/admin/merge-pending-payouts` (ADMIN-only via `@PreAuthorize("hasRole('ADMIN')")`) scans all PENDING messenger and shop payouts, groups by `toId`, merges any group with 2+ entries, and returns a `MergePendingPayoutsResult` summary. Idempotent — a second call with no duplicates returns zero merges. Lindani triggers this manually after deployment.

---

## Consequences

**Positive:**
- FNB CSV contains at most one PENDING row per driver/shop per cycle, eliminating fragmentation.
- Existing orders and tips from the failed payout are preserved in the survivor, so total payout amounts remain correct.
- Zero data loss: absorbed payouts are archived as MERGED, not deleted.
- generatePayoutForMessengerAndOrder and generatePayoutForShopAndOrder no longer throw when two PENDING payouts exist.

**Risks:**
- MongoDB has no transactions. Survivor is saved after absorbed. If the process crashes between the two saves, the absorbed payout remains MERGED but the survivor does not yet have its orders. The orders will then be missing from the next CSV row. Mitigation: `existsByToIdAndOrderId` is unscoped — a re-run of payout generation will not add the orders again, but `mergePendingPayouts()` can be called a second time safely since it only acts on groups with 2+ PENDING payouts (and the absorbed payout is now MERGED, not PENDING).
- Two PROCESSING payouts for the same toId (possible if the scheduler runs twice): handled by the sequential forEach loop which queries PENDING once per PROCESSING payout. The second PROCESSING payout's merge will also succeed if a PENDING survivor exists at that point.

---

## Test Coverage

| Test | AC | File |
|---|---|---|
| Messenger paid=false → merge into PENDING survivor | AC-08 | PendingPayoutMergeTest |
| Messenger paid=false → no PENDING → reverts to PENDING | AC-09 | PendingPayoutMergeTest |
| Shop paid=false → merge into PENDING survivor | AC-10 | PendingPayoutMergeTest |
| Shop paid=false → no PENDING → reverts to PENDING | AC-11 | PendingPayoutMergeTest |
| 2 PROCESSING payouts same toId | AC-12 | PendingPayoutMergeTest |
| mergedIntoId set correctly | AC-13 | PendingPayoutMergeTest |
| emailSent reset after merge | AC-14 | PendingPayoutMergeTest |
| Bank details not overwritten | AC-15 | PendingPayoutMergeTest |
| Tip dedup by receiptId | AC-16 | PendingPayoutMergeTest |
| Order dedup by id | AC-17 | PendingPayoutMergeTest |
| Mobile backfill | AC-18/18b | PendingPayoutMergeTest |
| mergePendingPayouts summary correct | AC-21 | PendingPayoutMergeTest |
| mergePendingPayouts idempotent | AC-22/22b | PendingPayoutMergeTest |
| GAP-3 fail path unchanged (no PENDING) | — | PayoutFailureStatusUpdateTest |
| FEAT-001 fail path mock updated | — | PayoutCompletionNotificationTest |
| IDEMPOTENCY tests updated | — | ReconServiceImplIdempotencyTest |
| CrossStageGuard test updated | — | CrossStageGuardPayoutTest |

---

## Implementation Notes

- `PayoutStage.MERGED` added to `izinga-recon/src/main/kotlin/io/curiousoft/izinga/recon/payout/Payout.kt`
- `Payout.mergedIntoId: String? = null` added to abstract `Payout` class
- `MergePendingPayoutsResult` and `MergeEntry` data classes added to `ReconService.kt`
- `mergePendingPayouts()` added to `ReconService` interface and implemented in `ReconServiceImpl`
- Helper methods `mergeMessengerPayoutIntoSurvivor` and `mergeShopPayoutIntoSurvivor` added to `ReconServiceImpl`
- `POST /recon/admin/merge-pending-payouts` added to `ReconController`
- All existing tests updated for `findAllByToIdAndPayoutStage` signature changes
