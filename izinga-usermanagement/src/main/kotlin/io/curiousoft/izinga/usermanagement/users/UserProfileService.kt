package io.curiousoft.izinga.usermanagement.users

import io.curiousoft.izinga.commons.model.Bank
import io.curiousoft.izinga.commons.model.BankAccType
import io.curiousoft.izinga.commons.model.IcaAcceptanceLog
import io.curiousoft.izinga.commons.model.ProfileRoles
import io.curiousoft.izinga.commons.model.StoreType
import io.curiousoft.izinga.commons.model.UserProfile
import io.curiousoft.izinga.commons.repo.IcaAcceptanceLogRepo
import io.curiousoft.izinga.commons.repo.StoreRepository
import io.curiousoft.izinga.commons.repo.UserProfileRepo
import io.curiousoft.izinga.usermanagement.referral.ReferralCodeService
import io.curiousoft.izinga.usermanagement.userconfig.FieldSpec
import io.curiousoft.izinga.usermanagement.userconfig.UserConfig
import io.curiousoft.izinga.usermanagement.userconfig.UserConfigService
import lombok.extern.slf4j.Slf4j
import org.slf4j.LoggerFactory
import org.springframework.context.ApplicationEventPublisher
import org.springframework.http.HttpStatus
import org.springframework.security.core.GrantedAuthority
import org.springframework.stereotype.Service
import org.springframework.web.server.ResponseStatusException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.TimeZone
import java.util.stream.Collectors
import java.util.stream.Stream

@Service
class UserProfileService(
    val userProfileRepo: UserProfileRepo,
    val eventPublisher: ApplicationEventPublisher,
    userConfigService: UserConfigService,
    private val icaAcceptanceLogRepo: IcaAcceptanceLogRepo,
    private val referralCodeService: ReferralCodeService,
    private val storeRepository: StoreRepository,
) : ProfileServiceImpl<UserProfileRepo, UserProfile>(userProfileRepo, eventPublisher) {

    private val log = LoggerFactory.getLogger(UserProfileService::class.java)
    private lateinit var userConfig: MutableList<UserConfig?>

    init {
        userConfig = userConfigService.findAll().toMutableList()
    }

    // ADR-026 Phase 2: MCP gate (rejectTokenlessMcp + validateCallerPhone) moved to
    // UserMcpController. This method is now ungated — internal callers
    // (FirebaseJwtAuthenticationConverter, WhatsAppOtpService, UserController,
    // DocumentUploadMcpService, StoreDriverInviteService, StoreAdminStoreProfileEventHandler)
    // are unaffected by this change.
    fun findUserByPhone(phone: String): UserProfile? {
        if (phone.length < 9) {
            return null
        }
        val last9Digits = phone.substring(phone.length - 9)
        return listOf("0", "+27", "27")
            .firstNotNullOfOrNull { profileRepo.findByMobileNumber("$it$last9Digits") }
    }

    // ADR-026 Phase 2: MCP gate (validateMcpAudience("ADMIN") + audit) moved to
    // UserMcpController. This method is now ungated — non-MCP callers (REST, scheduler,
    // event listeners) are unaffected by this change.
    fun findByLocation(role: ProfileRoles,
                       latitude: Double,
                       longitude: Double,
                       range: Double,
                       storeType: StoreType): List<UserProfile>? {
        val maxLong = longitude + range
        val minLong = longitude - range
        val maxLat = latitude + range
        val minLat = latitude - range
        return profileRepo.findByRoleAndServiceTypeAndLatitudeBetweenAndLongitudeBetween(role, storeType, minLat,
            maxLat, minLong, maxLong
        )
    }

    /**
     * RP-004a: Entry point called from UserController when a `ref` query param is present.
     * Resolves the referral code to a REFERRAL_PARTNER and sets [UserProfile.referredByPartnerId]
     * before delegating to the standard create flow.
     *
     * @param referralCode raw referral code string from the `ref` query param; null = no attribution.
     */
    @Throws(Exception::class)
    fun create(profile: UserProfile, referralCode: String?): UserProfile {
        if (!referralCode.isNullOrBlank()) {
            val partner = referralCodeService.resolveCode(referralCode)
            if (partner != null) {
                log.info("Referral code {} resolved to partnerId={} for new user mobileNumber={}",
                    referralCode, partner.id, profile.mobileNumber)
                profile.referredByPartnerId = partner.id
            } else {
                log.warn("Referral code {} could not be resolved — no attribution set for mobileNumber={}",
                    referralCode, profile.mobileNumber)
            }
        }
        return create(profile)
    }

    // ADR-026 Phase 2: MCP gate (rejectTokenlessMcp + validateCallerPhone + audit) moved to
    // UserMcpController. This method is now ungated — internal callers (UserController,
    // WhatsAppOtpService, StoreAdminStoreProfileEventHandler) are unaffected.
    @Throws(Exception::class)
    override fun create(profile: UserProfile): UserProfile {
        validateUserProfileForCreate(profile)
        //remove empty spaces and dashes from the mobile number
        profile.mobileNumber = fomatMobileNumber(profile.mobileNumber!!)

        // ONB-FIX: a role=null placeholder is created for every phone number that completes
        // WhatsApp OTP verification (see WhatsAppOtpService.createUserProfile()).  A raw
        // existsByMobileNumber() check would therefore reject 100% of new signups, because a
        // placeholder always exists by the time the user submits their profile form.
        //
        // Instead, look up the existing record and branch on its role:
        //  • role != null  → a completed profile already exists → genuine duplicate, reject.
        //  • role == null  → this is the OTP placeholder → completing it is the intended path.
        //    Copy the placeholder's id onto the incoming profile so that UserProfile.id continues
        //    to equal the Firebase UID set in resolveOrCreateFirebaseUser().  ProfileServiceImpl
        //    .create() will preserve this id (it now skips UUID assignment when id is already set),
        //    and the subsequent profileRepo.save() upserts over the placeholder document.
        val existingProfile = profileRepo.findByMobileNumber(profile.mobileNumber!!)
        if (existingProfile != null) {
            if (existingProfile.role != null) {
                throw Exception("User with phone number " + profile.mobileNumber + " already exist.")
            }
            // Placeholder found — carry its id forward (Firebase UID invariant)
            profile.id = existingProfile.id
        }

        // T-09: validate ambassadorId if provided; clear it if not a valid active ambassador
        val requestedAmbassadorId = profile.ambassadorId
        if (!requestedAmbassadorId.isNullOrBlank()) {
            val ambassador = profileRepo.findById(requestedAmbassadorId).orElse(null)
            if (ambassador != null && ambassador.role == ProfileRoles.AMBASSADOR && ambassador.profileApproved == true) {
                log.info("Valid ambassador referral: ambassadorId={} for new user mobileNumber={}", requestedAmbassadorId, profile.mobileNumber)
                profile.ambassadorId = requestedAmbassadorId
            } else {
                log.warn("Invalid or inactive ambassador referral: ambassadorId={} — setting to null for mobileNumber={}", requestedAmbassadorId, profile.mobileNumber)
                profile.ambassadorId = null
            }
        }

        return super.create(profile)
    }

    /**
     * SEC-B01 / ADR-037 — L3 field-level authorization enforcement for PATCH /user/{id}.
     *
     * This overload is called by UserController.update() after L1 (@PreAuthorize) and L2
     * (SecurityConfig filter chain) have already verified the caller is authenticated and
     * authorized at the coarse level. This method applies fine-grained field-level rules
     * against the PERSISTED document before delegating to the existing update(profileId, profile)
     * overload which handles RP-011 referral attribution and ICA audit log insertion.
     *
     * IMPORTANT — no-op / echo-back rule: ALL field checks compare the REQUESTED value against
     * the PERSISTED value. A field present in the request body with the same value as persisted
     * is always a no-op and must never be rejected. This is required because every known frontend
     * caller (izinga-onboarding, ijudi Flutter app, cs-lifestyle) sends the entire profile object
     * as the PATCH body, not a sparse patch. A naive "field present in body → reject" check would
     * break every approval flow.
     *
     * @param profileId  Mongo document id of the profile to update.
     * @param profile    Request-body profile as deserialized by Spring MVC.
     * @param callerId   authentication.name from the Spring Security context (== Mongo doc id == Firebase UID).
     * @param callerAuthorities  authentication.authorities from the Spring Security context.
     */
    @Throws(Exception::class)
    fun update(
        profileId: String,
        profile: UserProfile,
        callerId: String,
        callerAuthorities: Collection<GrantedAuthority>
    ): UserProfile {
        val isAdmin = callerAuthorities.any { it.authority == "ROLE_ADMIN" }
        val isStoreAdmin = callerAuthorities.any { it.authority == "ROLE_STORE_ADMIN" }
        val isMessengerAdmin = callerAuthorities.any { it.authority == "ROLE_MESSENGER_ADMIN" }
        val isSelf = callerId == profileId

        val persisted = userProfileRepo.findById(profileId).orElse(null)
            ?: throw ResponseStatusException(HttpStatus.NOT_FOUND, "User not found")

        // ---- Role change check ----
        // TRAP 2 — OTP placeholder completion: when persisted.role == null and caller is self,
        // the user is completing their own registration (placeholder profile was created during
        // WhatsApp OTP verification). This is a first-time role ASSIGNMENT, not a role CHANGE.
        // Allow any non-privileged role; self-assigning any privileged role is blocked.
        // Privileged roles are granted server-side by dedicated flows:
        //   STORE_ADMIN  → StoreService.createNewStore() sets it after store creation
        //   MESSENGER_ADMIN → granted by an ADMIN via a separate admin flow
        //   ADMIN        → no self-service path at all
        if (persisted.role == null && isSelf) {
            val privileged = setOf(ProfileRoles.ADMIN, ProfileRoles.STORE_ADMIN, ProfileRoles.MESSENGER_ADMIN)
            if (profile.role in privileged) {
                throw ResponseStatusException(HttpStatus.FORBIDDEN, "self-assignment of privileged role not permitted")
            }
            // Otherwise allow — OTP placeholder completion with a non-privileged role passes through
        } else if (profile.role != null && profile.role != persisted.role) {
            // Actual role change detected (body differs from persisted, persisted is not null)
            if (!isAdmin || isSelf) {
                throw ResponseStatusException(HttpStatus.FORBIDDEN, "role change not permitted")
            }
            // ADMIN changing another user's role: ALLOW — passes through
        }

        // For non-ADMIN callers (or ADMIN self-edit), restore role from persisted so the
        // BeanUtils copy in the delegate does not propagate an echo-back null-wipe.
        // For placeholder completion (persisted.role == null, isSelf), leave profile.role
        // as-is so the first-time role assignment is persisted.
        if (persisted.role != null && (!isAdmin || isSelf)) {
            profile.role = persisted.role
        }

        // ---- profileApproved check ----
        val requestingApproval = profile.profileApproved == true && persisted.profileApproved != true
        val requestingDeApproval = profile.profileApproved == false && persisted.profileApproved == true
        if (requestingApproval || requestingDeApproval) {
            if (isSelf) {
                throw ResponseStatusException(HttpStatus.FORBIDDEN, "self-approval not permitted")
            }
            if (!isAdmin) {
                when {
                    isStoreAdmin && requestingApproval -> {
                        val targetStoreId = persisted.tag["storeId"]
                        val callerStoreIds = storeRepository.findByOwnerId(callerId)?.mapNotNull { it.id } ?: emptyList()
                        if (targetStoreId.isNullOrBlank() || !callerStoreIds.contains(targetStoreId)) {
                            throw ResponseStatusException(HttpStatus.FORBIDDEN, "not authorized to approve this user")
                        }
                    }
                    isMessengerAdmin && requestingApproval -> {
                        val targetMessengerAdminId = persisted.tag["messengerAdminId"]
                        if (targetMessengerAdminId != callerId) {
                            throw ResponseStatusException(HttpStatus.FORBIDDEN, "not authorized to approve this user")
                        }
                    }
                    else -> throw ResponseStatusException(HttpStatus.FORBIDDEN, "approval not permitted for this role")
                }
            }
            // Set profileApprovedDate server-side on approved=true transition
            if (requestingApproval) {
                val sdf = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'")
                sdf.timeZone = TimeZone.getTimeZone("UTC")
                profile.profileApprovedDate = sdf.format(Date())
            }
        } else {
            // Non-admin cross-user gate: STORE_ADMIN and MESSENGER_ADMIN may ONLY make
            // approval or de-approval changes. Any other cross-user patch that doesn't flip
            // profileApproved is blocked — these roles must not edit arbitrary profile fields.
            // ADMIN and self-edits always pass through.
            if (!isSelf && !isAdmin) {
                throw ResponseStatusException(HttpStatus.FORBIDDEN, "approval not permitted for this role")
            }
            // Not an approval or de-approval action — always restore profileApprovedDate from persisted
            profile.profileApprovedDate = persisted.profileApprovedDate
        }

        // ---- ICA fields: self-only (Legal condition 3) ----
        // Cross-user ICA field writes are silently restored from persisted rather than 403'd,
        // to avoid breaking callers that send full profile objects with the user's existing
        // ICA values. This prevents ICA acceptance forgery while remaining compatible with the
        // pending-approvals flow (AC-10).
        if (!isSelf) {
            profile.icaAccepted = persisted.icaAccepted
            profile.icaAcceptedDate = persisted.icaAcceptedDate
            profile.icaVersion = persisted.icaVersion
        }

        // ---- Always-immutable fields — restore from persisted regardless of caller ----
        profile.mobileNumber = persisted.mobileNumber   // phone changes require OTP flow
        profile.id = persisted.id                       // primary key must never change
        // Restore crminalCheckData.criminalCheckPass specifically — it is a safety control
        if (persisted.crminalCheckData != null) {
            if (profile.crminalCheckData == null) {
                profile.crminalCheckData = persisted.crminalCheckData
            } else {
                profile.crminalCheckData!!.criminalCheckPass = persisted.crminalCheckData!!.criminalCheckPass
            }
        }

        // ---- ambassadorId: self-writable only while unset (registration attribution) ----
        // Once set, ambassadorId is locked — commission attribution must not change post-registration.
        if (persisted.ambassadorId != null) {
            profile.ambassadorId = persisted.ambassadorId
        }

        // ---- bank: self or ADMIN may write; STORE_ADMIN/MESSENGER_ADMIN cross-user: deny ----
        // Fine-grained: only non-approval fields are restricted here; approval itself is handled above.
        if (!isSelf && !isAdmin) {
            profile.bank = persisted.bank
        }

        // Delegate to existing update() which applies RP-011 referral attribution and ICA audit log
        return update(profileId, profile)
    }

    @Throws(Exception::class)
    override fun update(profileId: String, profile: UserProfile): UserProfile {
        // Phase 1: fast-fail validation of non-bank fields — fires before any DB query.
        // This preserves the existing short-circuit behaviour: a blank name or address still
        // rejects with 400 without touching the database.
        validateUserProfileForUpdate(profile)

        // Load persisted once — used for both:
        //   (a) EWALLET accountId unchanged-check in validateBankForProfile (Option A, CEO 2026-12-13)
        //   (b) RP-011 referral attribution and ICA acceptance log (wasIcaAccepted check below)
        // This avoids a second query inside validateBankForProfile while making persisted
        // available to bank validation. The outer update(profileId, profile, callerId, authorities)
        // already holds its own persisted load (~line 179); the two loads are independent and
        // intentional — the outer load covers security checks, this one covers domain logic.
        val persisted = userProfileRepo.findById(profileId).orElse(null)

        // Phase 2: bank validation with persisted context (Option A — blank/unchanged accepted)
        profile.bank?.let { validateBankForProfile(it, persisted?.bank?.accountId) }

        val wasIcaAccepted = persisted?.icaAccepted == true

        // RP-011: resolve referral code on update — first-touch only (never re-attribute)
        val submittedReferralCode = profile.referralCode
        profile.referralCode = null  // never persist the raw code on the profile
        // Restore the server-assigned referral code so BeanUtils.copyProperties does not wipe it
        profile.referralCode = persisted?.referralCode
        if (!submittedReferralCode.isNullOrBlank() && persisted?.referredByPartnerId == null) {
            val partner = referralCodeService.resolveCode(submittedReferralCode)
            if (partner != null) {
                log.info("Referral code {} resolved to partnerId={} for existing user id={}",
                    submittedReferralCode, partner.id, profileId)
                profile.referredByPartnerId = partner.id
            } else {
                log.warn("Referral code {} could not be resolved during update for userId={}",
                    submittedReferralCode, profileId)
            }
        }

        val updated = super.update(profileId, profile)
        if (!wasIcaAccepted && updated.icaAccepted == true) {
            val logEntry = IcaAcceptanceLog(
                userId = updated.id ?: profileId,
                mobileNumber = updated.mobileNumber ?: "",
                icaVersion = updated.icaVersion ?: "unknown",
                acceptedAt = updated.icaAcceptedDate ?: Date()
            )
            try {
                icaAcceptanceLogRepo.insert(logEntry)
                log.info("ICA acceptance logged for userId={} icaVersion={}", logEntry.userId, logEntry.icaVersion)
            } catch (e: Exception) {
                log.error("Failed to write ICA acceptance log for userId={}", profileId, e)
            }
        }
        return updated
    }

    fun pendingAproval(): List<UserProfile> {
        // Two exclusion layers:
        // 1. DB layer: findByProfileApprovedAndRoleNot(CUSTOMER) removes explicitly-CUSTOMER docs.
        // 2. In-memory: filter out docs where the role field is entirely absent from MongoDB
        //    (null). MongoDB's $ne operator does NOT exclude missing-field documents — a missing
        //    role is treated as "not equal to CUSTOMER" and passes through. These null-role records
        //    are incomplete OTP-placeholder signups that never selected a service type; they have no
        //    legitimate pending-approval status and must not appear in the admin queue.
        return profileRepo.findByProfileApprovedAndRoleNot(false, ProfileRoles.CUSTOMER)
            .filter { it.role != null }
    }

    fun findMessengersByAdminId(messengerAdminId: String): List<UserProfile> {
        return profileRepo.findByRoleAndMessengerAdminId(ProfileRoles.MESSENGER, messengerAdminId)
    }

    fun findMessengersByStoreId(storeId: String): List<UserProfile> {
        return profileRepo.findByRoleAndStoreId(ProfileRoles.MESSENGER, storeId)
    }

    fun findMessengersByLocation(latitude: Double, longitude: Double, range: Double): List<UserProfile>? {
        val maxLat = latitude + range
        val minLat = latitude - range
        val maxLng = longitude + range
        val minLng = longitude - range
        return profileRepo.findByRoleAndLatitudeBetweenAndLongitudeBetween(
            ProfileRoles.MESSENGER, minLat, maxLat, minLng, maxLng
        )
    }

    /**
     * Validates required fields for a new UserProfile submitted via POST /user.
     *
     * Root cause context: Profile.kt declares @NotBlank on constructor parameters without an
     * explicit @field: use-site target. Kotlin routes bare constructor-parameter annotations to
     * the @param: target, which Hibernate Validator ignores — it only inspects @field:-targeted
     * annotations. This makes all @NotBlank/@NotNull constraints on Profile/UserProfile constructor
     * parameters inert when @Valid is processed by either Spring MVC or the programmatic validator
     * in ProfileServiceImpl.validate(). Manual explicit checks here are the proven-safe pattern,
     * mirroring StoreService.validateBankForCreate().
     *
     * @throws ResponseStatusException HTTP 400 if any required field is missing or blank.
     */
    private fun validateUserProfileForCreate(profile: UserProfile) {
        if (profile.name.isNullOrBlank()) {
            throw ResponseStatusException(HttpStatus.BAD_REQUEST, "name is required")
        }
        if (profile.mobileNumber.isNullOrBlank()) {
            throw ResponseStatusException(HttpStatus.BAD_REQUEST, "mobileNumber is required")
        }
        if (profile.role == null) {
            throw ResponseStatusException(HttpStatus.BAD_REQUEST, "role is required")
        }
        if (profile.imageUrl.isNullOrBlank()) {
            throw ResponseStatusException(HttpStatus.BAD_REQUEST, "imageUrl is required")
        }
        // ONB-EWALLET-01b REQ-01: blank emailAddress is normalised to null — not an error.
        if (profile.emailAddress != null && profile.emailAddress!!.isBlank()) {
            profile.emailAddress = null
        }
        profile.bank?.let { validateBankForProfile(it) }
    }

    /**
     * Validates non-bank fields on a UserProfile update request submitted via PATCH /user/{id}.
     *
     * Rejects any field that is explicitly sent as a non-null blank string — e.g. name: "" — which
     * the broken constructor-parameter @NotBlank annotations would silently allow through.
     * Null values are permitted: they indicate "field not being changed in this request" semantics.
     *
     * Bank validation is intentionally NOT performed here; it is called separately from
     * update(profileId, profile) with the persisted bank accountId so that the EWALLET
     * unchanged-check (Option A, CEO decision 2026-12-13) has access to the stored value.
     *
     * @throws ResponseStatusException HTTP 400 if any explicitly-provided non-bank field is blank.
     */
    private fun validateUserProfileForUpdate(profile: UserProfile) {
        if (profile.name != null && profile.name!!.isBlank()) {
            throw ResponseStatusException(HttpStatus.BAD_REQUEST, "name is required")
        }
        if (profile.surname != null && profile.surname!!.isBlank()) {
            throw ResponseStatusException(HttpStatus.BAD_REQUEST, "surname is required")
        }
        // ONB-EWALLET-01b REQ-01: blank emailAddress is normalised to null — not an error.
        // Email is optional (izinga-onboarding v1.32.0+). BeanUtils.copyProperties will clear
        // the stored email when null is copied — this is intentional per CEO decision OQ-EMAIL-01.
        if (profile.emailAddress != null && profile.emailAddress!!.isBlank()) {
            profile.emailAddress = null
        }
        if (profile.address != null && profile.address!!.isBlank()) {
            throw ResponseStatusException(HttpStatus.BAD_REQUEST, "address is required")
        }
        if (profile.mobileNumber != null && profile.mobileNumber!!.isBlank()) {
            throw ResponseStatusException(HttpStatus.BAD_REQUEST, "mobileNumber is required")
        }
        if (profile.imageUrl != null && profile.imageUrl!!.isBlank()) {
            throw ResponseStatusException(HttpStatus.BAD_REQUEST, "imageUrl is required")
        }
        // Bank validation is called separately in update(profileId, profile) with persisted context.
    }

    /**
     * Validates bank details provided on a UserProfile, mirroring the logic in
     * StoreService.validateBankForCreate(). Legacy BankAccType values wallet and string
     * are rejected as they are not valid for real bank account registrations.
     *
     * EWALLET accounts are identified by phone number only — accountId, name, and branchCode
     * are not applicable and are therefore not required when bank.type == BankAccType.EWALLET.
     *
     * ONB-EWALLET-01b REQ-06 — CEO decision 2026-12-13: Option A for EWALLET accountId.
     * See three rules below.
     *
     * EWALLET writers audit (2026-12-13 — updated per CEO Option A, 2026-12-13):
     *   - izinga-onboarding user-update.component.ts (v1.31.x): sets accountId = mobileNumber.
     *     Sends a valid SA mobile. PASS. No breaking change.
     *   - izinga-onboarding user-management.component.ts (v1.31.x): sets accountId = mobileNumber.
     *     Sends a valid SA mobile. PASS. No breaking change.
     *   - izinga-onboarding pending-approvals.component.ts (v1.31.x): sets accountId = mobileNumber.
     *     Sends a valid SA mobile. PASS. No breaking change.
     *   - furniture-delivery-app user-profile.component.ts: sets accountId = "" for EWALLET.
     *     Sends BLANK accountId. NOT BREAKING under Option A (blank → accepted).
     *     Follow-up: FE should collect the driver's payout mobile number explicitly.
     *   - ijudi Flutter lib/viewmodel/register-view-model.dart: creates Bank(accountId = null).
     *     Sends null accountId. NOT BREAKING under Option A (null → accepted).
     *   - ijudi Flutter lib/ui/profile/view/profile-view.dart: re-sends the "- - -" placeholder
     *     (profile.g.dart:12 deserialises null to "- - -"). Sends "- - -" accountId.
     *     NOT BREAKING under Option A (digits-only of "- - -" is "" → accepted).
     *     Follow-up: Flutter profile view should collect and persist a valid payout mobile number.
     * NOTE-01: Flutter "- - -" path documented per code-review note 2026-12-13.
     *
     * @param bank              bank details from the incoming request.
     * @param persistedAccountId accountId already stored for this profile's bank (null for create).
     *                           Used for the EWALLET unchanged-check (Rule 2).
     * @throws ResponseStatusException HTTP 400 if any required bank field is missing or invalid.
     */
    private fun validateBankForProfile(bank: Bank, persistedAccountId: String? = null) {
        if (bank.type == null) {
            throw ResponseStatusException(HttpStatus.BAD_REQUEST, "Bank account type is required")
        }
        if (bank.type == BankAccType.wallet || bank.type == BankAccType.string) {
            throw ResponseStatusException(HttpStatus.BAD_REQUEST, "Bank account type '${bank.type!!.name}' is not valid")
        }
        if (bank.phone.isNullOrBlank()) {
            throw ResponseStatusException(HttpStatus.BAD_REQUEST, "Bank phone is required")
        }
        if (bank.type == BankAccType.EWALLET) {
            // CEO decision 2026-12-13: Option A — three rules for EWALLET accountId.
            //
            // Rule 1: compute digits-only of incoming accountId (strip everything that is not 0–9).
            // null, "" (furniture-delivery-app), whitespace, and "- - -" (Flutter profile-view.dart
            // placeholder, deserialised from null by profile.g.dart:12) all produce an empty
            // digits string → ACCEPT; leave accountId as sent; no normalisation.
            val rawDigits = bank.accountId?.replace(Regex("[^0-9]"), "") ?: ""
            if (rawDigits.isEmpty()) {
                // blank / null / whitespace / "- - -" → accept without validation
                // Note: blank EWALLET accounts are still excluded from the FNB payout CSV
                // (payout-csv logic since v1.23.1). Follow-up: clients should collect a valid
                // payout mobile number.
                return
            }

            // Rule 2: unchanged from persisted → ACCEPT (never re-validate stored data on update).
            // Covers: manager-approval path (bank copied from persisted in outer update()),
            // T&C-acceptance full-profile PATCH, any path that re-sends the existing accountId.
            // Comparison uses digits-only on both sides to be robust against formatting differences.
            val persistedDigits = persistedAccountId?.replace(Regex("[^0-9]"), "") ?: ""
            if (persistedDigits.isNotEmpty() && rawDigits == persistedDigits) {
                return  // unchanged — accept without format validation
            }

            // Rule 3: non-blank and new/changed → validate as SA mobile number and normalise.
            // Accepted input formats (after digit extraction):
            //   27XXXXXXXXX (11 digits) — covers both "+27XXXXXXXXX" and "27XXXXXXXXX" inputs
            //   0XXXXXXXXX  (10 digits) — standard SA local format
            // After normalisation the first two digits of the 10-digit form must be 06, 07, or 08.
            val normalised = when {
                rawDigits.length == 11 && rawDigits.startsWith("27") -> "0${rawDigits.substring(2)}"
                rawDigits.length == 10 && rawDigits.startsWith("0")   -> rawDigits
                else -> throw ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "eWallet number must be a valid South African mobile number")
            }
            val prefix2 = normalised.substring(0, 2)
            if (prefix2 != "06" && prefix2 != "07" && prefix2 != "08") {
                throw ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "eWallet number must be a valid South African mobile number")
            }
            bank.accountId = normalised
        } else {
            // Non-EWALLET: accountId, name, branchCode are all required.
            if (bank.accountId.isNullOrBlank()) {
                throw ResponseStatusException(HttpStatus.BAD_REQUEST, "Bank account ID is required")
            }
            if (bank.name.isNullOrBlank()) {
                throw ResponseStatusException(HttpStatus.BAD_REQUEST, "Bank name is required")
            }
            if (bank.branchCode.isNullOrBlank()) {
                throw ResponseStatusException(HttpStatus.BAD_REQUEST, "Bank branch code is required")
            }
        }
    }

    private fun fomatMobileNumber(mobileNumber: String): String {
        require(mobileNumber.length >= 9) { "Invalid mobile number" }
        val last9Digits = mobileNumber.substring(mobileNumber.length - 9)
        var mobileNumberFormmatted = last9Digits.replace("\\s".toRegex(), "")
        mobileNumberFormmatted = mobileNumberFormmatted.replace("-", "")
        return "+27$mobileNumberFormmatted"
    }

    fun getAllMissingFields(profile: UserProfile): List<String> {
        val missingAddress = getMissingFields(profile)
        val missingFields = getMissingMandatoryFields(profile, userConfig)
        missingFields.addAll(missingAddress)
        return missingFields
    }

    // ADR-026 Phase 2: MCP gate moved to UserMcpController. This method is now ungated —
    // it delegates to the ungated findUserByPhone (also ungated after Phase 2).
    fun getAllMissingFields(mobileNumber: String): List<String> {
        return findUserByPhone(mobileNumber)?.let {
            getAllMissingFields(it)
        } ?: emptyList()
    }

    /**
     * Returns a list of missing mandatory field names for the given profile and userConfig.
     */
    private fun getMissingMandatoryFields(
        profile: UserProfile?,
        userConfig: MutableList<UserConfig?>?
    ): MutableList<String> {
        if (profile == null || userConfig == null) return mutableListOf<String>()
        return userConfig.stream()
            .filter { it: UserConfig? -> it!!.label == profile.description }
            .flatMap<FieldSpec?> { config: UserConfig? -> Stream.of<FieldSpec?>(*config!!.mandatoryFields.toTypedArray<FieldSpec?>()) }
            .filter { it: FieldSpec? -> profile.tag == null || profile.tag.get(it!!.name) == null }
            .map<String>(FieldSpec::name)
            .collect(Collectors.toList())
    }

    private fun getMissingFields(userProfile: UserProfile): MutableList<String> {
        val missingFields: MutableList<String> = ArrayList<String>()
        if (userProfile.description == null || userProfile.description!!.isBlank()) {
            missingFields.add("description")
        }
        if (userProfile.address == null || userProfile.address!!.isBlank()) {
            missingFields.add("address")
        }
        if (userProfile.latitude == 0.0 || userProfile.longitude == 0.0) {
            missingFields.add("geo coordinates")
        }
        if (userProfile.name == null || userProfile.name!!.isBlank()) {
            missingFields.add("name")
        }
        if (userProfile.imageUrl == null || userProfile.imageUrl!!.isBlank()) {
            missingFields.add("Profile Picture")
        }

        // ...add other checks as needed...
        return missingFields
    }

}