# ADR-029 Amendment 01 — Profile Link Notification MCP Tool

**Date:** 2026-12-11  
**Status:** Accepted  
**Amends:** ADR-029 (MCP WhatsApp Outbound Notification Tools)  
**Author:** iZinga Backend Developer (CEO-directed: Lindani Masinga, 11 Dec 2026)

---

## Context

The WhatsApp AI agent (`driver_support`) needs to send callers a URL button linking to their
iZinga profile page, payout balance, or iZinga card — without ever typing or guessing the URL
itself. The correct page differs by role:

- Driver / Messenger Admin → `www.izinga.co.za/driver` (template `izinga_driver_profile_link`)
- Trolley Assistant (a sub-type of MESSENGER) → `www.izinga.co.za/earn` (template `izinga_earn_profile_link`)
- Ambassador → `www.izinga.co.za/ambassador` (template `izinga_ambassador_profile_link`)
- Everyone else (CUSTOMER, STORE, ADMIN, REFERRAL_PARTNER, …) → `www.izinga.co.za/earn`

The routing decision must happen server-side. The tool takes zero agent-supplied input — no phone
number, no URL — to prevent prompt injection and URL hallucination.

---

## Decision

Extend ADR-029 with a third notification tool: **`send_profile_link_notification`**.

### Tool definition

| Attribute | Value |
|---|---|
| Tool name | `send_profile_link_notification` |
| Controller | `NotificationMcpController` |
| Audiences | CUSTOMER, DRIVER, STORE, ADMIN, OTP |
| Input | None (zero parameters) |
| Success return | `"Profile link sent."` |
| Auth gate | SEC-MCP-01 null-audience hard reject |

### Routing

The backend loads the caller's `UserProfile` via `McpCaller.resolveCallerProfile()` (same
three-prefix loop as `resolveUserId()`: `0`, `+27`, `27`; first match wins — C-02).

| Persisted role | Trolley? | Template |
|---|---|---|
| `MESSENGER_ADMIN` | n/a | `izinga_driver_profile_link` |
| `MESSENGER` | No | `izinga_driver_profile_link` |
| `MESSENGER` | Yes | `izinga_earn_profile_link` |
| `AMBASSADOR` | n/a | `izinga_ambassador_profile_link` |
| Anything else | n/a | `izinga_earn_profile_link` |
| No profile | n/a | return `PROFILE_NOT_FOUND:...` |

Trolley Assistant detection: `profile.getDescription()` is compared case-insensitively against
the shared constant set `TROLLEY_ASSISTANT_KEYS` = `{"Trolley Assistant", "TROLLEY_ASSISATNT",
"TROLLEY_ASSISTANT"}` (C-03). The sic typo `TROLLEY_ASSISATNT` matches the live DB value.

### Cooldown (C-05)

Key: `PROFILE_LINK:<normalised-phone>` (last 9 digits, digits-only).  
Default window: 10 minutes (600 000 ms), overridable via `mcp.profile.link.cooldown.millis`.  
Reuses the `acquireCooldown(String, long windowMillis)` overload added in ADR-028.

### Privacy (C-04)

No raw phone number appears in any agent-visible return string or exception message. DEBUG logs
use `maskPhone()` (last 4 digits only). The normalised phone in the cooldown key is not returned
to the agent.

### Tool count

ADR-029 tool count: 19 → **20**.

---

## Consequences

- The agent can send a profile link on demand without ever constructing or guessing a URL.
- Server-side role resolution makes the routing tamper-proof.
- Per-caller 10-minute cooldown prevents the agent from flooding a user's WhatsApp.
- Three new Meta templates must be live before the tool can deliver: `izinga_driver_profile_link`,
  `izinga_ambassador_profile_link`, `izinga_earn_profile_link`. Each is UTILITY category, language
  `en`, no variables, one static URL button.
- `AiAgentConfigInitializer` seed prompt for `driver_support` updated (new environments only).

---

## Open questions

None — all conditions (C-01 through C-06) resolved at implementation time.
