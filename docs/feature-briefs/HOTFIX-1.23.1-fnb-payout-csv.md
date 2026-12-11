# Feature Brief

**Feature name:** FNB Payout CSV — Quote Removal, Amount Precision & Upload Reliability

**Status:** Approved for Implementation

**Version:** 1.23.1 (hotfix)

**Requested by:** Lindani Masinga

**Priority:** P0 — Production broken. Every payout CSV since v1.17.0 (6 Nov 2026) rejected by FNB; bank-results upload crashes mid-batch leaving drivers unpaid with no completion notification.

**Business objective:** Restore FNB batch payment acceptance. Commit 2bca9bb4 (BUG-7, v1.17.0) wrapped every CSV field in double quotes; FNB treated the quotes as part of the value and rejected all rows with error 1506 "Invalid Item Amount". Separately, a driver accumulating duplicate PROCESSING payouts triggers `IncorrectResultSizeDataAccessException` in the results-upload path, aborting the loop and silently skipping completion events and WhatsApp notifications for all subsequent rows. This is fully correctable in backend code with no frontend change.

**Audience:** Internal — operations (Hloniphani runs payout CSVs; admin runs recon upload).

**Products affected:** `ijudi-api` only — `CsvWriter.kt`, `CsvReconController`, `ReconServiceImpl`.

**Out of scope:**
- FNB hash-total column (Row 3 col B) — not enabled on the FNB profile; no change required.
- `izinga-onboarding` admin recon page — no frontend change.
- Backfilling or retrying the rejected CSVs from 6 Nov–10 Dec 2026 — ops task for Lindani.
- Payout amount recalculation logic outside CSV serialisation.

---

## Requirements

**REQ-01 — Remove quoting; sanitise field values.**
`CsvWriter.kt` `csvAppend` must write each field unquoted with a plain `,` separator and no trailing space, matching FNB's own CSV template. The pre-1.17.0 `", "` trailing-space form is also superseded — use plain `,`. Every field value must be sanitised before writing: strip embedded commas, double-quote characters, and CR/LF characters, then trim leading/trailing whitespace. Header rows are unchanged in content. This fully reverts the quoting hunk of 2bca9bb4; commas are stripped instead of quoted — note that trade-off in the CHANGELOG.

**REQ-02 — Amount: exactly 2 decimal places, HALF_UP, period separator.**
`MessengerPayout.total` is a `Double` sum; it must be converted to `BigDecimal` via `toBigDecimal()` before rounding to 2 decimal places with HALF_UP. The serialised form uses a period (`.`) as the decimal separator and no thousands separator (e.g. `195.16`, not `195,16` or `1,234.56`).

**REQ-03 — Exclude zero/negative totals; keep them PENDING.**
Any payout row whose total is `<= 0` must be excluded from the generated CSV and must NOT have its stage flipped to PROCESSING. It stays PENDING so it continues to accumulate orders. This applies to all four CSV endpoints in `CsvReconController` (driver, shop, ambassador, referral). The number of excluded rows is logged at INFO level before the file is returned.

**REQ-04 — Truncate long references to 20 characters.**
Recipient Name, Own Reference, and Recipient Reference fields are truncated to 20 characters if longer (FNB field width is 20 AN for each).

**REQ-05 — Phone normalisation for Send Money / eWallet.**
For payout rows whose FNB account-type code is `S` (Send Money) or `D` (eWallet Pro): if the stored account number matches the pattern `+27` followed by exactly 9 digits, or `27` followed by exactly 9 digits (11 total after stripping `+`), convert it to local format `0XXXXXXXXX` before writing. No other account types are modified.

Decision made where facts left a choice: a type-`1` (current) account stored in the system whose value matches the cellphone pattern — log a WARN containing the payout ID only (no phone number) and write the value as-is without conversion. Do not error or skip the row.

**REQ-06 — `updatePayoutStatus`: use findAll for MESSENGER and SHOP.**
In `ReconServiceImpl.updatePayoutStatus`, the MESSENGER and SHOP result handlers must switch from `findBy...` (single-result) to `findAllBy...` (list), matching the existing AMBASSADOR and REFERRAL_PARTNER pattern. When more than one PROCESSING payout exists for the same `toId`, log a WARN containing the payout IDs only (no PII). If the same `toId` appears more than once in the uploaded results list, the first entry is applied and subsequent entries for that `toId` are skipped (no error thrown).

**REQ-07 — Per-result error isolation in the upload loop.**
A failure on any single result row must be caught, logged at ERROR with `toId` and payout ID, and the loop must continue. All `OrderPayoutEvent` publications and WhatsApp completion notifications must fire for every payout that reached COMPLETED status, regardless of errors on other rows.

---

## Acceptance Criteria

- **AC-01:** Given a generated driver payout CSV with a valid amount such as 195.16, when imported into FNB's online banking, then FNB accepts every row without error 1506 or any quote-related error.
- **AC-02:** Given a payout total of `35.300000000000004` (floating-point noise), when the CSV is generated, then the written amount is `35.30`.
- **AC-03:** Given a payout total of `0.00` or `-5.00`, when the CSV is generated, then that row is absent from the file, the payout stage remains PENDING, and the response log contains an INFO entry with the exclusion count.
- **AC-04:** Given a Recipient Name of 26 characters, when the CSV is generated, then the written value is exactly 20 characters.
- **AC-05:** Given an eWallet (`S`) payout with account `+27629496392`, when the CSV is generated, then the written account is `0629496392`.
- **AC-06:** Given a type-`1` account stored as `+27629496392`, when the CSV is generated, then a WARN is logged with the payout ID (no phone number), the value is written as-is, and no exception is thrown.
- **AC-07:** Given a driver with 2 PROCESSING payouts for the same `toId`, when the bank results PATCH is called, then both payouts are updated, a WARN is logged with both payout IDs, and no `IncorrectResultSizeDataAccessException` is thrown.
- **AC-08:** Given one invalid result row in a 10-row upload, when the PATCH is processed, then the remaining 9 rows are processed, their completion events and WhatsApp notifications fire, and the response does not indicate a total failure.
- **AC-09:** `./mvnw clean test` (full, unscoped) exits green with unit/integration tests covering each of REQ-01 through REQ-07.
- **AC-10:** `CHANGELOG.md` contains a `[1.23.1]` entry that states BUG-7 quoting is fully reverted, that commas are stripped from field values instead of quoted, and lists all fixes.

---

## Dependencies

- Base branch is `master` (hotfix; must NOT branch from `develop`).
- Shared ijudi-test DB: never run two full test suites simultaneously — use the mkdir lock per project convention.
- Ops follow-ups for Lindani (data issues, not blocking release):
  - Hloniphani's profile has account `+27629496392` stored with type `1` (current) — cellphone in a cheque-account field; needs manual correction before next payout run.
  - Thokoza has a blank account number; needs manual correction.
  - Review all rejected CSVs from 6 Nov–10 Dec 2026 and determine whether manual resubmission is required.

## Risks

- `CsvWriter.kt` is used by all four payout CSV endpoints; the sanitisation change must not alter valid data (amounts, branch codes, account numbers that contain no commas or quotes). Test each endpoint's output independently.
- The `findAllBy` switch (REQ-06) changes live behaviour for MESSENGER and SHOP in production — test against the shared ijudi-test DB, not mocks, before release.

---

## Agent Task Breakdown

| Task | Agent | Depends on |
|---|---|---|
| T-01: Revert `csvAppend` quoting; add field sanitisation (REQ-01) + unit tests (AC-01, AC-09 partial) | iZinga Backend Developer | none |
| T-02: Amount precision — HALF_UP 2dp from BigDecimal (REQ-02) + tests (AC-02) | iZinga Backend Developer | T-01 |
| T-03: Zero/negative total exclusion with PENDING gate (REQ-03) + tests (AC-03) | iZinga Backend Developer | T-01 |
| T-04: Recipient/reference truncation to 20 chars (REQ-04) + tests (AC-04) | iZinga Backend Developer | T-01 |
| T-05: Phone normalisation + type-1 WARN (REQ-05) + tests (AC-05, AC-06) | iZinga Backend Developer | T-01 |
| T-06: `updatePayoutStatus` findAll + duplicate de-dupe + per-row isolation (REQ-06, REQ-07) + tests (AC-07, AC-08) | iZinga Backend Developer | none |
| T-07: CHANGELOG `[1.23.1]` entry (AC-10) | iZinga Backend Developer | T-01–T-06 |
| T-08: Full unscoped `./mvnw clean test` green; live-verify on local UAT profile against real API | iZinga QA & Test Automation | T-07 |

---

**Marketing trigger:** No — internal operations fix; no customer-facing change.

**UI/UX Designer required:** No — no frontend changes; admin recon page is unchanged.

**Legal & Compliance required:** No — no new data collection, no change to data retention or consent flows; fix only corrects serialisation format of existing payout data already covered by existing policy.

**Definition of done:** `hotfix/fnb-payout-csv` merged to `master` and `develop`; version bumped to `1.23.1`; `./mvnw clean test` exits green (full, unscoped); a live UAT payout CSV imported into FNB sandbox accepted without error 1506; CHANGELOG published.
