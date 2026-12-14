# ADR-038: eWallet Payout Notification Dispatch

**Status:** Accepted  
**Date:** 2026-12-14  
**Feature:** EWALLET-HELP-01 (Scope 1)  
**Author:** iZinga Backend Developer  
**Approved by:** iZinga Solution Architect (binding amendments applied)

---

## Context

FNB eWallet recipients receive their payout to a cell number, not to a bank account. The existing
`driver_payout_completed_v2` WhatsApp template is inaccurate and confusing for eWallet drivers.
EWALLET-HELP-01 introduces a dedicated template (`driver_payout_completed_ewallet`) with
eWallet-appropriate body wording (Legal-approved per `legal-review-ewallet-help-01.md`) and a
static URL button labelled "How to withdraw" linking to the iZinga-hosted help page
`https://earn.izinga.co.za/ewallet-help` (domain pending Lindani's final confirmation before Meta
submission — do not substitute another domain).

The `PayoutNotificationPort.notifyDriverPayoutCompleted` interface must be extended to carry the
bank account type so the implementation can dispatch the correct template.

---

## Decision

### 1. Port change (izinga-commons)

Add a required fifth parameter `bankAccType: BankAccType` to
`PayoutNotificationPort.notifyDriverPayoutCompleted`. No default value — callers are required to
pass this explicitly to make the routing decision visible at every call site.

### 2. Dispatch rule (izinga-messaging — WhatsappNotificationService)

| `bankAccType` | Template dispatched |
|---|---|
| `EWALLET` | `driver_payout_completed_ewallet` |
| All other values | `driver_payout_completed_v2` (unchanged) |

The cooldown is acquired once at the top of `notifyDriverPayoutCompleted`, before template
selection. If the cooldown blocks, neither template is sent — consistent with ADR-028 and ADR-032.

### 3. eWallet template call structure

The `driver_payout_completed_ewallet` template has a static URL button in its approved Meta
definition. Static URL buttons must NOT receive a BUTTON component in the API call — doing so
causes Meta error 132000 ("template structure mismatch"). The API call sends only a single BODY
component with two TEXT parameters: `{{1}}` = driver name, `{{2}}` = amount.

### 4. Fallback rule (non-2xx Meta response)

If the Meta API returns a non-2xx HTTP status for the eWallet template:
- Log the status code and error body with prefix `[EWALLET-HELP-01]`
- Fall back to `sendV2PayoutNotification` (identical to the previous behaviour)

This handles the go-live gap: if the template is not yet Active in Meta Business Manager, the
driver still receives the v2 notification rather than no notification at all.

### 5. IOException rule (no fallback)

If the Meta API call for the eWallet template throws `IOException` (network reset, timeout, etc.):
- Log with prefix `[EWALLET-HELP-01]` and return
- Do NOT fall back to v2 — the request may already have been accepted by Meta

This prevents the driver from receiving two notifications for the same payout if Meta accepted
the eWallet template but the connection dropped before the response arrived.

### 6. Null-type rule (izinga-recon call site)

Legacy Mongo documents may deserialize with `payout.toType == null` despite `BankAccType` being
declared non-null in the Kotlin data class. The call site in `ReconServiceImpl.updatePayoutStatus`
must guard:

```kotlin
bankAccType = payout.toType ?: BankAccType.CHEQUE
```

This ensures null/unknown types route to v2, never to the eWallet template.

### 7. Go-live gate

`driver_payout_completed_ewallet` MUST be Active in Meta Business Manager before this change is
released to production. Until then, the non-2xx fallback (rule 4) safely sends v2 for all eWallet
payouts.

Pre-submission open items (block Meta submission until resolved):
- **Domain confirmation:** Lindani must confirm `earn.izinga.co.za/ewallet-help` as the final URL
  for the "How to withdraw" button before submitting the template to Meta.
- **ATM-fee sentence:** the template body includes a sentence about ATM fees that is conditional on
  whether iZinga secures the FNB eWallet Pro sponsored-withdrawal option. Lindani must confirm the
  final body wording (which removes or adjusts that sentence) before Meta submission. Body text is
  owned by Legal (`legal-review-ewallet-help-01.md`) — do not adjust it in code.

---

## Consequences

**Positive:**
- eWallet drivers receive a contextually accurate WhatsApp notification with a direct link to
  retrieve their cash from an ATM or agent.
- The fallback rule prevents any regression for eWallet drivers during the Meta template
  activation window.
- Legacy Mongo documents are handled safely with the CHEQUE fallback.

**Neutral:**
- All callers of `notifyDriverPayoutCompleted` must be updated (currently one: `ReconServiceImpl`).
- All tests for the port and its call site must be updated with the new parameter.

**Negative / Risks:**
- If the go-live gate is bypassed before the template is Active, eWallet drivers fall back to v2
  (acceptable degraded behavior, not a silent failure).
- The IOException no-fallback rule means the driver may receive no notification if the eWallet
  template call times out and Meta did NOT accept it. This is preferable to a potential duplicate.

---

## Alternatives Considered

**Default parameter `bankAccType: BankAccType = BankAccType.CHEQUE`:** Rejected. A default value
makes the routing decision invisible at call sites and masks unintentional omissions, particularly
for future callers. The Solution Architect required an explicit parameter.

**Client-side fallback in the go-live gate:** Rejected. The non-2xx server-side fallback covers
the activation window without requiring a separate client-side feature flag.
