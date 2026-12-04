package io.curiousoft.izinga.usermanagement.users

import io.curiousoft.izinga.commons.model.ProfileRoles
import io.curiousoft.izinga.commons.model.UserProfile
import io.curiousoft.izinga.commons.repo.IcaAcceptanceLogRepo
import io.curiousoft.izinga.commons.repo.StoreRepository
import io.curiousoft.izinga.commons.repo.UserProfileRepo
import io.curiousoft.izinga.qrcodegenerator.tips.QRCodeService
import io.curiousoft.izinga.recon.payout.repo.AmbassadorPayoutRepository
import io.curiousoft.izinga.usermanagement.referral.ReferralCodeService
import io.curiousoft.izinga.usermanagement.userconfig.UserConfigService
import org.junit.jupiter.api.Test
import org.mockito.Mockito.doNothing
import org.mockito.Mockito.`when`
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.boot.test.mock.mockito.MockBean
import org.springframework.context.ApplicationEventPublisher
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity
import org.springframework.security.test.context.support.WithMockUser
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status

/**
 * ADR-037 / NOTE-01 — Spring Security integration tests for the two NOTE-item endpoints:
 *
 *   DELETE /user/{id}             — @PreAuthorize("hasRole('ADMIN')")
 *   GET    /user/pending-approvals — @PreAuthorize("hasRole('ADMIN')")
 *
 * Both endpoints expose data that must be ADMIN-only:
 * - Deletion is irreversible; a non-ADMIN self-deleting or cross-deleting user data is a
 *   data-integrity risk.
 * - Pending-approvals is an internal admin queue; exposing it to any authenticated user
 *   leaks PII for all pending registrations.
 *
 * Tests:
 *   DEL-01: ADMIN deletes a user → 200 (service called, guard passes)
 *   DEL-02: CUSTOMER deletes a user → 403 (blocked at @PreAuthorize)
 *   DEL-03: MESSENGER deletes a user → 403 (blocked at @PreAuthorize)
 *   DEL-04: STORE_ADMIN deletes a user → 403 (blocked at @PreAuthorize)
 *   DEL-05: MESSENGER_ADMIN deletes a user → 403 (blocked at @PreAuthorize)
 *   PA-01:  ADMIN reads pending approvals → 200
 *   PA-02:  CUSTOMER reads pending approvals → 403
 *   PA-03:  MESSENGER reads pending approvals → 403
 *
 * @EnableMethodSecurity is required: @WebMvcTest does NOT enable it automatically.
 * Without it, @PreAuthorize is silently ignored.
 */
@WebMvcTest(controllers = [UserController::class])
@Import(UserControllerAdminOnlyEndpointsSecurityTest.TestConfig::class)
class UserControllerAdminOnlyEndpointsSecurityTest {

    @Autowired
    lateinit var mockMvc: MockMvc

    @MockBean
    lateinit var userProfileRepo: UserProfileRepo

    @MockBean
    lateinit var storeRepository: StoreRepository

    @MockBean
    lateinit var icaAcceptanceLogRepo: IcaAcceptanceLogRepo

    @MockBean
    lateinit var referralCodeService: ReferralCodeService

    @MockBean
    lateinit var userConfigService: UserConfigService

    @MockBean
    lateinit var eventPublisher: ApplicationEventPublisher

    @MockBean
    lateinit var qrCodeService: QRCodeService

    @MockBean
    lateinit var ambassadorPayoutRepo: AmbassadorPayoutRepository

    @TestConfiguration
    @EnableMethodSecurity(prePostEnabled = true)
    class TestConfig {
        @Bean
        fun userProfileService(
            userProfileRepo: UserProfileRepo,
            eventPublisher: ApplicationEventPublisher,
            userConfigService: UserConfigService,
            icaAcceptanceLogRepo: IcaAcceptanceLogRepo,
            referralCodeService: ReferralCodeService,
            storeRepository: StoreRepository
        ) = UserProfileService(
            userProfileRepo, eventPublisher, userConfigService,
            icaAcceptanceLogRepo, referralCodeService, storeRepository
        )
    }

    // ── Helpers ───────────────────────────────────────────────────────────────────────

    private fun stubDeleteSucceeds(id: String) {
        // UserProfileService.delete() calls profileRepo.deleteById() after finding the profile.
        // We stub findById to return a minimal valid profile so the service does not throw.
        val profile = UserProfile("Test", UserProfile.SignUpReason.DELIVERY_DRIVER, "addr", "img.png", "+27820000001", ProfileRoles.MESSENGER)
        profile.id = id
        profile.termsAccepted = true
        `when`(userProfileRepo.findById(id)).thenReturn(java.util.Optional.of(profile))
        doNothing().`when`(userProfileRepo).deleteById(id)
    }

    private fun stubPendingApprovals() {
        `when`(userProfileRepo.findByProfileApprovedAndRoleNot(false, ProfileRoles.CUSTOMER)).thenReturn(emptyList())
    }

    // ── DELETE /user/{id} ─────────────────────────────────────────────────────────────

    @Test
    @WithMockUser(username = "admin-X", roles = ["ADMIN"])
    fun `DEL-01 ADMIN can delete a user`() {
        stubDeleteSucceeds("user-Z")
        mockMvc.perform(delete("/user/user-Z"))
            .andExpect(status().isOk)
    }

    @Test
    @WithMockUser(username = "user-A", roles = ["CUSTOMER"])
    fun `DEL-02 CUSTOMER is blocked from deleting a user`() {
        mockMvc.perform(delete("/user/user-Z"))
            .andExpect(status().isForbidden)
    }

    @Test
    @WithMockUser(username = "user-A", roles = ["MESSENGER"])
    fun `DEL-03 MESSENGER is blocked from deleting a user`() {
        mockMvc.perform(delete("/user/user-Z"))
            .andExpect(status().isForbidden)
    }

    @Test
    @WithMockUser(username = "store-admin-A", roles = ["STORE_ADMIN"])
    fun `DEL-04 STORE_ADMIN is blocked from deleting a user`() {
        mockMvc.perform(delete("/user/user-Z"))
            .andExpect(status().isForbidden)
    }

    @Test
    @WithMockUser(username = "messenger-admin-A", roles = ["MESSENGER_ADMIN"])
    fun `DEL-05 MESSENGER_ADMIN is blocked from deleting a user`() {
        mockMvc.perform(delete("/user/user-Z"))
            .andExpect(status().isForbidden)
    }

    // ── GET /user/pending-approvals ───────────────────────────────────────────────────

    @Test
    @WithMockUser(username = "admin-X", roles = ["ADMIN"])
    fun `PA-01 ADMIN can read pending approvals`() {
        stubPendingApprovals()
        mockMvc.perform(get("/user/pending-approvals"))
            .andExpect(status().isOk)
    }

    @Test
    @WithMockUser(username = "user-A", roles = ["CUSTOMER"])
    fun `PA-02 CUSTOMER is blocked from reading pending approvals`() {
        mockMvc.perform(get("/user/pending-approvals"))
            .andExpect(status().isForbidden)
    }

    @Test
    @WithMockUser(username = "user-A", roles = ["MESSENGER"])
    fun `PA-03 MESSENGER is blocked from reading pending approvals`() {
        mockMvc.perform(get("/user/pending-approvals"))
            .andExpect(status().isForbidden)
    }
}
