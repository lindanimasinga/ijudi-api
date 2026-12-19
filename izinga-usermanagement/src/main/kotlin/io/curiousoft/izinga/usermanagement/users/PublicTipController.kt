package io.curiousoft.izinga.usermanagement.users

import io.curiousoft.izinga.usermanagement.utils.IjudiUtils.isSAMobileNumber
import org.slf4j.LoggerFactory
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

// SEC-TIP-01: Narrow public endpoint for the anonymous tip flow (pay.izinga.co.za/tip).
//
// This endpoint deliberately opens a public read path AFTER SEC-PII-01 gated GET /user/{id}.
// It is intentionally public (no authentication required) because the tip payer is an
// anonymous member of the public scanning a QR code — they cannot supply a Bearer token.
//
// Security controls compensating for the public nature:
//  1. Response projection: returns ONLY id, name, imageUrl via TipRecipientResponse.
//     No bank details, mobileNumber, emailAddress, idNumber, address, lat/long, role, or
//     any other PII are present in the response.
//  2. SecurityConfig: explicitly permit-listed (GET, "/public/tip-recipient/{id}"),
//     placed ABOVE anyRequest(), referencing SEC-TIP-01 / SEC-PII-01.
//  3. The existing GET /user/{id} authenticated() matcher is UNCHANGED.
//
// Resolution logic mirrors UserController.findUser: the {idOrPhone} path variable is
// resolved as a mobile number if it matches the SA mobile number pattern, otherwise as a
// user id. This matches the two lookups that pay.izinga.co.za/tip performs today.
@RestController
@RequestMapping("/public/tip-recipient")
class PublicTipController(
    private val profileService: UserProfileService
) {

    private val logger = LoggerFactory.getLogger(PublicTipController::class.java)

    /**
     * GET /public/tip-recipient/{idOrPhone}
     *
     * Resolves the tip recipient by user id OR South African mobile number.
     * Returns 200 with a [TipRecipientResponse] containing ONLY id, name, imageUrl.
     * Returns 404 (empty body) when no user is found — no stack trace, no error body.
     */
    @GetMapping(value = ["/{idOrPhone}"], produces = ["application/json"])
    fun findTipRecipient(@PathVariable idOrPhone: String): ResponseEntity<TipRecipientResponse> {
        // SEC-TIP-01 / SEC-PII-01: redact phone numbers from logs — log type, not value.
        val isPhone = isSAMobileNumber(idOrPhone)
        val loggable = if (isPhone) "PHONE_REDACTED" else idOrPhone
        logger.info("Public tip-recipient lookup type={}", if (isPhone) "phone" else "id")
        val user = if (isPhone) {
            profileService.findUserByPhone(idOrPhone)
        } else {
            profileService.find(idOrPhone)
        }
        return if (user != null) {
            val id = user.id
            if (id == null) {
                logger.warn("Found user with null id for loggable={} — returning 404", loggable)
                ResponseEntity.notFound().build()
            } else {
                logger.info("Tip-recipient found id={}", id)
                ResponseEntity.ok(TipRecipientResponse(id = id, name = user.name, imageUrl = user.imageUrl))
            }
        } else {
            logger.info("Tip-recipient not found loggable={}", loggable)
            ResponseEntity.notFound().build()
        }
    }
}
