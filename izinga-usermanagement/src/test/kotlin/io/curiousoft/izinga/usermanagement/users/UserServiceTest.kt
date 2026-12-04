package io.curiousoft.izinga.usermanagement.users

import io.curiousoft.izinga.commons.model.IcaAcceptanceLog
import io.curiousoft.izinga.commons.model.Profile
import io.curiousoft.izinga.commons.model.ProfileRoles
import io.curiousoft.izinga.commons.model.StoreType
import io.curiousoft.izinga.commons.model.UserProfile
import io.curiousoft.izinga.commons.repo.IcaAcceptanceLogRepo
import io.curiousoft.izinga.commons.repo.StoreRepository
import io.curiousoft.izinga.commons.repo.UserProfileRepo
import io.curiousoft.izinga.commons.security.AgentIdentityAuditService
import io.curiousoft.izinga.usermanagement.referral.ReferralCodeService
import io.curiousoft.izinga.usermanagement.userconfig.UserConfigService
import org.junit.Assert
import org.junit.Before
import org.junit.Test
import org.junit.jupiter.api.Disabled
import org.junit.runner.RunWith
import org.mockito.ArgumentCaptor
import org.mockito.Mock
import org.mockito.Mockito
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.junit.MockitoJUnitRunner
import org.springframework.context.ApplicationEventPublisher
import java.util.*

@RunWith(MockitoJUnitRunner::class)
class UserServiceTest {

    @Mock
    lateinit var userConfigService: UserConfigService

    //system under test
    lateinit var profileService: UserProfileService
    @Mock
    lateinit var profileRepo: UserProfileRepo
    @Mock
    lateinit var profileUpdatedEventPublisher: ApplicationEventPublisher
    @Mock
    lateinit var icaAcceptanceLogRepo: IcaAcceptanceLogRepo

    @Mock
    lateinit var referralCodeService: ReferralCodeService

    @Mock
    lateinit var storeRepository: StoreRepository

    @Mock
    lateinit var agentIdentityAuditService: AgentIdentityAuditService

    @Before
    fun setUp() {
        profileService = UserProfileService(profileRepo, profileUpdatedEventPublisher, userConfigService, icaAcceptanceLogRepo, referralCodeService, storeRepository)
    }

    @Test
    @Throws(Exception::class)
    fun create() {

        //given
        val initialProfile = UserProfile(
            "name",
            UserProfile.SignUpReason.BUY,
            "address",
            "https://image.url",
            "081mobilenumb",
            ProfileRoles.CUSTOMER
        )

        //when
        // Production normalizes "081mobilenumb" → "+27obilenumb" (last 9 digits + "+27" prefix),
        // then calls findByMobileNumber (not existsByMobileNumber) as part of the ONB-FIX placeholder
        // detection logic. Stub it to return null to simulate no pre-existing profile.
        Mockito.`when`(profileRepo.findByMobileNumber("+27obilenumb")).thenReturn(null)
        Mockito.`when`(profileRepo.save(initialProfile)).thenReturn(initialProfile)
        val profile: Profile = profileService.create(initialProfile)

        //verify
        Mockito.verify(profileRepo).findByMobileNumber("+27obilenumb")
        Mockito.verify(profileRepo).save(initialProfile)
        Assert.assertNotNull(profile.id)
    }

    @Test
    @Throws(Exception::class)
    fun createAlreadyExists() {

        //given
        val initialProfile = UserProfile(
            "name",
            UserProfile.SignUpReason.BUY,
            "address",
            "https://image.url",
            "081mobilenumb",
            ProfileRoles.CUSTOMER
        )

        //when
        // Production normalizes "081mobilenumb" → "+27obilenumb" (last 9 digits + "+27" prefix),
        // then calls findByMobileNumber. Stub it to return a completed profile (role != null) to
        // trigger the genuine-duplicate branch (ONB-FIX: role=null placeholder is not a duplicate).
        val existingProfile = UserProfile("existing", UserProfile.SignUpReason.BUY, "addr", "https://img.url", "+27obilenumb", ProfileRoles.CUSTOMER)
        Mockito.`when`(profileRepo.findByMobileNumber("+27obilenumb")).thenReturn(existingProfile)
        try {
            val profile: Profile = profileService.create(initialProfile)
            Assert.fail()
        } catch (e: Exception) {
            // initialProfile.mobileNumber was mutated to "+27obilenumb" by fomatMobileNumber()
            Assert.assertEquals("User with phone number " + initialProfile.mobileNumber + " already exist.", e.message)
        }
    }

    @Test
    @Throws(Exception::class)
    fun update() {

        //given
        val profileId = "myID"
        val initialProfile = UserProfile(
            "name",
            UserProfile.SignUpReason.BUY,
            "address",
            "https://image.url",
            "081mobilenumb",
            ProfileRoles.CUSTOMER
        )
        val patchProfileRequest = UserProfile(
            "secondName",
            UserProfile.SignUpReason.BUY,
            "address2",
            "https://image.url2",
            "078mobilenumb",
            ProfileRoles.MESSENGER
        )

        //when
        Mockito.`when`(profileRepo.findById(profileId)).thenReturn(Optional.of(initialProfile))
        Mockito.`when`(profileRepo.save(initialProfile)).thenReturn(initialProfile)
        val profile: Profile = profileService.update(profileId, patchProfileRequest)

        //verify
        // findById is called twice: once in UserProfileService.update() for the ICA-acceptance check,
        // and once in the super (ProfileServiceImpl.update()) for the BeanUtils copy.
        Mockito.verify(profileRepo, Mockito.times(2)).findById(profileId)
        Mockito.verify(profileRepo).save(initialProfile)
    }

    @Test
    fun delete() {
        //given
        val profileId = "myID"
        //when
        profileService.delete(profileId)

        //verify
        Mockito.verify(profileRepo).deleteById(profileId)
    }

    @Test
    fun find() {
        //given
        val profileId = "myID"
        Mockito.`when`(profileRepo.findById(profileId)).thenReturn(Optional.of(Mockito.mock(UserProfile::class.java)))


        //when
        val profile: Profile? = profileService.find(profileId)

        //verify
        Mockito.verify(profileRepo).findById(profileId)
    }

    @Test
    fun findUserByPhone() {
        //given
        val phone = "08128155778"
        //when
        val profile: Profile? = profileService.findUserByPhone(phone)

        //verify
        // Production calls findByMobileNumber("0" + last9Digits) where last9 of "08128155778" = "128155778"
        Mockito.verify(profileRepo).findByMobileNumber("0128155778")
    }

    @Test
    fun `update - first time ICA acceptance writes audit log`() {
        // given
        val profileId = "icaUserId"
        val persisted = UserProfile("name", UserProfile.SignUpReason.BUY, "address", "https://img.url", "+27821234567", ProfileRoles.CUSTOMER)
        persisted.id = profileId
        persisted.icaAccepted = null  // not yet accepted

        val incoming = UserProfile("name", UserProfile.SignUpReason.BUY, "address", "https://img.url", "+27821234567", ProfileRoles.CUSTOMER)
        incoming.icaAccepted = true
        incoming.icaVersion = "v1"
        incoming.icaAcceptedDate = Date()

        val saved = UserProfile("name", UserProfile.SignUpReason.BUY, "address", "https://img.url", "+27821234567", ProfileRoles.CUSTOMER)
        saved.id = profileId
        saved.icaAccepted = true
        saved.icaVersion = "v1"
        saved.icaAcceptedDate = incoming.icaAcceptedDate
        saved.mobileNumber = "+27821234567"

        Mockito.`when`(profileRepo.findById(profileId)).thenReturn(Optional.of(persisted))
        Mockito.`when`(profileRepo.save(persisted)).thenReturn(saved)

        // when
        profileService.update(profileId, incoming)

        // verify audit log written
        val captor = ArgumentCaptor.forClass(IcaAcceptanceLog::class.java)
        verify(icaAcceptanceLogRepo).insert(captor.capture())
        Assert.assertEquals(profileId, captor.value.userId)
        Assert.assertEquals("v1", captor.value.icaVersion)
        Assert.assertEquals("+27821234567", captor.value.mobileNumber)
    }

    @Test
    fun `update - ICA already accepted does not write audit log`() {
        // given
        val profileId = "icaUserId2"
        val persisted = UserProfile("name", UserProfile.SignUpReason.BUY, "address", "https://img.url", "+27821234567", ProfileRoles.CUSTOMER)
        persisted.id = profileId
        persisted.icaAccepted = true  // already accepted

        val incoming = UserProfile("name", UserProfile.SignUpReason.BUY, "address", "https://img.url", "+27821234567", ProfileRoles.CUSTOMER)
        incoming.icaAccepted = true
        incoming.icaVersion = "v1"

        val saved = UserProfile("name", UserProfile.SignUpReason.BUY, "address", "https://img.url", "+27821234567", ProfileRoles.CUSTOMER)
        saved.id = profileId
        saved.icaAccepted = true
        saved.icaVersion = "v1"
        saved.mobileNumber = "+27821234567"

        Mockito.`when`(profileRepo.findById(profileId)).thenReturn(Optional.of(persisted))
        Mockito.`when`(profileRepo.save(persisted)).thenReturn(saved)

        // when
        profileService.update(profileId, incoming)

        // verify audit log NOT written
        verify(icaAcceptanceLogRepo, never()).insert(Mockito.any(IcaAcceptanceLog::class.java))
    }

    @Test
    fun `update - ICA not set in request does not write audit log`() {
        // given
        val profileId = "icaUserId3"
        val persisted = UserProfile("name", UserProfile.SignUpReason.BUY, "address", "https://img.url", "+27821234567", ProfileRoles.CUSTOMER)
        persisted.id = profileId
        persisted.icaAccepted = null

        val incoming = UserProfile("name", UserProfile.SignUpReason.BUY, "address", "https://img.url", "+27821234567", ProfileRoles.CUSTOMER)
        incoming.icaAccepted = null

        val saved = UserProfile("name", UserProfile.SignUpReason.BUY, "address", "https://img.url", "+27821234567", ProfileRoles.CUSTOMER)
        saved.id = profileId
        saved.icaAccepted = null
        saved.mobileNumber = "+27821234567"

        Mockito.`when`(profileRepo.findById(profileId)).thenReturn(Optional.of(persisted))
        Mockito.`when`(profileRepo.save(persisted)).thenReturn(saved)

        // when
        profileService.update(profileId, incoming)

        // verify audit log NOT written
        verify(icaAcceptanceLogRepo, never()).insert(Mockito.any(IcaAcceptanceLog::class.java))
    }

    @Test
    fun findMessengerByLocation() {
        //given
        val latitude = 10.0
        val longitude = 10.0
        val range = 0.2
        val patchProfileRequest = UserProfile(
            "secondName",
            UserProfile.SignUpReason.BUY,
            "address2",
            "https://image.url2",
            "078mobilenumb",
            ProfileRoles.MESSENGER
        )

        //when
        // findByLocation now delegates to findByRoleAndServiceTypeAndLatitudeBetweenAndLongitudeBetween
        // (storeType was added to the bounding-box query to allow filtering by service type)
        Mockito.`when`(
            profileRepo.findByRoleAndServiceTypeAndLatitudeBetweenAndLongitudeBetween(
                ProfileRoles.MESSENGER,
                StoreType.FOOD,
                latitude - range, latitude + range, longitude - range, longitude + range
            )
        )
            .thenReturn(listOf(patchProfileRequest))
        val messangers = profileService.findByLocation(ProfileRoles.MESSENGER, latitude, longitude, range, StoreType.FOOD)

        //verify
        Assert.assertEquals(1L, messangers?.size?.toLong())
        Mockito.verify(profileRepo).findByRoleAndServiceTypeAndLatitudeBetweenAndLongitudeBetween(
            ProfileRoles.MESSENGER,
            StoreType.FOOD,
            latitude - range, latitude + range, longitude - range, longitude + range
        )
    }

    @Test
    fun `update - referral code is preserved when request payload has null referralCode`() {
        // given — an RP with an existing server-assigned code
        val profileId = "rpUserId"
        val persisted = UserProfile("RP Name", UserProfile.SignUpReason.BUY, "address", "https://img.url", "+27821234567", ProfileRoles.CUSTOMER)
        persisted.id = profileId
        persisted.referralCode = "SERVER-ASSIGNED-CODE"

        // incoming request carries no referralCode (null — the normal client behaviour)
        val incoming = UserProfile("RP Name Updated", UserProfile.SignUpReason.BUY, "address", "https://img.url", "+27821234567", ProfileRoles.CUSTOMER)
        incoming.referralCode = null

        Mockito.`when`(profileRepo.findById(profileId)).thenReturn(Optional.of(persisted))
        Mockito.`when`(profileRepo.save(persisted)).thenReturn(persisted)

        // when
        profileService.update(profileId, incoming)

        // then — the persisted entity still has the original referral code (not null)
        val captor = ArgumentCaptor.forClass(UserProfile::class.java)
        verify(profileRepo).save(captor.capture())
        Assert.assertEquals("SERVER-ASSIGNED-CODE", captor.value.referralCode)
    }

    @Test
    fun `update - client-submitted referralCode in request is not used to overwrite server-assigned code`() {
        // given — an RP with an existing server-assigned code
        val profileId = "rpUserId2"
        val persisted = UserProfile("RP Name", UserProfile.SignUpReason.BUY, "address", "https://img.url", "+27821234567", ProfileRoles.CUSTOMER)
        persisted.id = profileId
        persisted.referralCode = "SERVER-ASSIGNED-CODE"

        // attacker or mistaken client submits a different referral code
        val incoming = UserProfile("RP Name", UserProfile.SignUpReason.BUY, "address", "https://img.url", "+27821234567", ProfileRoles.CUSTOMER)
        incoming.referralCode = "CLIENT-SUBMITTED-CODE"

        Mockito.`when`(profileRepo.findById(profileId)).thenReturn(Optional.of(persisted))
        Mockito.`when`(profileRepo.save(persisted)).thenReturn(persisted)

        // when
        profileService.update(profileId, incoming)

        // then — the server-assigned code wins; the client-submitted code is never persisted
        val captor = ArgumentCaptor.forClass(UserProfile::class.java)
        verify(profileRepo).save(captor.capture())
        Assert.assertEquals("SERVER-ASSIGNED-CODE", captor.value.referralCode)
        Assert.assertNotEquals("CLIENT-SUBMITTED-CODE", captor.value.referralCode)
    }
}