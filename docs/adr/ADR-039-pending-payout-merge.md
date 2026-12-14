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
3. If non-empty: `mergeIntoSurvivor(absorbed, survivor)`, set `absorbed.payoutStage = MERGED`, `absorbed.mergedIntoId = survivor.id`, **save survivor first, then save absorbed** (see D-04a).
4. If empty: revert absorbed payout to PENDING (ADR-028 path, unchanged).

If the merge itself throws, catch and revert absorbed to PENDING (safe fallback).

### D-04a: Save order rule — context-dependent

The save order depends on the stage of the absorbed payout:

| Context | Absorbed stage | Save order | Crash consequence |
|---|---|---|---|
| `updatePayoutStatus` paid=false | PROCESSING | **Survivor first, then absorbed** | Crash leaves absorbed in PROCESSING — never exported. Orders may be absent from next CSV, but no double-pay. |
| `mergePendingPayouts()` cleanup and inline merge in `generatePayoutFor*` | PENDING | **Absorbed first (MERGED), then survivor** | Crash after absorbed=MERGED leaves survivor without those orders — no double-pay. The repair pass (D-10a) re-attaches them. |

**Never** use absorbed-first when absorbed is PROCESSING: a PROCESSING payout in-flight would remain MERGED indefinitely if survivor is saved but absorbed is not (the orders would be lost from the survivor, since PROCESSING payouts are not re-exported).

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

`POST /recon/admin/merge-pending-payouts` (ADMIN-only via `@PreAuthorize("hasRole('ADMIN')")`) scans all PENDING messenger and shop payouts, groups by `toId`, merges any group with 2+ entries using absorbed-first ordering (see D-04a), runs the repair pass (D-10a), and returns a `MergePendingPayoutsResult` summary. Idempotent — a second call with no duplicates or repairs returns zero merges and zero repairs. Lindani triggers this manually after deployment.

### D-10a: Repair pass in mergePendingPayouts()

After the duplicate-merge phase, the endpoint scans all MERGED payouts and re-attaches any orders/tips missing from their survivor (identified via `mergedIntoId`). This heals any crash gap from the absorbed-first ordering (D-04a).

Rules:
- If `mergedIntoId` points to a PENDING survivor: re-attach missing orders (and tips for messenger) using the same deduplication logic as D-07/D-08. Save survivor. Count as one repair.
- If `mergedIntoId` points to a non-PENDING survivor (PROCESSING, COMPLETED, VOIDED): do not touch it. Add to `orphanedMergedEntries` for Lindani to review.
- If the survivor document is not found: add to `orphanedMergedEntries` with `survivorStage = "NOT_FOUND"`.
- Idempotent: a second run with no missing orders/tips performs 0 repairs.

---

## Consequences

**Positive:**
- FNB CSV contains at most one PENDING row per driver/shop per cycle, eliminating fragmentation.
- Existing orders and tips from the failed payout are preserved in the survivor, so total payout amounts remain correct.
- Zero data loss: absorbed payouts are archived as MERGED, not deleted.
- generatePayoutForMessengerAndOrder and generatePayoutForShopAndOrder no longer throw when two PENDING payouts exist.

**Risks:**
- **MongoDB no-transactions — crash gap in cleanup/inline merge path (absorbed-first):** If the process crashes after `save(absorbed=MERGED)` but before `save(survivor)`, the survivor is missing the absorbed orders. Those orders will be absent from the next CSV, but they cannot be double-paid (the absorbed payout is already MERGED and never exported). Mitigation: the repair pass in `mergePendingPayouts()` (D-10a) re-attaches missing orders idempotently. `existsByToIdAndOrderId` is unscoped so no duplicate guard is bypassed.
- **MongoDB no-transactions — crash gap in updatePayoutStatus path (survivor-first):** If the process crashes after `save(survivor)` but before `save(absorbed=MERGED)`, the absorbed payout remains PROCESSING. It will not be re-exported (PROCESSING payouts are excluded from the PENDING bundle), but it also cannot be reprocessed. This is an orphaned PROCESSING payout. Mitigation: Lindani must run a periodic sweep (future follow-up) to detect lingering PROCESSING payouts that are stale. The save-order choice here (survivor-first) is intentional — it is the lesser of two evils versus the double-pay risk of absorbed-first.
- **Two PROCESSING payouts for the same toId** (possible if the scheduler runs twice): handled by the sequential forEach loop which queries PENDING once per PROCESSING payout. The second PROCESSING payout's merge will also succeed if a PENDING survivor exists at that point.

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
| Repair pass re-attaches missing orders to PENDING survivor | AC-23 | PendingPayoutMergeTest |
| Repair pass idempotent — no missing orders, no save | AC-23b | PendingPayoutMergeTest |
| Repair pass survivor not PENDING — listed in orphanedMergedEntries | AC-25 | PendingPayoutMergeTest |
| generatePayoutForMessengerAndOrder with 2 PENDING — inline merge | FIX-02a | PendingPayoutMergeTest |
| generatePayoutForShopAndOrder with 2 PENDING — inline merge | FIX-02b | PendingPayoutMergeTest |
| existsByToIdAndOrderId=true (messenger) → NotApplicable, no save | FIX-03a | PendingPayoutMergeTest |
| existsByToIdAndOrderId=true (shop) → NotApplicable, no save | FIX-03b | PendingPayoutMergeTest |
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
- Code review fixes (2026-12-14): D-04a save-order rule formalized; repair pass (D-10a) added to `mergePendingPayouts()`; `OrphanedMergeEntry` added to `MergePendingPayoutsResult`; FIX-02a/b, FIX-03a/b, AC-23/23b/25 tests added
