package io.curiousoft.izinga.usermanagement.users

import io.curiousoft.izinga.commons.model.IzingaConstants
import io.curiousoft.izinga.commons.model.Profile
import io.curiousoft.izinga.commons.model.ProfileRoles
import io.curiousoft.izinga.commons.model.StoreType
import io.curiousoft.izinga.commons.model.UserProfile
import io.curiousoft.izinga.commons.repo.UserProfileRepo
import io.curiousoft.izinga.qrcodegenerator.tips.QRCodeService
import io.curiousoft.izinga.recon.payout.AmbassadorPayout
import io.curiousoft.izinga.recon.payout.repo.AmbassadorPayoutRepository
import io.curiousoft.izinga.usermanagement.referral.ReferralCodeService
import io.curiousoft.izinga.usermanagement.utils.IjudiUtils.isSAMobileNumber
import org.slf4j.LoggerFactory
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.security.access.prepost.PreAuthorize
import org.springframework.security.core.Authentication
import org.springframework.web.bind.annotation.*
import jakarta.validation.Valid

@RestController
@RequestMapping("/user")
class UserController(
    private val profileService: UserProfileService,
    private val userProfileRepo: UserProfileRepo,
    private val qrCodeService: QRCodeService,
    private val ambassadorPayoutRepo: AmbassadorPayoutRepository,
    private val referralCodeService: ReferralCodeService
) {

    private val logger = LoggerFactory.getLogger(UserController::class.java)

    @RequestMapping(method = [RequestMethod.POST], consumes = ["application/json"], produces = ["application/json"])
    @Throws(Exception::class)
    fun create(
        @RequestBody profile: @Valid UserProfile,
        @RequestParam(required = false) ref: String?
    ): ResponseEntity<Profile> {
        // RP-004a: resolve referral code from query param (primary) or payload referralCode field (fallback).
        // cs-lifestyle (RP-004b) ships with referralCode in the JSON payload; query param takes precedence
        // if somehow both are present. After resolving, null out profile.referralCode so it is not
        // persisted as the user's own code — that field is reserved for REFERRAL_PARTNER users assigned
        // via POST /user/{userId}/referral-code.
        val effectiveRef = if (!ref.isNullOrBlank()) ref else profile.referralCode
        profile.referralCode = null

        // F4-1 fix: strip privileged and server-managed fields from anonymous create requests.
        // POST /user is intentionally public (self-registration flow). These fields must only
        // be set by privileged server-side flows — never from the request body on initial create.
        //
        // - role: privileged roles (ADMIN, STORE_ADMIN, MESSENGER_ADMIN) are downgraded to CUSTOMER.
        //   Normal roles (CUSTOMER, MESSENGER, STORE, AMBASSADOR, REFERRAL_PARTNER) are preserved.
        //   STORE/MESSENGER roles are set during registration when the user selects their service type.
        //   The existing update() guard (UserProfileService) separately blocks privileged self-assignment
        //   on PATCH /user/{id}; this guard covers the create path which update() does not reach.
        //
        // - profileApproved: cleared unconditionally. Admin or store-admin approval only.
        // - icaAccepted / icaAcceptedDate / icaVersion: cleared. ICA acceptance is recorded via
        //   the PATCH /user/{id} update flow after the user explicitly views and accepts the ICA.
        val privilegedRoles = setOf(ProfileRoles.ADMIN, ProfileRoles.STORE_ADMIN, ProfileRoles.MESSENGER_ADMIN)
        if (profile.role in privilegedRoles) {
            logger.warn("F4-1: stripping privileged role={} to CUSTOMER for mobileNumber={}", profile.role, profile.mobileNumber)
            profile.role = ProfileRoles.CUSTOMER
        }
        if (profile.profileApproved == true) {
            logger.warn("F4-1: stripping profileApproved=true from create request for mobileNumber={}", profile.mobileNumber)
            profile.profileApproved = false
        }
        if (profile.icaAccepted != null || profile.icaAcceptedDate != null || profile.icaVersion != null) {
            logger.warn("F4-1: stripping ICA fields from create request for mobileNumber={}", profile.mobileNumber)
            profile.icaAccepted = null
            profile.icaAcceptedDate = null
            profile.icaVersion = null
        }

        logger.info("Create user request for mobileNumber={} effectiveRef={}", profile.mobileNumber, effectiveRef)
        val created = profileService.create(profile, effectiveRef)
        logger.info("User created with id={}", created.id)
        return ResponseEntity.ok(created)
    }

    @PatchMapping(value = ["/{id}"], consumes = ["application/json"], produces = ["application/json"])
    @PreAuthorize(
        "hasRole('ADMIN') or hasRole('STORE_ADMIN') or hasRole('MESSENGER_ADMIN') " +
        "or #id == authentication.name"
    )
    @Throws(Exception::class)
    fun update(
        @PathVariable id: String?,
        @RequestBody profile: @Valid UserProfile,
        authentication: Authentication
    ): ResponseEntity<Profile> {
        logger.info("Update user request for id={}", id)
        val updated = profileService.update(id!!, profile, authentication.name, authentication.authorities)
        logger.info("User updated id={}", updated.id)
        return ResponseEntity.ok(updated)
    }

    @GetMapping(value = ["/{id}"], produces = ["application/json"])
    fun findUser(@PathVariable id: String?): ResponseEntity<Profile> {
        // SEC-PII-01: redact phone numbers from logs — log type, not value.
        val isPhone = isSAMobileNumber(id!!)
        val loggable = if (isPhone) "PHONE_REDACTED" else id
        logger.info("Find user request type={}", if (isPhone) "phone" else "id")
        val user: Profile? = if (isPhone) profileService.findUserByPhone(id) else profileService.find(id)
        return if (user != null) {
            logger.info("Found user id={}", user.id)
            ResponseEntity.ok(user)
        } else {
            logger.info("User not found loggable={}", loggable)
            ResponseEntity.notFound().build()
        }
    }

    @GetMapping(produces = ["application/json"])
    fun findUsers(
        @RequestParam(required = false, defaultValue = "false") includePendingUsers: Boolean,
        @RequestParam(required = false) role: ProfileRoles?,
        @RequestParam(required = false) messengerAdminId: String?,
        @RequestParam(required = false) storeId: String?,
        @RequestParam(required = false) latitude: Double?,
        @RequestParam(required = false) longitude: Double?,
        @RequestParam(required = false) range: Double?,
        @RequestParam(required = false, defaultValue = "FOOD") storeType: StoreType = StoreType.FOOD) : ResponseEntity<List<UserProfile?>?> {
        logger.info("Find users request role={} messengerAdminId={} storeId={} latitude={} longitude={} range={}", role, messengerAdminId, storeId, latitude, longitude, range)
        val users = when {
            role == ProfileRoles.MESSENGER && !messengerAdminId.isNullOrBlank() -> profileService.findMessengersByAdminId(messengerAdminId)
            role == ProfileRoles.MESSENGER && !storeId.isNullOrBlank() -> profileService.findMessengersByStoreId(storeId)
            role == ProfileRoles.MESSENGER && latitude != null && longitude != null && range != null -> profileService.findMessengersByLocation(latitude, longitude, range)
            role != null -> profileService.findByLocation(
                role,
                latitude!!,
                longitude!!,
                range!!,
                storeType
            )
            else -> profileService.findAll()
        }
        logger.info("Returning {} users", users?.size)
        return ResponseEntity.ok(users?.filter { user -> includePendingUsers || (user.profileApproved && user.termsAccepted == true) })
    }

    @GetMapping(value = ["/pending-approvals"], produces = ["application/json"])
    @PreAuthorize("hasRole('ADMIN')")
    fun pendingApprovals(): ResponseEntity<List<UserProfile>> {
        logger.info("Pending approvals request received")
        val pending = profileService.pendingAproval()
        logger.info("Found {} pending approvals", pending.size)
        return ResponseEntity.ok(pending)
    }

    @GetMapping(value = ["/{userId}/ambassador-qr"], produces = [MediaType.IMAGE_PNG_VALUE])
    @PreAuthorize("hasRole('ADMIN') or #userId == authentication.name")
    fun getAmbassadorQrCode(@PathVariable userId: String): ResponseEntity<ByteArray> {
        logger.info("Ambassador QR code request for userId={}", userId)

        val profile = userProfileRepo.findById(userId).orElse(null)
            ?: return ResponseEntity.notFound().build<ByteArray>().also {
                logger.warn("Ambassador QR request for unknown userId={}", userId)
            }

        if (profile.role != ProfileRoles.AMBASSADOR || profile.profileApproved != true) {
            logger.warn("Ambassador QR denied: userId={} role={} approved={}", userId, profile.role, profile.profileApproved)
            return ResponseEntity.status(HttpStatus.FORBIDDEN).build()
        }

        return try {
            val qrContent = "https://driver.izinga.co.za/indivisuals?ref=$userId"
            val label = profile.name ?: userId
            val qrImage = qrCodeService.generateQRCodeImage("REFER A FRIEND", qrContent, label, 450, 450)
            logger.info("Ambassador QR generated for userId={}", userId)
            ResponseEntity.ok().contentType(MediaType.IMAGE_PNG).body(qrImage)
        } catch (e: Exception) {
            logger.error("Failed to generate ambassador QR for userId={}", userId, e)
            ResponseEntity.internalServerError().build()
        }
    }

    @GetMapping(value = ["/{userId}/ambassador-drivers"], produces = ["application/json"])
    fun getAmbassadorDrivers(@PathVariable userId: String): ResponseEntity<List<UserProfile>> {
        logger.info("Ambassador drivers request for userId={}", userId)
        val profile = userProfileRepo.findById(userId).orElse(null)
            ?: return ResponseEntity.notFound().build()
        if (profile.role != ProfileRoles.AMBASSADOR || profile.profileApproved != true) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).build()
        }
        val drivers = userProfileRepo.findByAmbassadorId(userId)
        logger.info("Found {} drivers for ambassadorId={}", drivers.size, userId)
        return ResponseEntity.ok(drivers)
    }

    @GetMapping(value = ["/{userId}/ambassador-payouts"], produces = ["application/json"])
    fun getAmbassadorPayouts(@PathVariable userId: String): ResponseEntity<List<AmbassadorPayout>> {
        logger.info("Ambassador payouts request for userId={}", userId)
        val profile = userProfileRepo.findById(userId).orElse(null)
            ?: return ResponseEntity.notFound().build()
        if (profile.role != ProfileRoles.AMBASSADOR || profile.profileApproved != true) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).build()
        }
        val payouts = ambassadorPayoutRepo.findByToId(userId)
        logger.info("Found {} payouts for ambassadorId={}", payouts.size, userId)
        return ResponseEntity.ok(payouts)
    }

    /**
     * RP-002/RP-003: Assigns a referral code to a REFERRAL_PARTNER user.
     *
     * Called by izinga-onboarding immediately after the Referral Partner accepts the ICA.
     * Idempotent — if the partner already has a code this is a no-op and the existing
     * code is returned. Returns 404 if the user does not exist, 400 if the user is not
     * a REFERRAL_PARTNER.
     *
     * Accessible to the partner themselves (self-service after enrollment) and to admins
     * for manual assignment. Uses the same self-or-admin pattern as other user endpoints
     * in this controller.
     *
     * POST /user/{userId}/referral-code
     */
    @PreAuthorize("hasRole('ADMIN') or #userId == authentication.name")
    @PostMapping(value = ["/{userId}/referral-code"], produces = ["application/json"])
    fun assignReferralCode(@PathVariable userId: String): ResponseEntity<UserProfile> {
        logger.info("Assign referral code request for userId={}", userId)
        val profile = userProfileRepo.findById(userId).orElse(null)
            ?: return ResponseEntity.notFound().build<UserProfile>().also {
                logger.warn("assignReferralCode: userId={} not found", userId)
            }
        if (profile.role != ProfileRoles.REFERRAL_PARTNER) {
            logger.warn("assignReferralCode denied: userId={} role={} is not REFERRAL_PARTNER", userId, profile.role)
            return ResponseEntity.badRequest().build()
        }
        val updated = referralCodeService.assignReferralCode(profile)
        logger.info("Referral code assigned/confirmed for userId={} code={}", userId, updated.referralCode)
        return ResponseEntity.ok(updated)
    }

    @DeleteMapping(value = ["/{id}"], produces = ["application/json"])
    @PreAuthorize("hasRole('ADMIN')")
    fun deleteUser(@PathVariable id: String?): ResponseEntity<*> {
        logger.info("Delete user request for id={}", id)
        profileService.delete(id!!)
        logger.info("Deleted user id={}", id)
        return ResponseEntity.ok().build<Any>()
    }
}

@RestController
@RequestMapping("/ambassador")
class AmbassadorAdminController(
    private val profileService: UserProfileService,
    private val userProfileRepo: UserProfileRepo
) {
    private val logger = LoggerFactory.getLogger(AmbassadorAdminController::class.java)

    companion object {
        /**
         * Placeholder used for the imageUrl field on admin-initiated ambassador records
         * created before the ambassador has uploaded a profile photo.
         * Delegates to the shared [IzingaConstants.PENDING_PHOTO_URL] constant (B-02) so
         * all modules use the same URL.  Kept here for backward compatibility with any
         * test or callsite that references AmbassadorAdminController.PENDING_PHOTO_URL.
         */
        const val PENDING_PHOTO_URL = IzingaConstants.PENDING_PHOTO_URL
    }

    data class CreateAmbassadorRequest(
        val name: String,
        val mobileNumber: String,
        val emailAddress: String? = null
    )

    data class CreateAmbassadorResponse(
        val userId: String,
        val referralUrl: String
    )

    @PostMapping(consumes = ["application/json"], produces = ["application/json"])
    @PreAuthorize("hasRole('ADMIN')")
    fun createAmbassador(@RequestBody request: CreateAmbassadorRequest): ResponseEntity<*> {
        logger.info("Admin creating ambassador for mobileNumber={}", request.mobileNumber)

        if (userProfileRepo.findByMobileNumber(request.mobileNumber) != null) {
            logger.warn("Ambassador creation failed — mobileNumber already exists: {}", request.mobileNumber)
            return ResponseEntity.status(HttpStatus.CONFLICT)
                .body(mapOf("error" to "A user with this phone number already exists"))
        }

        // address is intentionally blank: this is an admin-initiated record created before
        // the ambassador has set a home address.  imageUrl uses PENDING_PHOTO_URL (a "no
        // photo yet" placeholder) because the ambassador has not yet taken a selfie.
        // UserProfileService.validateUserProfileForCreate() requires imageUrl to be non-blank
        // on all profileService.create() calls; an empty string would cause a 400 here.
        // ONB-EWALLET-01b REQ-01: blank emailAddress is normalised to null before persisting.
        val normalizedEmail = request.emailAddress?.trim()?.takeIf { it.isNotBlank() }
        val profile = UserProfile(
            request.name,
            UserProfile.SignUpReason.DELIVERY_DRIVER,
            "",
            PENDING_PHOTO_URL,
            request.mobileNumber,
            ProfileRoles.AMBASSADOR
        ).apply {
            profileApproved = true
            emailAddress = normalizedEmail
        }

        val created = profileService.create(profile)
        val referralUrl = "https://driver.izinga.co.za/indivisuals?ref=${created.id}"
        logger.info("Ambassador created id={} referralUrl={}", created.id, referralUrl)
        return ResponseEntity.status(HttpStatus.CREATED)
            .body(CreateAmbassadorResponse(userId = created.id!!, referralUrl = referralUrl))
    }
}