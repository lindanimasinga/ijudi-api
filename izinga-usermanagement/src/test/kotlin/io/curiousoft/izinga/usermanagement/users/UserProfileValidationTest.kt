package io.curiousoft.izinga.usermanagement.users

import io.curiousoft.izinga.commons.model.Bank
import io.curiousoft.izinga.commons.model.BankAccType
import io.curiousoft.izinga.commons.model.ProfileRoles
import io.curiousoft.izinga.commons.model.UserProfile
import io.curiousoft.izinga.commons.repo.IcaAcceptanceLogRepo
import io.curiousoft.izinga.commons.repo.StoreRepository
import io.curiousoft.izinga.commons.repo.UserProfileRepo
import io.curiousoft.izinga.commons.security.AgentIdentityAuditService
import io.curiousoft.izinga.usermanagement.referral.ReferralCodeService
import io.curiousoft.izinga.usermanagement.userconfig.UserConfigService
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.Mockito.`when`
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.junit.jupiter.MockitoExtension
import org.springframework.context.ApplicationEventPublisher
import org.springframework.http.HttpStatus
import org.springframework.web.server.ResponseStatusException
import java.util.Optional

/**
 * Tests for the explicit required-field validation added to UserProfileService.
 *
 * Background: Profile.kt and UserProfile.kt declare @NotBlank/@NotNull on constructor parameters
 * without an explicit @field: use-site target.  Kotlin routes bare constructor-parameter
 * annotations to the @param: target, which Hibernate Validator ignores when validating an
 * object graph.  This means all annotation-based constraints on these fields are silently
 * inert at runtime — empirically proven by PATCHing with name:"" and receiving HTTP 200.
 *
 * The fix adds explicit manual validation in UserProfileService mirroring the proven-safe
 * StoreService.validateBankForCreate() pattern, throwing ResponseStatusException(400, reason)
 * for any missing or blank required field.
 */
@ExtendWith(MockitoExtension::class)
class UserProfileValidationTest {

    @Mock lateinit var userProfileRepo: UserProfileRepo
    @Mock lateinit var eventPublisher: ApplicationEventPublisher
    @Mock lateinit var userConfigService: UserConfigService
    @Mock lateinit var icaAcceptanceLogRepo: IcaAcceptanceLogRepo
    @Mock lateinit var referralCodeService: ReferralCodeService
    @Mock lateinit var storeRepository: StoreRepository
    @Mock lateinit var agentIdentityAuditService: AgentIdentityAuditService

    private lateinit var profileService: UserProfileService

    @BeforeEach
    fun setUp() {
        `when`(userConfigService.findAll()).thenReturn(emptyList())
        profileService = UserProfileService(
            userProfileRepo, eventPublisher, userConfigService, icaAcceptanceLogRepo, referralCodeService, storeRepository
        )
    }

    // -----------------------------------------------------------------------
    // create() — required-field guards
    // -----------------------------------------------------------------------

    @Test
    fun `create rejects null name`() {
        val profile = UserProfile(null, UserProfile.SignUpReason.BUY, "address", "https://img", "+27812815707", ProfileRoles.CUSTOMER)
        val ex = assertThrows(ResponseStatusException::class.java) { profileService.create(profile) }
        assertEquals(HttpStatus.BAD_REQUEST, ex.statusCode)
        assertEquals("name is required", ex.reason)
        verify(userProfileRepo, never()).save(profile)
    }

    @Test
    fun `create rejects blank name`() {
        val profile = UserProfile("  ", UserProfile.SignUpReason.BUY, "address", "https://img", "+27812815707", ProfileRoles.CUSTOMER)
        val ex = assertThrows(ResponseStatusException::class.java) { profileService.create(profile) }
        assertEquals(HttpStatus.BAD_REQUEST, ex.statusCode)
        assertEquals("name is required", ex.reason)
        verify(userProfileRepo, never()).save(profile)
    }

    @Test
    fun `create rejects null mobileNumber`() {
        val profile = UserProfile("John", UserProfile.SignUpReason.BUY, "address", "https://img", null, ProfileRoles.CUSTOMER)
        val ex = assertThrows(ResponseStatusException::class.java) { profileService.create(profile) }
        assertEquals(HttpStatus.BAD_REQUEST, ex.statusCode)
        assertEquals("mobileNumber is required", ex.reason)
        verify(userProfileRepo, never()).save(profile)
    }

    @Test
    fun `create rejects blank mobileNumber`() {
        val profile = UserProfile("John", UserProfile.SignUpReason.BUY, "address", "https://img", "", ProfileRoles.CUSTOMER)
        val ex = assertThrows(ResponseStatusException::class.java) { profileService.create(profile) }
        assertEquals(HttpStatus.BAD_REQUEST, ex.statusCode)
        assertEquals("mobileNumber is required", ex.reason)
        verify(userProfileRepo, never()).save(profile)
    }

    @Test
    fun `create rejects null role`() {
        val profile = UserProfile("John", UserProfile.SignUpReason.BUY, "address", "https://img", "+27812815707", null)
        val ex = assertThrows(ResponseStatusException::class.java) { profileService.create(profile) }
        assertEquals(HttpStatus.BAD_REQUEST, ex.statusCode)
        assertEquals("role is required", ex.reason)
        verify(userProfileRepo, never()).save(profile)
    }

    /**
     * B-01: signUpReason is now optional at create time — null is permitted.
     * The AmbassadorAdminController always supplies an explicit SignUpReason value so it is
     * unaffected.  The driver-invite endpoint (B-04) creates profiles with signUpReason = null,
     * which this test covers.
     */
    @Test
    fun `create accepts null signUpReason — B-01`() {
        val profile = UserProfile("John", null, "address", "https://img", "+27812815707", ProfileRoles.CUSTOMER)
        `when`(userProfileRepo.findByMobileNumber("+27812815707")).thenReturn(null)
        `when`(userProfileRepo.save(profile)).thenReturn(profile)
        profileService.create(profile)
        verify(userProfileRepo).save(profile)
    }

    @Test
    fun `create rejects null imageUrl`() {
        val profile = UserProfile("John", UserProfile.SignUpReason.BUY, "address", null, "+27812815707", ProfileRoles.CUSTOMER)
        val ex = assertThrows(ResponseStatusException::class.java) { profileService.create(profile) }
        assertEquals(HttpStatus.BAD_REQUEST, ex.statusCode)
        assertEquals("imageUrl is required", ex.reason)
        verify(userProfileRepo, never()).save(profile)
    }

    @Test
    fun `create rejects blank imageUrl`() {
        val profile = UserProfile("John", UserProfile.SignUpReason.BUY, "address", "", "+27812815707", ProfileRoles.CUSTOMER)
        val ex = assertThrows(ResponseStatusException::class.java) { profileService.create(profile) }
        assertEquals(HttpStatus.BAD_REQUEST, ex.statusCode)
        assertEquals("imageUrl is required", ex.reason)
        verify(userProfileRepo, never()).save(profile)
    }

    @Test
    fun `create passes with valid minimal profile`() {
        val profile = UserProfile("John", UserProfile.SignUpReason.BUY, "Cape Town", "https://img", "0812815707", ProfileRoles.CUSTOMER)
        // No existing record for this phone — findByMobileNumber returns null (clean new signup)
        `when`(userProfileRepo.findByMobileNumber("+27812815707")).thenReturn(null)
        `when`(userProfileRepo.save(profile)).thenReturn(profile)
        profileService.create(profile)
        verify(userProfileRepo).save(profile)
    }

    /**
     * Regression guard for the createAmbassador() break introduced when commit 3340ec4
     * added an unconditional imageUrl check to validateUserProfileForCreate().
     *
     * Admin-initiated AMBASSADOR records are created with blank address (no home address
     * yet) and PENDING_PHOTO_URL as imageUrl (no selfie yet).  Both must be accepted by
     * profileService.create() — address is not validated at create time, and imageUrl is
     * non-blank (the placeholder satisfies the check).
     */
    @Test
    fun `create succeeds for ambassador shape — blank address and pending-photo placeholder imageUrl`() {
        val pendingPhotoUrl = AmbassadorAdminController.PENDING_PHOTO_URL
        val profile = UserProfile(
            "Sipho Dlamini",
            UserProfile.SignUpReason.DELIVERY_DRIVER,
            "",                   // blank address — intentional for admin-initiated records
            pendingPhotoUrl,      // placeholder, not blank — satisfies imageUrl check
            "0831234567",
            ProfileRoles.AMBASSADOR
        ).apply { profileApproved = true }
        `when`(userProfileRepo.findByMobileNumber("+27831234567")).thenReturn(null)
        `when`(userProfileRepo.save(profile)).thenReturn(profile)
        profileService.create(profile)
        verify(userProfileRepo).save(profile)
    }

    /**
     * Confirm the self-signup path (POST /user) still correctly rejects a blank imageUrl.
     * This must NOT regress — the ambassador fix must NOT weaken this guard.
     */
    @Test
    fun `create still rejects blank imageUrl for self-signup CUSTOMER profile`() {
        val profile = UserProfile("Jane", UserProfile.SignUpReason.BUY, "Johannesburg", "", "0821234567", ProfileRoles.CUSTOMER)
        val ex = assertThrows(ResponseStatusException::class.java) { profileService.create(profile) }
        assertEquals(HttpStatus.BAD_REQUEST, ex.statusCode)
        assertEquals("imageUrl is required", ex.reason)
        verify(userProfileRepo, never()).save(profile)
    }

    // -----------------------------------------------------------------------
    // create() — OTP placeholder completion logic (ONB-FIX)
    // -----------------------------------------------------------------------

    /**
     * Core regression guard for the fix described in the ONB-FIX commit.
     *
     * When a role=null placeholder exists for a phone number (created during WhatsApp OTP
     * verification), create() must succeed and must reuse the placeholder's id so the
     * UserProfile.id == Firebase UID invariant is preserved.
     */
    @Test
    fun `create succeeds when existing record is a role-null OTP placeholder — reuses placeholder id`() {
        val placeholderId = "firebase-uid-abc123"
        val placeholder = UserProfile(
            "Customer", UserProfile.SignUpReason.BUY, "", "", "+27892341670", null
        ).also { it.id = placeholderId }

        val incoming = UserProfile(
            "Sipho", UserProfile.SignUpReason.BUY, "Durban", "https://img/avatar.jpg",
            "+27892341670", ProfileRoles.CUSTOMER
        )

        `when`(userProfileRepo.findByMobileNumber("+27892341670")).thenReturn(placeholder)
        `when`(userProfileRepo.save(incoming)).thenReturn(incoming)

        profileService.create(incoming)

        // id must be the placeholder's id (= Firebase UID), NOT a freshly generated UUID
        assertEquals(placeholderId, incoming.id)
        verify(userProfileRepo).save(incoming)
    }

    /**
     * Genuine duplicate: phone already has a fully-registered profile (role != null).
     * create() must still reject with the existing error message and must not call save().
     */
    @Test
    fun `create rejects phone that already has a completed profile with non-null role`() {
        val completedProfile = UserProfile(
            "Existing User", UserProfile.SignUpReason.BUY, "Cape Town", "https://img",
            "+27892341670", ProfileRoles.CUSTOMER
        ).also { it.id = "existing-id" }

        val incoming = UserProfile(
            "New Attempt", UserProfile.SignUpReason.BUY, "Durban", "https://img/avatar.jpg",
            "+27892341670", ProfileRoles.CUSTOMER
        )

        `when`(userProfileRepo.findByMobileNumber("+27892341670")).thenReturn(completedProfile)

        val ex = assertThrows(Exception::class.java) { profileService.create(incoming) }
        assert(ex.message!!.contains("already exist")) {
            "Expected 'already exist' in: ${ex.message}"
        }
        verify(userProfileRepo, never()).save(incoming)
    }

    @Test
    fun `create rejects bank with missing accountId`() {
        val bank = Bank().apply { accountId = ""; name = "FNB"; branchCode = "250655"; phone = "0800"; type = BankAccType.CHEQUE }
        val profile = UserProfile("John", UserProfile.SignUpReason.BUY, "address", "https://img", "+27812815707", ProfileRoles.CUSTOMER)
        profile.bank = bank
        val ex = assertThrows(ResponseStatusException::class.java) { profileService.create(profile) }
        assertEquals(HttpStatus.BAD_REQUEST, ex.statusCode)
        assertEquals("Bank account ID is required", ex.reason)
    }

    @Test
    fun `create rejects bank with missing name`() {
        val bank = Bank().apply { accountId = "12345678"; name = ""; branchCode = "250655"; phone = "0800"; type = BankAccType.CHEQUE }
        val profile = UserProfile("John", UserProfile.SignUpReason.BUY, "address", "https://img", "+27812815707", ProfileRoles.CUSTOMER)
        profile.bank = bank
        val ex = assertThrows(ResponseStatusException::class.java) { profileService.create(profile) }
        assertEquals(HttpStatus.BAD_REQUEST, ex.statusCode)
        assertEquals("Bank name is required", ex.reason)
    }

    @Test
    fun `create rejects bank with missing branchCode`() {
        val bank = Bank().apply { accountId = "12345678"; name = "FNB"; branchCode = ""; phone = "0800"; type = BankAccType.CHEQUE }
        val profile = UserProfile("John", UserProfile.SignUpReason.BUY, "address", "https://img", "+27812815707", ProfileRoles.CUSTOMER)
        profile.bank = bank
        val ex = assertThrows(ResponseStatusException::class.java) { profileService.create(profile) }
        assertEquals(HttpStatus.BAD_REQUEST, ex.statusCode)
        assertEquals("Bank branch code is required", ex.reason)
    }

    @Test
    fun `create rejects bank with missing phone`() {
        val bank = Bank().apply { accountId = "12345678"; name = "FNB"; branchCode = "250655"; phone = ""; type = BankAccType.CHEQUE }
        val profile = UserProfile("John", UserProfile.SignUpReason.BUY, "address", "https://img", "+27812815707", ProfileRoles.CUSTOMER)
        profile.bank = bank
        val ex = assertThrows(ResponseStatusException::class.java) { profileService.create(profile) }
        assertEquals(HttpStatus.BAD_REQUEST, ex.statusCode)
        assertEquals("Bank phone is required", ex.reason)
    }

    @Test
    fun `create rejects bank with null type`() {
        val bank = Bank().apply { accountId = "12345678"; name = "FNB"; branchCode = "250655"; phone = "0800"; type = null }
        val profile = UserProfile("John", UserProfile.SignUpReason.BUY, "address", "https://img", "+27812815707", ProfileRoles.CUSTOMER)
        profile.bank = bank
        val ex = assertThrows(ResponseStatusException::class.java) { profileService.create(profile) }
        assertEquals(HttpStatus.BAD_REQUEST, ex.statusCode)
        assertEquals("Bank account type is required", ex.reason)
    }

    @Test
    fun `create rejects bank with wallet legacy type`() {
        val bank = Bank().apply { accountId = "12345678"; name = "FNB"; branchCode = "250655"; phone = "0800"; type = BankAccType.wallet }
        val profile = UserProfile("John", UserProfile.SignUpReason.BUY, "address", "https://img", "+27812815707", ProfileRoles.CUSTOMER)
        profile.bank = bank
        val ex = assertThrows(ResponseStatusException::class.java) { profileService.create(profile) }
        assertEquals(HttpStatus.BAD_REQUEST, ex.statusCode)
        assertEquals("Bank account type 'wallet' is not valid", ex.reason)
    }

    @Test
    fun `create rejects bank with string legacy type`() {
        val bank = Bank().apply { accountId = "12345678"; name = "FNB"; branchCode = "250655"; phone = "0800"; type = BankAccType.string }
        val profile = UserProfile("John", UserProfile.SignUpReason.BUY, "address", "https://img", "+27812815707", ProfileRoles.CUSTOMER)
        profile.bank = bank
        val ex = assertThrows(ResponseStatusException::class.java) { profileService.create(profile) }
        assertEquals(HttpStatus.BAD_REQUEST, ex.statusCode)
        assertEquals("Bank account type 'string' is not valid", ex.reason)
    }

    // -----------------------------------------------------------------------
    // update() — required-field guards (the empirically proven gap)
    // -----------------------------------------------------------------------

    private fun persistedProfile(id: String = "testId") = UserProfile(
        "John", UserProfile.SignUpReason.BUY, "Cape Town", "https://img", "+27812815707", ProfileRoles.CUSTOMER
    ).also { it.id = id }

    @Test
    fun `update rejects blank name — this is the proven empirical bug`() {
        val incoming = UserProfile("", UserProfile.SignUpReason.BUY, "address", "https://img", "+27812815707", ProfileRoles.CUSTOMER)
        val ex = assertThrows(ResponseStatusException::class.java) { profileService.update("testId", incoming) }
        assertEquals(HttpStatus.BAD_REQUEST, ex.statusCode)
        assertEquals("name is required", ex.reason)
        // Validation fires before any repo call
        verify(userProfileRepo, never()).findById("testId")
        verify(userProfileRepo, never()).save(incoming)
    }

    @Test
    fun `update rejects whitespace-only name`() {
        val incoming = UserProfile("   ", UserProfile.SignUpReason.BUY, "address", "https://img", "+27812815707", ProfileRoles.CUSTOMER)
        val ex = assertThrows(ResponseStatusException::class.java) { profileService.update("testId", incoming) }
        assertEquals(HttpStatus.BAD_REQUEST, ex.statusCode)
        assertEquals("name is required", ex.reason)
    }

    @Test
    fun `update allows null name — field not being changed`() {
        // null name means this PATCH is not changing the name field;
        // BeanUtils.copyProperties will set it to null but that is a separate
        // data integrity concern (the persisted record had a valid name).
        val incoming = UserProfile(null, UserProfile.SignUpReason.BUY, "address", "https://img", "+27812815707", ProfileRoles.CUSTOMER)
        val persisted = persistedProfile()
        `when`(userProfileRepo.findById("testId")).thenReturn(Optional.of(persisted))
        `when`(userProfileRepo.save(persisted)).thenReturn(persisted)
        profileService.update("testId", incoming)
        verify(userProfileRepo).save(persisted)
    }

    @Test
    fun `update rejects blank surname`() {
        val incoming = UserProfile("John", UserProfile.SignUpReason.BUY, "address", "https://img", "+27812815707", ProfileRoles.CUSTOMER)
        incoming.surname = ""
        val ex = assertThrows(ResponseStatusException::class.java) { profileService.update("testId", incoming) }
        assertEquals(HttpStatus.BAD_REQUEST, ex.statusCode)
        assertEquals("surname is required", ex.reason)
        verify(userProfileRepo, never()).findById("testId")
    }

    @Test
    fun `update allows null surname — not required if not provided`() {
        val incoming = UserProfile("John", UserProfile.SignUpReason.BUY, "address", "https://img", "+27812815707", ProfileRoles.CUSTOMER)
        incoming.surname = null
        val persisted = persistedProfile()
        `when`(userProfileRepo.findById("testId")).thenReturn(Optional.of(persisted))
        `when`(userProfileRepo.save(persisted)).thenReturn(persisted)
        profileService.update("testId", incoming)
        verify(userProfileRepo).save(persisted)
    }

    // ONB-EWALLET-01b REQ-01 / AC-01: blank emailAddress is normalised to null, not rejected.
    @Test
    fun `update normalises blank emailAddress to null and returns HTTP 200`() {
        val incoming = UserProfile("John", UserProfile.SignUpReason.BUY, "address", "https://img", "+27812815707", ProfileRoles.CUSTOMER)
        incoming.emailAddress = ""
        val persisted = persistedProfile()
        `when`(userProfileRepo.findById("testId")).thenReturn(Optional.of(persisted))
        `when`(userProfileRepo.save(persisted)).thenReturn(persisted)
        profileService.update("testId", incoming)
        // After normalization, emailAddress must be null — no exception, no 400
        verify(userProfileRepo).save(persisted)
        assertEquals(null, incoming.emailAddress)
    }

    @Test
    fun `update allows null emailAddress — not required if not provided`() {
        val incoming = UserProfile("John", UserProfile.SignUpReason.BUY, "address", "https://img", "+27812815707", ProfileRoles.CUSTOMER)
        incoming.emailAddress = null
        val persisted = persistedProfile()
        `when`(userProfileRepo.findById("testId")).thenReturn(Optional.of(persisted))
        `when`(userProfileRepo.save(persisted)).thenReturn(persisted)
        profileService.update("testId", incoming)
        verify(userProfileRepo).save(persisted)
    }

    @Test
    fun `update rejects blank address`() {
        val incoming = UserProfile("John", UserProfile.SignUpReason.BUY, "", "https://img", "+27812815707", ProfileRoles.CUSTOMER)
        val ex = assertThrows(ResponseStatusException::class.java) { profileService.update("testId", incoming) }
        assertEquals(HttpStatus.BAD_REQUEST, ex.statusCode)
        assertEquals("address is required", ex.reason)
        verify(userProfileRepo, never()).findById("testId")
    }

    @Test
    fun `update allows null address`() {
        val incoming = UserProfile("John", UserProfile.SignUpReason.BUY, null, "https://img", "+27812815707", ProfileRoles.CUSTOMER)
        val persisted = persistedProfile()
        `when`(userProfileRepo.findById("testId")).thenReturn(Optional.of(persisted))
        `when`(userProfileRepo.save(persisted)).thenReturn(persisted)
        profileService.update("testId", incoming)
        verify(userProfileRepo).save(persisted)
    }

    @Test
    fun `update rejects blank mobileNumber`() {
        val incoming = UserProfile("John", UserProfile.SignUpReason.BUY, "address", "https://img", "", ProfileRoles.CUSTOMER)
        val ex = assertThrows(ResponseStatusException::class.java) { profileService.update("testId", incoming) }
        assertEquals(HttpStatus.BAD_REQUEST, ex.statusCode)
        assertEquals("mobileNumber is required", ex.reason)
        verify(userProfileRepo, never()).findById("testId")
    }

    @Test
    fun `update rejects blank imageUrl`() {
        val incoming = UserProfile("John", UserProfile.SignUpReason.BUY, "address", "", "+27812815707", ProfileRoles.CUSTOMER)
        val ex = assertThrows(ResponseStatusException::class.java) { profileService.update("testId", incoming) }
        assertEquals(HttpStatus.BAD_REQUEST, ex.statusCode)
        assertEquals("imageUrl is required", ex.reason)
        verify(userProfileRepo, never()).findById("testId")
    }

    @Test
    fun `update allows null imageUrl — field not being changed`() {
        val incoming = UserProfile("John", UserProfile.SignUpReason.BUY, "address", null, "+27812815707", ProfileRoles.CUSTOMER)
        val persisted = persistedProfile()
        `when`(userProfileRepo.findById("testId")).thenReturn(Optional.of(persisted))
        `when`(userProfileRepo.save(persisted)).thenReturn(persisted)
        profileService.update("testId", incoming)
        verify(userProfileRepo).save(persisted)
    }

    @Test
    fun `update allows null bank — bank is optional`() {
        val incoming = UserProfile("John", UserProfile.SignUpReason.BUY, "Cape Town", "https://img", "+27812815707", ProfileRoles.CUSTOMER)
        incoming.bank = null
        val persisted = persistedProfile()
        `when`(userProfileRepo.findById("testId")).thenReturn(Optional.of(persisted))
        `when`(userProfileRepo.save(persisted)).thenReturn(persisted)
        profileService.update("testId", incoming)
        verify(userProfileRepo).save(persisted)
    }

    @Test
    fun `update rejects bank with missing accountId`() {
        val bank = Bank().apply { accountId = null; name = "FNB"; branchCode = "250655"; phone = "0800"; type = BankAccType.CHEQUE }
        val incoming = UserProfile("John", UserProfile.SignUpReason.BUY, "Cape Town", "https://img", "+27812815707", ProfileRoles.CUSTOMER)
        incoming.bank = bank
        val ex = assertThrows(ResponseStatusException::class.java) { profileService.update("testId", incoming) }
        assertEquals(HttpStatus.BAD_REQUEST, ex.statusCode)
        assertEquals("Bank account ID is required", ex.reason)
    }

    @Test
    fun `update rejects bank with missing bank name`() {
        val bank = Bank().apply { accountId = "12345678"; name = null; branchCode = "250655"; phone = "0800"; type = BankAccType.CHEQUE }
        val incoming = UserProfile("John", UserProfile.SignUpReason.BUY, "Cape Town", "https://img", "+27812815707", ProfileRoles.CUSTOMER)
        incoming.bank = bank
        val ex = assertThrows(ResponseStatusException::class.java) { profileService.update("testId", incoming) }
        assertEquals(HttpStatus.BAD_REQUEST, ex.statusCode)
        assertEquals("Bank name is required", ex.reason)
    }

    @Test
    fun `update rejects bank with missing branchCode`() {
        val bank = Bank().apply { accountId = "12345678"; name = "FNB"; branchCode = null; phone = "0800"; type = BankAccType.CHEQUE }
        val incoming = UserProfile("John", UserProfile.SignUpReason.BUY, "Cape Town", "https://img", "+27812815707", ProfileRoles.CUSTOMER)
        incoming.bank = bank
        val ex = assertThrows(ResponseStatusException::class.java) { profileService.update("testId", incoming) }
        assertEquals(HttpStatus.BAD_REQUEST, ex.statusCode)
        assertEquals("Bank branch code is required", ex.reason)
    }

    @Test
    fun `update rejects bank with missing phone`() {
        val bank = Bank().apply { accountId = "12345678"; name = "FNB"; branchCode = "250655"; phone = null; type = BankAccType.CHEQUE }
        val incoming = UserProfile("John", UserProfile.SignUpReason.BUY, "Cape Town", "https://img", "+27812815707", ProfileRoles.CUSTOMER)
        incoming.bank = bank
        val ex = assertThrows(ResponseStatusException::class.java) { profileService.update("testId", incoming) }
        assertEquals(HttpStatus.BAD_REQUEST, ex.statusCode)
        assertEquals("Bank phone is required", ex.reason)
    }

    @Test
    fun `update rejects bank with null type`() {
        val bank = Bank().apply { accountId = "12345678"; name = "FNB"; branchCode = "250655"; phone = "0800"; type = null }
        val incoming = UserProfile("John", UserProfile.SignUpReason.BUY, "Cape Town", "https://img", "+27812815707", ProfileRoles.CUSTOMER)
        incoming.bank = bank
        val ex = assertThrows(ResponseStatusException::class.java) { profileService.update("testId", incoming) }
        assertEquals(HttpStatus.BAD_REQUEST, ex.statusCode)
        assertEquals("Bank account type is required", ex.reason)
    }

    @Test
    fun `update rejects bank with wallet legacy type`() {
        val bank = Bank().apply { accountId = "12345678"; name = "FNB"; branchCode = "250655"; phone = "0800"; type = BankAccType.wallet }
        val incoming = UserProfile("John", UserProfile.SignUpReason.BUY, "Cape Town", "https://img", "+27812815707", ProfileRoles.CUSTOMER)
        incoming.bank = bank
        val ex = assertThrows(ResponseStatusException::class.java) { profileService.update("testId", incoming) }
        assertEquals(HttpStatus.BAD_REQUEST, ex.statusCode)
        assertEquals("Bank account type 'wallet' is not valid", ex.reason)
    }

    @Test
    fun `update with complete valid profile succeeds`() {
        val bank = Bank().apply { accountId = "12345678"; name = "FNB"; branchCode = "250655"; phone = "0800"; type = BankAccType.CHEQUE }
        val incoming = UserProfile("John", UserProfile.SignUpReason.BUY, "Cape Town", "https://img", "+27812815707", ProfileRoles.CUSTOMER)
        incoming.surname = "Doe"
        incoming.emailAddress = "john@example.com"
        incoming.bank = bank
        val persisted = persistedProfile()
        `when`(userProfileRepo.findById("testId")).thenReturn(Optional.of(persisted))
        `when`(userProfileRepo.save(persisted)).thenReturn(persisted)
        profileService.update("testId", incoming)
        verify(userProfileRepo).save(persisted)
    }

    // -----------------------------------------------------------------------
    // EWALLET — create() bank validation
    // -----------------------------------------------------------------------

    @Test
    fun `create accepts EWALLET bank with valid 10-digit accountId`() {
        // ONB-EWALLET-01b REQ-06 / AC-15: valid 10-digit local accepted and stored unchanged.
        val bank = Bank().apply { phone = "0812815707"; type = BankAccType.EWALLET; accountId = "0812815707" }
        val profile = UserProfile("John", UserProfile.SignUpReason.BUY, "address", "https://img", "+27812815707", ProfileRoles.CUSTOMER)
        profile.bank = bank
        // fomatMobileNumber normalizes "+27812815707" → last9="812815707" → "+27812815707"
        `when`(userProfileRepo.findByMobileNumber("+27812815707")).thenReturn(null)
        `when`(userProfileRepo.save(profile)).thenReturn(profile)
        profileService.create(profile)
        verify(userProfileRepo).save(profile)
        assertEquals("0812815707", bank.accountId)
    }

    @Test
    fun `create rejects EWALLET bank missing phone`() {
        val bank = Bank().apply { phone = null; type = BankAccType.EWALLET }
        val profile = UserProfile("John", UserProfile.SignUpReason.BUY, "address", "https://img", "+27812815707", ProfileRoles.CUSTOMER)
        profile.bank = bank
        val ex = assertThrows(ResponseStatusException::class.java) { profileService.create(profile) }
        assertEquals(HttpStatus.BAD_REQUEST, ex.statusCode)
        assertEquals("Bank phone is required", ex.reason)
    }

    @Test
    fun `create still rejects CHEQUE bank missing accountId — regression guard`() {
        val bank = Bank().apply { accountId = null; name = "FNB"; branchCode = "250655"; phone = "0800"; type = BankAccType.CHEQUE }
        val profile = UserProfile("John", UserProfile.SignUpReason.BUY, "address", "https://img", "+27812815707", ProfileRoles.CUSTOMER)
        profile.bank = bank
        val ex = assertThrows(ResponseStatusException::class.java) { profileService.create(profile) }
        assertEquals(HttpStatus.BAD_REQUEST, ex.statusCode)
        assertEquals("Bank account ID is required", ex.reason)
    }

    @Test
    fun `create still rejects CHEQUE bank missing name — regression guard`() {
        val bank = Bank().apply { accountId = "12345678"; name = null; branchCode = "250655"; phone = "0800"; type = BankAccType.CHEQUE }
        val profile = UserProfile("John", UserProfile.SignUpReason.BUY, "address", "https://img", "+27812815707", ProfileRoles.CUSTOMER)
        profile.bank = bank
        val ex = assertThrows(ResponseStatusException::class.java) { profileService.create(profile) }
        assertEquals(HttpStatus.BAD_REQUEST, ex.statusCode)
        assertEquals("Bank name is required", ex.reason)
    }

    @Test
    fun `create still rejects CHEQUE bank missing branchCode — regression guard`() {
        val bank = Bank().apply { accountId = "12345678"; name = "FNB"; branchCode = null; phone = "0800"; type = BankAccType.CHEQUE }
        val profile = UserProfile("John", UserProfile.SignUpReason.BUY, "address", "https://img", "+27812815707", ProfileRoles.CUSTOMER)
        profile.bank = bank
        val ex = assertThrows(ResponseStatusException::class.java) { profileService.create(profile) }
        assertEquals(HttpStatus.BAD_REQUEST, ex.statusCode)
        assertEquals("Bank branch code is required", ex.reason)
    }

    // -----------------------------------------------------------------------
    // EWALLET — update() bank validation
    // -----------------------------------------------------------------------

    @Test
    fun `update accepts EWALLET bank with valid 10-digit accountId`() {
        // ONB-EWALLET-01b REQ-06 / AC-15: valid 10-digit local accepted and stored unchanged.
        val bank = Bank().apply { phone = "0812815707"; type = BankAccType.EWALLET; accountId = "0812815707" }
        val incoming = UserProfile("John", UserProfile.SignUpReason.BUY, "Cape Town", "https://img", "+27812815707", ProfileRoles.CUSTOMER)
        incoming.bank = bank
        val persisted = persistedProfile()
        `when`(userProfileRepo.findById("testId")).thenReturn(Optional.of(persisted))
        `when`(userProfileRepo.save(persisted)).thenReturn(persisted)
        profileService.update("testId", incoming)
        verify(userProfileRepo).save(persisted)
        assertEquals("0812815707", bank.accountId)
    }

    @Test
    fun `update rejects EWALLET bank missing phone`() {
        // Phone check fires in Phase 2 (bank validation), after the persisted profile is loaded.
        // findById is therefore called — the never().findById assertion was removed when
        // update() was reworked to two-phase for Option A (CEO decision 2026-12-13).
        val bank = Bank().apply { phone = ""; type = BankAccType.EWALLET }
        val incoming = UserProfile("John", UserProfile.SignUpReason.BUY, "Cape Town", "https://img", "+27812815707", ProfileRoles.CUSTOMER)
        incoming.bank = bank
        val ex = assertThrows(ResponseStatusException::class.java) { profileService.update("testId", incoming) }
        assertEquals(HttpStatus.BAD_REQUEST, ex.statusCode)
        assertEquals("Bank phone is required", ex.reason)
    }

    @Test
    fun `update still rejects CHEQUE bank missing accountId — regression guard`() {
        val bank = Bank().apply { accountId = null; name = "FNB"; branchCode = "250655"; phone = "0800"; type = BankAccType.CHEQUE }
        val incoming = UserProfile("John", UserProfile.SignUpReason.BUY, "Cape Town", "https://img", "+27812815707", ProfileRoles.CUSTOMER)
        incoming.bank = bank
        val ex = assertThrows(ResponseStatusException::class.java) { profileService.update("testId", incoming) }
        assertEquals(HttpStatus.BAD_REQUEST, ex.statusCode)
        assertEquals("Bank account ID is required", ex.reason)
    }

    // -----------------------------------------------------------------------
    // ONB-EWALLET-01b REQ-01: create() email normalization
    // -----------------------------------------------------------------------

    @Test
    fun `create normalises blank emailAddress to null — AC-02`() {
        // ONB-EWALLET-01b REQ-01 / AC-02: blank email on create → stored as null, not rejected.
        val profile = UserProfile("John", UserProfile.SignUpReason.BUY, "address", "https://img", "+27812815707", ProfileRoles.CUSTOMER)
        profile.emailAddress = ""
        `when`(userProfileRepo.findByMobileNumber("+27812815707")).thenReturn(null)
        `when`(userProfileRepo.save(profile)).thenReturn(profile)
        profileService.create(profile)
        verify(userProfileRepo).save(profile)
        assertEquals(null, profile.emailAddress)
    }

    @Test
    fun `create stores valid emailAddress unchanged — AC-03`() {
        // ONB-EWALLET-01b REQ-01 / AC-03: valid email on create → stored as-is.
        val profile = UserProfile("John", UserProfile.SignUpReason.BUY, "address", "https://img", "+27812815707", ProfileRoles.CUSTOMER)
        profile.emailAddress = "john@example.com"
        `when`(userProfileRepo.findByMobileNumber("+27812815707")).thenReturn(null)
        `when`(userProfileRepo.save(profile)).thenReturn(profile)
        profileService.create(profile)
        verify(userProfileRepo).save(profile)
        assertEquals("john@example.com", profile.emailAddress)
    }

    @Test
    fun `create stores null emailAddress unchanged — AC-02 null variant`() {
        // ONB-EWALLET-01b REQ-01: null email on create → remains null, not rejected.
        val profile = UserProfile("John", UserProfile.SignUpReason.BUY, "address", "https://img", "+27812815707", ProfileRoles.CUSTOMER)
        profile.emailAddress = null
        `when`(userProfileRepo.findByMobileNumber("+27812815707")).thenReturn(null)
        `when`(userProfileRepo.save(profile)).thenReturn(profile)
        profileService.create(profile)
        verify(userProfileRepo).save(profile)
        assertEquals(null, profile.emailAddress)
    }

    @Test
    fun `update stores valid emailAddress unchanged — AC-03`() {
        // ONB-EWALLET-01b REQ-01 / AC-03: valid email on update → stored as-is.
        val incoming = UserProfile("John", UserProfile.SignUpReason.BUY, "Cape Town", "https://img", "+27812815707", ProfileRoles.CUSTOMER)
        incoming.emailAddress = "john@example.com"
        val persisted = persistedProfile()
        `when`(userProfileRepo.findById("testId")).thenReturn(Optional.of(persisted))
        `when`(userProfileRepo.save(persisted)).thenReturn(persisted)
        profileService.update("testId", incoming)
        verify(userProfileRepo).save(persisted)
        assertEquals("john@example.com", incoming.emailAddress)
    }

    // -----------------------------------------------------------------------
    // ONB-EWALLET-01b REQ-06: EWALLET accountId SA mobile number validation
    // -----------------------------------------------------------------------

    @Test
    fun `update accepts EWALLET bank with plus27 prefix — normalises to 0XXXXXXXXX — AC-16`() {
        // ONB-EWALLET-01b REQ-06 / AC-16: +27XXXXXXXXX accepted and normalised to 0XXXXXXXXX.
        val bank = Bank().apply { phone = "0812815707"; type = BankAccType.EWALLET; accountId = "+27812815707" }
        val incoming = UserProfile("John", UserProfile.SignUpReason.BUY, "Cape Town", "https://img", "+27812815707", ProfileRoles.CUSTOMER)
        incoming.bank = bank
        val persisted = persistedProfile()
        `when`(userProfileRepo.findById("testId")).thenReturn(Optional.of(persisted))
        `when`(userProfileRepo.save(persisted)).thenReturn(persisted)
        profileService.update("testId", incoming)
        verify(userProfileRepo).save(persisted)
        assertEquals("0812815707", bank.accountId)
    }

    @Test
    fun `update accepts EWALLET bank with 27 prefix — normalises to 0XXXXXXXXX — AC-17`() {
        // ONB-EWALLET-01b REQ-06 / AC-17: 27XXXXXXXXX accepted and normalised to 0XXXXXXXXX.
        val bank = Bank().apply { phone = "0812815707"; type = BankAccType.EWALLET; accountId = "27812815707" }
        val incoming = UserProfile("John", UserProfile.SignUpReason.BUY, "Cape Town", "https://img", "+27812815707", ProfileRoles.CUSTOMER)
        incoming.bank = bank
        val persisted = persistedProfile()
        `when`(userProfileRepo.findById("testId")).thenReturn(Optional.of(persisted))
        `when`(userProfileRepo.save(persisted)).thenReturn(persisted)
        profileService.update("testId", incoming)
        verify(userProfileRepo).save(persisted)
        assertEquals("0812815707", bank.accountId)
    }

    @Test
    fun `update rejects EWALLET bank with landline prefix — AC-18`() {
        // ONB-EWALLET-01b REQ-06 / AC-18: landline number (011XXXXXXX) rejected with 400.
        val bank = Bank().apply { phone = "0812815707"; type = BankAccType.EWALLET; accountId = "0112815707" }
        val incoming = UserProfile("John", UserProfile.SignUpReason.BUY, "Cape Town", "https://img", "+27812815707", ProfileRoles.CUSTOMER)
        incoming.bank = bank
        val ex = assertThrows(ResponseStatusException::class.java) { profileService.update("testId", incoming) }
        assertEquals(HttpStatus.BAD_REQUEST, ex.statusCode)
        assertEquals("eWallet number must be a valid South African mobile number", ex.reason)
    }

    @Test
    fun `update accepts EWALLET bank with blank accountId — Option A Rule 1`() {
        // ONB-EWALLET-01b REQ-06 / CEO decision 2026-12-13 Option A:
        // Blank accountId → ACCEPT; leave accountId as sent; no normalisation.
        // Covers furniture-delivery-app user-profile.component.ts which sends accountId = "" for EWALLET.
        val bank = Bank().apply { phone = "0812815707"; type = BankAccType.EWALLET; accountId = "" }
        val incoming = UserProfile("John", UserProfile.SignUpReason.BUY, "Cape Town", "https://img", "+27812815707", ProfileRoles.CUSTOMER)
        incoming.bank = bank
        val persisted = persistedProfile()
        `when`(userProfileRepo.findById("testId")).thenReturn(Optional.of(persisted))
        `when`(userProfileRepo.save(persisted)).thenReturn(persisted)
        profileService.update("testId", incoming)
        verify(userProfileRepo).save(persisted)
        assertEquals("", bank.accountId)   // left as-is, not normalised
    }

    @Test
    fun `update accepts EWALLET bank with null accountId — Option A Rule 1`() {
        // ONB-EWALLET-01b REQ-06 / CEO decision 2026-12-13 Option A:
        // Null accountId → ACCEPT; leave accountId as sent; no normalisation.
        // Covers ijudi Flutter register-view-model.dart which creates Bank(accountId = null).
        val bank = Bank().apply { phone = "0812815707"; type = BankAccType.EWALLET; accountId = null }
        val incoming = UserProfile("John", UserProfile.SignUpReason.BUY, "Cape Town", "https://img", "+27812815707", ProfileRoles.CUSTOMER)
        incoming.bank = bank
        val persisted = persistedProfile()
        `when`(userProfileRepo.findById("testId")).thenReturn(Optional.of(persisted))
        `when`(userProfileRepo.save(persisted)).thenReturn(persisted)
        profileService.update("testId", incoming)
        verify(userProfileRepo).save(persisted)
        assertEquals(null, bank.accountId)   // left as-is, not normalised
    }

    @Test
    fun `update accepts EWALLET accountId with spaces stripped — AC-15 variant`() {
        // ONB-EWALLET-01b REQ-06: spaces in accountId are stripped before validation and normalisation.
        val bank = Bank().apply { phone = "0812815707"; type = BankAccType.EWALLET; accountId = "081 281 5707" }
        val incoming = UserProfile("John", UserProfile.SignUpReason.BUY, "Cape Town", "https://img", "+27812815707", ProfileRoles.CUSTOMER)
        incoming.bank = bank
        val persisted = persistedProfile()
        `when`(userProfileRepo.findById("testId")).thenReturn(Optional.of(persisted))
        `when`(userProfileRepo.save(persisted)).thenReturn(persisted)
        profileService.update("testId", incoming)
        verify(userProfileRepo).save(persisted)
        assertEquals("0812815707", bank.accountId)
    }

    @Test
    fun `create accepts EWALLET bank with blank accountId — Option A Rule 1`() {
        // ONB-EWALLET-01b REQ-06 / CEO decision 2026-12-13 Option A:
        // Blank accountId on create → ACCEPT; leave accountId as sent; no normalisation.
        val bank = Bank().apply { phone = "0812815707"; type = BankAccType.EWALLET; accountId = "" }
        val profile = UserProfile("John", UserProfile.SignUpReason.BUY, "address", "https://img", "+27812815707", ProfileRoles.CUSTOMER)
        profile.bank = bank
        `when`(userProfileRepo.findByMobileNumber("+27812815707")).thenReturn(null)
        `when`(userProfileRepo.save(profile)).thenReturn(profile)
        profileService.create(profile)
        verify(userProfileRepo).save(profile)
        assertEquals("", bank.accountId)   // left as-is
    }

    @Test
    fun `create accepts EWALLET bank with plus27 prefix — normalises to 0XXXXXXXXX — AC-16 create variant`() {
        // ONB-EWALLET-01b REQ-06 / AC-16: +27XXXXXXXXX on create normalised to 0XXXXXXXXX.
        val bank = Bank().apply { phone = "0812815707"; type = BankAccType.EWALLET; accountId = "+27812815707" }
        val profile = UserProfile("John", UserProfile.SignUpReason.BUY, "address", "https://img", "+27812815707", ProfileRoles.CUSTOMER)
        profile.bank = bank
        `when`(userProfileRepo.findByMobileNumber("+27812815707")).thenReturn(null)
        `when`(userProfileRepo.save(profile)).thenReturn(profile)
        profileService.create(profile)
        verify(userProfileRepo).save(profile)
        assertEquals("0812815707", bank.accountId)
    }

    // -----------------------------------------------------------------------
    // ONB-EWALLET-01b REQ-06 Option A: additional create() tests
    // -----------------------------------------------------------------------

    @Test
    fun `create accepts EWALLET bank with whitespace-only accountId — Option A Rule 1`() {
        // CEO decision 2026-12-13 Option A: whitespace-only → digits-only is "" → ACCEPT.
        val bank = Bank().apply { phone = "0812815707"; type = BankAccType.EWALLET; accountId = "   " }
        val profile = UserProfile("John", UserProfile.SignUpReason.BUY, "address", "https://img", "+27812815707", ProfileRoles.CUSTOMER)
        profile.bank = bank
        `when`(userProfileRepo.findByMobileNumber("+27812815707")).thenReturn(null)
        `when`(userProfileRepo.save(profile)).thenReturn(profile)
        profileService.create(profile)
        verify(userProfileRepo).save(profile)
        assertEquals("   ", bank.accountId)   // left as-is
    }

    @Test
    fun `create accepts EWALLET bank with dash-space placeholder — Option A Rule 1`() {
        // CEO decision 2026-12-13 Option A: "- - -" (Flutter profile-view.dart placeholder
        // deserialised from null by profile.g.dart:12) → digits-only is "" → ACCEPT.
        val bank = Bank().apply { phone = "0812815707"; type = BankAccType.EWALLET; accountId = "- - -" }
        val profile = UserProfile("John", UserProfile.SignUpReason.BUY, "address", "https://img", "+27812815707", ProfileRoles.CUSTOMER)
        profile.bank = bank
        `when`(userProfileRepo.findByMobileNumber("+27812815707")).thenReturn(null)
        `when`(userProfileRepo.save(profile)).thenReturn(profile)
        profileService.create(profile)
        verify(userProfileRepo).save(profile)
        assertEquals("- - -", bank.accountId)   // left as-is
    }

    @Test
    fun `create accepts EWALLET bank with null accountId — Option A Rule 1`() {
        // CEO decision 2026-12-13 Option A: null → ACCEPT; left as-is.
        // Covers ijudi Flutter register-view-model.dart (Bank(accountId = null)).
        val bank = Bank().apply { phone = "0812815707"; type = BankAccType.EWALLET; accountId = null }
        val profile = UserProfile("John", UserProfile.SignUpReason.BUY, "address", "https://img", "+27812815707", ProfileRoles.CUSTOMER)
        profile.bank = bank
        `when`(userProfileRepo.findByMobileNumber("+27812815707")).thenReturn(null)
        `when`(userProfileRepo.save(profile)).thenReturn(profile)
        profileService.create(profile)
        verify(userProfileRepo).save(profile)
        assertEquals(null, bank.accountId)   // left as-is
    }

    @Test
    fun `create rejects EWALLET bank with new invalid accountId — landline — Option A Rule 3`() {
        // CEO decision 2026-12-13 Option A Rule 3: non-blank new value → validate.
        // Landline prefix 011 → 400.
        val bank = Bank().apply { phone = "0812815707"; type = BankAccType.EWALLET; accountId = "0112815707" }
        val profile = UserProfile("John", UserProfile.SignUpReason.BUY, "address", "https://img", "+27812815707", ProfileRoles.CUSTOMER)
        profile.bank = bank
        val ex = assertThrows(ResponseStatusException::class.java) { profileService.create(profile) }
        assertEquals(HttpStatus.BAD_REQUEST, ex.statusCode)
        assertEquals("eWallet number must be a valid South African mobile number", ex.reason)
    }

    // -----------------------------------------------------------------------
    // ONB-EWALLET-01b REQ-06 Option A: additional update() tests
    // -----------------------------------------------------------------------

    @Test
    fun `update accepts EWALLET bank with dash-space placeholder — Option A Rule 1`() {
        // CEO decision 2026-12-13 Option A: "- - -" placeholder → digits-only "" → ACCEPT.
        // NOTE-01: Flutter profile-view.dart re-sends "- - -" when accountId is null on the profile.
        val bank = Bank().apply { phone = "0812815707"; type = BankAccType.EWALLET; accountId = "- - -" }
        val incoming = UserProfile("John", UserProfile.SignUpReason.BUY, "Cape Town", "https://img", "+27812815707", ProfileRoles.CUSTOMER)
        incoming.bank = bank
        val persisted = persistedProfile()
        `when`(userProfileRepo.findById("testId")).thenReturn(Optional.of(persisted))
        `when`(userProfileRepo.save(persisted)).thenReturn(persisted)
        profileService.update("testId", incoming)
        verify(userProfileRepo).save(persisted)
        assertEquals("- - -", bank.accountId)   // left as-is
    }

    @Test
    fun `update accepts unchanged invalid EWALLET accountId on persisted profile — Option A Rule 2`() {
        // CEO decision 2026-12-13 Option A Rule 2: unchanged from persisted → ACCEPT without
        // format validation. This covers profiles that were stored with invalid accountIds before
        // Option A was deployed; unrelated updates (T&C acceptance, role changes, ICA) must not
        // be blocked by pre-existing invalid data.
        val invalidAccountId = "0112815707"   // landline prefix — would be rejected if NEW
        val bankIncoming = Bank().apply { phone = "0812815707"; type = BankAccType.EWALLET; accountId = invalidAccountId }
        val incoming = UserProfile("John", UserProfile.SignUpReason.BUY, "Cape Town", "https://img", "+27812815707", ProfileRoles.CUSTOMER)
        incoming.bank = bankIncoming
        val persistedProfile = persistedProfile().also {
            it.bank = Bank().apply { phone = "0812815707"; type = BankAccType.EWALLET; accountId = invalidAccountId }
        }
        `when`(userProfileRepo.findById("testId")).thenReturn(Optional.of(persistedProfile))
        `when`(userProfileRepo.save(persistedProfile)).thenReturn(persistedProfile)
        profileService.update("testId", incoming)   // must not throw 400
        verify(userProfileRepo).save(persistedProfile)
    }

    @Test
    fun `update accepts EWALLET bank on manager-approval path — bank copied from persisted — Option A Rule 2`() {
        // CEO decision 2026-12-13 Option A Rule 2: manager-approval path in the outer
        // update(profileId, profile, callerId, authorities) copies persisted.bank into
        // profile.bank (line ~287). The inner update() receives the same value as persisted,
        // so rawDigits == persistedDigits → ACCEPT regardless of whether the accountId is valid.
        val persistedAccountId = "- - -"   // invalid but already on file
        val bankIncoming = Bank().apply { phone = "0812815707"; type = BankAccType.EWALLET; accountId = persistedAccountId }
        val incoming = UserProfile("John", UserProfile.SignUpReason.BUY, "Cape Town", "https://img", "+27812815707", ProfileRoles.CUSTOMER)
        incoming.bank = bankIncoming
        val persistedProfile = persistedProfile().also {
            it.bank = Bank().apply { phone = "0812815707"; type = BankAccType.EWALLET; accountId = persistedAccountId }
        }
        `when`(userProfileRepo.findById("testId")).thenReturn(Optional.of(persistedProfile))
        `when`(userProfileRepo.save(persistedProfile)).thenReturn(persistedProfile)
        profileService.update("testId", incoming)   // must not throw
        verify(userProfileRepo).save(persistedProfile)
    }

    @Test
    fun `update accepts EWALLET bank when changed from blank to valid — Option A Rule 3`() {
        // CEO decision 2026-12-13 Option A Rule 3: non-blank and new/changed → validate.
        // Persisted has blank accountId (accepted under Rule 1 when originally saved).
        // User now supplies a valid mobile number → Rule 3 validates and normalises.
        val bankIncoming = Bank().apply { phone = "0812815707"; type = BankAccType.EWALLET; accountId = "0812815707" }
        val incoming = UserProfile("John", UserProfile.SignUpReason.BUY, "Cape Town", "https://img", "+27812815707", ProfileRoles.CUSTOMER)
        incoming.bank = bankIncoming
        val persistedProfile = persistedProfile().also {
            it.bank = Bank().apply { phone = "0812815707"; type = BankAccType.EWALLET; accountId = "" }
        }
        `when`(userProfileRepo.findById("testId")).thenReturn(Optional.of(persistedProfile))
        `when`(userProfileRepo.save(persistedProfile)).thenReturn(persistedProfile)
        profileService.update("testId", incoming)
        verify(userProfileRepo).save(persistedProfile)
        assertEquals("0812815707", bankIncoming.accountId)   // normalised (unchanged from input here)
    }

    @Test
    fun `update rejects EWALLET bank with new invalid accountId — landline — Option A Rule 3`() {
        // CEO decision 2026-12-13 Option A Rule 3: new non-blank value must be a valid SA mobile.
        // Incoming has a landline (0112815707), persisted had blank accountId → it's a NEW value.
        val bankIncoming = Bank().apply { phone = "0812815707"; type = BankAccType.EWALLET; accountId = "0112815707" }
        val incoming = UserProfile("John", UserProfile.SignUpReason.BUY, "Cape Town", "https://img", "+27812815707", ProfileRoles.CUSTOMER)
        incoming.bank = bankIncoming
        val persistedProfile = persistedProfile().also {
            it.bank = Bank().apply { phone = "0812815707"; type = BankAccType.EWALLET; accountId = "" }
        }
        `when`(userProfileRepo.findById("testId")).thenReturn(Optional.of(persistedProfile))
        val ex = assertThrows(ResponseStatusException::class.java) { profileService.update("testId", incoming) }
        assertEquals(HttpStatus.BAD_REQUEST, ex.statusCode)
        assertEquals("eWallet number must be a valid South African mobile number", ex.reason)
    }

    @Test
    fun `update accepts EWALLET bank when changed from valid to another valid — Option A Rule 3`() {
        // CEO decision 2026-12-13 Option A Rule 3: new valid value replaces old valid value.
        // Persisted: 0821234567 → Incoming: +27831234567 → normalised 0831234567.
        val bankIncoming = Bank().apply { phone = "0831234567"; type = BankAccType.EWALLET; accountId = "+27831234567" }
        val incoming = UserProfile("John", UserProfile.SignUpReason.BUY, "Cape Town", "https://img", "+27812815707", ProfileRoles.CUSTOMER)
        incoming.bank = bankIncoming
        val persistedProfile = persistedProfile().also {
            it.bank = Bank().apply { phone = "0821234567"; type = BankAccType.EWALLET; accountId = "0821234567" }
        }
        `when`(userProfileRepo.findById("testId")).thenReturn(Optional.of(persistedProfile))
        `when`(userProfileRepo.save(persistedProfile)).thenReturn(persistedProfile)
        profileService.update("testId", incoming)
        verify(userProfileRepo).save(persistedProfile)
        assertEquals("0831234567", bankIncoming.accountId)   // normalised from +27831234567
    }
}
