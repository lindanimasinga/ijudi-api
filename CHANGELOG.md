# Changelog

## [1.26.0] — 2026-12-19

**Release type:** Security Patch Release — Pentest Remediation (SEC-PII-01, SEC-YOCO-01, SEC-TIP-01).

**Release gates:**
- Code Review PASS on all security branches before merge to develop.
- Full unscoped reactor suite: 984 tests / 0 failures / 0 errors on develop (d2a6ca15).
- QA full regression pass on release/1.26.0: PENDING (Gate 2 not yet complete).
- Release approved by Lindani Masinga: PENDING.

**Finish-blockers before release/*→main:**
1. Manual mode required (auto-mode classifier blocks `git flow release finish`).
2. Prod Mongo URI + WhatsApp `cloud.appSecret` rotation (#148) — backend logged "whatsapp.cloud.appSecret is not configured".
3. JUnit4 silent-skip test-count gap: confirm full JUnit4 suite count is accurate before sign-off.
4. QA full regression PASS on this release branch.

**Non-blocking follow-up:**
- Rate-limiting on `/public/tip-recipient` — ADR to be raised post-release.

**Deployment sequence:** ijudi-api backend first. All dependent frontends (izinga-pay 1.2.0,
furniture-delivery-app 2.8.0, cs-lifestyle 1.0.0, izinga-onboarding 1.34.0) depend on the
new `/public/tip-recipient` endpoint and the authenticated `/user` gate. Deploy backend before
any frontend.

**Rollback:** redeploy tag `1.25.0`. The new `/public/tip-recipient` endpoint and log-redaction
changes are purely additive. Removing the `/yoco/payment/finalise/json` endpoint (SEC-YOCO-01)
is a breaking removal — ensure no client is calling that path before rolling forward.

### Changes

**SEC-PII-01 — Authenticated /user endpoint**
- [SECURITY] `GET /user/{mobileNumber}` and related user-lookup paths now require a valid Firebase
  JWT Bearer token. Unauthenticated callers receive HTTP 401. This closes the open PII exposure
  identified in the pen-test.

**SEC-YOCO-01 — Remove unauthenticated /finalise/json endpoint**
- [REMOVED] `POST /yoco/payment/finalise/json` removed. The authenticated Yoco webhook path
  `/yoco/payment/finalise/raw` (HMAC-signed) remains and is the only valid finalisation channel.
  Any client still calling `/finalise/json` must be updated before this release ships.

**SEC-TIP-01 — Narrow public tip-recipient lookup**
- [NEW] `GET /public/tip-recipient?mobileNumber={number}` — returns only the display name and
  masked identifier required for the anonymous tip confirmation screen. No PII beyond name is
  exposed. Phone number is normalised and not echoed back.
- [IMPROVED] Phone number redacted from tip-recipient and user-lookup log statements (replaced
  with `[REDACTED]`).

---

## [1.25.0] — 2026-12-15

**Release type:** Minor Feature Release — PAYOUT-MERGE-01 (ADR-039) + EWALLET-HELP-01 Scope 1 (ADR-038).

**Release gates:**
- Code Review PASS on both features: EWALLET-HELP-01 merged to develop 0019838b; PAYOUT-MERGE-01 36e87fc7 merged to develop a3c6a1af.
- Full reactor suite green on the release branch.
- QA Gate 1 live UAT PASS on 2026-12-15, run 2, on an isolated-m2 build of a3c6a1af:
  - real izinga-pay tip with Yoco test mode and a mock Yoco event;
  - two failed payouts merged into the newest PENDING;
  - next tip joined the survivor, and tip_message showed balance 40.00;
  - paid result sent `driver_payout_completed_ewallet` with Meta 200.
  - Run 1 was void because of stale ~/.m2 jars.
- Meta template `driver_payout_completed_ewallet` is ACTIVE.
- Release approved by Lindani Masinga 2026-12-15.

**Not verified live:** idempotency of `POST /recon/admin/merge-pending-payouts`. It needs an ADMIN token that agents may not handle, so Lindani runs it after deploy.

**Deployment sequence:** deploy the ijudi-api backend. The template's "Read More" button links to `https://earn.izinga.co.za/ewallet-help` (izinga-onboarding 1.33.0). The message is only sent when an FNB results upload marks an eWallet payout paid. Do not submit eWallet results until onboarding 1.33.0 is live.

**Rollback:** redeploying 1.24.0 is only safe while NO payout has stage `MERGED`.
- 1.24.0's `PayoutStage` enum has no `MERGED`. Loading such a document fails, which breaks the date-range admin payout lists (`GET /recon/payoutBundle`).
- Once the merge endpoint has run, or any failed result has merged, roll forward with a fix instead of rolling back.
- Survivors keep the merged orders either way, so no money is lost or duplicated.

---

**Branch:** `feature/payout-merge`

**Summary:** PAYOUT-MERGE-01 — Merge duplicate PENDING payouts on failed FNB result (ADR-039).
When an FNB CSV result marks a PROCESSING payout as `paid=false`, the failed payout is now
merged into the newest existing PENDING payout for the same toId (if one exists), rather than
being reverted to PENDING as a separate entry. The failed payout becomes `MERGED` (terminal stage)
with `mergedIntoId` set. This prevents FNB CSV fragmentation (two rows for the same driver/shop)
and eliminates `IncorrectResultSizeDataAccessException` in the generate methods. A one-off cleanup
endpoint `POST /recon/admin/merge-pending-payouts` (ADMIN-only) is provided to merge any existing
duplicate PENDING payouts in production.

### Changes

- **`izinga-recon` `Payout.kt`**: `PayoutStage` enum gains `MERGED` (terminal). `Payout` abstract
  class gains `mergedIntoId: String? = null` (null for all non-MERGED payouts).
- **`izinga-recon` `ReconServiceImpl.kt`**:
  - `updatePayoutStatus` messenger/shop `paid=false` paths: query `findAllByToIdAndPayoutStage(toId, PENDING)`;
    if survivor found, merge + mark MERGED; else revert to PENDING (ADR-028 path, unchanged).
  - `generatePayoutForMessengerAndOrder` and `generatePayoutForShopAndOrder`: replaced
    `findByToIdAndPayoutStage(id, PENDING)` with `findAllByToIdAndPayoutStage` to prevent
    `IncorrectResultSizeDataAccessException` when duplicates exist; inline merge of extras.
  - New private helpers `mergeMessengerPayoutIntoSurvivor` and `mergeShopPayoutIntoSurvivor`:
    merge orders (deduplicated by id), tips (deduplicated by receiptId — guards `Tip.hashCode`
    inconsistency), attemptCount, failureReason, emailSent, mobileNumber backfill.
  - `mergePendingPayouts()`: scan all PENDING messenger and shop payouts, merge extras per toId
    (absorbed-first save order — see ADR-039 D-04a); run repair pass to re-attach any orders/tips
    missing from survivors due to crash-gap; return `MergePendingPayoutsResult` summary including
    `messengerRepairsPerformed`, `shopRepairsPerformed`, and `orphanedMergedEntries`.
  - Code-review fixes: save-order comments added at all 4 save sites; absorbed-first vs survivor-first
    semantics formalized and tested (ADR-039 D-04a).
- **`izinga-recon` `ReconService.kt`**: `MergePendingPayoutsResult`, `MergeEntry` data classes;
  `mergePendingPayouts()` method added to interface.
- **`izinga-recon` `ReconController.kt`**: `POST /recon/admin/merge-pending-payouts` endpoint
  (ADMIN-only via `@PreAuthorize("hasRole('ADMIN')")`).
- **`docs/adr/ADR-039-pending-payout-merge.md`**: Architecture decision record.
- **Existing tests updated** for `findAllByToIdAndPayoutStage(PENDING)` signature in
  `PayoutFailureStatusUpdateTest`, `PayoutCompletionNotificationTest`, `ReconServiceImplIdempotencyTest`,
  `CrossStageGuardPayoutTest`.
- **New test file** `PendingPayoutMergeTest.kt`: 14 test methods covering AC-08 through AC-22.

**Go-live prerequisite:** run `POST /recon/admin/merge-pending-payouts` once immediately after
deployment to consolidate any existing duplicate PENDING payouts in production.

---

**Branch:** `feature/ewallet-withdraw-help`

**Summary:** EWALLET-HELP-01 Scope 1 — eWallet Payout Completion Notification. Adds a dedicated
WhatsApp UTILITY template (`driver_payout_completed_ewallet`) for FNB eWallet payout recipients.
Template body wording is Legal-approved (see `legal-review-ewallet-help-01.md`); two BODY TEXT
params: `{{1}}` driver name, `{{2}}` amount. Static URL button "Read More" links to the
iZinga-hosted help page `https://earn.izinga.co.za/ewallet-help`. The final approved template
contains no fee or ATM-cost wording (Lindani, 2026-12-14). BODY component only in API call —
no BUTTON component.

**Go-live gate (met):** `driver_payout_completed_ewallet` is ACTIVE in Meta Business Manager
(verified 2026-12-14). The non-2xx fallback to v2 remains as a safety net.

### Changes

- **`izinga-commons` `PayoutNotificationPort.kt`**: `notifyDriverPayoutCompleted` gains a required
  fifth parameter `bankAccType: BankAccType` (ADR-038). No default value — explicit at every call
  site.
- **`izinga-messaging` `WhatsappNotificationService.java`**: `notifyDriverPayoutCompleted`
  dispatches `driver_payout_completed_ewallet` (BODY-only, two TEXT params, NO BUTTON component)
  when `bankAccType == EWALLET`. All other types dispatch `driver_payout_completed_v2` unchanged.
  On non-2xx from the eWallet template, logs and falls back to v2. On `IOException`, logs and
  returns without fallback (Meta may have already accepted — no duplicate guard needed).
- **`izinga-recon` `ReconServiceImpl.kt`**: `updatePayoutStatus` call site passes
  `bankAccType = payout.toType ?: BankAccType.CHEQUE` (null guard for legacy Mongo documents).
- **`docs/adr/ADR-038-ewallet-payout-notification-dispatch.md`**: documents port change, dispatch
  rule, fallback rule, IOException no-fallback rule, null-type fallback rule, and go-live gate.

### Tests

- **`izinga-messaging` `WhatsappNotificationServiceTest.java`**: all existing
  `notifyDriverPayoutCompleted` calls updated with `BankAccType.CHEQUE` as 5th arg. New tests:
  EWALLET dispatches ewallet template (BODY-only verified); CHEQUE and SAVINGS dispatch v2;
  eWallet non-2xx falls back to v2; eWallet IOException no fallback; `BankAccType` import added.
- **`izinga-recon` `PayoutCompletionNotificationTest.kt`**: all existing verify/every calls
  updated with 5th param. New tests: EWALLET payout passes `BankAccType.EWALLET`; CHEQUE payout
  passes `BankAccType.CHEQUE`; null `toType` passes `BankAccType.CHEQUE` (reflection to simulate
  legacy Mongo document).

## [1.24.0] — 2026-12-14

**Branch:** `feature/email-optional-ewallet-guard`

**Release gates:** Code Review PASS (re-review of 624e8e5c) · full unscoped `./mvnw clean test` BUILD SUCCESS on 624e8e5c (0 failures/errors) · QA live sign-off on local `uat` backend (REQ-01 + REQ-06, 11/11 eWallet cases) · izinga-onboarding 1.32.0 live first (2026-12-14) · **PayFast sandbox check (REQ-05) NOT run — Lindani approved release without it on 2026-12-14; watch no-email store checkouts after deploy** · Release approved by Lindani Masinga 2026-12-14.

**Summary:** ONB-EWALLET-01b — Email Optional + eWallet Number Guard. Email address is now optional across all three profile types (user, ambassador, store): blank values are silently normalised to null instead of returning HTTP 400. EWALLET `accountId` is checked under Option A: a blank or unchanged value is accepted as sent, and a new or changed non-blank value must be a valid South African mobile number, which is normalised to `0XXXXXXXXX` (HTTP 400 otherwise). PayFast checkout omits `email_address` when the owner has no email (instead of incorrectly passing the owner ID). Email notification paths are hardened: payout sends are per-payout isolated with try/catch, and admin notification recipients are filtered by non-blank email before MailerSend is called.

### Changes

- **[REQ-01] `izinga-usermanagement` `UserProfileService.kt`**: `validateUserProfileForUpdate` and `validateUserProfileForCreate` now normalise blank `emailAddress` to null instead of returning 400. Email is no longer required.
- **[REQ-01] `izinga-usermanagement` `UserController.kt`**: `AmbassadorAdminController.createAmbassador` normalises blank `emailAddress` to null before calling `profileService.create()`.
- **[REQ-02] `izinga-ordermanager` `StoreService.java`**: `create()` and `update()` normalise blank `emailAddress` to null before persisting.
- **[REQ-03] `izinga-recon` `DailyPayoutEmailNotificationService.kt`**: `sendPayoutEmail` now skips payouts with null/blank email at DEBUG level (without setting `emailSent = false` — the payout remains eligible for disbursement). Each individual send is wrapped in try/catch so a MailerSend failure on one payout does not abort the loop. `emailSent` is set to `true` only on actual send success. `updateBundle` is always called for both bundles.
- **[REQ-04] `izinga-ordermanager` `EmailNotificationService.java`**: `notifyAdminNewOrder` and `notifyAdminOrderNotPaid` now filter ADMIN profiles to those with a non-blank email (`StringUtils.hasText`) and return early when the filtered list is empty, preventing null-recipient MailerSend calls.
- **[REQ-05] `izinga-payfast` `PayFastCheckoutService.kt`**: `resolveOwnerEmail` now returns null when the owner profile has no email (never falls back to the owner UUID). `buildPayFastParams` omits `email_address` from the PayFast form when the resolved email is null/blank; the MD5 signature is then computed over the present parameters only, which is correct per PayFast's Scheme 1 checkout signature specification.
- **[REQ-06] `izinga-usermanagement` `UserProfileService.kt`**: `validateBankForProfile` now validates `accountId` for EWALLET type using Option A rules (CEO decision 2026-12-13). Three rules applied in order: (1) blank/null/whitespace/`"- - -"` → ACCEPT, leave as sent, no normalisation; (2) unchanged from persisted (digit comparison) → ACCEPT without format validation — covers manager-approval path, T&C-acceptance PATCH, re-sends of existing value, and existing Mongo profiles with any accountId; (3) non-blank and new/changed → validate as SA mobile (`0XXXXXXXXX`, `+27XXXXXXXXX`, `27XXXXXXXXX`), normalise to `0XXXXXXXXX`, reject with HTTP 400 if invalid. The inner `update(profileId, profile)` overload is reworked to two-phase: fast-fail non-bank field checks first (no DB query), then load persisted once, then bank validation with persisted accountId for the unchanged-check. NOTE-01: Flutter `profile-view.dart` re-sends the `"- - -"` placeholder (deserialized from null by `profile.g.dart:12`); this is now accepted under Rule 1; follow-up tracked to have Flutter persist and re-send the actual stored value.

### EWALLET clients — Option A (no hard release gate)

**CEO decision 2026-12-13:** blank and null EWALLET accountIds are accepted by the backend. The original gate (waiting for furniture-delivery-app + Flutter patch) is removed. No client or data-cleanup gate; deploy after izinga-onboarding 1.32.0 (done).
Blank EWALLET accounts are still excluded from the FNB payout CSV (since v1.23.1) — these drivers do not appear in disbursement runs until a valid accountId is supplied.

| Client | Sends blank/null accountId? | Breaking under Option A? | Follow-up |
|---|---|---|---|
| izinga-onboarding user-update.component.ts (v1.31.x) | No — sends valid mobile | No | None |
| izinga-onboarding user-management.component.ts (v1.31.x) | No | No | None |
| izinga-onboarding pending-approvals.component.ts (v1.31.x) | No | No | None |
| furniture-delivery-app user-profile.component.ts | YES — sends `""` | Not breaking under Option A | FE should collect payout mobile; not required before deploy |
| ijudi Flutter register-view-model.dart | YES — sends `null` | Not breaking under Option A | Flutter register should prompt for payout mobile; not required before deploy |
| ijudi Flutter profile-view.dart | YES — sends `"- - -"` placeholder | Not breaking under Option A | Flutter profile view should re-send actual stored value; not required before deploy. NOTE-01. |

### Tests added

- `UserProfileValidationTest.kt` (21 new test methods — 11 original + 10 Option A additions): update blank email → null (AC-01); create blank/null/valid email (AC-02/03); update valid email stored unchanged; EWALLET +27/27 prefix normalisation (AC-16/17); EWALLET 10-digit accepted (AC-15); EWALLET landline rejected (AC-18); Option A Rule 1: blank/null/whitespace/"- - -" accountId accepted on create and update (AC-19 revised); Option A Rule 2: unchanged invalid accountId accepted on update (AC-19b); manager-approval path accepted (AC-19b variant); Option A Rule 3: new valid value normalised; new invalid value rejected; changed valid to another valid normalised.
- `DailyPayoutEmailNotificationServiceTest.kt` (8 new test methods — 7 original + 1 NOTE-02): null email skip; blank email skip; successful send → emailSent=true; MailerSend failure → emailSent=false, no crash; first failure does not block second payout; already-sent payouts skipped; updateBundle fires for both bundles even when empty; NOTE-02: all PENDING ambassador payouts saved regardless of approval status, userProfileRepo.findById never called.
- `EmailNotificationServiceTest.java` (5 new test methods, JUnit 5 + Mockito): all admins blank → early return; all admins null → early return; notifyAdminOrderNotPaid blank → early return; no admins → no NPE; mixed null/valid → valid email(s) processed.
- `StoreServiceEmailNormalizationTest.java` (6 new test methods, JUnit 5 + Mockito): create blank → null; create null → null (no NPE); create valid → unchanged; update blank → null; update null → null; update valid → unchanged.
- `PayFastCheckoutServiceTest.kt` (4 new test methods, MockK): null email → email_address absent; blank email → email_address absent; profile not found → email_address absent (no UUID fallback); valid email → email_address present; signature valid in all cases.

### Open items

- **PayFast sandbox check — Lindani** (waived for release 2026-12-14): REQ-05 email-address omission is proven by unit tests against PayFast's documented Scheme 1 signature algorithm but has not been run against the PayFast sandbox. Monitor no-email store subscription checkouts after deploy; roll back if PayFast rejects them.
- **furniture-delivery-app EWALLET follow-up** (non-blocking): FE should collect the driver's payout mobile number and populate `bank.accountId` explicitly. Not required before deploy under Option A.
- **ijudi Flutter EWALLET follow-up** (non-blocking): registration flow should prompt for payout mobile number; `profile-view.dart` should persist and re-send the actual stored value instead of the `"- - -"` placeholder. Not required before deploy under Option A. See NOTE-01.
- **izinga-onboarding v1.32.0 ship-first** (advisory): recommended to deploy before v1.24.0 as a co-ordinated rollout, but no longer a hard gate under Option A.

---

## [1.23.2] — 2026-12-12

**Status:** Hotfix branch `hotfix/redact-outbound-http-logs` cut from `master` @ `1.23.1` tag on 2026-12-12.

**Release type:** Security Hotfix (P0 — active credential exposure in production CloudWatch logs)

**Summary:** Replaced the hand-written logging interceptors in `WhatsAppFactory` and `ZoomSMSFactory` with OkHttp's `HttpLoggingInterceptor` (Level.BODY) backed by a new shared `MaskingHttpLogger`. The Meta WhatsApp system-user bearer token was appearing in CloudWatch at INFO on every outbound WhatsApp send (hundreds of occurrences per day); the ZoomConnect API token and account email were logged in URL query parameters on every SMS send. Both are now masked. Sending behaviour and Retrofit response-body readability are unaffected.

**CEO decision 2026-12-12:** Request and response bodies continue to be logged at INFO (no change in log verbosity). Phone numbers embedded in logged bodies are masked to their last 4 digits (e.g. `+27831234847` → `...4847`). wamid strings (Meta message IDs, base64-encoded) are not affected by phone masking.

### Changes

- [SECURITY] `WhatsAppFactory.java`: replaced hand-written logging interceptor and helpers (`headerAsString`, `requestAsString`, `responseAsString`) with `HttpLoggingInterceptor` at `Level.BODY`. Added `redactHeader` calls for `Authorization`, `Cookie`, `Set-Cookie`, `X-Auth-Token`, `X-Api-Key`, `Api-Key`, `Apikey`, `Token` — OkHttp replaces matched header values with `██`; header names remain visible. Logging interceptor is added AFTER the auth/host interceptor so it logs the final request (with the Authorization header present). Package-private `buildLoggingInterceptor(Logger)` factory method extracted for testability.
- [SECURITY] `ZoomSMSFactory.java`: same replacement as above. The URL-rewriting interceptor still appends `token` and `email` params to the outbound URL; the logging interceptor (added after) sees those params in the URL, and `MaskingHttpLogger` replaces their values with `[REDACTED]` before writing to SLF4J. The actual HTTP request to ZoomConnect carries the original credentials.
- [NEW] `izinga-messaging/.../logging/MaskingHttpLogger.java`: shared `HttpLoggingInterceptor.Logger` implementation used by both factories. Each log line is forwarded to SLF4J INFO after: (1) query-param redaction — values of `token`, `access_token`, `api_key`, `apikey`, `key`, `secret`, `password`, `email` replaced with `[REDACTED]`; (2) phone-number masking — runs of 9+ consecutive digits (optional leading `+`) replaced with `...` + last 4 digits. The logger is named after the calling factory class so existing log-filter configuration continues to work.

### Tests added

- `MaskingHttpLoggerTest.java` (17 tests): query-param redaction for all 8 sensitive param names and mixed-case; phone masking for `+27`-prefixed, `0`-prefixed, and 9-digit bare numbers; phone masking in a JSON body; no-op cases (short run, no digits, null); wamid guard; wa_id masked but wamid untouched; `log()` delegation to SLF4J at INFO.
- `WhatsAppFactoryInterceptorTest.java` (2 tests, MockWebServer + ListAppender): (a) bearer token does not appear in any log event while MockWebServer confirms the outgoing request carries the full Authorization header; (b) wamid untouched and wa_id masked in logged response body.
- `ZoomSMSFactoryInterceptorTest.java` (2 tests, MockWebServer + ListAppender): (a) token and email values do not appear in any log event while MockWebServer confirms the outgoing request URL carries the original query params; (b) phone in request body masked in logs but sent unchanged to server.
- `izinga-messaging/pom.xml`: added `com.squareup.okhttp3:mockwebserver:4.12.0` (test scope).

### Breaking changes

None. All existing API endpoints, URL paths, HTTP methods, enum values, and JSON shapes are unchanged. Log content is structurally the same as before (method, URL, headers, body) except that credential values and phone numbers are now masked.

---

## [1.23.1] — 2026-12-11

**Status:** Hotfix branch `hotfix/fnb-payout-csv` cut from `master` @ `1.23.0` tag on 2026-12-11.

**Release type:** Hotfix (P0 — production defect affecting every FNB payout CSV)

**Summary:** Six defects fixed (four pre-existing, two in the original 1.23.1 scope). BUG-7 (commit `2bca9bb4`) introduced RFC 4180 double-quoting of every CSV field; FNB BInSol rejects quoted fields with error 1506 "Invalid Item Amount", so every payout CSV since v1.17.0 has been rejected. Separately, `updatePayoutStatus` used `findByToIdAndPayoutStage` (single-result, throws `IncorrectResultSizeDataAccessException` for a toId with two PROCESSING payouts) which silently aborted the upload loop, skipping downstream completion events and WhatsApp notifications. Additionally: the action date used `YYYY` (ISO week-based year) instead of `yyyy` (calendar year), causing dates 27–31 Dec to emit the following year; email notification columns wrote `yes` even with blank address, potentially charging FNB fees for empty notifications; payouts with blank account or branch code were included in the file (FNB rejects them); and field values containing non-ASCII characters (accented letters, emoji) were written verbatim into ASCII-only fields.

### Changes

- [FIX] `CsvWriter.kt`: removed RFC 4180 double-quoting from `csvAppend` (REQ-01 / AC-01). Fields are now written as plain unquoted text; embedded commas, double-quote characters, and CR/LF are stripped from field values; leading/trailing whitespace is trimmed. This directly unblocks FNB error 1506.
- [FIX] `CsvWriter.kt`: amount formatted to exactly 2 decimal places via `BigDecimal.setScale(2, RoundingMode.HALF_UP).toPlainString()` — eliminates floating-point noise such as `35.300000000000004` (REQ-02 / AC-02).
- [FIX] `CsvWriter.kt`: recipient name and own/recipient reference fields truncated to 20 characters (REQ-04 / AC-04).
- [FIX] `CsvWriter.kt`: eWallet (type `S` and `D`) account numbers in international format (`+27XXXXXXXXX` or `27XXXXXXXXX`) normalised to local `0XXXXXXXXX`; type-1 (cheque/current) accounts matching a cellphone pattern produce a WARN log and are written as-is (REQ-05 / AC-05, AC-06). `resolveAccountNumber()` helper introduced; account numbers are never logged in full (payout id only).
- [FIX] `CsvWriter.kt`: **action date year bug** — `DateTimeFormatter.ofPattern("dd-MM-YYYY")` used ISO week-based year (`YYYY`); on 2026-12-27..31 this emits `2027`, scheduling every payment one year late. Fixed to `dd-MM-yyyy` (calendar year). Date is derived using `ZoneId.of("Africa/Johannesburg")` (SA local time) rather than UTC, so midnight rollover at 22:00 UTC is handled correctly. A `Clock` parameter (default `Clock.systemDefaultZone()`) is injected for testability. (AC-date-01..04)
- [FIX] `CsvWriter.kt`: **email notification columns** — previously wrote lowercase `yes` in EMAIL 1 NOTIFY even when `emailAddress` was null or blank, which FNB interprets as a notification request and charges fees. Now writes `Yes` + address (AN100) + subject (AN25) only when `emailAddress` is non-blank; otherwise all three email columns are empty. Subject is truncated to 25 chars, address to 100 chars. (AC-email-01..04)
- [FIX] `CsvWriter.kt`: **character safety** — after comma/quote/CR/LF stripping, the sanitisation pipeline now applies Unicode NFD normalisation (decomposes accented chars into base + combining marks), then filters to printable ASCII only (code points 0x20–0x7E). Control characters, non-ASCII characters, combining marks, and emoji are all stripped. Example: `é` → `e`, `ë` → `e`, `😀` → (dropped). (AC-char-01..03)
- [FIX] `CsvReconController.kt`: partitioning of payouts for CSV export consolidated into a single internal `partitionWritable()` function used by all 4 endpoints (no duplicated 8-line blocks). Excludes: `total <= 0` (stays PENDING, INFO logged), blank/whitespace `toAccountNumber` (stays PENDING, WARN per payout using payout id only — no account number logged), blank/whitespace `toBranchCode` for non-eWallet types (same). Type S/D rows with blank branch are NOT excluded — see branch override fix below. (REQ-03 / AC-03, AC-account)
- [FIX] `CsvWriter.kt` + `CsvReconController.kt`: **eWallet and Send Money branch code override** — FNB SA CSV Import Guide mandates branch code 250655 (FNB Universal Branch Code) for all type-S (eWallet) and type-D (Send Money) recipients. Production files contained type-S rows with branches 226022 and 220226. `resolveBranchCode()` helper introduced: for S/D type codes, always writes 250655 regardless of stored value; logs WARN with payout id only when stored value differs (no account or branch values logged). `partitionWritable()` updated: blank branch no longer excludes S/D rows (branch is fixed at write time). Other account types are unchanged. (REQ-branch)
- [FIX] `ReconServiceImpl.kt`: `updatePayoutStatus` SHOP and MESSENGER handlers switched from `findByToIdAndPayoutStage` (single-result) to `findAllByToIdAndPayoutStage` (list); when >1 PROCESSING payout is found for the same toId, all are updated and a WARN is logged — no `IncorrectResultSizeDataAccessException` (REQ-06 / AC-07).
- [FIX] `ReconServiceImpl.kt`: per-result and per-payout `try/catch` added so a save failure on one row does not abort the remaining rows; completion events and WhatsApp notifications fire for all successfully updated payouts (REQ-07 / AC-08).

### Tests added

- `CsvWriterQuotingTest.kt`: 9 tests verifying REQ-01 unquoted sanitisation behaviour (rewritten from BUG-7 version).
- `CsvWriterFnbFormatTest.kt`: 11 tests covering AC-01..AC-06 and the golden CSV structure (no double-quote, 3 FNB header rows, column header, 2dp amount precision, truncation, eWallet normalisation, type-1 WARN).
- `CsvWriterDateEmailCharTest.kt`: 12 tests — AC-date-01..04 (SAST date, week-year regression guard), AC-email-01..04 (blank/non-blank address, address/subject truncation), AC-char-01..03 (accented char, emoji, control char).
- `PartitionWritableTest.kt`: 8 tests — zero/negative total excluded, blank account excluded, whitespace account excluded, blank branch code (non-eWallet) excluded, valid included, mixed partition, **type-S eWallet with blank branch included** (branch override applies).
- `CsvWriterBranchCodeTest.kt`: 4 tests — AC-branch-01 type-S with stored branch 226022 overridden to 250655 (WARN path); AC-branch-01b type-S already 250655 unchanged; AC-branch-02 type-D (mockk proxy) with blank branch overridden to 250655; AC-branch-03 type-2 savings with branch 470010 unchanged.
- `UpdatePayoutStatusFindAllTest.kt`: 5 tests covering AC-07 (2 PROCESSING payouts for same toId → both updated, no exception) and AC-08 (save/findAll exception on 1 of 10 rows → 9 remaining rows still processed, 9 events fired).
- `PayoutFailureStatusUpdateTest.kt`, `PayoutCompletionNotificationTest.kt`, `ReconServiceImplTest.kt`, `ReferralPartnerPayoutStatusSyncTest.kt`: all PROCESSING-stage mock setups migrated from `findByToIdAndPayoutStage` → `findAllByToIdAndPayoutStage` returning lists.

### Breaking changes

None. All existing API endpoints, URL paths, HTTP methods, enum values, and JSON shapes are unchanged. The CSV output format changes are intentional (revert a regression and add missing FNB-required behaviour) and are required for FNB BInSol compatibility.

### Trade-off (AC-10)

A field value that contains a comma (e.g. a store name "Food & Co, Durban") will have its comma stripped rather than quoted. This is the correct behaviour for FNB BInSol compatibility; RFC 4180 quoting is not supported by the FNB format.

### Note — trailing-comma layout

Each data row in the generated CSV ends with a trailing comma after the final field (produced by `csvAppend`). Pre-1.17.0 files accepted by FNB also had this layout. The column count is unchanged.

---

## [1.23.0] — 2026-12-11

**Status:** Release branch `release/1.23.0` cut from `develop` @ `336262f5` on 2026-12-11.

**Release type:** Feature (P2 — new functionality, additive only)

**Summary:** New MCP tool `send_profile_link_notification` (PR #172). When a WhatsApp contact asks to change their profile, view payouts or view their iZinga card, the agent calls the tool and the backend sends the caller a Meta template button to their own dashboard: drivers / Driver Managers → driver.izinga.co.za, ambassadors → ambassador.izinga.co.za, Trolley Assistants and everyone else → earn.izinga.co.za.

**Gates:** Code Review: PASS (iZinga Code Reviewer, 11 Dec 2026 — 966/0/0/4 ordermanager). Security design review: APPROVED WITH CONDITIONS, conditions C-02…C-06 implemented. Full unscoped `./mvnw clean test` on `c5f9dc5e`: BUILD SUCCESS, 0 failures, 0 errors in every module. Local UAT check: tool listed (20 tools), tokenless call refused with nothing sent. Meta templates `izinga_driver_profile_link`, `izinga_ambassador_profile_link`, `izinga_earn_profile_link` approved (Utility, English). Release authorised by Lindani Masinga in chat, 11 Dec 2026 ("release"). Live WhatsApp send test to follow after deploy.

### Changes

- [FIX] `sendProfileLink()` checks `response.isSuccessful()` — a Meta 4xx/5xx is now FAILED (not SENT); successful sends log at INFO with template, last-4 and Meta message id; cooldown hits log at INFO; no phone number or cooldown key in any log line (C-04). (commit `c5f9dc5e`)
- [FIX] A failed send releases the cooldown so the caller can retry immediately (NOTE-01). (commit `0021bb03`)
- [IMPROVED] `driver_support` seed prompt (new environments only): per-result replies for Sent / COOLDOWN / PROFILE_NOT_FOUND / SEND_FAILED; plain dashboard link only on SEND_FAILED. (commit `0021bb03`)

- [NEW] `feat(mcp)`: `send_profile_link_notification` MCP tool — sends the WhatsApp caller a Meta template button linking to their iZinga profile, payout balance, and iZinga card. Takes zero agent-supplied input; the backend resolves the caller's profile from the JWT phone and routes to the correct template (`izinga_driver_profile_link`, `izinga_ambassador_profile_link`, or `izinga_earn_profile_link`) based on `ProfileRoles`. Feature branch `feature/mcp-profile-link-notification`.
- [IMPROVED] `WhatsappNotificationService.sendProfileLink()` — ADR-028-compatible cooldown (default 10 min, configurable via `mcp.profile.link.cooldown.millis`), tri-state `ProfileLinkOutcome` enum (SENT / COOLDOWN / FAILED).
- [IMPROVED] `McpCaller.resolveCallerProfile()` — returns full `UserProfile` using the same three-prefix loop as `resolveUserId()` (C-02 tie-break: first prefix wins).
- [IMPROVED] `NotificationMcpController` now carries static constants for the three profile-link templates and `TROLLEY_ASSISTANT_KEYS` (C-03). The null-audience gate (SEC-MCP-01) is enforced before any profile lookup.
- [IMPROVED] `AiAgentConfigInitializer` seed prompt for `driver_support` updated with profile-link section (new environments only).
- [DOCS] `ADR-029-amendment-01-profile-link-notification.md` added.
- MCP tool count: 19 → **20**. `EXPECTED_TOOL_COUNT`, golden snapshot, and `McpArchitectureTest` updated. `McpAccessMatrixTest` has 6 new rows for the new tool.

### Breaking changes

None. All existing endpoints, enums, and contracts unchanged.

---

## [1.22.0] — 2026-12-11

**Status:** Release branch `release/1.22.0` cut from `develop` @ `0241b290` on 2026-12-11.

**Release type:** Feature (P2 — new functionality)

**Summary:** Replaces the QR card artwork in the admin card generator with Lindani's chosen D1 (dark) and D5 (light) brand designs. No API, endpoint, parameter, or contract change.

### Changes

- [NEW] `feat(qrcode)`: D1 dark card theme — dark background, iZinga purple brand strip, Catamaran + JetBrains Mono typography, official iZinga logo (white), trust line "Secure card payment via iZinga Pay", default heading "SCAN TO PAY". (commit `64b8c443`, PR #171)
- [NEW] `feat(qrcode)`: D5 light card theme — light background, purple brand strip, same typography and logo (dark), no trust line, default heading "SCAN TO PAY". (commit `64b8c443`, PR #171)
- [IMPROVED] Bundled OFL-licensed fonts: Catamaran ExtraBold + Regular, JetBrains Mono Bold. No external font dependency at runtime.
- [IMPROVED] Official iZinga logo files (`izinga-logo-white.png`) added to `izinga-qrcode-generator` resources; no recolouring applied.
- [IMPROVED] `QRCodeServiceTest.kt` extended with 21 pixel-level tests covering D1 and D5 heading, trust line (D1 only), logo placement, and QR decode integrity. Module total: 29/29 tests.
- [IMPROVED] Feature brief `QR-CARD-01-d1-d5-brand-designs.md` added to `docs/feature-briefs/`.
- [IMPROVED] `docs(qrcode)`: final design decisions confirmed in brief and test header comments (commit `1d16b252`).

### Breaking changes

None. `CardTheme` enum values (`DARK`, `LIGHT`, `DEFAULT`), `GET /generateQRCodes` and `GET /v2/generateQRCodes` parameter names, the 638×1011 PNG output dimensions, zip file naming, ADMIN-only gate, and all JWT/auth token structures are unchanged.

### Not in this release

- PR #169 `bugfix/sec-linkcode-auth` (SEC-LC-01): excluded, in a separate worktree.
- Tiered pricing on the welcome page (coming-soon state): separate release.
- Bootstrap 4/5 utility shim for `izinga-onboarding`: separate release.

### Deployment sequence

1. `ijudi-api` only. No frontend deploy required for this change.
2. Deploy = push `master` after `git flow release finish`, which triggers `.github/workflows/aws-ecr-push.yml`: build (JDK 17) + tests, ECR push (af-south-1), ECS rolling deploy.
3. Preferred window: 05:00–07:00 SAST.

### Rollback steps

1. ECS rolling deploy of the previous image tagged for `1.21.0` (commit `81c130b7`) in the `ijudi-api-service` service on the `ijudi-api` cluster (af-south-1). Card artwork reverts to 1.21.0 rendering.
2. No database migrations in this release — rollback is clean with no data-recovery concern.
3. Notify Lindani Masinga immediately with reason for rollback.

### Smoke test plan

1. `GET /generateQRCodes?batchSize=1` with no `Authorization` header → **HTTP 401**. Confirms ADMIN-only gate remains live.
2. `GET /v2/generateQRCodes?batchSize=1` with no `Authorization` header → **HTTP 401**. Confirms v2 endpoint also still gated.
3. `GET /linkCode/ZZZZZ` with no auth header → **HTTP 200**. Confirms `/linkCode` remains public.
4. Any public GET (e.g. `/v2/store?longitude=28&latitude=-26&range=5`) → **HTTP 200**. Confirms general API health after deploy.
5. ADMIN generates one DARK card from `/admin/cards`: confirm iZinga logo appears, heading reads "SCAN TO PAY", trust line reads "Secure card payment via iZinga Pay", and the QR code scans to the expected URL.
6. ADMIN generates one LIGHT card from `/admin/cards`: confirm iZinga logo appears, heading reads "SCAN TO PAY", no trust line is printed, and the QR code scans to the expected URL.

### Post-deployment monitoring

- **15 min**: Confirm `/generateQRCodes` still returns 401 for unauthenticated requests (smoke check 1); verify no 500-errors in ECS logs.
- **1 hour**: Confirm no regression in order placement, driver payout notifications, or user profile updates.
- **24 hours**: Growth & Analytics to watch for anomalies in order volume, sign-ups, or errors following the deploy.

---

## [1.21.0] — 2026-12-10

**Status:** Release branch `release/1.21.0` cut from `develop` @ `37cab994` on 2026-12-10. Pending merge to `master`.

**Release type:** Feature (P2 — new functionality)

**Summary:** Changes the default QR card heading from "SCAN TO TIP" to "SCAN TO PAY". No endpoint, parameter, contract, or layout change; the caller-supplied `heading` query parameter continues to be printed verbatim.

### Changes

- [IMPROVED] `feat(qr-card)`: `DEFAULT_CARD_HEADING` constant in `QRCodeService` updated from `"SCAN TO TIP"` to `"SCAN TO PAY"`. When no `heading` query parameter is provided to `GET /generateQRCodes` or `GET /v2/generateQRCodes`, the printed card heading now reads "SCAN TO PAY". A caller-supplied heading continues to be printed verbatim — no change to callers that already pass an explicit heading. Local variables and comments in `QRCodeService` renamed for consistency. (commit `5be0bdff`, PR #170)
- [NEW] Three new pixel-level tests added to `QRCodeServiceTest` (QR-SVC-06, QR-SVC-07, QR-SVC-08) covering default heading rendering, explicit heading override, and pixel-level assertion on the generated card. `QRCodeServiceTest` now has 8 tests total.

### Breaking changes

None. This is a default-value change only. Any caller that relied on the card printing "SCAN TO TIP" when no heading is supplied will now receive "SCAN TO PAY". No REST endpoint, response shape, parameter name, enum, or JWT structure changed.

### Not in this release

PR #169 `bugfix/sec-linkcode-auth` (SEC-LC-01 — `/linkCode/{code}` authentication hardening) is intentionally excluded. It remains open on `develop` for Lindani Masinga to merge himself. `GET /linkCode/{code}` remains public in this release. The `izinga-onboarding` admin card UI helper text update (PR #77) follows in its own separate release after this backend is verified live.

### Deployment sequence

1. `ijudi-api` only. No frontend deploy required for this change.
2. Deploy = push `master` after `git flow release finish`, which triggers `.github/workflows/aws-ecr-push.yml`: build (JDK 17) + tests, ECR push (af-south-1), ECS rolling deploy.
3. Preferred window: 05:00–07:00 SAST; deployed 2026-12-10.

### Rollback steps

1. ECS rolling deploy of the previous image tagged for `1.20.0` (commit `7782d8a5`) in the `ijudi-api-service` service on the `ijudi-api` cluster (af-south-1). Card heading reverts to "SCAN TO TIP" for callers that do not supply an explicit heading.
2. No database migrations in this release — rollback is clean with no data-recovery concern.
3. Notify Lindani Masinga immediately with reason for rollback.

### Smoke test plan

1. `GET /generateQRCodes?batchSize=1` with no `Authorization` header → **HTTP 401**. Confirms ADMIN-only gate (from 1.20.0) remains live.
2. `GET /v2/generateQRCodes?batchSize=1` with no `Authorization` header → **HTTP 401**. Confirms v2 endpoint also still gated.
3. `GET /linkCode/ZZZZZ` with no auth header → **HTTP 200**. Confirms `/linkCode` remains public.
4. `OPTIONS /generateQRCodes?batchSize=1` with `Origin: https://onboarding-izinga.web.app`, `Access-Control-Request-Method: GET`, `Access-Control-Request-Headers: authorization,app-version` → **HTTP 200** with correct `Access-Control-Allow-Headers`. Confirms CORS preflight still passes.
5. Any public GET (e.g. `/v2/store?longitude=28&latitude=-26&range=5`) → **HTTP 200**. Confirms general API health after deploy.
6. The rendered card heading is "SCAN TO PAY" — to be verified by Lindani using an ADMIN token on the production endpoint after deploy.

### Post-deployment monitoring

- **15 min**: Confirm `/generateQRCodes` still returns 401 for unauthenticated requests (smoke check 1); verify no 500-errors in ECS logs.
- **1 hour**: Confirm no regression in order placement, driver payout notifications, or user profile updates.
- **24 hours**: Growth & Analytics to watch for anomalies in order volume, sign-ups, or errors following the deploy.

### Gate citations

- PO addendum: Lindani Masinga — direct dispatch 2026-12-10; "SCAN TO PAY" heading change approved. No Architect / Security / Legal / UI / Marketing gate required for this default-value-only change.
- AI Code Review (iZinga Code Reviewer): PASS on commit `5be0bdff` (PR #170). https://github.com/lindanimasinga/ijudi-api/pull/170#issuecomment-7596925887
- Developer full unscoped suite: 0 failures / 0 errors / 4 skipped (run on `5be0bdff`).
- Reviewer full unscoped suite: 0 failures / 0 errors / 4 skipped (run on `5be0bdff`).
- CI: PR run 48618771853 — green.

---

## [1.20.0] — 2026-12-10

**Status:** Release branch `release/1.20.0` cut from `develop` @ `b805a421` on 2026-12-10. Pending merge to `master`.

**Release type:** Feature (P2 — new functionality) with security hardening

**Summary:** Adds optional DARK/LIGHT theme selection to `GET /generateQRCodes` and `GET /v2/generateQRCodes`, enforces a batchSize limit of 1–100, and gates both endpoints behind `ROLE_ADMIN` (previously public). PR #169 (`bugfix/sec-linkcode-auth`, SEC-LC-01 `/linkCode` authentication) is NOT included in this release.

### Changes

- [NEW] `feat(qr-card)`: Optional `theme` query parameter on `GET /generateQRCodes` and `GET /v2/generateQRCodes`. Accepted values: `DARK` (default — existing black background, white QR) or `LIGHT` (white background, `#212121` text and QR). Any other value returns HTTP 400. When a `theme` parameter is supplied, zip entry filenames carry a `_dark` or `_light` suffix to distinguish downloads. Introduces `CardTheme` enum. (commit `cb219327`, PR #168)
- [IMPROVED] `feat(qr-card)`: `batchSize` validated 1–100 on both endpoints. Requests outside this range return HTTP 400. Previously the parameter was unbounded, allowing arbitrarily large zip generation. (commit `cb219327`, PR #168)
- [NEW] `@NoRepositoryBean` annotation added to `ProfileRepo` in `izinga-commons`. Prevents Spring from attempting to instantiate the abstract base repository. `StoreRepository` and `UserProfileRepo` (which extend it) are unaffected — they were and remain concrete instantiated beans. (commit `cb219327`, PR #168)
- [NEW] `spring-security-test` added as a test-scope dependency; 25 new tests covering theme rendering, batchSize validation, ADMIN auth enforcement, and CORS preflight on the QR endpoints.

### Breaking changes — behaviour change / security hardening

`GET /generateQRCodes` and `GET /v2/generateQRCodes` now require `ROLE_ADMIN`. Previously these endpoints were public (no authentication required). After this release:

- An unauthenticated request returns **HTTP 401**.
- An authenticated request by a non-ADMIN user returns **HTTP 403**.

**Consumer impact:** The only known consumer is `izinga-onboarding`. It has been sending a Firebase Bearer token (ADMIN user) to this endpoint since v1.27.0, which shipped to production earlier on 2026-12-10. No other caller exists in any iZinga repo. No deploy-order dependency remains.

### Not in this release

PR #169 `bugfix/sec-linkcode-auth` (SEC-LC-01 — `/linkCode/{code}` authentication hardening) is intentionally excluded. It remains open on `develop` for Lindani Masinga to merge himself. `GET /linkCode/{code}` remains public in this release.

### Deployment sequence

1. `ijudi-api` only. No frontend deploy required. `izinga-onboarding` v1.27.0 is already live and already sends auth tokens.
2. Deploy = push `master` after `git flow release finish`, which triggers `.github/workflows/aws-ecr-push.yml`: build (JDK 17) + tests, ECR push (af-south-1), ECS rolling deploy.
3. **Do NOT open a pull request from `release/1.20.0` to `master`.** The workflow triggers on `pull_request` to `master` and would deploy the PR head to production immediately.
4. Preferred window: 05:00–07:00 SAST.

### Rollback steps

1. ECS rolling deploy of the previous image tagged for `1.19.0` (commit `b0f9c01f`) in the `ijudi-api-service` service on the `ijudi-api` cluster (af-south-1). This restores public `/generateQRCodes` — notify Lindani immediately.
2. `izinga-onboarding` v1.27.0 is unaffected by rollback (it already sends auth tokens, and the 1.19.0 endpoint accepted them too).
3. LIGHT card generation will be lost on rollback — no persisted data is affected.
4. Notify Lindani Masinga immediately with reason for rollback.

### Smoke test plan

1. `GET /generateQRCodes?batchSize=1` with no `Authorization` header → **HTTP 401**. Confirms ADMIN-only gate is live.
2. `GET /v2/generateQRCodes?batchSize=1` with no `Authorization` header → **HTTP 401**. Confirms v2 endpoint also gated.
3. `GET /linkCode/ZZZZZ` with no auth header → **HTTP 200**. Confirms `/linkCode` remains public (not in this release).
4. `OPTIONS /generateQRCodes?batchSize=1` with `Origin: https://onboarding-izinga.web.app`, `Access-Control-Request-Method: GET`, `Access-Control-Request-Headers: authorization,app-version` → **HTTP 200** with correct `Access-Control-Allow-Headers`. Confirms CORS preflight still passes for onboarding frontend.
5. Any public GET (e.g. `/v2/store?longitude=28&latitude=-26&range=5`) → **HTTP 200**. Confirms general API health after deploy.

### Post-deployment monitoring

- **15 min**: Confirm `/generateQRCodes` returns 401 for unauthenticated requests (smoke check 1); verify no 500-errors in ECS logs; confirm `izinga-onboarding` admin card generation flow still works (authenticated ADMIN token accepted).
- **1 hour**: Confirm no regression in order placement, driver payout notifications (FEAT-001 from 1.19.0), or user profile updates.
- **24 hours**: Growth & Analytics to watch for anomalies in order volume, sign-ups, or errors following the deploy.

### Gate citations

- AI Code Review (iZinga Code Reviewer): PASS on commit `cb219327` (PR #168). Full unscoped `./mvnw clean test` on JDK 17 run twice: 932 run / 0 failures / 0 errors / 4 skipped (both runs). `@NoRepositoryBean` safety verified. Matcher order and CORS preflight verified. Recorded at https://github.com/lindanimasinga/ijudi-api/pull/168#issuecomment-7595393566.
- CI: PR run passed; `develop` push run 48610520441 on `b805a421` = success.
- Live verification 2026-12-10: built jar of `b805a421` on `uat` profile; unauthenticated → 401 on both QR endpoints, `/linkCode` → 200, CORS preflight → 200; authenticated ADMIN: DARK and LIGHT batches downloaded, light pixel = white, zip filenames correct.
- Product Owner sign-off: Lindani Masinga — direct dispatch 2026-12-10.

---

## [1.19.0] — 2026-12-04

**Status:** Release branch `release/1.19.0` cut from `develop` @ `7bc4d4c6` on 2026-12-04. Pending merge to `master`.

**Release type:** Feature (P2 — new functionality) with security patch bundled

**Summary:** Adds driver payout completion WhatsApp notification via the `driver_payout_completed_v2` template (FEAT-001), closes BREACH-2026-002 (unauthenticated `PATCH /user/{id}` privilege-escalation and two related endpoint exposure issues), and fixes a silent wallet-balance event suppression bug (BUG-003). Live end-to-end UAT verified on 2026-12-04 (payout QJWJD, HTTP 200 from Meta Graph API, template accepted).

### Changes

- [NEW] `feat(FEAT-001)`: Driver payout completion WhatsApp notification. When a `MessengerPayout` transitions to COMPLETED (`paid=true`), the system sends the `driver_payout_completed_v2` WhatsApp template to the driver's registered mobile number. Template parameters: `{{1}}` = driver name, `{{2}}` = amount formatted to 2 decimal places (HALF_UP). ADR-032 cooldown throttle keyed on `payout.id` (per-payout, so a driver completing two separate payouts within 24h receives both notifications). Null/blank mobile guard logs and swallows. Exception-swallow contract preserved — no exception propagates to the payout status update path. (commit `577abf73`, ADR-032)
- [NEW] `feat(FEAT-001)`: Mobile number snapshot on `MessengerPayout`. `ReconServiceImpl.generatePayoutForMessengerAndOrder()` now snapshots the driver's mobile number into `Payout.mobileNumber` at payout creation time. Backfill runs on all PENDING payouts where `mobileNumber` is null — a driver's mobile is captured before payout completion fires. (commit `577abf73`)
- [FIX] `fix(FEAT-001)`: Template WABA correction — `driver_payout_completed` v1 was approved under the wrong Meta WhatsApp Business Account (WABA). A new template `driver_payout_completed_v2` (identical UTILITY body, two TEXT params) was submitted and approved under the correct "iZinga" WABA (ID 1938989483522995). Live-fire verified end-to-end on 2026-12-04: payout QJWJD, HTTP 200, Meta status "accepted", `WhatsappNotificationService` logged "Sent driver payout completed notification for payout QJWJD". (commit `b7b75ee5`)
- [FIX] `fix(FEAT-001)`: Success-logging bug in `notifyDriverPayoutCompleted()` — the method previously logged "Sent" even when Meta returned a non-2xx error response. Now captures the HTTP response object, logs success only on `response.isSuccessful()`, and logs an error with HTTP status code and error body otherwise. ADR-032 exception-swallow contract preserved. (commit `b7b75ee5`)
- [FIX] `fix(BUG-003)`: `OrderPayoutEventHandler` wrong ID comparison — the filter compared `payout.getToId()` against `order.getId()` (the order ID), but `Payout.toId` holds a user/messenger ID. The filter never matched, so `PayoutBalanceUpdatedEvent` (which pushes the driver's updated wallet balance to their Apple/Google Wallet pass) was never fired. Fixed to compare against `order.getShippingData().getMessengerId()`. Null guards added for `null` shippingData / messengerId (logs warning, returns early instead of NPE). (commit `a74990c6`)
- [FIX] `fix(BREACH-2026-002)` (ADR-037): Three-layer authentication and field-level authorization fix for `PATCH /user/{id}`. L2 — `SecurityConfig.java`: adds `.requestMatchers(PATCH, "/user/*").authenticated()` to block unauthenticated calls at the filter-chain level. L1 — `UserController.kt`: adds `@PreAuthorize("authentication.name == #id or hasAnyRole('ADMIN','STORE_ADMIN','MESSENGER_ADMIN')")`. L3 — `UserProfileService.kt`: new 4-param `update()` overload with field-level enforcement: role changes blocked for non-ADMIN callers; self-approval blocked for all roles including ADMIN; `STORE_ADMIN`/`MESSENGER_ADMIN` scope-checked; ICA fields self-only; `phone`/`id` always restored from persisted; `criminalCheckPass` restored from persisted. (commits `4ad5b15f`, `f34fea93`, `caadd7fe`, ADR-037)
- [FIX] `fix(BREACH-2026-002)`: Block `STORE_ADMIN` + `MESSENGER_ADMIN` self-assignment in OTP placeholder completion path. A WhatsApp-registered placeholder user (`role=null`) could previously self-assign `STORE_ADMIN` or `MESSENGER_ADMIN`, gaining those Spring Security authorities on the next request. The privileged-role set now includes all three: `ADMIN`, `STORE_ADMIN`, `MESSENGER_ADMIN`. (commit `f34fea93`)
- [FIX] `fix(BREACH-2026-002)`: Add `ADMIN`-only guards to `DELETE /user/{id}` and `GET /user/pending-approvals`. Both endpoints were missing `@PreAuthorize` and were accessible to any authenticated caller — `DELETE` exposed permanent data loss risk; `GET` exposed PII (names, phones, roles of all pending registrations). Both now require `hasRole('ADMIN')`. (commit `caadd7fe`)

### Breaking changes

Partial — security: `PATCH /user/{id}`, `DELETE /user/{id}`, and `GET /user/pending-approvals` now require authentication and appropriate role. Any unauthenticated or insufficiently authorized caller will receive 401/403 instead of 200. These are security fixes for endpoints that were incorrectly open; no legitimate production client flow uses them unauthenticated or cross-user. All three iZinga frontend apps (`cs-lifestyle`, `furniture-delivery-app`, `izinga-onboarding`) call `PATCH /user/{id}` only on the authenticated user's own profile — this is unaffected.

### Deployment sequence

1. `ijudi-api` only — no frontend deploy required. All changes are backend-only: event-driven WhatsApp notification, event handler ID fix, and security layer additions. No REST endpoint shapes, response models, or MCP tool names changed.
2. Deploy = `git flow release finish` push to `master`, which triggers `.github/workflows/aws-ecr-push.yml`: build + tests, ECR push, then ECS rolling deploy.
3. **Do NOT open a pull request from `release/1.19.0` to `master`.** The workflow also triggers on `pull_request` to `master` and would deploy the PR head to production immediately.
4. Preferred window: 05:00–07:00 SAST.

### Rollback steps

1. Redeploy the `v1.18.1` artifact (tag `1.18.1` on `master`) via ECS rolling deploy. This re-exposes BREACH-2026-002 — treat rollback as a P0 security incident and notify Lindani immediately.
2. Driver payout WhatsApp notifications will stop on rollback — no driver data is lost.
3. Apple/Google Wallet balance events (BUG-003 fix) will regress — no data loss.
4. Notify Lindani immediately with the reason for rollback and open a P0 security incident if rolling back to the vulnerable version.

### Smoke test plan

1. Complete a payout lifecycle for any driver with a mobile number on file: PENDING → PROCESSING → COMPLETED via admin recon dashboard. Expected: WhatsApp template message delivered to driver and "Sent driver payout completed notification for payout [ID]" in application logs. Confirms FEAT-001 end-to-end.
2. Send `PATCH /user/{id}` with no auth header. Expected: HTTP 401. Confirms BREACH-2026-002 L2 (SecurityConfig filter-chain block).
3. Send `PATCH /user/{id}` as an authenticated CUSTOMER trying to change `role` to `"ADMIN"`. Expected: HTTP 403. Confirms BREACH-2026-002 L3 (UserProfileService role-change guard).
4. Send `PATCH /user/{id}` as the owner of the profile with a legitimate field update (e.g., `name`). Expected: HTTP 200 and name updated. Confirms normal self-update flow unaffected.
5. Send `DELETE /user/{id}` as a non-ADMIN authenticated caller. Expected: HTTP 403. Send as ADMIN. Expected: HTTP 200. Confirms BREACH-2026-002 admin guard on DELETE.
6. Send `GET /user/pending-approvals` as a CUSTOMER. Expected: HTTP 403. As ADMIN. Expected: HTTP 200. Confirms BREACH-2026-002 admin guard on pending-approvals.
7. After payout COMPLETED event: check application logs for `PayoutBalanceUpdatedEvent` publish for the correct messenger ID. Confirms BUG-003 fix (wallet pass balance events now fire).

### Post-deployment monitoring

- **15 min**: Check logs for "Sent driver payout completed notification for payout" on first payout completion after deploy; confirm zero 500-errors on user endpoints; verify `connect=3s response=15s` OpenAI config still present in startup log.
- **1 hour**: Confirm at least one `PayoutBalanceUpdatedEvent` fired for a completed payout (BUG-003 regression check); verify no auth bypass attempts succeed on `PATCH /user/{id}`.
- **24 hours**: Growth & Analytics to monitor driver payout notification delivery rate and confirm Apple/Google Wallet balance updates are reaching drivers.

### Known deferred issues (carry forward — do NOT fix in this release)

1. **DEF-001 (FEAT-001)**: `WhatsappConfig.driverPhoneId` is declared in `WhatsappConfig.java` but never read by `WhatsappSenderResolver.resolve()`. DRIVER audience routes through the legacy fallback `phoneId` rather than a dedicated driver phone line. This was not blocking on this release because the legacy fallback phone number lives under the correct WABA. To be fixed in a future release with a targeted `DRIVER` audience branch in `WhatsappSenderResolver`.
2. **DEF-002 (FEAT-001)**: `WhatsappLineAdminController`'s phone-number-active-toggle endpoint validates `phoneNumberId.length() <= 15`, which would reject a correctly-sized 16-digit Meta phone number ID. No impact on this release; fix in future hardening pass.

### Gate citations

- Code Review (Gate 1, all branches): PASS — commits were reviewed and merged to `develop` via FEAT-001 and BUG-002 branches (Gate 1 complete).
- Security review (BREACH-2026-002): ADR-037 authored; Lindani Masinga reviewed the three-layer fix directly.
- QA Gate 2 (Release Manager sign-off): PASS — real end-to-end UAT on `uat` profile, 2026-12-04. Payout QJWJD: tip order → Yoco payment finalise → payout lifecycle PENDING → PROCESSING → COMPLETED → WhatsApp send. HTTP 200 from Meta Graph API, template `driver_payout_completed_v2` accepted, message status "accepted". Full unit test suite: BUILD SUCCESS, 0 failures, 0 errors (Corretto 17, `./mvnw clean test`, 2026-12-04).
- Product Owner sign-off: Lindani Masinga — direct dispatch 2026-12-04.

### Process note — BREACH-2026-002 hotfix path deviation

The `hotfix/BUG-002-patch-user-authz-complete` branch was merged to `develop` only, not to `master` directly as gitflow requires for hotfix branches. This is a Gate 1 / gitflow process deviation. The security fix is included in this release and will reach `master` via the v1.19.0 release. The deviation is noted here for the post-mortem. Future P0 security fixes must be merged to `master` first, then back-merged to `develop`, per the hotfix gitflow rule.

---

## [1.18.1] — 2026-11-11

**Status:** Merged to `master` and deployed to production on 2026-11-11. Tag `1.18.1` on `master` @ `e8c6214d`.

**Release type:** Patch (P1 — bug fixes, no new features)

**Summary:** Fixes two production defects in the WhatsApp AI agent pipeline that together prevented MCP tools from ever being invoked: (1) a new-session pre-dispatch shortcut that bypassed the AI agent entirely on first messages (`ADR-030`), and a Lombok `@Builder.Default` omission that silently left `AiAgentConfig.useTools=false` on all MongoDB-persisted configs, so even existing-session messages never reached OpenAI with tools enabled; (2) adds configurable retry (3 attempts, exponential back-off), dedicated connect/response timeouts (3 s / 15 s), and a customer-facing fallback message for all genuine OpenAI API failures, replacing the previous behaviour of total WhatsApp silence on any transient error (`ADR-031`).

### Changes

- [FIX] `fix(messaging)` CAUSE-A — ADR-030: Removed the `if (session.isNewSession())` pre-dispatch block from `WhatsappInboundEventHandler.handlePreDispatchFlows()`. The block sent a `sendLandingOptions` template and returned `null`, meaning the AI agent was never invoked on the first message of any session. The AI agent now handles all inbound messages including new sessions, and invokes the `send_landing_options_notification` MCP tool when appropriate. `WhatsappNotificationService.sendLandingOptions` is preserved — it is still used by `NotificationMcpController` and `SchedulerService`. (commit `dd3f5289`, ADR-030)
- [FIX] `fix(messaging)` CAUSE-B — Lombok `@Builder.Default` on `AiAgentConfig.useTools`: without this annotation Lombok ignores the field's `= true` initializer; the builder always produced `useTools=false`. All MongoDB-persisted `AiAgentConfig` documents (both `customer_support` and `driver_support`) therefore had `useTools=false`, so tools were never sent to OpenAI. Added `@Builder.Default`, plus backfill in `AiAgentConfigInitializer` on both existing-document paths so stale documents are corrected on next application startup. (commit `dd3f5289`)
- [FIX] `fix(messaging)` ADR-031 — OpenAI API retry and timeout: added `OpenAiRetryConfig` bean (`spring-retry` 2.0.10, BOM-managed) with `SimpleRetryPolicy(3, retryable-exception-map)`. Retryable: `ResourceAccessException`, `HttpServerErrorException`, `HttpClientErrorException.TooManyRequests`; non-retryable: all other 4xx (including HTTP 400 context-window overflow). `ExponentialBackOffPolicy`: 2 000 ms initial, ×2.0, 10 000 ms cap. No `@EnableRetry` or AOP weaving — programmatic `RetryTemplate` only. (commit `9425208c`, ADR-031)
- [FIX] `fix(messaging)` ADR-031 — Dedicated OpenAI `RestTemplate` with configurable timeouts: new `@Bean("openAiRestTemplate")` in `YocoHeaderConfig` (`izinga-yoco-pay`), injected via `@Qualifier` at `AiCustomerServiceAgent` and `StoreAiAgent`. Timeouts: connect 3 s, response 15 s (raised from initial 8 s after QA live-fire measured real round-trips of 6.73 s and 4.98 s on `uat`). Both values are configurable via `izinga.ai.openai.connect-timeout-seconds` and `izinga.ai.openai.response-timeout-seconds` in `application.yml` without a release. `@Primary` added to the existing shared `restTemplate()` bean to prevent `NoUniqueBeanDefinitionException` with two `RestTemplate` candidates. The shared bean body is unchanged. (commits `79217762`, `9425208c`, ADR-031)
- [FIX] `fix(messaging)` ADR-031 FIX-01 — Guard AI dispatch on `extractUserText`: IMAGE and INTERACTIVE messages now log `[AI-SKIP]` and return without sending the fallback, preventing double-message on driver document uploads and delivery-quote-acceptance taps. LOCATION messages still reach the AI via `Location#describe()`. (commit `8dde1721`, ADR-031 Decision 6)
- [FIX] `fix(messaging)` ADR-031 — Customer-facing fallback message: all genuine-failure exits from `handleWhatsappQueryForAgent` (exhausted retries, non-retryable 4xx, catch-all, misconfigured system prompt) now dispatch: "Sorry, I'm having a bit of trouble right now 🙏 Please try again in a moment, or reach us on WhatsApp at +27812815707 or email hello@curiousoft.dev." Fallback is dispatched from `WhatsappInboundEventHandler` (single choke point), not from inside the agents, so the correct WhatsApp line (determined by audience and storeId from `LineContext`) is always used. (commit `9425208c`, ADR-031 Decision 5)
- [IMPROVED] `docs(messaging)`: diagnostic logging for OpenAI request/response added in TASK 1 (`38791810`). Debug-log before AI dispatch check added in CAUSE-A fix (`dd3f5289`). Attempt counter at INFO (attempt=1 on first try) and WARN (attempt≥2 on retries) added per ADR-031 logging convention, providing positive evidence the call was made and greppable retry events (`[AI-ATTEMPT] attempt=N`).

### Breaking changes

None. All changes are confined to `izinga-messaging` and `izinga-yoco-pay` internals. No REST API endpoint shapes, response models, MCP tool names, enum values, JWT/auth token structure, or public contracts altered. The `useTools` backfill runs on startup — no manual migration required.

### Deployment sequence

1. `ijudi-api` only — no frontend changes required. The WhatsApp AI agent fix and OpenAI resilience changes are entirely server-side.

### Rollback steps

1. Redeploy the v1.18.0 artifact (tag `1.18.0` on `master`) via ECS. The WhatsApp AI agent will revert to never invoking MCP tools; existing-session `useTools=false` documents will remain uncorrected.
2. The `@Builder.Default` / `useTools` backfill is an in-place document update on startup; rolling back to 1.18.0 does not un-backfill already-corrected documents, but it does stop future corrections. No data loss.
3. The `OpenAiRetryConfig` bean and dedicated `RestTemplate` are new additions only — no schema or config changes that persist on rollback. Rolling back removes the timeouts and retry; OpenAI calls resume with no timeout and no retry (pre-patch behaviour).
4. Notify Lindani immediately if rollback is triggered and state which symptom prompted it.

### Smoke test plan

1. Send a WhatsApp message as a customer on a new session (first message on a fresh session) — verify the AI agent responds with an appropriate template or reply, not silence. Confirms CAUSE-A fix (new-session bypass removed).
2. Send a WhatsApp message as a customer on an existing session and expect a tool-use response (e.g., ask about an open order) — verify the AI agent calls the relevant MCP tool (e.g., `find_order_by_id`) and returns a data-driven reply. Confirms CAUSE-B fix (`useTools=true` now effective).
3. Check application startup logs — verify `connect=3s response=15s` is logged for the OpenAI `RestTemplate` configuration, and that the application starts with no `NoUniqueBeanDefinitionException`. Confirms ADR-031 timeout config loaded.
4. Send an image (driver document upload) via WhatsApp — verify `[AI-SKIP]` appears in logs and no apology fallback is sent to the driver. Confirms ADR-031 FIX-01 (IMAGE guard).
5. Simulate an OpenAI 503 (or disconnect the VPN mid-flight) and send a WhatsApp message — verify `[AI-ATTEMPT] attempt=1`, `[AI-ATTEMPT] attempt=2`, `[AI-ATTEMPT] attempt=3` appear in logs at WARN level, and the customer receives the fallback message. Confirms retry and fallback dispatch.

### Post-deployment monitoring

- 15 min: Check logs for `[AI-SKIP]` only on IMAGE/INTERACTIVE, absence of null-return events from `StoreAiAgent` or `AiCustomerServiceAgent`, and absence of `NoUniqueBeanDefinitionException`. Confirm `connect=3s response=15s` in startup log.
- 1 hour: Confirm WhatsApp AI MCP tool-call volume is non-zero — at least one `[AI-ATTEMPT]` log line from a real customer message. Growth & Analytics to watch for first confirmed MCP tool invocations (should be the first time these have ever fired in production).
- 24 hours: Review AI agent response quality — confirm customers are receiving data-driven replies via MCP tools rather than template-only responses. Flag any unexpected double-messages or spurious fallback apologies to Engineering.

### Gate citations

- Code Review: PASS — iZinga Code Reviewer, `bugfix/mcp-tool-dispatch-fix` (commits `38791810`, `dd3f5289`, `685bdc47`; merge `4177d3fe`) — 2026-11-10
- Code Review: PASS — iZinga Code Reviewer, `bugfix/openai-api-retry-resilience` (commits `9425208c`, `8dde1721`, `79217762`, `7af800ca`, `5c3faa96`; merge `259f8f31`) — 2026-11-11
- QA full regression (Gate 2): PASS on `release/1.18.1` @ `8bc6e404` — 1694 tests, 0 failures, 0 errors, 19 skipped, BUILD SUCCESS, Corretto 17 (2026-11-11). Note: the development verification in ADR-031 reported 918 tests; the Release Manager Gate 2 run on the release branch reports 1694. Module breakdown: izinga-ordermanager 911, izinga-messaging 257, izinga-usermanagement 248, izinga-recon 162, izinga-payfast 62, izinga-commons 35, izinga-documentmanagement 13, izinga-yoco-pay 6. The 776-test gap versus the development count likely reflects modules not included in the developer's environment run; this is flagged into `task_723cde3e` (pre-existing build-instability investigation) but is NOT a blocker — the release branch runs clean with 0 failures and 0 errors across all 1694 tests.
- Live-fire on `uat` profile (`+27812815707` only): both fixes verified end-to-end (2026-11-10–11). ADR-031 live-fire record: `docs/test-plans/platform/openai-retry-resilience.md`. Tool-dispatch test plan: `docs/test-plans/customer/whatsapp-ai-agent-tool-dispatch.md`.
- Product Owner sign-off: Lindani Masinga — direct dispatch 2026-11-11

---

## [1.18.0] — 2026-11-08

**Status:** Merged to `master` and deployed to production on 2026-11-09. Tag `1.18.0` on `master` @ `1d629e68`.

**Release type:** Feature (P2 — new functionality)

**Summary:** Adds two WhatsApp outbound notification MCP tools — `send_landing_options_notification` and `send_shop_options_notification` — enabling AI agents to send iZinga service-category and shop-options template messages directly from an MCP `tools/call`. Tool count grows from 17 to 19 across 7 controllers. The `izinga_shop_options` Meta template is Approved/Active and was live-fire verified against the UAT profile on 2026-11-08.

### Changes

- [NEW] `feat(ADR-029)`: `send_landing_options_notification` MCP tool — implemented in `NotificationMcpController.sendLandingOptionsNotification()`. Sends the `izinga_landing_options` WhatsApp template via `WhatsappNotificationService.sendLandingOptions`. Gate: SEC-MCP-01 null-audience hard reject enforced; `@McpAudience({CUSTOMER, DRIVER, STORE, ADMIN, OTP})` — all five caller types. Routes via `WhatsappSenderResolver.resolve(audience, storeId)` so the correct branded WhatsApp phone ID is used. (commits `af0e5779`, `4556dcfd`, PR #163)
- [NEW] `feat(ADR-029)`: `send_shop_options_notification` MCP tool — implemented in `NotificationMcpController.sendShopOptionsNotification()`. Sends the `izinga_shop_options` WhatsApp template via new `WhatsappNotificationService.sendShopOptions(mobileNumber, name)`. Explicitly annotated `@McpPublicTool`: unauthenticated MCP callers may invoke it by design, as the template contains only public shop-category listings and no personal or account data. Routes always via the main customer WhatsApp line (`Audience.CUSTOMER, null`). The `@McpPublicTool` annotation does NOT weaken the SEC-MCP-01 null-audience gate on any existing tool; it is structurally enforced by the new ArchUnit R7 rule. (commits `af0e5779`, `335bcc6a`, `4556dcfd`, PR #163)
- [NEW] `feat(ADR-029)`: `@McpPublicTool` annotation — new `@Target(METHOD) @Retention(RUNTIME)` marker in `izinga-ordermanager`. It is the only mechanism by which a tool method opts out of the SEC-MCP-01 null-audience gate. It may NOT be added to any existing tool. (commit `4556dcfd`, PR #163)
- [NEW] `feat(ADR-029)`: ArchUnit R7 — `R7_toolMethodsMustHaveIdentityGateOrBePublicTool` rule added to `McpArchitectureTest`. Applies to all `@Tool`-annotated methods in `@McpToolController` classes that are NOT `@McpPublicTool`, and asserts each has an inline identity gate (or delegates to a private helper that does). Non-vacuity proven by `R7ViolatorFixture` (a deliberately misconfigured fixture in `fixtures.izinga.violations`, outside the production component scan). (commit `4556dcfd`, PR #163)
- [NEW] `feat(ADR-029)`: `WhatsappNotificationService.sendShopOptions(String mobileNumber, String name)` (returns `boolean`) added to `izinga-messaging`. Phone normalisation (`0` → `+27`), null/blank guard, `izinga_shop_options` template construction, Meta API call, graceful `Exception` absorption returning `false` with ERROR log on failure (AC-09 defect fix). (commit `335bcc6a`, PR #163)
- [FIX] `fix(messaging)` DEF-1/AC-09: `sendShopOptions` catches `DataAccessException` from `WhatsappSenderResolver.resolve()` as a checked `Exception` (not `IOException`), so a Mongo connection failure during template routing logs and returns `false` instead of propagating unchecked. (commit `335bcc6a`, PR #163)
- [FIX] `fix(security)` SEC-06 FIX-01/FIX-02: `NotificationMcpController` log statements mask the caller's phone number before writing to log output. (commit `b149604a`, PR #163)
- [IMPROVED] `refactor(ADR-029)`: `McpToolContractSnapshotTest` golden file updated — `EXPECTED_TOOL_COUNT` 17 → 19, `NotificationMcpController` wired, two new tool names added. `McpArchitectureTest` controller count 6 → 7, tool name list updated. `McpAccessMatrixTest` gains 12 new matrix rows (6 per new tool across all audience combinations). (commit `4556dcfd`, PR #163)
- [IMPROVED] `docs(ADR-029)`: ADR updated with final implementation details, test plan, and UAT platform test spec. (commits `e8c80e5a`, PR #163)

### Breaking changes

None. All changes are additive. No REST endpoint paths, methods, or response shapes changed. No existing MCP tool names changed or removed. No JWT/auth token structure changed. No enum values changed. The 17 existing tools are byte-for-byte identical to 1.17.0 — no security invariant on any existing tool is weakened.

### Live-fire verification (2026-11-08, UAT profile)

`send_shop_options_notification` was tested end-to-end against the real UAT profile:

- MCP `tools/call` issued to `send_shop_options_notification` with **no auth header** (tokenless, verifying public access is real, not just documented).
- `izinga_shop_options` template status on Meta: **Approved / Active** at time of test.
- Meta API returned: HTTP 200, `wamid…` message ID, `"messages"[0].message_status: "accepted"`.
- WhatsApp message delivered to +27812815707.

`send_landing_options_notification` was tested in the same session against the authenticated path and confirmed functional via the Spring MVC unit tests (100% branch coverage, 9 test cases).

### Deployment sequence

1. **ijudi-api only.** No frontend deploy is required. All changes are backend-only (new MCP tools, new messaging service method). izinga-onboarding, cs-lifestyle, furniture-delivery-app, and ijudi (Flutter) keep working unchanged.
2. Deploy = `git flow release finish` push to `master`, which triggers `.github/workflows/aws-ecr-push.yml`: build with tests, ECR push, then an ECS rolling deploy (`ijudi-api` cluster, `ijudi-api-service`, Fargate, min 100% / max 200%, deployment circuit breaker **disabled**).
3. **Do NOT open a pull request from `release/1.18.0` to `master`.** `aws-ecr-push.yml` also triggers on `pull_request` to `master` and would deploy the PR head to production immediately.
4. Preferred window: 05:00–07:00 SAST.

### Rollback steps

1. **Full rollback (ECS task re-pinning):** `aws ecs update-service --cluster ijudi-api --service ijudi-api-service --task-definition first-run-task-definition:LATEST_1_17_0_REVISION --force-new-deployment --region af-south-1`. Pin to the ECS task revision that was live before this deploy (confirm the revision number in ECS before deploying). The two new MCP tools become unavailable; all 17 existing tools remain functional on 1.17.0.
2. **No data migration to revert.** The `NotificationMcpController`, `@McpPublicTool`, `sendShopOptions`, R7 rule, and updated contract snapshot are all additive and have no MongoDB side effects. Rolling back leaves no stranded schema state.
3. **Forward-fix path:** if only the new tools misbehave post-deploy, they can be disabled in a `hotfix/1.18.1` cut from `master` without affecting any other functionality.
4. Notify Lindani immediately if rollback is triggered.

### Smoke test plan

1. **Startup**: CloudWatch `/ecs/first-run-task-definition` shows `Started IjudiApplication`, MCP `Registered tools: 19`, and no `Could not resolve placeholder` or `IllegalStateException`.
2. **send_shop_options_notification — tokenless path**: `POST https://api.izinga.co.za/mcp` `tools/call send_shop_options_notification` with no `?scope=` parameter. Expected: Meta API call succeeds and a WhatsApp message is delivered to the target number; no IDENTITY_REFUSAL.
3. **send_landing_options_notification — authenticated path**: invoke `send_landing_options_notification` via a valid CUSTOMER or DRIVER scope token. Expected: `izinga_landing_options` template delivered to the target number.
4. **send_landing_options_notification — tokenless DENY**: invoke `send_landing_options_notification` with no scope token. Expected: `IDENTITY_REFUSAL:` rejection; no template sent; audit record written to `agent_identity_audit_log`.
5. **Existing tool unchanged — tokenless still rejected**: `POST /mcp` `tools/call find_order_by_id` without `?scope=`. Expected: `IDENTITY_REFUSAL` unchanged (R7 invariant preserved — no existing tool was reclassified as public).
6. **Customer WhatsApp line functional**: from a known test number, trigger the customer flow. Expected: AI agent replies using `find_store_or_shops_by_id` and `find_order_by_id` without error (confirms 1.17.0 MCP surface is fully intact).

### Post-deployment monitoring

- **15 min**: CloudWatch logs confirm MCP tool registration at 19; no ERROR on new controller initialization. Meta API calls for the two new tools confirm HTTP 200.
- **1 hour**: No unusual spikes in `/mcp` calls or unexpected IDENTITY_REFUSAL events on existing tools. Growth & Analytics to watch for anomalies in order volume or error rates.
- **24 hours**: Confirm `send_shop_options_notification` activity in logs aligns with expected onboarding flow volume; no unintended mass-notification events.

### Gate citations

- Code Review: PASS — iZinga Code Reviewer, PR #163 (Gate 1)
- QA Gate 1: PASS — iZinga QA & Test Automation, per-feature on `feature/mcp-whatsapp-outbound-notifications` (Gate 1, prior to PR #163 merge)
- QA Gate 2 (full regression): PASS — iZinga Release Manager, 1,666 tests run, 0 failures, 0 errors, 19 skipped (full unscoped reactor, `release/1.18.0` @ `2fab1a2f`, 2026-11-08, Corretto 17)
- Product Owner sign-off: required prior to release finish
- Deployment authorised by: Lindani Masinga — pending direct instruction

---

## [1.17.0] — 2026-11-06

**Status:** Release branch `release/1.17.0` cut from `develop` @ `22a90484` on 2026-11-06. NOT yet merged to `master`. Finish is waiting on the open gate items listed under "Gate citations".

**Release type:** Feature + Security (P1/P2). Contains **breaking changes to the MCP tool surface only**. Lindani Masinga approved shipping them as 1.17.0, with no major-version bump, on 2026-11-06. The REST API contract is unchanged (see "Breaking changes").

**Summary:** Hardens the AI-agent MCP surface end to end. Every MCP tool is now scoped to the WhatsApp caller's identity (ADR-024). Tokenless MCP calls are rejected (SEC-MCP-01/02, ADR-027). All 17 tools sit behind a dedicated controller layer, and `create_user` is removed from MCP (ADR-026). The store-scope JWT now signs with the real Secrets Manager secret instead of a public fallback (SEC-WA02-01-B, PR #162). About 300 JUnit 4 tests that had been silently skipped are running again (868 → 1,167 at PR #155 merge), and the real production bugs they exposed are fixed. Payout disbursement is fixed: no more duplicate messenger payouts, no more silently abandoned payouts, one notification per 24 h at most, and payouts no longer fail when a driver has no email address (ADR-028).

### Changes

**AI-agent identity scoping and MCP authentication**

- [NEW] `feat(ADR-024)`: Caller-identity scoping on all MCP tools. The scope JWT now carries a `callerPhone` claim. `CallerIdentityValidator` (izinga-commons) makes CUSTOMER and DRIVER callers reach only their own profile, orders, payouts and documents, or orders assigned to them as a driver. Any attempt to reach a third party throws `IDENTITY_REFUSAL:` with product-reviewed wording. Each violation writes an async record to the new `agent_identity_audit_log` collection. (PR #151, commits `0263571d`, `de49462e`)
- [FIX] `fix(security)` SEC-MCP-01 (#153): Closes the tokenless MCP auth bypass. Before this fix, a `/mcp` request with no scope token, or with an invalid or expired one, skipped every identity check. `StoreScopeValidationFilter` now flags every `/mcp/**` request as an MCP request before parsing the token, and all 17 tools hard-reject a null audience. (PR #156, `ddbc9f71`)
- [FIX] `fix(security)` SEC-MCP-02 (#154): Adds per-tool audience gates to the four tools that had none: `find_orders_by_messenger_id`, `find_stores_by_owner`, `find_users`, `start_order`. (PR #156, `ddbc9f71`)
- [NEW] SEC-MCP-07: Bank `accountId` is masked in every store payload returned to an MCP caller (`find_store_or_shops_by_id`, `find_stores_by_owner`, `find_stores`). The masked value is never written to MongoDB. (PR #156)
- [NEW] `feat(security)` ADR-027 AMD-01: New `ADMIN` MCP audience (`Audience.ADMIN`). It is minted at runtime only when the WhatsApp caller resolves to a `ProfileRoles.ADMIN` profile **and** webhook HMAC signature verification is active (`whatsapp.cloud.appSecret` configured). It fails closed: while `appSecret` is unset, as it is in production today, ADMIN is never minted and no extra DB read happens. ADMIN can never come from `AiAgentConfig`; a config with audience ADMIN is demoted to CUSTOMER with a WARN. Gate changes: `find_users` → ADMIN only; `find_orders_by_messenger_id` → DRIVER (own) + ADMIN; `find_stores_by_owner` → STORE (owner match) + ADMIN; `start_order` → CUSTOMER, STORE, ADMIN. (PR #156, `9a5f1eb4`)
- [IMPROVED] `refactor` ADR-026 / MCP-SEC-03: All MCP `@Tool` methods moved out of domain services into dedicated `@McpToolController` beans: `OrderCreationMcpController`, `DocumentUploadMcpController`, `UserMcpController`, `OrderMcpController`, `StoreMcpController`, `PayoutMcpController`. Domain services no longer read caller-identity ThreadLocals. `GuardedToolCallback` fails closed if a tool is ever invoked outside the MCP request path. Each tool declares its allowed audiences with `@McpAudience`. ArchUnit rules R1–R6, a tool-contract golden-file snapshot and an access-matrix test now break the build on any regression. `@RequiresAudience` is retired. (PRs #157, #158, #159, #160; `c71d0290` … `ff1d9fe9`)
- [REMOVED] **BREAKING (MCP surface):** `create_user` removed from the MCP tool surface (ADR-026 Phase 2b / OQ-7, Lindani's decision 2026-11-05). MCP now exposes 17 tools instead of 18. User creation stays on REST (`UserController`) and internal callers. AI agents can no longer register users over WhatsApp; drivers and stores register through driver.izinga.co.za, shop.izinga.co.za or izinga-onboarding. (PR #160, `4e388c0f`)

**Secrets / startup**

- [FIX] `fix(security)` SEC-WA02-01-B: Removed the silent `:change-this-secret-to-minimum-32-chars!` fallback for the store-scope JWT secret. The fallback is publicly visible in git, and production has been signing and verifying scope JWTs with it, so anyone with repo access could forge a scope token. A missing secret now fails startup loudly. (PR #152, `9777c3c2`)
- [FIX] `fix` (release-blocking): The store-scope JWT placeholder is now `${store.scope.jwt.secret}`, matching the key name actually stored in AWS Secrets Manager (`izinga-uat` and `izinga-prod`). Without this fix, PR #152 would have crashed `izinga-ordermanager` on startup in UAT and production (`Could not resolve placeholder 'STORE_SCOPE_JWT_SECRET'`). Live boot against the real `izinga-uat` secret was verified before and after the fix. The key's presence in `izinga-prod` (64 chars) was confirmed by the Release Manager on 2026-11-06. The local-dev env var `STORE_SCOPE_JWT_SECRET` still works through relaxed binding. (PR #162, `b612cf6a`)

**Test engine and the production bugs it exposed (PR #155, `d4a43158`)**

- [FIX] `test`: Added `junit-vintage-engine`. Since the Spring Boot 3.3.6 / Surefire 3.2.5 upgrade, every JUnit 4 test class had been silently reporting 0 tests. The full reactor now runs **1,632 tests** (0 failures, 0 errors, 19 skipped).
- [FIX] Payout scheduler duplicate messenger payouts: `updateMissingPayouts` compared messenger payouts against `order.getShopId()`, so the "payout already exists" check never matched and a second messenger payout was generated. The same path also called a `@Tool` method from the scheduler thread, which crashed under caller-identity enforcement. It now calls the internal generate methods.
- [FIX] Google Maps outage / unroutable address: `IjudiUtils.calculateDrivingDirectionKM` no longer crashes on an empty geocode response and no longer prices a no-route trip as 0 km. Delivery-distance logic is extracted into `DeliveryCalculationService`. `POST /order` and the delivery-price estimate now return **503** (`DeliveryDistanceUnavailableException`) or **400** with `{"error": "..."}`, and no order is persisted, instead of a 500.
- [FIX] Service fee: no longer NPEs on INSTORE orders without `shippingData`. The delivery-fee part of the service fee is 0 when the order has free delivery or no shipping data.
- [FIX] `PATCH /store/{id}` data loss: a partial payload no longer wipes `name`, `address`, `latitude`/`longitude` or `categories`. The admin-set flags `profileApproved`, `hasPaymentAgreement`, `deliversFromMultipleAddresses`, `generateMissingImages` and `quoteRequired` are OR-merged and are no longer reset to `false` by an omitted field. **Side effect:** these five flags can no longer be switched from `true` to `false` through this endpoint. See "Known behaviour changes".
- [FIX] `OrderServiceImpl`: null `orderType` guard; terminal-stage progress guard (400 instead of an index error); vehicle-type normalisation for delivery fee lookup.
- [FIX] `Device.token` `@NotBlank` now actually validates (`@field:` target). A blank device token is rejected with 400 at the model.
- [FIX] FCM: `FCMMessage`/`FCMNotification` equality; WebPush block sent only when a link is present.
- [FIX] `GooglePassGenerator`: credentials refresh lazily instead of at construction.

**Payout disbursement (PR #161, `2bca9bb4`, `375f8929`, ADR-028)**

- [NEW] ADR-028: Payout generation returns a sealed `PayoutGenerationOutcome`: `Created`, `NotApplicable` or `Deferred`. When a store or messenger with a payment agreement has no bank details, the outcome is `Deferred`. The order keeps `payoutCreated=false` and is retried on the next hourly scheduler run. Before this change the payout was silently dropped and the order marked done.
- [NEW] ADR-028: A cross-stage double-pay guard checks `existsByToIdAndOrderId` (on `orders._id`) before generating any payout, covering PENDING, PROCESSING, COMPLETED and VOIDED. New compound indexes `messenger_payout_cross_stage_idx` and `shop_payout_cross_stage_idx` are auto-created on startup.
- [NEW] BUG-3 / GAP-7: WhatsApp notification to drivers (`driver_missing_bank_details`) and store owners (`store_missing_bank_details`) when a payout is deferred for missing bank details. It is throttled to one per recipient per type per 24 h through the new `payout_notification_cooldowns` collection (TTL 86,400 s). The store template is still pending Meta approval, so sends fail with HTTP 400, which is logged and swallowed and never blocks payout generation.
- [FIX] DEF-1: A messenger with no email address no longer NPEs during payout generation (`emailAddress` is no longer forced with `!!`).
- [FIX] GAP-3: The bank reconciliation result now persists `failureReason` and increments `attemptCount` on each attempt. On `paid=false` the payout goes back to PENDING for retry. On `paid=true` it advances to COMPLETED and the reason is cleared.
- [FIX] BUG-7: The payout bundle CSV (FNB BInSol) now quotes every field per RFC 4180, with internal quotes doubled, and the trailing `", "` separator becomes `","`. A comma in a store name or reference no longer shifts the columns. **This changes the bank upload file format.** See "Pre-deploy checks".

**Docs / tests**

- ADR-026, ADR-027, ADR-028, the MCP-SEC-03 feature brief, the start-order prompt-injection security review, and test plans: `admin/mcp-controller-layer-separation.md`, `admin/mcp-tools.md`, `driver/payout-disbursement.md`, `driver/ai-agent-boundary-discipline.md`, `driver/ai-agent-whatsapp-live-trace.md`, `admin/junit4-engine-and-production-null-guards.md`.
- Added `.env.example` for local dev and put `.env` in `.gitignore`.
- `MCP_VSCODE_GUIDE.md` updated for the `create_user` removal.

### Breaking changes

**REST API:** none. No REST endpoint path, method or success-response shape was removed or renamed. Behaviour changes on REST are limited to error paths: 400/503 with an `{"error"}` body where there used to be a 500, plus the PATCH flag semantics described under "Known behaviour changes". JWT/Firebase auth structure is unchanged. `Audience` (internal MCP/WhatsApp enum, not exposed on REST) gains the `ADMIN` value. `Payout` gains `failureReason` and `attemptCount`, which are additive.

**MCP surface (breaking for MCP clients):**
1. `create_user` is removed (18 → 17 tools).
2. Every MCP tool call now needs a valid, unexpired store-scope JWT in the `?scope=` query parameter. Tokens have a 5-minute TTL and are signed with the real `store.scope.jwt.secret`. External MCP clients without a scope token get `IDENTITY_REFUSAL` on every tool. That covers the Claude connector used by the "iZinga Driver Customer Service" agent, VS Code / Copilot set up from `MCP_VSCODE_GUIDE.md`, and any token minted under the old public fallback secret. In-process WhatsApp agents mint their own tokens and are unaffected.
3. Audience narrowing: CUSTOMER/DRIVER can no longer call `find_stores_by_owner`; STORE can no longer call `find_users`. Until `whatsapp.cloud.appSecret` is configured in production, `find_users` cannot be reached at all, and `find_orders_by_messenger_id` is DRIVER-own only.

### Known behaviour changes (accepted or flagged, not regressions in the success path)

- `PATCH /store/{id}` can no longer turn `profileApproved`, `hasPaymentAgreement`, `deliversFromMultipleAddresses`, `generateMissingImages` or `quoteRequired` from `true` to `false`. Visible impact: in izinga-onboarding, choosing "Generate missing images → NO" on business-update is silently ignored for a store where it is currently YES. Any store un-approval or suspension must go through a direct DB update until a targeted admin endpoint exists.
- Orders whose payouts were silently abandoned under 1.16.0 (already `payoutCreated=true` with no payout) are **not** retried. The deferred retry applies only to orders processed from now on.
- Existing duplicate PENDING messenger payouts created by the pre-fix scheduler bug are **not** cleaned up by this release. **Known risk, accepted by Lindani Masinga on 2026-11-06.** The cleanup is deferred and will be handled separately, outside this release's scope. Until then, check payout bundles for repeated recipient/order pairs before upload.
- `agent_identity_audit_log` stores `callerPhone`, but the code creates only a plain (non-TTL) index on `timestamp`. The 90-day retention in the KDoc is not enforced until a TTL index is created in MongoDB (POPIA retention follow-up).

### Known open items (NOT in this release, not blocking)

- WhatsApp webhook signature verification (`whatsapp.cloud.appSecret`) is still not configured in production. This is a known risk Lindani has accepted. While it stays unset, ADMIN MCP minting stays dormant (fail-closed). Configuring it later turns on HMAC verification and ADMIN minting together and needs its own rollout plan.
- ADR-028 PQ-1 (missing-profile retry semantics) and PQ-2 (720 h window escalation): open product questions.
- F4-1 (store-line agent tool allowlist not enforced), REST role self-assignment (#138), formal ADR-025 retirement: tracked separately.
- Two Claude agent `.md` files still reference the removed `create_user` MCP tool. The Agent Engineering Manager owns that fix; it is not part of this code release.
- Build instability (task_723cde3e): `OrderControllerTest` / `OrderServiceTest` flake non-deterministically on CI. The master deploy build runs `mvn clean package` with tests, so a flake can fail the deploy job, which then needs a re-run.

### Deployment sequence

1. **ijudi-api only.** No frontend deploy is required. Every REST change is additive or error-path only. izinga-onboarding, cs-lifestyle, furniture-delivery-app and ijudi (Flutter) keep working unchanged.
2. Deploy = `git flow release finish` push to `master`, which triggers `.github/workflows/aws-ecr-push.yml`: build with tests, ECR push, then an ECS rolling deploy (`ijudi-api` cluster, `ijudi-api-service`, Fargate, min 100 % / max 200 %, deployment circuit breaker **disabled**).
3. **Do NOT open a pull request from `release/1.17.0` to `master`.** `aws-ecr-push.yml` also triggers on `pull_request` to `master`, its deploy job has no event guard, and the `production` environment has no protection rules. Opening the PR would deploy the PR head to production immediately.
4. Preferred window: 05:00–07:00 SAST. During the rolling overlap, the old task (fallback secret) and the new task (real secret) both sit behind the load balancer. A scope JWT minted on one task can fail validation on the other, so a few WhatsApp agent replies may get `IDENTITY_REFUSAL` for up to ~5–10 minutes.

### Pre-deploy checks

- [x] `store.scope.jwt.secret` present in `izinga-prod` (64 chars) and `izinga-uat` (64 chars). Checked on key names and length only; the value was never read out.
- [x] Every other property newly injected in this release (`google.maps.api.key`, `ukheshe.main.account`, `service.markup.perc`) resolves in prod. No new ECS env vars, no IAM change, no new secrets.
- [ ] FNB BInSol dry-run: running in parallel, not a hard blocker on release prep (Lindani, 2026-11-06). Shop and messenger dry-run bundles were generated with the 1.17.0 `CsvWriter.kt` code path using synthetic QA data: a name containing a comma, a name containing double quotes, and plain names, with R1–R3 amounts and fake accounts. Lindani is to import them into FNB Online Banking himself, validate only and do NOT authorise, and confirm the quoted format is accepted before the first post-release payout bundle is uploaded.
- [x] ~~Prod Mongo duplicate-payout count~~: deferred. Known risk accepted by Lindani on 2026-11-06 and out of scope for this release.
- [ ] Confirm whether any external MCP client (the Claude connector behind "iZinga Driver Customer Service") is still needed against prod. It will lose all tools at cutover.

### Rollback steps

**Full rollback (preferred for any startup failure, auth regression or payout anomaly). Takes about 3–5 minutes and needs no CI:**
1. `aws ecs update-service --cluster ijudi-api --service ijudi-api-service --task-definition first-run-task-definition:299 --force-new-deployment --region af-south-1`. Revision 299 is the live 1.16.0 task (image `ijudi-api:ae3df6a3…`, tag `1.16.0`).
2. Do **not** revert on `master` while incident-handling: every push to `master` redeploys. Forward-fix through `hotfix/1.17.1` cut from `master`, which then back-merges to `develop`.
3. Notify Lindani that rollback was triggered, with the reason.

**Data and behaviour consequences of rolling back to 1.16.0:**
- No schema migration needs reverting. `agent_identity_audit_log`, `payout_notification_cooldowns`, the two payout compound indexes and the new `failureReason`/`attemptCount` fields are additive and ignored by 1.16.0.
- Rolling back **re-opens**: the tokenless MCP bypass, the public fallback JWT secret, `create_user` on MCP, duplicate messenger payouts, silent payout abandonment, the Maps-outage 500s and PATCH data loss. Orders left `payoutCreated=false` by a `Deferred` outcome will be marked done by 1.16.0's scheduler without a payout. Keep any rollback short and do not export a payout bundle while on 1.16.0.

**Per-piece rollback (forward-fix in `hotfix/1.17.1`, used when only one area misbehaves):**
- **App fails to start (secret/placeholder):** with the circuit breaker off, ECS keeps the 1.16.0 task serving and retries the new task, and the GitHub deploy job times out on service stability. Run step 1 above to stop the retries, then fix the key in Secrets Manager or the placeholder (`b612cf6a`).
- **ADMIN-over-MCP (PR #156 AMD-01):** dormant while `appSecret` is unset, so nothing to roll back at deploy. If ADMIN misbehaves after `appSecret` is configured later, removing `appSecret` and restarting disables ADMIN minting with no code change (this also disables HMAC verification).
- **SEC-MCP-01/02 or ADR-024 rejecting a legitimate agent:** first check the agent's `AiAgentConfig.audience` and its `?scope=` minting. The code is layered (ADR-024 → #156 → ADR-026), so there is no isolated revert. Use the full rollback if WhatsApp agents broadly fail.
- **`create_user` removal:** revert `4e388c0f` in a hotfix to restore the tool (golden file and ArchUnit tests update with it).
- **Payout CSV rejected by FNB:** revert the `csvAppend` hunk of `2bca9bb4` (`CsvWriter.kt`) in a hotfix. Until then, re-save the CSV without quotes manually for the upload.
- **Deferred retry / notification throttle misbehaving (e.g. a notification storm or a scheduler loop):** hotfix-revert the ADR-028 scheduler hunk. The 24 h cooldown caps notifications even while a fix is pending.
- **PATCH flag OR-merge blocking a required un-set:** set the flag directly in Mongo as a stop-gap; the targeted admin endpoint is a follow-up.

### Smoke test plan (run immediately after the ECS deployment reaches steady state)

1. **Startup**: CloudWatch `/ecs/first-run-task-definition` shows `Started IjudiApplication`, MCP `Registered tools: 17`, and no `Could not resolve placeholder` / `IllegalStateException`. Expected: one healthy task on the new image, old task drained.
2. **Tokenless MCP rejected**: `POST https://api.izinga.co.za/mcp` `tools/call find_order_by_id` without `?scope=`. Expected: `IDENTITY_REFUSAL` or audience-violation refusal, no order data.
3. **Customer WhatsApp line**: from a test number with a known order, ask "where is my order". Expected: the agent looks the order up and replies with the real status. This proves scope JWT mint and validate both work with the real secret. Asking about another number's order should return the refusal wording.
4. **Store WhatsApp line**: message a store line. Expected: the store agent answers using `find_store_or_shops_by_id`, and no bank account number appears.
5. **Order placement (REST)**: place a normal order through cs-lifestyle or furniture-delivery-app. Expected: 200 and the order is created with a correct delivery fee and service fee. A delivery-price estimate for an unroutable address should return 400 with an `error` message, not 500.
6. **Store PATCH**: in izinga-onboarding business-update, save a store without touching categories. Expected: name, address, coordinates and categories are preserved.
7. **First hourly payout scheduler run**: logs show created/deferred counters with no NPE, and no second messenger payout for an order that already has one.

### Post-deployment monitoring

- **15 min**: ECS service has 1 running task on the new image; no 5xx spike on the ALB target group; no `IDENTITY_REFUSAL` / `AUDIENCE_VIOLATION` burst beyond the rolling-overlap window; WhatsApp agents replying.
- **1 h**: first payout scheduler run is clean (counts of created / deferred / errors); `payout_notification_cooldowns` entries appear only for recipients actually missing bank details; `store_missing_bank_details` HTTP 400s are expected (template pending Meta) and must not block payouts; `agent_identity_audit_log` growth rate is sane; no 503 spike from `DeliveryDistanceUnavailableException` (that would point to a Maps key or quota problem, see the Oct 2026 key-rotation gap).
- **24 h**: order volume within normal range (Growth & Analytics); no duplicate payouts in the next payout bundle; deferred-payout list reviewed (drivers and stores needing bank details); no support complaints about the WhatsApp agents refusing legitimate own-account lookups; no store-owner reports of settings that "won't save".

### Gate citations

- Code Review PASS (Gate 1): PR #151 (2026-11-01), #152 (2026-11-01), #155 (on merged result), #156 (after one FAIL cycle), #160 (ADR-026 phases), #161. **PR #162: no Code Review PASS or QA sign-off recorded on the PR** (and its PR CI run failed on the known `OrderControllerTest` flake). Gate 1 evidence gap, flagged to the Product Owner and Lindani. Mitigated: a one-line config change, independently verified by the Release Manager (prod key present, full suite green).
- Feature Brief: MCP-SEC-03 "Approved for Implementation" (PR #158/#159) for ADR-026; ADR-024, ADR-027 AMD-01 and ADR-028 approved by Lindani Masinga.
- QA Gate 1: per-feature PASS with live UAT verification for ADR-026 (17 tools, `create_user` absent, 2026-11-05) and ADR-028 (4 live scheduler runs, 2026-11-06).
- Release Manager full unscoped regression on `develop` tip `22a90484`: `./mvnw -B clean test`, Corretto 17.0.15, **1,632 tests, 0 failures, 0 errors, 19 skipped, BUILD SUCCESS** (2026-11-06). GitHub Actions `Java CI with Maven` on the same SHA (run 42231404309): 1,632 / 0 / 0 / 19, success.
- QA Gate 2 (full regression on `release/1.17.0` by iZinga QA & Test Automation, 2026-11-06): **PASS**.
  - Ran `./mvnw -B clean package` on Corretto 17.0.15, then live-booted the built release jar on the `uat` profile against the real `izinga-uat` secret, with no local `STORE_SCOPE_JWT_SECRET`.
  - All 10 regression checks passed: tokenless rejection; 17-tool surface with `create_user` absent; CUSTOMER own vs cross-account; STORE bank masking; 400 on an unroutable address; `start_order` consent and idempotency gates; PATCH partial-body preservation; payout scheduler Created/Deferred/NotApplicable with no NPE or duplicates; RFC 4180 CSV quoting.
  - **Reactor-wide result: 1,632 tests, 0 failures, 0 errors, 19 skipped.** The Release Manager counted `<testcase>` elements across every module's surefire XML: commons 35, yoco-pay 3, recon 162, usermanagement 248, payfast 62, document-management 13 (1 skipped), messaging 221 (14 skipped), ordermanager 888 (4 skipped).
  - QA's report of "888 tests" was the ordermanager module total, not the reactor total.
  - Adding up the surefire XML *header* counts gives 1,626 instead. That is a reporting artefact, not a regression: `McpArchitectureTest` runs under two engines (6 `@ArchTest` rules on the ArchUnit engine, 6 `@Test` methods on Jupiter), both write the same report file, and the second header overwrites the first. The file still lists all 12 testcases.
- Product Owner sign-off (2026-11-06): **CONDITIONAL.**
  - (a) `create_user` removal: accepted outright.
  - (b) PATCH flag OR-merge: accepted, with a mandatory P1 bugfix brief for an admin-only endpoint that can set the 5 flags back to `false`.
  - (c) Payouts abandoned before 1.17.0: accepted, with a mandatory post-deploy data-reconciliation task. This is real money owed to drivers and stores. Owners: Financial Manager and Data Intelligence, once a reconciliation list exists.
  - (e) PR #162 Gate 1 gap: accepted, on condition that a retrospective comment documenting the verification actually done is posted on PR #162 within 48 h.
  - **(d) External MCP clients: OPEN BLOCKER.** The "iZinga Driver Customer Service" Claude agent has 13 MCP tools wired to the production backend through the Claude connector, and there is no scope-token minting path for it. After deploy, **every** one of its tools returns `IDENTITY_REFUSAL`. Lindani must confirm one of two outcomes. If the agent is dev/internal only, the release proceeds and token minting becomes a follow-up. If production or ops workflows rely on it, the release holds pending its own ADR.
- MCP breaking change: approved by Lindani Masinga as part of 1.17.0 (no major bump), 2026-11-06. No Hloniphani notification required (Lindani's decision).
- Deployment authorisation: **pending.** Requires Lindani Masinga's explicit, direct go-ahead before `git flow release finish`.

---

## [1.16.0] — 2026-10-20

**Release type:** Feature (P2 — new functionality)

**Summary:** Adds WhatsApp inbound location-message handling (AI agents can now receive and act on a customer's live location pin) and two new MCP tools — `find_stores` and `start_order` — enabling AI agent-driven store discovery and order placement, plus a critical idempotency fix that prevented duplicate orders on repeated `start_order` calls.

### Changes

- [NEW] `feat(izinga-messaging)`: WhatsApp inbound location-message handling — `WhatsappInboundEventHandler` now parses `type: location` payloads and routes the customer's latitude, longitude, and optional label to `StoreAiAgent` and `AiCustomerServiceAgent` for location-aware responses. (merge commit 9b68f73, PR #149)
- [NEW] `feat(ADR-020)`: `find_stores` MCP tool — Spring AI `@Tool` method on `StoreService` that returns nearby open stores given a latitude, longitude, and radius. Strips PII (owner details) and applies markup before returning results to the AI agent. (commit f37e04a, PR #150)
- [NEW] `feat(ADR-020)`: `start_order` MCP tool — Spring AI `@Tool` method on `McpOrderService` that validates customer identity, confirms customer intent flag, performs idempotency check, and places an order on behalf of an AI agent session. Guards per SA-022-01: `customerConfirmed` must be `true` before the order is created. (commit f37e04a, PR #150)
- [FIX] `fix`: Correct BSON field name in idempotency `@Query` (`OrderRepository`) — `BaseModel.createdDate` is stored in MongoDB as `createdDate` (not `date`, which is the Jackson `@JsonProperty` alias only). The wrong field name caused the `$gte` condition to evaluate false on a non-existent field, silently returning `null` for every idempotency lookup and allowing duplicate orders on repeated `start_order` calls. Corrected to `createdDate`. (commit e5508de)

### Breaking changes

None. All changes are additive. No REST endpoints added, removed, or modified. No MCP tool names changed or removed. No JWT/auth token structure changed. No enum values changed.

### Legal & Compliance note

This release was reviewed under addendum L-REVIEW-001-A2 (Legal & Compliance review, 2026-10-20) with verdict "AGREE-WITH-RESERVATIONS". The customer-identity binding code fix identified in L-REVIEW-001-A2 was deliberately excluded from this release at Lindani Masinga's direction; the AI agent's system prompt provides a compensating prompt-level instruction. A follow-up Security & Compliance review covering the identity-binding gap has been scoped as a separate backlog item and does not block this release.

### Deployment sequence

1. ijudi-api only — no frontend changes required. All new functionality is backend-only (WhatsApp webhook handling, MCP server tools).

### Rollback steps

1. Redeploy the v1.15.0 artifact (tip of `master` before this release, commit `1116430`) via ECS. The `find_stores` and `start_order` MCP tools will be unavailable and WhatsApp location messages will be unhandled (silently ignored at the webhook level). No data loss — no schema changes.
2. Notify Lindani immediately if rollback is triggered.
3. BSON field name fix note: rolling back removes the idempotency correction. Duplicate order risk on repeated `start_order` calls re-activates. Monitor order duplication metrics if rollback is held for more than 1 hour.

### Smoke test plan

1. **WhatsApp location message** — Send a WhatsApp message with a live location pin to the iZinga AI assistant number. Verify the AI agent acknowledges the location (responds with a location-aware reply, not a null or error response).
2. **find_stores MCP tool** — Invoke `find_stores` via the MCP client with a valid lat/long pair inside a known store's delivery radius. Verify a list of open stores is returned with no raw owner PII fields visible.
3. **start_order MCP tool — happy path** — Invoke `start_order` with `customerConfirmed: true`, valid customer ID, valid store ID, and a well-formed basket. Verify an order is created and the order ID is returned.
4. **start_order idempotency** — Submit the same `start_order` call twice with the same idempotency key within the time window. Verify only one order is created in MongoDB (`createdDate` field must exist in the order document — verify via `db.orders.findOne()` that the field is present and typed as a date, not missing).
5. **start_order guard — customerConfirmed: false** — Invoke `start_order` with `customerConfirmed: false`. Verify the call is rejected (400 or equivalent) and no order document is created.

### Post-deployment monitoring

- **15 min**: Check application logs for MCP server registration of both `find_stores` and `start_order` tools in the Spring context startup output. Verify no NullPointerException events from `WhatsappInboundEventHandler` on any inbound message type.
- **1 hour**: Confirm no duplicate order complaints from customers; check order creation rates are within normal bounds (idempotency fix should reduce any previously-silent duplicates). Growth & Analytics to watch for anomalies in order volume.
- **24 hours**: Verify MCP tool invocation logs if AI agent traffic is active; confirm `start_order` idempotency key lookup is hitting the `createdDate` field correctly in slow-query logs.

### Gate citations

- Code Review: PASS — iZinga Code Reviewer (both feature branches, Gate 1)
- QA Gate 1: PASS — iZinga QA & Test Automation (per-feature, both branches)
- Legal & Compliance: AGREE-WITH-RESERVATIONS — addendum L-REVIEW-001-A2, 2026-10-20
- QA Gate 2 (full regression): PASS — iZinga QA & Test Automation, 0 failures / 0 errors across all 10 modules (full unscoped reactor, release/1.16.0, 2026-10-20, Corretto 17)
- Deployment authorised by: Lindani Masinga — direct instruction 2026-10-20

---

## [1.15.0] — 2026-10-12

**Release type:** Feature (P2 — new functionality)

**Summary:** ADR-018 — a store (or messenger-admin) can invite a driver to join by mobile number via WhatsApp, with 5-day expiry and public deep-link accept/reject.

### Changes

- [NEW] Store-driver invitation (ADR-018): `POST /store/{storeId}/invite` and `POST /messenger-admin/{adminId}/invite` create an invite for a driver by mobile number, mapped to 5 outcomes (CREATED, ALREADY_LINKED, CONFLICT 409, INVITED new, INVITED idempotent). `GET /invite/{code}` is a public, unauthenticated deep-link lookup for the WhatsApp message's URL button. Accept/reject via `POST .../invite/{code}/accept` and `.../reject` enforce caller-phone match against the invitation, 5-day expiry (410 GONE past expiry), and atomic re-check on accept to guard the race between two near-simultaneous accepts. New entity `StoreDriverInvitation`, repo `StoreDriverInvitationRepo`, service `StoreDriverInviteService`, and 3 controllers in `StoreDriverInviteController.kt`. Notification sent via new `driver_store_invite` WhatsApp template (UTILITY, Meta-approved 2026-10-12) through `DriverInviteNotificationPort`. (branch `feature/ADR-018-store-driver-invitation`)
- [NEW] `InviteCodeResponse` includes `contextType` (STORE | MESSENGER_ADMIN) so the frontend can route accept/reject to the correct endpoint family.

### Breaking changes

None. All new endpoints are additive; no existing endpoint path, method, response field, or enum value was modified. `SecurityConfig` changes are additive rule insertions only.

### Deployment sequence

1. ijudi-api first (this release) — the frontend release depends on these endpoints already being live.
2. izinga-onboarding (INVITE-DRV-01) follows immediately after.

### Rollback steps

1. Redeploy the v1.14.1 artifact (tag `1.14.1` on master) via ECS. No data migration rollback required — `StoreDriverInvitation` documents are additive and not read by any other service; a rollback simply stops new invites from being created or accepted.
2. Notify Lindani that rollback was triggered.

### Smoke test plan

1. As a STORE_ADMIN, POST `/store/{storeId}/invite` with a new mobile number — verify 201 CREATED and a `driver_welcome_2` WhatsApp message is sent.
2. Invite an existing-profile mobile number — verify 201/200 INVITED and a `driver_store_invite` WhatsApp message is sent with a working deep link.
3. Open `GET /invite/{code}` unauthenticated — verify store name, masked phone, status, and expiry are returned with no auth required.
4. Accept the invite as the matching driver — verify 200 and the invitation status moves to ACCEPTED.
5. Attempt to accept as a different authenticated user — verify 403.
6. Attempt to accept an expired invite — verify 410 GONE.

### Post-deployment monitoring

- 15 min: Confirm `POST /store/*/invite` and `GET /invite/*` appear in access logs with 2xx/404 responses only (no 5xx).
- 1 hour: Confirm `driver_store_invite` WhatsApp sends return `message_status: accepted` in logs, not template-not-found errors.
- 24 hours: Confirm no anomalous spike in 403 (phone-mismatch) or 410 (expired) responses that would indicate a client-side bug in the frontend's invite flow.

### Gate citations

- Feature Brief: INVITE-DRV-01 (store driver invitation UI) — approved by Lindani Masinga
- Code Review: PASS, approved for deploy — iZinga Code Reviewer, 2026-10-12
- QA Gate: SIGN-OFF — 258 tests, 0 failures, 0 errors, Skipped: 3 (pre-existing), BUILD SUCCESS, Corretto 17, 2026-10-12
- Manual live verification: full end-to-end flow confirmed working against the real WhatsApp Graph API, including the live `driver_store_invite` template — Lindani Masinga + Claude, 2026-10-12

---

## [1.14.1] — 2026-10-11

**Release type:** Hotfix (P0 — production broken)

**Summary:** Emergency fix for a YAML misconfiguration that silently disabled the WhatsApp AI assistant for all users across releases 1.12.0, 1.13.0, and 1.14.0 (approximately 3 days of outage, 2026-10-08 to 2026-10-11).

### Incident summary

Commit `2740db1` (2026-10-08) accidentally nested the `spring.ai.mcp.server` configuration block under `feign:` instead of `spring:`. Spring Boot therefore never loaded the MCP server config, leaving `StoreAiAgent` unable to resolve the MCP server and returning `null` on every WhatsApp AI request. Because `StoreAiAgent` catches the failure silently, affected users received no response — not even an error message. All customer, driver, and PRO store WhatsApp AI interactions were silently dropped for the full outage window.

Root cause independently verified against the live file; fix is a pure YAML indentation move (8 lines, 1 file). This is the second key corrected by this fix — `spring.ai.mcp.server` mirrors an identical block (`spring.ai.mcp.client`) fixed in the same commit via `a4e13d6`.

**Outage window:** ~2026-10-08 to 2026-10-11 (3 days). Post-mortem required within 24 hours.

### Changes

- [FIX] Move `spring.ai.mcp.server` configuration block from under `feign:` to under `spring:` where Spring Boot can load it. Affected file: `izinga-ordermanager/src/main/resources/application.yml`. (commit `1054f08`)

### Breaking changes

None. Pure YAML indentation correction — zero application code changes, no API shape, enum, or JWT structure altered.

### Deployment sequence

1. ijudi-api only — no frontend changes required.

### Rollback steps

1. Redeploy the v1.14.0 artifact (tag `1.14.0` on master) via ECS. The WhatsApp AI assistant will revert to the broken state, but no data is lost — this fix is configuration-only.
2. Notify Lindani immediately if rollback is triggered.
3. Note: rolling back to any version before this fix reactivates the silent failure; do not remain on a rolled-back version without a forward plan.

### Smoke test plan

1. Send a WhatsApp message to the iZinga AI assistant as a customer — verify a non-null response is returned (any valid AI response confirms the MCP server config loaded).
2. Send a WhatsApp message as a driver — verify a non-null AI response.
3. Send a WhatsApp message via a PRO store channel — verify a non-null AI response.
4. Check application logs at startup for `izinga-mcp-server` registration — verify the MCP server appears in the Spring context startup output (previously absent).
5. Confirm `StoreAiAgent` no longer logs null-return events for inbound WhatsApp messages in the 15 minutes post-deploy.

### Post-deployment monitoring

- 15 min: Check logs for MCP server startup registration and absence of null-return events in `StoreAiAgent`.
- 1 hour: Confirm WhatsApp AI response volume has recovered to pre-incident levels; Growth & Analytics to watch for message delivery anomalies.
- 24 hours: Full post-mortem completed; verify no secondary symptoms (missed orders or escalations) attributable to the 3-day outage window.

### Gate citations

- Root cause: independently verified by Lindani Masinga against live file (2026-10-11)
- Code Review: PASS — iZinga Code Reviewer (commit `1054f08`); independently verified by Lindani Masinga
- QA Gate 2 (full regression): PASS — 258 tests, 0 failures, 0 errors, BUILD SUCCESS, Corretto 17 (run on release/1.14.1, 2026-10-11)
- P0 co-founder approval: Lindani Masinga — direct dispatch 2026-10-11

---

## [1.14.0] — 2026-10-10

**Release type:** Feature (P2 — new functionality)

**Summary:** Introduces ambassador tiered commission payouts by vehicle type (ADR-019), broadens the missing-document scheduler notification to all non-CUSTOMER drivers, and removes a hardcoded debug phone filter that was silently suppressing onboarding notifications in production.

### Changes

- [NEW] Ambassador tiered commission by vehicle type (ADR-019): payout rates are now BIKE R50 / CAR R60 / BAKKIE_AND_TRUCK R70 per approved driver. `AmbassadorReconService` reads `ProfileVehicle` from the approved driver profile to select the commission tier. Introduced `VehicleTierCommission` entity, `VehicleTierCommissionRepository`, and `AmbassadorTieredCommissionService`. (commits `a433c67`, `f5cd1ed`)
- [FIX] Missing-document onboarding notifications now fire for all non-CUSTOMER driver profiles. The scheduler role filter was narrowed incorrectly to `== MESSENGER`; it now uses `!= CUSTOMER` so DRIVER, STORE_ADMIN, and MESSENGER roles are all correctly included. Notification calls consolidated to a single `saveAll()` for efficiency; additional document-completeness checks added. (commit `07beff3`)
- [FIX] Removed hardcoded debug phone filter `"+27735749416"` from the `newDrivers` scheduler job. The leftover `.filter()` would have silently suppressed onboarding notifications for every unapproved driver except that one number in production. (commit `f7ab426`)

### Breaking changes

None. All changes are additive — new entities and service methods; no REST API endpoint shapes, response models, enum values, or JWT/auth token structure altered.

### Deployment sequence

1. ijudi-api only — no frontend changes required.

### Rollback steps

1. Redeploy the v1.13.0 artifact (tag `1.13.0` on master) via ECS. No data migration rollback required — the tiered-commission entities are additive and the data is not read by any other service.
2. Notify Lindani that rollback was triggered; monitor driver-approval notification delivery and ambassador payout recon for the 24 hours post-rollback.

### Smoke test plan

1. Approve a driver with vehicle type BIKE — verify ambassador commission payout of R50 is created in the recon payout table.
2. Approve a driver with vehicle type CAR — verify ambassador commission payout of R60 is created.
3. Approve a driver with vehicle type BAKKIE_AND_TRUCK — verify ambassador commission payout of R70 is created.
4. Trigger the `newDrivers` scheduler job (or wait for the next scheduled run) with at least one unapproved non-CUSTOMER driver who has incomplete documents — verify a WhatsApp notification is dispatched to that driver's mobile number.
5. Confirm no WhatsApp notification is sent to `+27735749416` unless that number is genuinely an unapproved driver in the system (i.e., the debug filter is gone and the job now processes all qualifying profiles).

### Post-deployment monitoring

- 15 min: Check scheduler logs — confirm `Processing N messenger drivers` where N > 1 (i.e., not filtered to a single number).
- 1 hour: Confirm ambassador payout records in the recon collection show the correct tiered amounts for any driver approvals that occurred.
- 24 hours: Growth & Analytics to confirm driver onboarding notification delivery rate is not anomalous; verify ambassador payout totals in the weekly recon.

### Gate citations

- Feature Brief: ADR-019 (ambassador tiered commission by vehicle type) — approved by Lindani Masinga
- Code Review: PASS — iZinga Code Reviewer (commits `a433c67`, `f5cd1ed`, `07beff3` independently reviewed); PASS — Release Manager re-review of `f7ab426` (clean single-line deletion, confirmed via `git show`) 2026-10-10
- QA Gate 2 (full regression): PASS — 258 tests, 0 failures, 0 errors, Skipped: 3 (pre-existing), BUILD SUCCESS, Corretto 17, 2026-10-10
- Product Owner sign-off: Lindani Masinga — "The blocking defect is fixed" 2026-10-10

---

## [1.13.0] — 2026-10-08

**Release type:** Patch (P1 — bug fix, no new features)

**Summary:** Removes CUSTOMER-role profiles and null-role OTP placeholders from the admin Pending Approvals list so only genuine driver and store approval requests are surfaced.

### Changes

- [FIX] `GET /pending-approvals` no longer returns CUSTOMER-role profiles — new Spring Data derived query `findByProfileApprovedAndRoleNot` excludes the CUSTOMER role at the database level (commit `abec2f6`).
- [FIX] `GET /pending-approvals` no longer returns null-role OTP placeholders — an in-memory post-query filter removes profiles where `role == null`; MongoDB `$ne` does not exclude documents with a missing field, so a code-level guard is required (commit `0173743`). The upstream cause (OTP placeholder created with `role=null`) was fixed in v1.12.0 (commit `73ff2a9`); this patch cleans up any pre-existing placeholders that already exist in production.

### Breaking changes

None. Change is additive and query-only; no API contract, response shape, or enum values altered.

### Deployment sequence

1. ijudi-api only — no frontend changes required; this is a backend-only patch.

### Rollback steps

1. Redeploy the v1.12.0 artifact (tag `1.12.0`, commit `a6f3f02` on master) via ECS to revert. No data migration required — the fix is query-only and leaves no persistent state.
2. Notify Lindani of rollback; monitor `/pending-approvals` response count post-revert.

### Smoke test plan (post-deploy — minimum checks within 15 minutes)

1. `GET /pending-approvals` with admin JWT — confirm response contains zero CUSTOMER-role entries — expected: only DRIVER and STORE_ADMIN profiles in the list.
2. `GET /pending-approvals` with admin JWT — confirm response contains zero null-role entries — expected: no profile with `role: null` present.
3. Create a new store (triggers OTP with `role=null`), then do NOT complete signup — call `GET /pending-approvals` and confirm the placeholder does not appear in the list.
4. Approve a driver and a store from the admin panel using the pending-approvals list — confirm approvals complete successfully end-to-end.
5. Verify total pending count reflects only actionable requests (drivers awaiting approval + stores awaiting approval) — no noise from sign-up artifacts.

### Post-deployment monitoring

- 15 min: `GET /pending-approvals` response count — confirm the count is not inflated by customer/null-role noise; spot-check 3–5 results.
- 1 hour: Admin panel error rate — confirm no 500s on the pending-approvals endpoint.
- 24 hours: Growth & Analytics to confirm driver and store approval throughput is normal (no approvals silently blocked).

### Gate citations

- Bugfix Branch: `bugfix/pending-approvals-exclude-customer` — merged to develop 2026-10-08
- Code Review: PASS WITH MINOR NOTES — iZinga Code Reviewer 2026-10-08 (both commits independently reviewed)
- QA Gate 1: PASS — 249/249 tests, 100% branch coverage on changed method, Corretto 17, 2026-10-08
- Live verification: pending count dropped 14 → 4, zero CUSTOMER/null-role records in raw JSON response
- QA Gate 2 (regression): PASS — 249 tests, 0 failures, 0 errors, BUILD SUCCESS, Corretto 17, 2026-10-08
- Product Owner sign-off: Lindani Masinga — "lets release" 2026-10-08

---

## [1.12.0] — 2026-10-08

**Release type:** Feature (P2)

**Summary:** Adds PayFast subscription billing (izinga-payfast module), store owner onboarding tiers (ONB-02), and a batch of OTP/signup bug fixes found during furniture-delivery E2E testing.

### Changes

- [NEW] `izinga-payfast` Maven module — full PayFast subscription billing: checkout initiation (`POST /merchant/subscription/initiate`), server-to-server ITN validation handler (`POST /merchant/subscription/itn`), `MerchantSubscription` lifecycle (PENDING_PAYMENT → ACTIVE / FAILED). Complies with all SEC-TB01 security requirements (atomic idempotency, server-side validate mandatory, `payFastToken` @JsonIgnore, no bypass path in production).
- [NEW] `SubscriptionTier` enum in `izinga-commons` — FREE, PREMIUM_1, PREMIUM_2 with display labels and pricing constants. Contract test (`SubscriptionTierContractTest`) prevents accidental enum value changes.
- [NEW] `StoreProfile` tier fields — `subscriptionTier`, `icaAccepted`, `icaAcceptedDate`, `icaVersion` (all additive, no breaking changes to existing API consumers).
- [NEW] STORE_ADMIN role assignment path — store creators are now assigned STORE_ADMIN role; ICA acceptance gate blocks store activation until ICA is accepted.
- [NEW] `StoreServiceSubscriptionEventListener` — activates store on `MerchantSubscriptionActivatedEvent` (PayFast ITN COMPLETE).
- [NEW] QA test-plan library (`docs/test-plans/`) — structured test plans for customer furniture-booking, driver quote-fulfilment, and store PayFast billing flows.
- [FIX] `ONB-FIX`: WhatsApp OTP placeholder created with `role=null` instead of `CUSTOMER` — prevents downstream signup rejection when the signup completes via `POST /user` (commits 73ff2a9, 361993f, 41b37ca).
- [FIX] `mobileNumber` unique index scoped to `UserProfile` only — removes erroneous cross-collection uniqueness constraint that was blocking driver/customer registrations when a store owner with the same number existed (commit 6368659).
- [FIX] Required-field validation — `@NotNull` / `@field:NotNull` use-site target applied correctly; profile create and update now reject missing `imageUrl`, `name`, `surname`, `emailAddress` (commits 22d0d11, 3340ec4, 2d1cb22).
- [FIX] `isUserNotFound()` used wrong Firebase Admin SDK error-code accessor — brand-new Firebase sign-ups threw 500 instead of returning a clean "not found" signal; now uses `getErrorCode()` not `getMessage()` (commit 791cb68).
- [FIX] `STORE-BANK-01`: store-submitted bank details are no longer unconditionally overwritten by the user's primary bank on store creation (commit 3e44483).
- [FIX] Pre-existing test failures in recon, usermanagement, and yoco-pay modules resolved (commit 2734ed8).
- [FIX] `ResponseStatusException` now propagates through `IjudiErrorHandler` — previously swallowed, causing opaque 500 responses for intentional HTTP error responses (commit ef84e8b).
- [FIX] Firebase storeId JWT claim set on store creation — downstream PayFast checkout uses JWT claim for IDOR-safe storeId resolution (commit 29406e5).
- [FIX] ICA gate bypass closed for CUSTOMER-role first-time store creators (commit 9f4b9e0).

### Breaking changes

None. All API changes are additive. `SubscriptionTier` enum values must not be renamed — enforced by `SubscriptionTierContractTest`.

### Known issues (tracked separately — not blocking this release)

- **SEC-CRIT-01**: Multiple production credentials hardcoded in `izinga-ordermanager/src/main/resources/application-prod.yml` — pre-existing, flagged 2026-10-02, credential rotation and git-history scrub tracked as high-priority issue per Lindani Masinga direct authorization 2026-10-08.
- **SEC-IDOR-01**: `OrderServiceImpl.acceptQuote()` trusts client-supplied `messengerId` with no identity check — pre-existing, tracked as follow-up.
- **BILLING-PROD-GATE**: PayFast merchant 16791971 production rate confirmation (Gate b) and BackOffice setup (Gate c) must be completed before Premium billing tiers are activated in production. Free tier activation is safe. PREMIUM_1 and PREMIUM_2 are disabled ("Coming Soon") in the frontend.

### Deployment sequence

1. ijudi-api (this release) — deploy first; backend changes are additive and safe for existing frontend clients.
2. izinga-onboarding v1.17.0 — deploy after backend is confirmed stable.

### Rollback steps

1. `git revert -m 1 <merge-commit-sha>` on master — reverts to v1.11.0 behavior; creates a revert commit rather than a forced reset.
2. Redeploy the previous artifact (v1.11.0 tag on master, `49f3392`).
3. If `MerchantSubscription` documents were written to MongoDB during the window: collection can remain; no foreign key constraints are broken by rolling back the code. Subscriptions will remain in PENDING_PAYMENT state until the next PayFast ITN lands — which will fail cleanly once the handler is restored in a hotfix.
4. Notify Lindani and Hloniphani of the rollback trigger conditions (500 rate spike, PayFast ITN failures, OTP signup failure rate).

### Smoke test plan (post-deploy — minimum checks within 15 minutes)

1. `POST /user` with `role=null` body — new store owner OTP flow completes signup without 400/500 — expected: 200 with profile created.
2. `POST /merchant/subscription/initiate` with valid STORE_ADMIN JWT — returns PayFast checkout URL and `mPaymentId` — expected: 200 with checkout params.
3. `POST /merchant/subscription/itn` with a valid sandbox COMPLETE ITN payload — `MerchantSubscription` transitions to ACTIVE, store `subscriptionTier` updated — expected: 200.
4. Store creation with different bank details from user bank — verify store retains submitted bank, not user's primary bank — expected: stored bank matches submitted values.
5. New user registration (fresh Firebase account) — verify no 500 on `isUserNotFound()` path — expected: clean 404 or redirect to registration flow.

### Post-deployment monitoring

- 15 min: Error rate on `/user`, `/merchant/subscription/initiate`, `/merchant/subscription/itn` — baseline < 1% errors.
- 1 hour: Monitor MongoDB `merchant_subscriptions` collection for unexpected FAILED states; confirm PENDING_PAYMENT → ACTIVE transitions via PayFast sandbox ITN.
- 24 hours: Growth & Analytics to check for OTP signup failure rate (target: < 2% drop-off at OTP step); store creation success rate.

### Gate citations

- Feature Brief: Lindani Masinga — direct authorization 2026-10-08 (this conversation)
- Code Review: PASS — iZinga Code Reviewer 2026-10-08
- QA Gate 1: PASS — 1460 tests / 0 failures (ijudi-api, 2026-10-08)
- Security gate (a): CONDITIONAL PASS — all six SEC-TB01 required changes verified in implementation
- SEC-CRIT-01: Acknowledged by Lindani Masinga 2026-10-08; rotation tracked as separate issue

**Approved by:** Lindani Masinga — 2026-10-08
