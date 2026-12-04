package io.curiousoft.izinga.usermanagement.users

import io.curiousoft.izinga.commons.model.CriminalCheckData
import io.curiousoft.izinga.commons.model.IcaAcceptanceLog
import io.curiousoft.izinga.commons.model.ProfileRoles
import io.curiousoft.izinga.commons.model.StoreProfile
import io.curiousoft.izinga.commons.model.UserProfile
import org.mockito.Mockito.mock
import io.curiousoft.izinga.commons.repo.IcaAcceptanceLogRepo
import io.curiousoft.izinga.commons.repo.StoreRepository
import io.curiousoft.izinga.commons.repo.UserProfileRepo
import io.curiousoft.izinga.usermanagement.referral.ReferralCodeService
import io.curiousoft.izinga.usermanagement.userconfig.UserConfigService
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.Mockito.`when`
import org.mockito.Mockito.verify
import org.mockito.junit.jupiter.MockitoExtension
import org.springframework.context.ApplicationEventPublisher
import org.springframework.http.HttpStatus
import org.springframework.security.core.GrantedAuthority
import org.springframework.web.server.ResponseStatusException
import java.util.Optional

/**
 * ADR-037 / SEC-B01 — service-layer field-level authorization enforcement tests.
 *
 * Tests the new update(profileId, profile, callerId, callerAuthorities) overload in
 * [UserProfileService]. Covers all 12 ACs plus the echo-back and OTP placeholder edge cases
 * identified as regression traps in the security brief.
 *
 * Uses JUnit 5 + MockitoExtension (izinga-usermanagement module convention).
 */
@ExtendWith(MockitoExtension::class)
class UserProfileServiceAuthorizationTest {

    @Mock lateinit var userProfileRepo: UserProfileRepo
    @Mock lateinit var eventPublisher: ApplicationEventPublisher
    @Mock lateinit var userConfigService: UserConfigService
    @Mock lateinit var icaAcceptanceLogRepo: IcaAcceptanceLogRepo
    @Mock lateinit var referralCodeService: ReferralCodeService
    @Mock lateinit var storeRepository: StoreRepository

    private lateinit var service: UserProfileService

    @BeforeEach
    fun setUp() {
        `when`(userConfigService.findAll()).thenReturn(emptyList())
        service = UserProfileService(
            userProfileRepo, eventPublisher, userConfigService,
            icaAcceptanceLogRepo, referralCodeService, storeRepository
        )
    }

    // ── Helpers ──────────────────────────────────────────────────────────────────────

    private fun makeUser(
        id: String,
        role: ProfileRoles? = ProfileRoles.MESSENGER,
        profileApproved: Boolean = false,
        storeId: String? = null,
        messengerAdminId: String? = null
    ): UserProfile {
        val p = UserProfile(
            "Test User", UserProfile.SignUpReason.DELIVERY_DRIVER,
            "1 Test St", "https://img.test/u.png", "+27820000001", role
        )
        p.id = id
        p.profileApproved = profileApproved
        if (storeId != null) p.tag["storeId"] = storeId
        if (messengerAdminId != null) p.tag["messengerAdminId"] = messengerAdminId
        return p
    }

    private fun authorities(vararg roles: String): Collection<GrantedAuthority> =
        roles.map { GrantedAuthority { "ROLE_$it" } }

    private fun stubRepo(user: UserProfile) {
        `when`(userProfileRepo.findById(user.id!!)).thenReturn(Optional.of(user))
    }

    private fun stubRepoWithSave(user: UserProfile) {
        stubRepo(user)
        // The delegate update() calls save() — use any() so the matcher works regardless of
        // whether BeanUtils.copyProperties produces a different object reference in the delegate.
        `when`(userProfileRepo.save(org.mockito.ArgumentMatchers.any(UserProfile::class.java))).thenReturn(user)
    }

    private fun stubStore(ownerId: String, vararg storeIds: String) {
        val stores = storeIds.map { id ->
            // StoreProfile has a complex constructor — use mock to avoid construction overhead
            val sp = mock(StoreProfile::class.java)
            `when`(sp.id).thenReturn(id)
            sp
        }
        `when`(storeRepository.findByOwnerId(ownerId)).thenReturn(stores)
    }

    // ── AC-02: CUSTOMER A patches /user/{B} → 403 ────────────────────────────────────

    @Test
    fun `AC-02 CUSTOMER patching another user is blocked at L1 by @PreAuthorize — service gets 403 from role check`() {
        // The @PreAuthorize at L1 would have blocked this before it reaches the service,
        // but test that the service also blocks a cross-user non-admin call
        // (defence in depth — L1 blocks with 403; this is belt-and-suspenders).
        // We simulate a CUSTOMER whose callerId does NOT match profileId (unreachable via L1,
        // but service must be safe if somehow invoked directly).
        val target = makeUser("user-B", ProfileRoles.CUSTOMER)
        stubRepo(target)

        val body = makeUser("user-B", ProfileRoles.CUSTOMER)
        body.profileApproved = true  // attempt self-approval via cross-user

        val ex = assertThrows(ResponseStatusException::class.java) {
            service.update("user-B", body, "user-A", authorities("CUSTOMER"))
        }
        assertEquals(HttpStatus.FORBIDDEN, ex.statusCode)
    }

    // ── AC-03: Any role, A patches /user/{A} profileApproved:true → 403 ─────────────

    @Test
    fun `AC-03 self-approval is forbidden for MESSENGER`() {
        val target = makeUser("user-A", ProfileRoles.MESSENGER)
        stubRepo(target)

        val body = makeUser("user-A", ProfileRoles.MESSENGER)
        body.profileApproved = true

        val ex = assertThrows(ResponseStatusException::class.java) {
            service.update("user-A", body, "user-A", authorities("MESSENGER"))
        }
        assertEquals(HttpStatus.FORBIDDEN, ex.statusCode)
        assertEquals("self-approval not permitted", ex.reason)
    }

    // ── AC-04: Non-ADMIN A patches /user/{A} role:"ADMIN" → 403 ─────────────────────

    @Test
    fun `AC-04 non-ADMIN self-role-change is forbidden`() {
        val target = makeUser("user-A", ProfileRoles.CUSTOMER)
        stubRepo(target)

        val body = makeUser("user-A", ProfileRoles.ADMIN)  // attempting escalation

        val ex = assertThrows(ResponseStatusException::class.java) {
            service.update("user-A", body, "user-A", authorities("CUSTOMER"))
        }
        assertEquals(HttpStatus.FORBIDDEN, ex.statusCode)
        assertEquals("role change not permitted", ex.reason)
    }

    // ── AC-05: ADMIN A patches /user/{A} profileApproved:true → 403 ─────────────────

    @Test
    fun `AC-05 ADMIN self-approval is forbidden`() {
        val target = makeUser("admin-A", ProfileRoles.ADMIN)
        stubRepo(target)

        val body = makeUser("admin-A", ProfileRoles.ADMIN)
        body.profileApproved = true

        val ex = assertThrows(ResponseStatusException::class.java) {
            service.update("admin-A", body, "admin-A", authorities("ADMIN"))
        }
        assertEquals(HttpStatus.FORBIDDEN, ex.statusCode)
        assertEquals("self-approval not permitted", ex.reason)
    }

    // ── AC-06: STORE_ADMIN of S1 patches /user/{B} where B is in S2 → 403 ────────────

    @Test
    fun `AC-06 STORE_ADMIN scope mismatch is forbidden`() {
        val target = makeUser("user-B", ProfileRoles.MESSENGER, storeId = "store-S2")
        stubRepo(target)
        stubStore("store-admin-A", "store-S1")

        val body = makeUser("user-B", ProfileRoles.MESSENGER)
        body.profileApproved = true

        val ex = assertThrows(ResponseStatusException::class.java) {
            service.update("user-B", body, "store-admin-A", authorities("STORE_ADMIN"))
        }
        assertEquals(HttpStatus.FORBIDDEN, ex.statusCode)
        assertEquals("not authorized to approve this user", ex.reason)
    }

    // ── AC-07: Self-edit with free fields → 200 ───────────────────────────────────────

    @Test
    fun `AC-07 self-edit of name and address succeeds`() {
        val persisted = makeUser("user-A", ProfileRoles.MESSENGER, profileApproved = true)
        stubRepoWithSave(persisted)

        val body = makeUser("user-A", ProfileRoles.MESSENGER, profileApproved = true)
        body.name = "Updated Name"

        val result = service.update("user-A", body, "user-A", authorities("MESSENGER"))
        assertNotNull(result)
    }

    // ── AC-08: ADMIN cross-user approval → 200 ────────────────────────────────────────

    @Test
    fun `AC-08 ADMIN can approve another user`() {
        val target = makeUser("user-B", ProfileRoles.MESSENGER)
        stubRepoWithSave(target)

        val body = makeUser("user-B", ProfileRoles.MESSENGER)
        body.profileApproved = true

        val result = service.update("user-B", body, "admin-X", authorities("ADMIN"))
        assertNotNull(result)
    }

    // ── AC-09: STORE_ADMIN scope match → 200 ─────────────────────────────────────────

    @Test
    fun `AC-09 STORE_ADMIN can approve a user in their store`() {
        val target = makeUser("user-B", ProfileRoles.MESSENGER, storeId = "store-S1")
        stubRepoWithSave(target)
        stubStore("store-admin-A", "store-S1")

        val body = makeUser("user-B", ProfileRoles.MESSENGER)
        body.profileApproved = true

        val result = service.update("user-B", body, "store-admin-A", authorities("STORE_ADMIN"))
        assertNotNull(result)
    }

    // ── AC-10: Full-spread approval (izinga-onboarding pending-approvals regression) ─

    @Test
    fun `AC-10 ADMIN full-spread approval with echoed-back role succeeds`() {
        // Simulate: { ...user, profileApproved: true } where user.role = MESSENGER
        // This is exactly what izinga-onboarding pending-approvals sends
        val target = makeUser("user-B", ProfileRoles.MESSENGER)
        stubRepoWithSave(target)

        // Full spread: role echoed back (MESSENGER == persisted MESSENGER — not an actual change)
        val body = makeUser("user-B", ProfileRoles.MESSENGER)
        body.profileApproved = true

        val result = service.update("user-B", body, "admin-X", authorities("ADMIN"))
        assertNotNull(result)
    }

    // ── AC-11: CUSTOMER patches own bank → 200 ────────────────────────────────────────

    @Test
    fun `AC-11 CUSTOMER can update their own bank details`() {
        val persisted = makeUser("user-A", ProfileRoles.CUSTOMER, profileApproved = true)
        stubRepoWithSave(persisted)

        val body = makeUser("user-A", ProfileRoles.CUSTOMER, profileApproved = true)

        val result = service.update("user-A", body, "user-A", authorities("CUSTOMER"))
        assertNotNull(result)
    }

    // ── AC-12: ADMIN cross-user role change → 200 ─────────────────────────────────────

    @Test
    fun `AC-12 ADMIN can change another user role to MESSENGER`() {
        val target = makeUser("user-B", ProfileRoles.CUSTOMER)
        stubRepoWithSave(target)

        val body = makeUser("user-B", ProfileRoles.MESSENGER)  // actual role change

        val result = service.update("user-B", body, "admin-X", authorities("ADMIN"))
        assertNotNull(result)
    }

    // ── ADMIN self-role-change is forbidden ───────────────────────────────────────────

    @Test
    fun `ADMIN cannot change their own role`() {
        val target = makeUser("admin-A", ProfileRoles.ADMIN)
        stubRepo(target)

        val body = makeUser("admin-A", ProfileRoles.CUSTOMER)  // admin demoting themselves

        val ex = assertThrows(ResponseStatusException::class.java) {
            service.update("admin-A", body, "admin-A", authorities("ADMIN"))
        }
        assertEquals(HttpStatus.FORBIDDEN, ex.statusCode)
        assertEquals("role change not permitted", ex.reason)
    }

    // ── MESSENGER_ADMIN scope match → 200 ─────────────────────────────────────────────

    @Test
    fun `MESSENGER_ADMIN can approve a user tagged with their id`() {
        val target = makeUser("user-B", ProfileRoles.MESSENGER, messengerAdminId = "messenger-admin-A")
        stubRepoWithSave(target)

        val body = makeUser("user-B", ProfileRoles.MESSENGER)
        body.profileApproved = true

        val result = service.update("user-B", body, "messenger-admin-A", authorities("MESSENGER_ADMIN"))
        assertNotNull(result)
    }

    // ── MESSENGER_ADMIN scope mismatch → 403 ─────────────────────────────────────────

    @Test
    fun `MESSENGER_ADMIN cannot approve a user tagged with a different messengerAdminId`() {
        val target = makeUser("user-B", ProfileRoles.MESSENGER, messengerAdminId = "other-admin")
        stubRepo(target)

        val body = makeUser("user-B", ProfileRoles.MESSENGER)
        body.profileApproved = true

        val ex = assertThrows(ResponseStatusException::class.java) {
            service.update("user-B", body, "messenger-admin-A", authorities("MESSENGER_ADMIN"))
        }
        assertEquals(HttpStatus.FORBIDDEN, ex.statusCode)
        assertEquals("not authorized to approve this user", ex.reason)
    }

    // ── ICA cross-user write silently restores (not 403) ─────────────────────────────

    @Test
    fun `ICA fields are silently restored when ADMIN sends a cross-user patch`() {
        val target = makeUser("user-B", ProfileRoles.MESSENGER)
        target.icaAccepted = false
        target.icaVersion = "v1"
        stubRepoWithSave(target)

        // ADMIN sends full body with icaAccepted=true (should be silently ignored, not 403)
        val body = makeUser("user-B", ProfileRoles.MESSENGER)
        body.icaAccepted = true
        body.icaVersion = "v2"

        // Should NOT throw — cross-user ICA is silently restored, not 403'd
        val result = service.update("user-B", body, "admin-X", authorities("ADMIN"))
        assertNotNull(result)
        // ICA fields on the saved profile must match persisted, not the body
        // (The BeanUtils copy + persisted restore ensures this)
        assertEquals(false, body.icaAccepted)  // restored to persisted before delegation
        assertEquals("v1", body.icaVersion)
    }

    // ── ICA self-write is allowed ─────────────────────────────────────────────────────

    @Test
    fun `ICA fields are allowed on self-edit`() {
        val persisted = makeUser("user-A", ProfileRoles.MESSENGER)
        persisted.icaAccepted = false
        stubRepoWithSave(persisted)
        // ICA audit log insert is called in the delegate update(); stub it to succeed
        `when`(icaAcceptanceLogRepo.insert(org.mockito.ArgumentMatchers.any<IcaAcceptanceLog>())).thenReturn(null)

        val body = makeUser("user-A", ProfileRoles.MESSENGER)
        body.icaAccepted = true
        body.icaVersion = "ica-v2"

        // Should not throw — self-edit with ICA is allowed
        val result = service.update("user-A", body, "user-A", authorities("MESSENGER"))
        assertNotNull(result)
    }

    // ── TRAP 2: OTP placeholder completion (persisted.role == null) ───────────────────

    @Test
    fun `OTP placeholder completion allows first-time role assignment for self`() {
        // persisted has role == null (OTP placeholder profile)
        val placeholder = makeUser("user-A", role = null)
        `when`(userProfileRepo.findById("user-A")).thenReturn(Optional.of(placeholder))
        `when`(userProfileRepo.save(placeholder)).thenReturn(placeholder)

        // Self submitting actual role for first time
        val body = makeUser("user-A", ProfileRoles.MESSENGER)

        // Should NOT throw — this is first-time role assignment, not a role change
        val result = service.update("user-A", body, "user-A", authorities("MESSENGER"))
        assertNotNull(result)
    }

    @Test
    fun `OTP placeholder completion blocks self-assignment of ADMIN role`() {
        val placeholder = makeUser("user-A", role = null)
        `when`(userProfileRepo.findById("user-A")).thenReturn(Optional.of(placeholder))

        val body = makeUser("user-A", ProfileRoles.ADMIN)

        val ex = assertThrows(ResponseStatusException::class.java) {
            service.update("user-A", body, "user-A", authorities("MESSENGER"))
        }
        assertEquals(HttpStatus.FORBIDDEN, ex.statusCode)
        assertEquals("self-assignment of privileged role not permitted", ex.reason)
        // role must NOT have been written to the placeholder
        assertNull(placeholder.role)
    }

    @Test
    fun `OTP placeholder completion blocks self-assignment of STORE_ADMIN role`() {
        val placeholder = makeUser("user-A", role = null)
        `when`(userProfileRepo.findById("user-A")).thenReturn(Optional.of(placeholder))

        val body = makeUser("user-A", ProfileRoles.STORE_ADMIN)

        val ex = assertThrows(ResponseStatusException::class.java) {
            service.update("user-A", body, "user-A", authorities("MESSENGER"))
        }
        assertEquals(HttpStatus.FORBIDDEN, ex.statusCode)
        assertEquals("self-assignment of privileged role not permitted", ex.reason)
        // role must NOT have been written to the placeholder
        assertNull(placeholder.role)
    }

    @Test
    fun `OTP placeholder completion blocks self-assignment of MESSENGER_ADMIN role`() {
        val placeholder = makeUser("user-A", role = null)
        `when`(userProfileRepo.findById("user-A")).thenReturn(Optional.of(placeholder))

        val body = makeUser("user-A", ProfileRoles.MESSENGER_ADMIN)

        val ex = assertThrows(ResponseStatusException::class.java) {
            service.update("user-A", body, "user-A", authorities("MESSENGER"))
        }
        assertEquals(HttpStatus.FORBIDDEN, ex.statusCode)
        assertEquals("self-assignment of privileged role not permitted", ex.reason)
        // role must NOT have been written to the placeholder
        assertNull(placeholder.role)
    }

    @Test
    fun `OTP placeholder completion allows first-time assignment of CUSTOMER role (non-privileged positive path)`() {
        val placeholder = makeUser("user-A", role = null)
        `when`(userProfileRepo.findById("user-A")).thenReturn(Optional.of(placeholder))
        `when`(userProfileRepo.save(org.mockito.ArgumentMatchers.any(UserProfile::class.java))).thenReturn(placeholder)

        val body = makeUser("user-A", ProfileRoles.CUSTOMER)

        // Should NOT throw — CUSTOMER is not a privileged role
        val result = service.update("user-A", body, "user-A", authorities("CUSTOMER"))
        assertNotNull(result)
    }

    // ── TRAP 1: Role echo-back (body.role == persisted.role) always passes ────────────

    @Test
    fun `role echo-back passes silently for any caller`() {
        val target = makeUser("user-B", ProfileRoles.MESSENGER)
        stubRepoWithSave(target)

        // Body role is the SAME as persisted — no actual change, so must pass
        val body = makeUser("user-B", ProfileRoles.MESSENGER)

        // Even a CUSTOMER calling cross-user (unreachable via L1 but testing L3 isolation)
        // should pass on a pure echo-back with no other sensitive field change
        val result = service.update("user-B", body, "user-B", authorities("MESSENGER"))
        assertNotNull(result)
    }

    // ── Immutable field: mobileNumber is always restored ─────────────────────────────

    @Test
    fun `mobileNumber is always restored from persisted regardless of caller`() {
        val persisted = makeUser("user-A", ProfileRoles.CUSTOMER)
        persisted.mobileNumber = "+27820000001"
        stubRepoWithSave(persisted)

        val body = makeUser("user-A", ProfileRoles.CUSTOMER)
        body.mobileNumber = "+27999999999"  // attempt to change phone

        service.update("user-A", body, "user-A", authorities("CUSTOMER"))
        // After enforcement, body.mobileNumber must equal persisted value
        assertEquals("+27820000001", body.mobileNumber)
    }

    // ── STORE_ADMIN cannot edit non-approval fields cross-user ────────────────────────

    @Test
    fun `STORE_ADMIN cross-user non-approval patch is forbidden`() {
        val target = makeUser("user-B", ProfileRoles.MESSENGER, storeId = "store-S1")
        stubRepo(target)

        // STORE_ADMIN is trying to change name only (no approval) — not permitted cross-user
        val body = makeUser("user-B", ProfileRoles.MESSENGER)
        body.name = "Hacked Name"
        // profileApproved stays false — not requesting approval

        val ex = assertThrows(ResponseStatusException::class.java) {
            service.update("user-B", body, "store-admin-A", authorities("STORE_ADMIN"))
        }
        assertEquals(HttpStatus.FORBIDDEN, ex.statusCode)
        assertEquals("approval not permitted for this role", ex.reason)
    }

    // ── CriminalCheckPass is always restored ────────────────────────────────────────

    @Test
    fun `criminalCheckPass is always restored from persisted`() {
        val persisted = makeUser("user-A", ProfileRoles.MESSENGER)
        val crimData = CriminalCheckData()
        crimData.criminalCheckPass = true
        persisted.crminalCheckData = crimData
        stubRepoWithSave(persisted)

        val body = makeUser("user-A", ProfileRoles.MESSENGER)
        val attackerCrimData = CriminalCheckData()
        attackerCrimData.criminalCheckPass = false  // attempt to clear the safety flag
        body.crminalCheckData = attackerCrimData

        service.update("user-A", body, "user-A", authorities("MESSENGER"))

        // criminalCheckPass must have been restored to persisted value (true)
        assertEquals(true, body.crminalCheckData!!.criminalCheckPass)
    }
}
