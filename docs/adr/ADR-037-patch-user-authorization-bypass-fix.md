# ADR-037 — PATCH /user/{id} Authentication and Field-Level Authorization Fix

**Status:** Accepted  
**Date:** 2026-12-03  
**Branch:** hotfix/patch-user-auth-bypass  
**Incident:** BREACH-2026-002

---

## Context

`PATCH /user/{id}` was fully unauthenticated. Any caller could write `role: "ADMIN"` to MongoDB and gain Spring Security `ROLE_ADMIN` authority on the next request, because `FirebaseJwtAuthenticationConverter` derives authorities directly from the persisted Mongo document.

---

## Decision

Three cooperating layers close the vulnerability:

**L2 — SecurityConfig.java:**  
Adds `.requestMatchers(PATCH, "/user/*").authenticated()` before `.anyRequest().permitAll()`, rejecting anonymous calls at the filter-chain level.

**L1 — UserController.kt:**  
Adds `@PreAuthorize("authentication.name == #id or hasAnyRole('ADMIN','STORE_ADMIN','MESSENGER_ADMIN')")` to `update()`, passing caller identity downstream.

**L3 — UserProfileService.kt:**  
New `update(profileId, profile, callerId, callerAuthorities)` overload enforces field-level rules:
- Role changes: only ADMIN may change another user's role; self-role-change always blocked.
- OTP placeholder completion (`persisted.role == null && isSelf`): first-time role assignment is allowed for non-privileged roles only. Privileged roles (`ADMIN`, `STORE_ADMIN`, `MESSENGER_ADMIN`) cannot be self-assigned.
- `profileApproved`: self-approval is always blocked; cross-user approval requires ADMIN, or scoped STORE_ADMIN/MESSENGER_ADMIN.
- `mobileNumber`, `icaAccepted`, `icaVersion`, `criminalCheckPass`: immutable / guarded fields are always restored from persisted state.

---

## Privileged Role Grant Flows (why self-assignment is safe to block)

| Role | How it is granted |
|---|---|
| `STORE_ADMIN` | `StoreService.createNewStore()` calls `user.setRole(ProfileRoles.STORE_ADMIN)` server-side after store creation succeeds. The user never self-selects this role. |
| `MESSENGER_ADMIN` | Granted by an ADMIN operator via a separate internal admin flow. No self-service path exists. |
| `ADMIN` | No self-service path at all. |

This confirms no legitimate registration flow depends on a placeholder user self-assigning a privileged role during OTP completion.

---

## Known Internal Callers That Bypass L3 (Intentional)

**`DocumentUploadMcpService.kt`** — calls the 2-argument `update(userId, user)` delegate directly, bypassing the 4-argument L3 overload. This is an intentional bypass: the object passed is loaded from the database, only `user.tag[fieldName]` (a document-attachment tag) is modified, and none of the L3-guarded fields (`role`, `profileApproved`, `mobileNumber`, `icaAccepted`, `icaVersion`, `criminalCheckPass`) are reachable through the tag map. This was assessed as a documentation gap (not a security hole) by the Code Reviewer in the hotfix re-spin review. Any future change to that path that touches L3-guarded fields must route through the 4-argument overload.

---

## Consequences

- All `PATCH /user/{id}` calls now require a valid Firebase JWT.
- Role escalation via self-patching is fully closed at three independent layers.
- OTP placeholder completion (`MESSENGER`, `CUSTOMER`, `AMBASSADOR` etc.) continues to work without change.
- `STORE_ADMIN` and `MESSENGER_ADMIN` placeholder self-assignment is now explicitly blocked (FIX-01 re-spin).
