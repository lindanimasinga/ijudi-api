# Feature Brief

**Feature name:** Redact Secrets and Phone Numbers from Outbound HTTP Logs

**Status:** Approved for Implementation

**Version:** 1.23.2 (hotfix)

**Requested by:** Lindani Masinga

**Priority:** P0 — Active credential exposure in production. The full Meta WhatsApp system-user token appears in CloudWatch at INFO on every outbound WhatsApp send (hundreds of occurrences per day). The ZoomConnect API token and account email are logged via URL query parameters on every SMS send.

**Business objective:** Stop live credential leakage into CloudWatch before the tokens can be harvested from log streams or exported. No new data is collected or stored; this is a pure logging-filter change that leaves all outbound HTTP behaviour intact.

**Audience:** Internal — no customer-facing or driver-facing change.

**Products affected:** `ijudi-api` — `izinga-messaging` module only (`WhatsAppFactory.java`, `ZoomSMSFactory.java`, new `logging/HttpLogRedactor.java`).

**Out of scope:**
- Rotating the Meta WhatsApp system-user token or the ZoomConnect token — ops task for Lindani (not agents; never read or print token values).
- Deciding CloudWatch log retention / purging for streams that already contain the token — Lindani's decision.
- Yoco Feign `loggerLevel: full` in `application.yml` — a prod log search returned 0 hits for `x-auth-token`; listed as a follow-up for Lindani, not in this hotfix.

---

## Requirements

**REQ-01 — Redact sensitive request and response headers.**
In both `WhatsAppFactory` and `ZoomSMSFactory`, the logging interceptor must replace the value of any header whose name (case-insensitive) matches `authorization`, `x-api-key`, `api-key`, `apikey`, `cookie`, `set-cookie`, `x-auth-token`, or `token` with the literal string `[REDACTED]`. The header name is still logged; only the value is replaced. This applies to both request headers and response headers.

**REQ-02 — Redact secret query parameters from logged URLs.**
Before logging any URL, replace the value of any query parameter whose name (case-insensitive) matches `token`, `access_token`, `api_key`, `apikey`, `key`, `secret`, `password`, or `email` with `[REDACTED]`. The parameter name is kept; only the value is replaced. The actual HTTP request is sent with the original, unmodified URL.

**REQ-03 — Logging levels: INFO summary only; DEBUG for headers and bodies.**
The interceptor must log at INFO: HTTP method, redacted URL (REQ-02 applied), response status code, and duration in ms. At DEBUG: redacted request headers (REQ-01 applied), redacted response headers (REQ-01 applied), request body with phone numbers masked (REQ-04 applied), response body with phone numbers masked (REQ-04 applied). Because production runs `io.curiousoft` at INFO, request and response bodies will not appear in prod CloudWatch at all — this is intentional and stated in the CHANGELOG.

**REQ-04 — Mask phone numbers in bodies logged at DEBUG.**
Any run of 9 or more consecutive digits, optionally preceded by `+`, in a log-bound body string must be replaced with `…` followed by the last 4 digits (e.g. `+27831234847` → `…4847`, `0831234847` → `…4847`). Apply this mask to request bodies and response bodies before they are written to the DEBUG log. The actual bytes sent over the wire and returned to callers are never modified.

**REQ-05 — Outbound behaviour and response-body readability unchanged.**
The `Authorization` header must still be sent in full on every WhatsApp request. ZoomConnect query parameters (`token`, `email`) must still be sent in full. The OkHttp response body must remain fully readable by Retrofit after the interceptor runs; use `responseAsString` (which clones the buffer via `peekBody`) or an equivalent non-consuming read — do not consume the body stream.

**REQ-06 — Shared redaction helper and test coverage.**
Implement `io.curiousoft.izinga.messaging.logging.HttpLogRedactor` (or equivalent package) used by both factories — no duplicated redaction logic. Provide unit tests covering: `Authorization` header redaction; mixed-case header name (`AUTHORIZATION`, `x-Api-Key`); query-param redaction for `token` and `email`; phone masking for `+27`-prefixed, `0`-prefixed, and 9-digit bare numbers; a body with no phone numbers left unchanged. Provide at least one interceptor-level test using MockWebServer (or a fake `Interceptor.Chain`) with a Logback `ListAppender` that asserts: (a) no log event at any level contains the literal bearer token value, and (b) the actual request captured by MockWebServer still carries the `Authorization` header with its full value.

---

## Acceptance Criteria

- **AC-01:** Given a WhatsApp outbound request, when logged at INFO, then no log event at any level contains the full Meta bearer token value; the header appears as `Authorization: [REDACTED]`.
- **AC-02:** Given a header named `AUTHORIZATION` or `x-Api-Key`, when logged, then the value is `[REDACTED]` regardless of casing.
- **AC-03:** Given a ZoomConnect URL containing `?token=abc123&email=user@example.com`, when logged, then the logged URL reads `?token=[REDACTED]&email=[REDACTED]`; the HTTP request is sent with the original URL unchanged.
- **AC-04:** Given a generic secret param name (`access_token`, `api_key`, `apikey`, `key`, `secret`, `password`), when that param appears in a logged URL, then its value is `[REDACTED]`.
- **AC-05:** Given a Meta response body containing a wa_id of 11+ digits, when logged at DEBUG, then all runs of 9+ digits are masked to their last 4 digits; at INFO level the body is not logged at all.
- **AC-06:** Given a request body with phone `+27831234847`, when logged at DEBUG, then the logged body shows `…4847`; the actual request body sent to Meta is unchanged.
- **AC-07:** Given a string containing no runs of 9+ digits, when phone-masked, then the string is returned unchanged.
- **AC-08:** Given a Logback `ListAppender` integration test, when a WhatsApp send is triggered, then zero log events across all levels contain the bearer token literal, and MockWebServer confirms the outgoing request header `Authorization` carries the full token value.
- **AC-09:** Given a ZoomConnect send, when the interceptor runs, then prod logs contain no token or email value, and the actual HTTP call to ZoomConnect includes the original query parameters.
- **AC-10:** Given that Retrofit reads the response body after the logging interceptor, then the full response body is available to the caller (no `IllegalStateException` or empty body).
- **AC-11:** `./mvnw clean test` (full, unscoped) exits green with all new and existing tests passing.
- **AC-12:** `CHANGELOG.md` contains a `[1.23.2]` entry that names the credential-exposure fix, states that prod (INFO) will no longer log request/response bodies at all, and lists the two affected factories.

---

## Dependencies

- Base branch is `master` (hotfix; must NOT branch from `develop`).
- Shared ijudi-test DB: use the mkdir lock — do not run two full suites simultaneously.

## Risks

- `responseAsString` / `peekBody` clone: confirm the OkHttp version in `izinga-messaging/pom.xml` supports `peekBody(Long.MAX_VALUE)` before using it; if not, buffer-and-rebuild manually. Flag to Lindani if OkHttp version requires an upgrade.
- Both factories must be updated — a partial fix that leaves one factory unredacted still exposes credentials in prod.

---

## Agent Task Breakdown

| Task | Agent | Depends on |
|---|---|---|
| T-01: Implement `HttpLogRedactor` with header, URL, and phone-mask methods + unit tests (REQ-06, AC-02–AC-07) | iZinga Backend Developer | none |
| T-02: Replace logging interceptors in `WhatsAppFactory` and `ZoomSMSFactory` with REQ-01–REQ-05 compliant logic using `HttpLogRedactor` | iZinga Backend Developer | T-01 |
| T-03: Interceptor-level MockWebServer + `ListAppender` test (AC-08, AC-09, AC-10) | iZinga Backend Developer | T-02 |
| T-04: CHANGELOG `[1.23.2]` entry (AC-12) | iZinga Backend Developer | T-01–T-03 |
| T-05: Full unscoped `./mvnw clean test` green; confirm prod INFO level suppresses bodies in local UAT run | iZinga QA & Test Automation | T-04 |
| T-06: Security sign-off — verify no token value reachable in any log path | iZinga Code Reviewer | T-05 |

---

**Marketing trigger:** No — internal security fix; no customer-facing change.

**UI/UX Designer required:** No — no frontend changes.

**Legal & Compliance required:** No — this fix reduces data exposed in internal logs and introduces no new data collection, consent flow, or external data sharing. Existing POPIA policy (privacy@izinga.co.za, IO: Lindani) is not affected.

**Security review:** Yes — iZinga Code Reviewer must confirm, as T-06, that no log path in either factory can emit a raw token or full phone number after this change.

**Definition of done:** `hotfix/redact-outbound-http-logs` merged to `master` and `develop`; version bumped to `1.23.2`; `./mvnw clean test` exits green (full, unscoped); a local UAT run at INFO confirms no bearer token or account email appears in log output; CHANGELOG published; Code Reviewer T-06 sign-off in hand.
