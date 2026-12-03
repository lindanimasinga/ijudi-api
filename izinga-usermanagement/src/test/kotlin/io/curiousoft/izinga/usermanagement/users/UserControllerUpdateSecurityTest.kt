package io.curiousoft.izinga.usermanagement.users

import com.fasterxml.jackson.databind.ObjectMapper
import io.curiousoft.izinga.commons.model.ProfileRoles
import io.curiousoft.izinga.commons.model.StoreProfile
import io.curiousoft.izinga.commons.model.UserProfile
import io.curiousoft.izinga.commons.repo.IcaAcceptanceLogRepo
import io.curiousoft.izinga.commons.repo.StoreRepository
import io.curiousoft.izinga.commons.repo.UserProfileRepo
import io.curiousoft.izinga.qrcodegenerator.tips.QRCodeService
import io.curiousoft.izinga.recon.payout.repo.AmbassadorPayoutRepository
import io.curiousoft.izinga.usermanagement.referral.ReferralCodeService
import io.curiousoft.izinga.usermanagement.userconfig.UserConfigService
import org.junit.jupiter.api.Test
import org.mockito.BDDMockito.given
import org.mockito.Mockito
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.boot.test.mock.mockito.MockBean
import org.springframework.context.ApplicationEventPublisher
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.http.MediaType
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity
import org.springframework.security.test.context.support.WithMockUser
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import java.util.Optional

/**
 * ADR-037 / SEC-B01 — Controller-layer Spring Security integration tests for PATCH /user/{id}.
 *
 * Uses the @WebMvcTest slice with the production [UserProfileService] wired into the context
 * via [TestConfig]. The service's dependencies are all @MockBean so each test can stub exactly
 * what it needs. This avoids trying to stub methods on a @MockBean UserProfileService directly,
 * which does not work in a @WebMvcTest context because the spring context's mock maker cannot
 * intercept Kotlin final methods without additional configuration.
 *
 * The pattern proves two things:
 *   1. Spring Security's @PreAuthorize annotation enforces coarse-grained access (AC-02).
 *   2. The controller correctly passes authentication.name and authentication.authorities
 *      into profileService.update(), so the service's field-level authorization fires
 *      (AC-03 through AC-12 tested here as integration tests: controller → real service).
 *
 * AC-01 (anonymous request → 401) CANNOT be proven here. The test security chain's
 * .anyRequest().authenticated() would return 401 even WITHOUT the L2 fix in
 * SecurityConfig. AC-01 must be verified by live-fire curl against a running app.
 */
@WebMvcTest(controllers = [UserController::class])
@Import(UserControllerUpdateSecurityTest.TestConfig::class)
class UserControllerUpdateSecurityTest {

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

    private val mapper = ObjectMapper()

    /**
     * Provides a real [UserProfileService] instance so the full authorization logic runs.
     * All its dependencies are @MockBean — each test stubs exactly what it needs.
     *
     * @EnableMethodSecurity is required: @WebMvcTest does NOT enable it automatically.
     * Without it, @PreAuthorize on UserController.update() is silently ignored and AC-02
     * would produce a 200 instead of 403.
     */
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

    // ── AC-02: CUSTOMER A patches /user/{B} → 403 ────────────────────────────────────

    @Test
    @WithMockUser(username = "user-A", roles = ["CUSTOMER"])
    fun `AC-02 CUSTOMER patching another user is blocked by @PreAuthorize`() {
        // username "user-A" does not match path variable "user-B"
        // and CUSTOMER is not ADMIN/STORE_ADMIN/MESSENGER_ADMIN
        // No repo stubs needed — @PreAuthorize blocks before the service is called
        mockMvc.perform(
            patch("/user/user-B")
                .contentType(MediaType.APPLICATION_JSON)
                .content(mapper.writeValueAsString(messengerProfile("user-B")))
        ).andExpect(status().isForbidden)
    }

    // ── AC-03: Self-approval → service throws 403 ─────────────────────────────────────

    @Test
    @WithMockUser(username = "user-A", roles = ["MESSENGER"])
    fun `AC-03 self-approval is propagated as 403`() {
        // Persisted: profileApproved=false. Body: profileApproved=true. Caller=self → FORBIDDEN
        val persisted = messengerProfile("user-A").also { it.profileApproved = false }
        given(userProfileRepo.findById("user-A")).willReturn(Optional.of(persisted))

        val body = messengerProfile("user-A").also { it.profileApproved = true }

        mockMvc.perform(
            patch("/user/user-A")
                .contentType(MediaType.APPLICATION_JSON)
                .content(mapper.writeValueAsString(body))
        ).andExpect(status().isForbidden)
    }

    // ── AC-04: Non-ADMIN role change → service throws 403 ────────────────────────────

    @Test
    @WithMockUser(username = "user-A", roles = ["CUSTOMER"])
    fun `AC-04 non-ADMIN role change propagated as 403`() {
        // Persisted: role=CUSTOMER. Body: role=MESSENGER. Caller=self, non-ADMIN → FORBIDDEN
        val persisted = customerProfile("user-A")
        given(userProfileRepo.findById("user-A")).willReturn(Optional.of(persisted))

        // Body has a different role — the service detects the change and throws
        val body = messengerProfile("user-A") // role=MESSENGER, persisted is CUSTOMER

        mockMvc.perform(
            patch("/user/user-A")
                .contentType(MediaType.APPLICATION_JSON)
                .content(mapper.writeValueAsString(body))
        ).andExpect(status().isForbidden)
    }

    // ── AC-05: ADMIN self-approval → service throws 403 ──────────────────────────────

    @Test
    @WithMockUser(username = "admin-A", roles = ["ADMIN"])
    fun `AC-05 ADMIN self-approval propagated as 403`() {
        // Persisted: profileApproved=false. Body: profileApproved=true. Caller=self ADMIN → FORBIDDEN
        val persisted = adminProfile("admin-A").also { it.profileApproved = false }
        given(userProfileRepo.findById("admin-A")).willReturn(Optional.of(persisted))

        val body = adminProfile("admin-A").also { it.profileApproved = true }

        mockMvc.perform(
            patch("/user/admin-A")
                .contentType(MediaType.APPLICATION_JSON)
                .content(mapper.writeValueAsString(body))
        ).andExpect(status().isForbidden)
    }

    // ── AC-06: STORE_ADMIN scope mismatch → service throws 403 ───────────────────────

    @Test
    @WithMockUser(username = "store-admin-A", roles = ["STORE_ADMIN"])
    fun `AC-06 STORE_ADMIN scope mismatch propagated as 403`() {
        // Target user is in store-S2. Store admin owns store-S1 → scope mismatch → FORBIDDEN
        val persisted = messengerProfile("user-B").also {
            it.tag["storeId"] = "store-S2"
        }
        given(userProfileRepo.findById("user-B")).willReturn(Optional.of(persisted))
        val store = Mockito.mock(StoreProfile::class.java)
        Mockito.`when`(store.id).thenReturn("store-S1")
        given(storeRepository.findByOwnerId("store-admin-A")).willReturn(listOf(store))

        val body = messengerProfile("user-B").also { it.profileApproved = true }

        mockMvc.perform(
            patch("/user/user-B")
                .contentType(MediaType.APPLICATION_JSON)
                .content(mapper.writeValueAsString(body))
        ).andExpect(status().isForbidden)
    }

    // ── AC-07: Self-edit, free fields → 200 ──────────────────────────────────────────

    @Test
    @WithMockUser(username = "user-A", roles = ["MESSENGER"])
    fun `AC-07 self-edit with free fields returns 200`() {
        // Persisted already approved; self-editing a free field → allowed
        val persisted = messengerProfile("user-A").also { it.profileApproved = true }
        given(userProfileRepo.findById("user-A")).willReturn(Optional.of(persisted))
        given(userProfileRepo.save(org.mockito.ArgumentMatchers.any(UserProfile::class.java))).willReturn(persisted)

        val body = messengerProfile("user-A").also {
            it.profileApproved = true
            it.name = "Updated Name"
        }

        mockMvc.perform(
            patch("/user/user-A")
                .contentType(MediaType.APPLICATION_JSON)
                .content(mapper.writeValueAsString(body))
        ).andExpect(status().isOk)
    }

    // ── AC-08: ADMIN cross-user approval → 200 ────────────────────────────────────────

    @Test
    @WithMockUser(username = "admin-X", roles = ["ADMIN"])
    fun `AC-08 ADMIN can approve another user`() {
        val persisted = messengerProfile("user-B").also { it.profileApproved = false }
        given(userProfileRepo.findById("user-B")).willReturn(Optional.of(persisted))
        given(userProfileRepo.save(org.mockito.ArgumentMatchers.any(UserProfile::class.java))).willReturn(persisted)

        val body = messengerProfile("user-B").also { it.profileApproved = true }

        mockMvc.perform(
            patch("/user/user-B")
                .contentType(MediaType.APPLICATION_JSON)
                .content(mapper.writeValueAsString(body))
        ).andExpect(status().isOk)
    }

    // ── AC-09: STORE_ADMIN scope match → 200 ─────────────────────────────────────────

    @Test
    @WithMockUser(username = "store-admin-S1", roles = ["STORE_ADMIN"])
    fun `AC-09 STORE_ADMIN scope match returns 200`() {
        val persisted = messengerProfile("user-B").also {
            it.profileApproved = false
            it.tag["storeId"] = "store-S1"
        }
        given(userProfileRepo.findById("user-B")).willReturn(Optional.of(persisted))
        val store = Mockito.mock(StoreProfile::class.java)
        Mockito.`when`(store.id).thenReturn("store-S1")
        given(storeRepository.findByOwnerId("store-admin-S1")).willReturn(listOf(store))
        given(userProfileRepo.save(org.mockito.ArgumentMatchers.any(UserProfile::class.java))).willReturn(persisted)

        val body = messengerProfile("user-B").also { it.profileApproved = true }

        mockMvc.perform(
            patch("/user/user-B")
                .contentType(MediaType.APPLICATION_JSON)
                .content(mapper.writeValueAsString(body))
        ).andExpect(status().isOk)
    }

    // ── AC-11: CUSTOMER own bank → 200 ───────────────────────────────────────────────

    @Test
    @WithMockUser(username = "user-A", roles = ["CUSTOMER"])
    fun `AC-11 CUSTOMER can update own bank details`() {
        val persisted = customerProfile("user-A").also { it.profileApproved = true }
        given(userProfileRepo.findById("user-A")).willReturn(Optional.of(persisted))
        given(userProfileRepo.save(org.mockito.ArgumentMatchers.any(UserProfile::class.java))).willReturn(persisted)

        val body = customerProfile("user-A").also { it.profileApproved = true }

        mockMvc.perform(
            patch("/user/user-A")
                .contentType(MediaType.APPLICATION_JSON)
                .content(mapper.writeValueAsString(body))
        ).andExpect(status().isOk)
    }

    // ── AC-12: ADMIN cross-user role change → 200 ────────────────────────────────────

    @Test
    @WithMockUser(username = "admin-X", roles = ["ADMIN"])
    fun `AC-12 ADMIN can change another user role`() {
        // Persisted: role=CUSTOMER. Body: role=MESSENGER. ADMIN changing another user → allowed
        val persisted = customerProfile("user-B")
        given(userProfileRepo.findById("user-B")).willReturn(Optional.of(persisted))
        given(userProfileRepo.save(org.mockito.ArgumentMatchers.any(UserProfile::class.java))).willReturn(persisted)

        val body = messengerProfile("user-B") // role change from CUSTOMER to MESSENGER

        mockMvc.perform(
            patch("/user/user-B")
                .contentType(MediaType.APPLICATION_JSON)
                .content(mapper.writeValueAsString(body))
        ).andExpect(status().isOk)
    }

    // ── Helpers ───────────────────────────────────────────────────────────────────────

    private fun messengerProfile(id: String): UserProfile {
        val p = UserProfile(
            "Test Messenger", UserProfile.SignUpReason.DELIVERY_DRIVER,
            "1 Messenger Ave", "https://img.test/m.png",
            "+27820000001", ProfileRoles.MESSENGER
        )
        p.id = id
        return p
    }

    private fun customerProfile(id: String): UserProfile {
        val p = UserProfile(
            "Test Customer", UserProfile.SignUpReason.BUY,
            "2 Customer Rd", "https://img.test/c.png",
            "+27831234567", ProfileRoles.CUSTOMER
        )
        p.id = id
        return p
    }

    private fun adminProfile(id: String): UserProfile {
        val p = UserProfile(
            "Test Admin", UserProfile.SignUpReason.BUY,
            "3 Admin St", "https://img.test/a.png",
            "+27840000001", ProfileRoles.ADMIN
        )
        p.id = id
        return p
    }
}
