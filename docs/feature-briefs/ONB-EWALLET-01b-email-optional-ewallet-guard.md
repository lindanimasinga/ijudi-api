# Feature Brief

**Feature name:** Email Optional + eWallet Number Guard (Backend)

**Status:** Approved for Implementation

**Brief ID:** ONB-EWALLET-01b

**Version:** 1.24.0 (minor; after 1.23.2 hotfix if that ships first)

**Requested by:** Lindani Masinga (CEO) — approved 2026-12-13 ("send to PO and start implementing")

**Stage 0:** APPROVED — Head of Strategy & BD, 2026-12-13, as part of ONB-EWALLET-01. Priority: P0 — payout reliability.

**Business objective:** Payouts must succeed for drivers who have no email address. Email is now optional in the user profile after izinga-onboarding v1.32.0; the backend currently returns HTTP 400 for blank email fields on user and store update/create paths, blocks the daily payout email loop when any single recipient has a null address, and allows EWALLET bank records to be saved without a validated payout-destination number. This brief closes the backend gap opened by the onboarding release, prevents payout loop aborts caused by missing emails, and enforces that every stored EWALLET accountId is a confirmed valid South African mobile number before the next payout run. CEO intent: "I want payout to be processed for users without email. Email is now optional in user profile."

**Audience:** Drivers / Messengers (indirect — backend correctness; directly unblocks payout generation and prevents misdirected eWallet payouts)

**Products affected:**
- `ijudi-api` — `izinga-ordermanager` module: `UserProfileService.kt`, `UserController.kt`, `StoreService`
- `ijudi-api` — `izinga-recon` module: `DailyPayoutEmailNotificationService.kt`
- `ijudi-api` — `izinga-ordermanager` module: `EmailNotificationService.java`
- `ijudi-api` — `izinga-payfast` module: `PayFastCheckoutService.kt`
- Tests: `UserProfileValidationTest`, `CsvWriterDateEmailCharTest`, plus new tests per REQ

**Linked frontend brief:** ONB-EWALLET-01 (`izinga-onboarding` v1.32.0) — this brief implements B-01 through B-06 from that brief's backend follow-up table.

**Out of scope:**
- Flutter ijudi app eWallet entry path — separate ticket
- MCP tool input validation UI/UX changes — developer audits and reports; handling is to reject (see REQ-06)
- WhatsApp onboarding flow EWALLET writes — developer audits and reports; handling is to reject (see REQ-06)
- CsvWriter email columns — already handle null/blank since v1.23.1; regression guard only (REQ-09)
- izinga-onboarding frontend — covered by ONB-EWALLET-01 (v1.32.0)
- Data clean-up of existing drivers with invalid EWALLET accountIds — ops task for Lindani/Hloniphani before next payout run
- izinga-pay — audit confirmed no change required
- Subscription checkout email gate (`subscription-checkout.component.ts` ~line 60) — kept intentionally; PayFast requires email for subscription checkout

---

## Requirements

**REQ-01 — UserProfileService: blank email normalised to null on update and create (B-01)**

`UserProfileService.kt`:
- `validateUserProfileForUpdate` (~lines 404–413): a blank or whitespace-only `emailAddress` value must be normalised to `null` before all further validation. Do NOT return HTTP 400 for a blank email. Apply normalisation before any format-check on this field.
- `validateUserProfileForCreate` (~lines 379–391): same treatment — blank `emailAddress` normalised to `null`.
- `UserController.kt` AmbassadorAdmin create path (~line 237) and update path (~line 270): same blank-to-null normalisation before the downstream service call.
- `ProfileServiceImpl.update` uses `BeanUtils.copyProperties`; a `null` value will clear the stored email — this is the intended behaviour per CEO decision OQ-EMAIL-01 (documented in ONB-EWALLET-01). No change to ProfileServiceImpl is required.
- `UserProfileValidationTest` (~lines 383–389): update any test cases that currently assert HTTP 400 for a blank email to instead assert HTTP 200 and confirm the stored value is `null`.

**REQ-02 — StoreService: blank store email normalised to null (B-02)**

`StoreService` create and update paths: a blank or whitespace-only store `emailAddress` value must be normalised to `null` before the entity is persisted. Do NOT return an error. No change to store email validation logic beyond this normalisation step. The frontend null-send introduced in onboarding v1.32.0 (REQ-26 of ONB-EWALLET-01) reduces the blast radius of this change; this backend fix ensures server-side safety regardless of client behaviour.

**REQ-03 — DailyPayoutEmailNotificationService: null/blank email guard + per-send isolation (B-03)**

`DailyPayoutEmailNotificationService.kt` (~lines 36–46 and ~61):
- For each payout in the bundle loop, check the recipient email using `takeIf { it.isNotBlank() }` before constructing the MailerSend request. A null or blank email must skip the send silently — log at DEBUG level only, not WARN or INFO, to prevent daily log spam on no-email payouts.
- Wrap each individual send attempt in a `try/catch`. A MailerSend failure (e.g. 422 Unprocessable Entity from a blank address stored before this fix) must be caught, logged at ERROR with the payout ID only (no PII), and the loop must continue to the next payout.
- `updateBundle` must be called for both bundles (sent and not-sent) in all cases — including when the email was skipped due to a null/blank address. `emailSent` must accurately reflect whether the email was actually sent (`true` only if the MailerSend call returned successfully). For payouts with no email address, `emailSent` is `false`.
- Payouts for users without an email address must still be generated and their payout stage flipped to PROCESSING; email absence must not block or delay payout disbursement.

**Decision (emailSent semantics for no-email payouts):** `emailSent = false`. On the next daily run the `takeIf { it.isNotBlank() }` guard skips the same payout again without ERROR log spam. No dedicated skip-flag is added — this is the simplest approach that avoids both re-send retries and noise. If a driver later adds an email address, the payout for that day's run will be emailed normally.

**REQ-04 — EmailNotificationService: filter admin recipients by non-blank email (B-04)**

`EmailNotificationService.java` (~lines 49, 58, 74):
- Build the admin recipient list by filtering with `StringUtils.hasText(email)` before adding any admin address to the recipient list.
- If no admins have a valid non-blank email address after filtering, return early. No exception must be thrown; the new-order notification must not be submitted to MailerSend with a blank `To` address.

**REQ-05 — PayFastCheckoutService: omit email_address when blank (B-05)**

`PayFastCheckoutService.kt` (~lines 142 and 168):
- Do NOT fall back to the store owner ID or any other identifier as the `email_address` parameter when the owner's email is absent.
- If the owner's email address is null or blank, omit the `email_address` parameter from the PayFast request entirely. PayFast accepts a checkout request without `email_address`; omitting it results in PayFast sending the payment confirmation to its own dashboard only.
- The PayFast signature must remain valid after this change — the signature is computed over the parameters that are present; removing `email_address` from the parameter map before signing is the correct approach. A unit test must verify that the generated signature matches the expected PayFast signing specification when `email_address` is absent.
- Note: the frontend subscription checkout email gate (`subscription-checkout.component.ts` ~line 60) is intentionally kept — this backend change handles non-subscription checkouts only.

**REQ-06 — validateBankForProfile: Option A EWALLET accountId guard (B-06)**

**CEO decision 2026-12-13: Option A** — replaces the original strict-validation approach.
Motivation: live clients (furniture-delivery-app, Flutter) send blank or null accountId for EWALLET.
Strict rejection would have broken new registrations from those apps and locked existing users out of T&C
acceptance, admin/manager approval, and referral enrolment. Option A accepts blank and unchanged values,
so both apps and all existing Mongo profiles are safe without any client patching first.

`UserProfileService.kt` `validateBankForProfile`:
- For `bank.type == EWALLET`, apply three rules in order:

  **Rule 1 — blank incoming → ACCEPT:**
  Compute digits-only of `accountId` (strip everything that is not 0–9).
  If digits-only is empty (null, `""`, whitespace, `"- - -"` Flutter placeholder, etc.) → ACCEPT;
  do NOT reject; leave `accountId` as sent; no normalisation; no fill from `mobileNumber`.

  **Rule 2 — unchanged from persisted → ACCEPT:**
  Compare digits-only of incoming against digits-only of the persisted `accountId`.
  If the stored digits are non-empty and both sides match → ACCEPT without format validation.
  This covers: manager-approval path (outer `update()` copies `persisted.bank` into `profile.bank`
  before calling inner `update()`), T&C-style full-profile PATCH, and any path that re-sends the
  value already on file. It also ensures pre-existing invalid data never blocks unrelated updates.

  **Rule 3 — non-blank and new/changed → validate and normalise:**
  Accept: `0XXXXXXXXX` (10 digits), `+27XXXXXXXXX` or `27XXXXXXXXX` (11 digits after digit-extract).
  After normalisation to `0XXXXXXXXX` the first two digits must be `06`, `07`, or `08`.
  If validation passes, store normalised `0XXXXXXXXX` in `bank.accountId`.
  If validation fails → HTTP 400 `"eWallet number must be a valid South African mobile number"`.

- Apply on create (no persisted bank → `persistedAccountId = null`) and on update (pass persisted
  bank accountId so the unchanged-check has the stored value available).
- For update: load persisted BEFORE calling bank validation; the inner `update(profileId, profile)`
  overload is reworked to two-phase — non-bank field checks first (fast-fail, no DB query), then
  load persisted once, then bank validation with persisted context.

**Release gate (original strict-reject gate removed under Option A):**
Deploying this REQ-06 is safe immediately — blank and unchanged EWALLET accountIds are accepted.
The recommended deployment order (ship `izinga-onboarding` v1.32.0 first) is kept as advisory only,
not a hard gate. Clients that currently send blank accountId are NOT breaking under Option A.

**Follow-up (non-blocking):**
- furniture-delivery-app `user-profile.component.ts`: should collect the driver's payout mobile number
  and populate `bank.accountId` explicitly instead of sending `""`. Not required before deploy.
- ijudi Flutter `register-view-model.dart`: should prompt for payout mobile number and populate
  `bank.accountId`. Not required before deploy.
- ijudi Flutter `profile-view.dart`: re-sends the `"- - -"` placeholder (deserialized from null by
  `profile.g.dart:12`). Should be updated to persist and re-send the actual stored value.
  Not required before deploy. See NOTE-01 in code-review notes.
- Blank EWALLET accounts are still excluded from the FNB payout CSV (since v1.23.1) — they are
  accepted by the backend but do not generate a CSV row. Follow-up: clients should collect a valid
  payout mobile number so the driver is included in the next disbursement run.

**Audit gate (completed 2026-12-13):** See EWALLET Writers Audit section below (updated for Option A).

**REQ-07 — Logging: mask PII in all modified classes**

No full email address or phone number must appear in any log statement added or modified by this brief. Where identification is needed, log entity IDs (payout ID, user ID, store ID) only. The domain portion of an email (after the `@`) may appear masked (e.g. `****@domain.com`) for DEBUG-level diagnostic logs only. This requirement applies to all six modified service files.

**REQ-08 — Tests: branch coverage per REQ, full unscoped suite green**

Each requirement must be covered by unit tests. Specific test locations:
- `UserProfileValidationTest` — REQ-01: blank email normalised on update and create; AmbassadorAdmin path; valid email still stored as-is.
- New tests in `StoreServiceTest` or equivalent — REQ-02: blank store email normalised on create and update.
- New tests in `DailyPayoutEmailNotificationServiceTest` or equivalent — REQ-03: skip on null, skip on blank, per-send isolation, updateBundle fires for both bundles regardless of send outcome, emailSent reflects actual send.
- New tests in `EmailNotificationServiceTest` or equivalent — REQ-04: admin filtered by hasText, all-blank early return with no exception.
- New tests in `PayFastCheckoutServiceTest` or equivalent — REQ-05: email_address absent from payload when blank, generated signature valid.
- `UserProfileValidationTest` or new `BankProfileValidationTest` — REQ-06: valid 10-digit local accepted and stored unchanged; `+27` prefix accepted and normalised; `27` prefix accepted and normalised; landline prefix rejected with 400; blank rejected with 400.
- Full unscoped `./mvnw clean test` must exit green. No scoped or excluded runs accepted as sign-off.

**REQ-09 — CsvWriter null/blank email regression guard (additive, no code change)**

`CsvWriter.kt` (~line 96) already writes blank CSV columns when the driver email is null or blank since v1.23.1. No code change is required. Add regression tests in `CsvWriterDateEmailCharTest` or equivalent to prevent future regressions:
- A payout with `email = null` is included in the generated CSV with blank email notification columns (columns H onward, per FNB CSV Import Guide April 2024), and the payout stage is flipped to PROCESSING.
- A payout with `email = ""` behaves identically.
- Both cases must produce a CSV that FNB's format accepts (no error 1506 or null-related rejection on those rows).

---

## Acceptance Criteria

- **AC-01:** Given a driver submits a profile update with `emailAddress: ""`, when the update endpoint is called, then the response is HTTP 200 and the stored `emailAddress` is `null`.
- **AC-02:** Given a driver is created via the create path with `emailAddress: "   "` (whitespace only), when the create endpoint is called, then the response is HTTP 200 and the stored `emailAddress` is `null`.
- **AC-03:** Given a driver submits a profile update with `emailAddress: "driver@example.com"`, when the update endpoint is called, then the stored `emailAddress` is `"driver@example.com"` unchanged.
- **AC-04:** Given the AmbassadorAdmin create or update endpoint is called with a blank `emailAddress`, when the endpoint is processed, then the stored `emailAddress` is `null` and no HTTP 400 is returned.
- **AC-05:** Given `UserProfileValidationTest` test cases that previously asserted HTTP 400 for blank email, when the tests run, then those cases assert HTTP 200 with `null` stored email.
- **AC-06:** Given a store is created or updated with a blank store `emailAddress`, when the service call completes, then the stored store `emailAddress` is `null` and no error is returned.
- **AC-07:** Given a payout bundle includes a driver whose `emailAddress` is `null`, when the daily payout email job runs, then no MailerSend call is made for that driver, no ERROR or WARN is logged, `updateBundle` is called, and `emailSent` is `false` for that payout.
- **AC-08:** Given a payout bundle includes a driver whose `emailAddress` is `""` (empty string), when the daily payout email job runs, then no MailerSend call is made, the loop continues to the next payout, `updateBundle` is called, and `emailSent` is `false`.
- **AC-09:** Given a MailerSend call fails for one payout in a 5-payout bundle, when the job runs, then the remaining 4 payouts are still processed, their `updateBundle` calls fire, and no exception propagates out of the loop.
- **AC-10:** Given the daily payout email job runs on day N+1 with a no-email payout (from day N) showing `emailSent: false`, when the job executes, then the payout is skipped by the `takeIf` guard, no ERROR is logged, and no MailerSend call is made.
- **AC-11:** Given a new-order event fires and the admin list includes one admin with `emailAddress: null` and one with `emailAddress: "admin@izinga.co.za"`, when `EmailNotificationService` builds the recipient list, then only `admin@izinga.co.za` is included in the MailerSend request.
- **AC-12:** Given a new-order event fires and all admins have `emailAddress: null` or blank, when `EmailNotificationService` processes the event, then it returns early without calling MailerSend and without throwing any exception.
- **AC-13:** Given a PayFast checkout is initiated for a store owner whose `emailAddress` is `null`, when `PayFastCheckoutService` builds the request, then `email_address` is absent from the PayFast payload and the generated signature is valid per the PayFast signing specification.
- **AC-14:** Given a PayFast checkout is initiated for a store owner whose `emailAddress` is `""` (blank), when `PayFastCheckoutService` builds the request, then `email_address` is absent and the signature is valid.
- **AC-15:** Given a profile update sets `bank.type = EWALLET` and `bank.accountId = "0821234567"` (new non-blank value), when `validateBankForProfile` is called, then the stored `accountId` is `"0821234567"` and the response is HTTP 200.
- **AC-16:** Given a profile update sets `bank.type = EWALLET` and `bank.accountId = "+27821234567"` (new non-blank value), when `validateBankForProfile` is called, then the stored `accountId` is `"0821234567"` (normalised to 10-digit local format).
- **AC-17:** Given a profile update sets `bank.type = EWALLET` and `bank.accountId = "27821234567"` (new non-blank value), when `validateBankForProfile` is called, then the stored `accountId` is `"0821234567"` (normalised).
- **AC-18:** Given a profile update sets `bank.type = EWALLET` and `bank.accountId = "0121234567"` (landline prefix — new value, not matching persisted), when `validateBankForProfile` is called, then the response is HTTP 400 with message `"eWallet number must be a valid South African mobile number"`.
- **AC-19 (CEO Option A 2026-12-13):** Given a profile create or update sets `bank.type = EWALLET` and `bank.accountId = ""` (blank), null, whitespace, or `"- - -"` (Flutter placeholder), when `validateBankForProfile` is called, then the response is HTTP 200 and `accountId` is left as sent (no normalisation). Previously this returned HTTP 400; that behaviour is SUPERSEDED by Option A.
- **AC-19b:** Given a profile update sets `bank.type = EWALLET` and the incoming `bank.accountId` matches the persisted `bank.accountId` (digits-only comparison), when `validateBankForProfile` is called with the persisted accountId, then the response is HTTP 200 regardless of whether the persisted value is a valid SA mobile number. This covers T&C-acceptance PATCH, manager-approval path, and any client that re-sends the existing accountId.
- **AC-19c:** Given a profile update sets `bank.type = EWALLET`, the persisted `bank.accountId` is blank, and the incoming `bank.accountId` is a new non-blank value that is a valid SA mobile number, when `validateBankForProfile` is called, then the value is normalised to `0XXXXXXXXX` and the response is HTTP 200.
- **AC-20:** Given a payout CSV is generated for a driver whose `emailAddress` is `null`, then the payout row is included in the CSV file, the email notification columns (H onward) are blank, and the payout stage is PROCESSING.
- **AC-21:** Given a payout CSV is generated for a driver whose `emailAddress` is `""` (empty string), then the payout row is included, the email notification columns are blank, and the payout stage is PROCESSING.
- **AC-22:** Given any log statement added or modified across the six service files in this brief, when inspected, then no full email address or phone number appears; masked identifiers or entity IDs are used.
- **AC-23:** `./mvnw clean test` (full, unscoped) exits green with all new and modified tests passing.

---

## Dependencies

- **izinga-onboarding v1.32.0 must be live in production before REQ-06 is deployed.** The admin user-management create path in onboarding v1.31.x silently pre-populates login mobile as EWALLET `accountId`; v1.32.0 adds explicit entry. Deploying REQ-06 before v1.32.0 will break admin-created EWALLET driver profiles with HTTP 400.
- **1.23.2 hotfix (if applicable):** release as 1.24.0 from develop; if a 1.23.2 hotfix ships first, 1.24.0 must be rebased on the back-merged develop to include it.
- Base branch: `develop` at `1c515825` (1.23.1 back-merge).
- Shared ijudi-test DB: never run two full test suites simultaneously — use the mkdir lock per project convention.
- Developer must complete the EWALLET-writer audit (REQ-06) and document findings in a code comment and CHANGELOG before the branch is merged to develop.

## Risks

- **B-06 audit may surface clients that break on deployment.** If the Flutter app or any MCP tool posts EWALLET with a blank `accountId`, those paths will start returning HTTP 400 after REQ-06 is deployed. The developer must list every affected client in the CHANGELOG and confirm with Lindani before the Release Manager merges REQ-06 if any unexpected caller is found.
- **DailyPayoutEmailNotificationService loop restructure.** REQ-03 wraps the existing send in try/catch. If the current code uses a stream rather than a loop, restructure carefully — test against the real job path, not just mocks.
- **PayFast signature.** Omitting `email_address` changes the parameter map fed to the signature function. The PayFast sandbox must confirm the new signature is accepted before merge. A unit test verifying the signature without `email_address` is mandatory (REQ-05, AC-13).
- **BeanUtils.copyProperties null-clear behaviour.** Sending `null` for `emailAddress` clears the stored email — confirmed intentional per CEO decision OQ-EMAIL-01 (documented in ONB-EWALLET-01). No change to `ProfileServiceImpl.update` is required; this risk is tracked and accepted.

---

## Agent Task Breakdown

| Task | Agent | Depends on |
|---|---|---|
| T-01: REQ-01 UserProfileService blank email → null on update + create + AmbassadorAdmin; update UserProfileValidationTest (AC-01–AC-05) | iZinga Backend Developer | none |
| T-02: REQ-02 StoreService blank email → null on create + update (AC-06) | iZinga Backend Developer | none |
| T-03: REQ-03 DailyPayoutEmailNotificationService skip guard + per-send try/catch + updateBundle always fires (AC-07–AC-10) | iZinga Backend Developer | none |
| T-04: REQ-04 EmailNotificationService admin recipient filter (AC-11–AC-12) | iZinga Backend Developer | none |
| T-05: REQ-05 PayFastCheckoutService omit email param + signature test (AC-13–AC-14) | iZinga Backend Developer | none |
| T-06: REQ-06 validateBankForProfile EWALLET SA mobile validation + normalisation; complete EWALLET-writer audit and document findings (AC-15–AC-19) | iZinga Backend Developer | none |
| T-07: REQ-09 CsvWriter null/blank email regression tests (AC-20–AC-21) | iZinga Backend Developer | none |
| T-08: REQ-07 logging PII review across all modified files (AC-22) | iZinga Backend Developer | T-01–T-07 |
| T-09: Full unscoped `./mvnw clean test` green; live-verify on UAT profile (AC-23) | iZinga QA & Test Automation | T-08 |
| T-10: CHANGELOG `[1.24.0]` entry listing all REQs, emailSent decision, EWALLET client list from audit | iZinga Documentation | T-09 |
| T-11: AI Code Review of feature branch | iZinga Code Reviewer | T-10 |
| T-12: Release 1.24.0 (develop → release/1.24.0 → main); gate: izinga-onboarding v1.32.0 must be live before this release if REQ-06 is included | iZinga Release Manager | T-11 (PASS) + onboarding v1.32.0 live |

---

**Marketing trigger:** No — backend correctness; no customer-facing change.

**UI/UX Designer required:** No — no frontend changes.

**Legal & Compliance required:** No — no new category of personal data collected; email and mobile number are already covered by the existing Privacy Policy (confirmed by Head of Strategy Stage 0 for ONB-EWALLET-01). eWallet number normalisation stores the same value already collected in a cleaned format.

**Definition of done:** `feature/email-optional-ewallet-guard` merged to `develop`; version bumped to `1.24.0`; `./mvnw clean test` exits green (full, unscoped); live-verify on UAT confirms all 23 ACs; EWALLET-writer audit documented in CHANGELOG; `izinga-onboarding` v1.32.0 live before REQ-06 is deployed to production. CHANGELOG entry published.

---

## EWALLET Writers Audit — 2026-12-13

Pre-implementation audit required by REQ-06. Every code path that saves `bank.type = EWALLET` was checked for whether it can send a blank or null `accountId` to the backend.

**Updated for CEO decision 2026-12-13 Option A — blank/null accountId is now ACCEPTED.**

| Client | Code Path | Posts blank/invalid accountId? | Breaking under Option A? | Follow-up |
|---|---|---|---|---|
| izinga-onboarding user-update.component.ts (v1.31.x) | `ewalletSelected()`: `bank.accountId = mobileNumber!` | No — sends valid mobile | No | None |
| izinga-onboarding user-management.component.ts (v1.31.x) | Line 309: `bank.accountId = newUser.mobileNumber` | No — sends valid mobile | No | None |
| izinga-onboarding pending-approvals.component.ts (v1.31.x) | Line 183: `bank.accountId = user.mobileNumber` | No — sends valid mobile | No | None |
| furniture-delivery-app user-profile.component.ts | Lines 113/130: `accountId: paymentType === 'EWALLET' ? "" : accountNumber` | YES — always sends `""` for EWALLET | **Not breaking under Option A** (blank → accepted) | FE should collect driver's payout mobile number; not required before deploy |
| ijudi Flutter register-view-model.dart | Line 81: `Bank(accountId: null)`, line 90: `type = EWALLET` | YES — sends `null` | **Not breaking under Option A** (null → accepted) | Flutter registration flow should prompt for payout mobile number; not required before deploy |
| ijudi Flutter profile-view.dart | Re-sends `"- - -"` placeholder (profile.g.dart:12 deserialises null to `"- - -"`) | YES — sends `"- - -"` | **Not breaking under Option A** (digits-only of `"- - -"` = `""` → accepted) | Flutter profile view should persist and re-send the actual stored value; not required before deploy. NOTE-01. |
| cs-lifestyle | No EWALLET write paths found | No | No | None |
| izinga-pay | No EWALLET write paths found | No | No | None |
| ijudi-api internal (admin/MCP/WhatsApp flows) | No EWALLET write paths found | No | No | None |

**Release gate for REQ-06 under Option A:** No hard gate. Safe to deploy immediately. Blank and null EWALLET accountIds are accepted by the backend. The original gate (waiting for furniture-delivery-app + Flutter patch) is removed. Blank EWALLET accounts are still excluded from the FNB payout CSV (since v1.23.1) — these drivers will not receive disbursement until a valid accountId is supplied.
