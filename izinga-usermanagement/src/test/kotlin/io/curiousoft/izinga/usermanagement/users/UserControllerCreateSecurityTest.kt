package io.curiousoft.izinga.usermanagement.users

import io.curiousoft.izinga.commons.model.ProfileRoles
import io.curiousoft.izinga.commons.model.UserProfile
import io.curiousoft.izinga.commons.repo.UserProfileRepo
import io.curiousoft.izinga.qrcodegenerator.tips.QRCodeService
import io.curiousoft.izinga.recon.payout.repo.AmbassadorPayoutRepository
import io.curiousoft.izinga.usermanagement.referral.ReferralCodeService
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.InjectMocks
import org.mockito.Mock
import org.mockito.Mockito.doReturn
import org.mockito.junit.jupiter.MockitoExtension
import java.util.*

/**
 * F4-1 fix: verifies that UserController.create() strips privileged and server-managed
 * fields from the request body before delegating to the service layer.
 *
 * POST /user is intentionally public (self-registration). These tests ensure that
 * an anonymous caller cannot self-assign a privileged role or pre-approve their own profile
 * by crafting a malicious request body.
 *
 * Test design note: the controller mutates the profile object in-place before calling the service.
 * We use doReturn().when().create(profile, null) with the EXACT same profile reference to stub the
 * service call. After controller.create() returns, we inspect the same profile object directly —
 * this avoids Kotlin+Mockito ArgumentCaptor NPE issues (captor.capture() returns null for non-null
 * Kotlin types). This pattern is safe because the controller passes the profile by reference.
 */
@ExtendWith(MockitoExtension::class)
class UserControllerCreateSecurityTest {

    @Mock lateinit var profileService: UserProfileService
    @Mock lateinit var userProfileRepo: UserProfileRepo
    @Mock lateinit var qrCodeService: QRCodeService
    @Mock lateinit var ambassadorPayoutRepo: AmbassadorPayoutRepository
    @Mock lateinit var referralCodeService: ReferralCodeService

    @InjectMocks
    lateinit var controller: UserController

    // ---- helper ----

    private fun makeProfile(
        role: ProfileRoles? = ProfileRoles.CUSTOMER,
        profileApproved: Boolean = false,
        icaAccepted: Boolean? = null,
        icaAcceptedDate: Date? = null,
        icaVersion: String? = null
    ): UserProfile {
        val p = UserProfile(
            "Test User",
            UserProfile.SignUpReason.BUY,
            "123 Street",
            "https://img.example.com/photo.jpg",
            "+27731234567",
            role
        )
        p.profileApproved = profileApproved
        p.icaAccepted = icaAccepted
        p.icaAcceptedDate = icaAcceptedDate
        p.icaVersion = icaVersion
        return p
    }

    /**
     * Stubs profileService.create(profile, null) so the controller does not NPE on `created.id`.
     *
     * Kotlin+Mockito compatibility note: `create()` returns non-nullable UserProfile.
     * When Mockito's doReturn().when() records the stub, the proxy call returns null as a
     * placeholder which Kotlin's null-safety check then rejects with NPE.
     * Mockito DOES register the stub before the return-value check fires, so runCatching()
     * swallows the NPE while leaving the stub intact.  This is the standard pure-Kotlin+Mockito
     * workaround when mockito-kotlin is not in the module's dependencies.
     */
    private fun stubCreate(request: UserProfile): UserProfile {
        val stub = makeProfile()
        @Suppress("UNCHECKED_CAST")
        runCatching { doReturn(stub).`when`(profileService).create(request, null as String?) }
        return stub
    }

    // ---- ROLE stripping tests ----

    @Test
    fun `ADMIN role in request body is downgraded to CUSTOMER`() {
        val request = makeProfile(role = ProfileRoles.ADMIN)
        stubCreate(request)
        controller.create(request, null)
        assertEquals(ProfileRoles.CUSTOMER, request.role,
            "ADMIN role must be stripped to CUSTOMER on anonymous create")
    }

    @Test
    fun `STORE_ADMIN role in request body is downgraded to CUSTOMER`() {
        val request = makeProfile(role = ProfileRoles.STORE_ADMIN)
        stubCreate(request)
        controller.create(request, null)
        assertEquals(ProfileRoles.CUSTOMER, request.role,
            "STORE_ADMIN role must be stripped to CUSTOMER on anonymous create")
    }

    @Test
    fun `MESSENGER_ADMIN role in request body is downgraded to CUSTOMER`() {
        val request = makeProfile(role = ProfileRoles.MESSENGER_ADMIN)
        stubCreate(request)
        controller.create(request, null)
        assertEquals(ProfileRoles.CUSTOMER, request.role,
            "MESSENGER_ADMIN role must be stripped to CUSTOMER on anonymous create")
    }

    @Test
    fun `CUSTOMER role in request body is preserved`() {
        val request = makeProfile(role = ProfileRoles.CUSTOMER)
        stubCreate(request)
        controller.create(request, null)
        assertEquals(ProfileRoles.CUSTOMER, request.role,
            "CUSTOMER role must be preserved — normal self-registration")
    }

    @Test
    fun `MESSENGER role in request body is preserved`() {
        val request = makeProfile(role = ProfileRoles.MESSENGER)
        stubCreate(request)
        controller.create(request, null)
        assertEquals(ProfileRoles.MESSENGER, request.role,
            "MESSENGER role must be preserved — driver self-registration")
    }

    @Test
    fun `STORE role in request body is preserved`() {
        val request = makeProfile(role = ProfileRoles.STORE)
        stubCreate(request)
        controller.create(request, null)
        assertEquals(ProfileRoles.STORE, request.role,
            "STORE role must be preserved — store owner self-registration")
    }

    // ---- profileApproved stripping ----

    @Test
    fun `profileApproved=true in request body is forced to false`() {
        val request = makeProfile(profileApproved = true)
        stubCreate(request)
        controller.create(request, null)
        assertEquals(false, request.profileApproved,
            "profileApproved must be reset to false on anonymous create — only admin can approve")
    }

    @Test
    fun `profileApproved=false in request body remains false`() {
        val request = makeProfile(profileApproved = false)
        stubCreate(request)
        controller.create(request, null)
        assertEquals(false, request.profileApproved,
            "profileApproved=false should remain false — no change needed")
    }

    // ---- ICA fields stripping ----

    @Test
    fun `icaAccepted=true plus date plus version are all cleared`() {
        val request = makeProfile(icaAccepted = true, icaAcceptedDate = Date(), icaVersion = "v2.0")
        stubCreate(request)
        controller.create(request, null)
        assertNull(request.icaAccepted, "icaAccepted must be stripped on create")
        assertNull(request.icaAcceptedDate, "icaAcceptedDate must be stripped on create")
        assertNull(request.icaVersion, "icaVersion must be stripped on create")
    }

    @Test
    fun `icaVersion-only in request body is cleared`() {
        val request = makeProfile(icaVersion = "v2.0")
        stubCreate(request)
        controller.create(request, null)
        assertNull(request.icaAccepted, "icaAccepted must be stripped on create")
        assertNull(request.icaAcceptedDate, "icaAcceptedDate must be stripped on create")
        assertNull(request.icaVersion, "icaVersion must be stripped on create")
    }

    // ---- combined attack scenario ----

    @Test
    fun `combined attack - ADMIN plus profileApproved plus icaAccepted all stripped`() {
        val request = makeProfile(
            role = ProfileRoles.ADMIN,
            profileApproved = true,
            icaAccepted = true,
            icaAcceptedDate = Date(),
            icaVersion = "v2.0"
        )
        stubCreate(request)
        controller.create(request, null)
        assertEquals(ProfileRoles.CUSTOMER, request.role)
        assertEquals(false, request.profileApproved)
        assertNull(request.icaAccepted)
        assertNull(request.icaAcceptedDate)
        assertNull(request.icaVersion)
    }
}
