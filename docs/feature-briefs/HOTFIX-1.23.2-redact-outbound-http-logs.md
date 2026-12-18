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

**REQ-01 — Redact sensitive request and response headers. (CEO decision 2026-12-12: use HttpLoggingInterceptor + redactHeader.)**
In both `WhatsAppFactory` and `ZoomSMSFactory`, replace the existing hand-written logging interceptor with `okhttp3.logging.HttpLoggingInterceptor` at `Level.BODY`, added AFTER the auth/URL-rewriting interceptor so it sees the final request. Call `interceptor.redactHeader(name)` for each of: `Authorization`, `Cookie`, `Set-Cookie`, `X-Auth-Token`, `X-Api-Key`, `Api-Key`, `Apikey`, `Token`. OkHttp replaces matched header values with `██` before the line reaches the custom logger; the header name is preserved. This applies to both request headers and response headers.

**REQ-02 — Redact secret query parameters from logged URLs. (CEO decision 2026-12-12: handled by MaskingHttpLogger.)**
Implement `MaskingHttpLogger` (see REQ-06) as the custom `HttpLoggingInterceptor.Logger`. Before forwarding each log line to SLF4J at INFO, replace the value of any query parameter whose name (case-insensitive) matches `token`, `access_token`, `api_key`, `apikey`, `key`, `secret`, `password`, or `email` with `[REDACTED]`. The parameter name is kept; only the value is replaced. The actual HTTP request is sent with the original, unmodified URL. `HttpLoggingInterceptor 4.12.0` has no built-in `redactQueryParams` — this is why the custom logger handles it.

**REQ-03 — Logging level: all log entries at INFO. (CEO decision 2026-12-12: bodies stay at INFO, phone-masked.)**
The interceptor must log at INFO: HTTP method, redacted URL (REQ-02 applied), redacted request headers (REQ-01 applied), phone-masked request body (REQ-04 applied), response status code, duration in ms, redacted response headers (REQ-01 applied), phone-masked response body (REQ-04 applied). There is no DEBUG-only path; all content is logged at INFO so it appears in prod CloudWatch.

**REQ-04 — Mask phone numbers in bodies logged at INFO. (CEO decision 2026-12-12: bodies stay at INFO, phone-masked.)**
Any run of 9 or more consecutive digits, optionally preceded by `+`, in a log-bound body string must be replaced with `…` followed by the last 4 digits (e.g. `+27831234847` → `…4847`, `0831234847` → `…4847`). Apply this mask to request bodies and response bodies before they are written to the INFO log. The actual bytes sent over the wire and returned to callers are never modified. The mask must NOT mangle wamid strings (e.g. `wamid.HBgLNDI3ODMxMjM0ODQ3`) — base64 character sequences interspersed with letters do not contain 9+ consecutive digits and must pass through unchanged.

**REQ-05 — Outbound behaviour and response-body readability unchanged.**
The `Authorization` header must still be sent in full on every WhatsApp request. ZoomConnect query parameters (`token`, `email`) must still be sent in full. The OkHttp response body must remain fully readable by Retrofit after the interceptor runs. `HttpLoggingInterceptor` uses a non-consuming peek (`response.peekBody`) internally at `Level.BODY` — this satisfies the constraint without any manual buffer management.

**REQ-06 — Shared masking logger and test coverage. (CEO decision 2026-12-12: HttpLoggingInterceptor + MaskingHttpLogger.)**
Implement `io.curiousoft.izinga.messaging.logging.MaskingHttpLogger` (a custom `HttpLoggingInterceptor.Logger`) used by both factories — no duplicated redaction logic. It logs each line via SLF4J at INFO after applying query-param redaction (REQ-02) and phone masking (REQ-04). Remove the hand-written `headerAsString`, `requestAsString`, and `responseAsString` helpers from both factories. Add `com.squareup.okhttp3:mockwebserver:4.12.0` (test scope) to `izinga-messaging/pom.xml`. Provide unit tests covering: query-param redaction for all eight sensitive names; phone masking for `+27`-prefixed, `0`-prefixed, and 9-digit bare numbers; `maskPhoneNumbers` with no-op strings (no phone, short run, null); wamid guard; combined log() delegation. Provide interceptor-level tests using MockWebServer and a Logback `ListAppender` for both `WhatsAppFactory` (token not in logs, server receives `Authorization` in full) and `ZoomSMSFactory` (token+email not in logs, server receives original query params).

---

## Acceptance Criteria

- **AC-01:** Given a WhatsApp outbound request, when logged at INFO, then no log event at any level contains the full Meta bearer token value; the header appears as `Authorization: [REDACTED]`.
- **AC-02:** Given a header named `AUTHORIZATION` or `x-Api-Key`, when logged, then the value is `[REDACTED]` regardless of casing.
- **AC-03:** Given a ZoomConnect URL containing `?token=abc123&email=user@example.com`, when logged, then the logged URL reads `?token=[REDACTED]&email=[REDACTED]`; the HTTP request is sent with the original URL unchanged.
- **AC-04:** Given a generic secret param name (`access_token`, `api_key`, `apikey`, `key`, `secret`, `password`), when that param appears in a logged URL, then its value is `[REDACTED]`.
- **AC-05:** Given a Meta response body containing a wa_id of 11+ digits, when logged at INFO, then all runs of 9+ consecutive digits are masked to their last 4 digits (e.g. `27831234847` → `...4847`); the wamid (base64 string) is logged unchanged. (CEO decision 2026-12-12: bodies stay at INFO, phone-masked.)
- **AC-06:** Given a request body with phone `+27831234847`, when logged at INFO, then the logged body shows `...4847`; the actual request body sent to Meta is unchanged. (CEO decision 2026-12-12: bodies stay at INFO, phone-masked.)
- **AC-07:** Given a string containing no runs of 9+ digits, when phone-masked, then the string is returned unchanged.
- **AC-08:** Given a Logback `ListAppender` integration test, when a WhatsApp send is triggered, then zero log events across all levels contain the bearer token literal, and MockWebServer confirms the outgoing request header `Authorization` carries the full token value.
- **AC-09:** Given a ZoomConnect send, when the interceptor runs, then prod logs contain no token or email value, and the actual HTTP call to ZoomConnect includes the original query parameters.
- **AC-10:** Given that Retrofit reads the response body after the logging interceptor, then the full response body is available to the caller (no `IllegalStateException` or empty body).
- **AC-11:** `./mvnw clean test` (full, unscoped) exits green with all new and existing tests passing.
- **AC-12:** `CHANGELOG.md` contains a `[1.23.2]` entry that names the credential-exposure fix, describes the `HttpLoggingInterceptor + MaskingHttpLogger` approach, states that request/response bodies ARE still logged at INFO but phone numbers are masked and credentials (headers + URL params) are redacted, and lists the two affected factories. (CEO decision 2026-12-12: no "bodies no longer appear" claim.)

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
