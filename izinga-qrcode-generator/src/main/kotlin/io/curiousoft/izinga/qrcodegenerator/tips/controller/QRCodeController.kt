package io.curiousoft.izinga.qrcodegenerator.tips.controller

import io.curiousoft.izinga.qrcodegenerator.tips.LinkCodeUser
import org.springframework.web.bind.annotation.RestController
import org.springframework.beans.factory.annotation.Autowired
import io.curiousoft.izinga.qrcodegenerator.tips.QRCodeService
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.http.ResponseEntity
import org.springframework.core.io.InputStreamResource
import java.util.zip.ZipOutputStream
import java.util.stream.IntStream
import java.io.ByteArrayInputStream
import java.lang.StringBuilder
import java.util.Locale
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.util.StreamUtils
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import java.io.ByteArrayOutputStream
import java.security.SecureRandom
import java.util.zip.ZipEntry
import jakarta.validation.Valid
import org.slf4j.LoggerFactory
import org.springframework.security.core.Authentication
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken

@RestController
class QRCodeController(@Autowired private val qrCodeService: QRCodeService) {
    private val random = SecureRandom()

    companion object {
        private val log = LoggerFactory.getLogger(QRCodeController::class.java)
    }

    @GetMapping("/generateQRCodes")
    fun generateQRCodes(@RequestParam batchSize: Int, @RequestParam(required = false) heading: String?, @RequestParam(required = false) izingaLogo: Boolean? = true): ResponseEntity<InputStreamResource> {
        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos).use { zos ->
            IntStream.range(0, batchSize).forEach { i: Int ->
                val label = generateUniqueCode()
                val uniqueUrl = "https://tips.izinga.co.za/tip?linkCode=${label}"
                val qrCodeImage = qrCodeService.generateQRCodeImage(heading, uniqueUrl, label, 450, 450)
                val entry = ZipEntry("QRCode_" + (i + 1) + ".png")
                entry.size = qrCodeImage!!.size.toLong()
                zos.putNextEntry(entry)
                StreamUtils.copy(ByteArrayInputStream(qrCodeImage), zos)
                zos.closeEntry()
            }
            zos.finish()
        }

        val bais = ByteArrayInputStream(baos.toByteArray())
        val headers = HttpHeaders().apply {
            add(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=qrcodes.zip")
            add(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_OCTET_STREAM_VALUE)
        }
        return ResponseEntity.ok()
            .headers(headers)
            .contentLength(baos.size().toLong())
            .body(InputStreamResource(bais))
    }

    /**
     * POST /linkCode — binds an unlinked QR tip card to a user profile.
     *
     * Security:
     *   - Anonymous callers are rejected with 401 at the SecurityConfig filter chain (SEC-LC-01)
     *     before this handler is ever reached.
     *   - This handler enforces ownership and profile-presence after the filter chain admits
     *     the authenticated request.
     *
     * Checks (in order):
     *   a. @Valid @RequestBody: @field:NotBlank on userId and linkCode — blank/whitespace → 400.
     *   b. Authentication must be a JwtAuthenticationToken — anything else → 403.
     *   c. Caller is authorised if they have ROLE_ADMIN, OR authentication.name == linkRequest.userId.
     *      STORE_ADMIN and MESSENGER_ADMIN receive no special access here. → 403 if neither.
     *   d. No-profile guard (SEC-LC-03): for a non-ADMIN caller, if authentication.name equals
     *      jwt.subject the caller has no iZinga profile (FirebaseJwtAuthenticationConverter falls
     *      back to the Firebase uid when no profile matches). Without this guard a profile-less
     *      token holder could bind a card to their own Firebase uid and receive tips. → 403.
     *   e. Already-linked check: if the code is already bound → 400 "Code already linked".
     *      Otherwise → 200 with the saved LinkCodeUser.
     *
     * Logging: INFO on every POST /linkCode attempt. Outcome tokens:
     *   SUCCESS | FORBIDDEN_WRONG_OWNER | FORBIDDEN_NO_PROFILE | ALREADY_LINKED | INVALID_INPUT
     * linkCode is never logged at INFO (DEBUG at most). Phone numbers are never logged.
     */
    @PostMapping("/linkCode")
    fun linkCodeToUser(
        authentication: Authentication?,
        @Valid @RequestBody linkRequest: LinkCodeUserRequest
    ): ResponseEntity<Any> {
        val caller = authentication?.name ?: "anonymous"

        // b. Must be a JwtAuthenticationToken. Anonymous access is blocked by SecurityConfig
        // (SEC-LC-01) before this handler runs; this guard covers non-JWT token types.
        val jwtAuth = authentication as? JwtAuthenticationToken
            ?: run {
                log.info("[linkCode] principal={} outcome=FORBIDDEN_WRONG_OWNER", caller)
                return ResponseEntity.status(HttpStatus.FORBIDDEN).build()
            }

        val isAdmin = jwtAuth.authorities.any { it.authority == "ROLE_ADMIN" }

        // c. Ownership check: ADMIN or self (name == userId in request body).
        if (!isAdmin && jwtAuth.name != linkRequest.userId) {
            log.info("[linkCode] principal={} outcome=FORBIDDEN_WRONG_OWNER", caller)
            return ResponseEntity.status(HttpStatus.FORBIDDEN).build()
        }

        // d. No-profile guard (SEC-LC-03): name == subject means FirebaseJwtAuthenticationConverter
        // found no profile for this token — it fell back to the raw Firebase uid as principal name.
        // Profile IDs are UUID v4; Firebase uids are distinct alphanumeric strings, so a match
        // means no profile exists. Deny to prevent tip-card binding by profile-less callers.
        if (!isAdmin && jwtAuth.name == jwtAuth.token.subject) {
            log.info("[linkCode] principal={} outcome=FORBIDDEN_NO_PROFILE", caller)
            return ResponseEntity.status(HttpStatus.FORBIDDEN).build()
        }

        // e. Existing behaviour: check if code already linked, then save.
        return qrCodeService.getLinkedUser(linkRequest.linkCode)?.let {
            log.info("[linkCode] principal={} outcome=ALREADY_LINKED", caller)
            ResponseEntity.badRequest().body("Code already linked")
        } ?: run {
            log.info("[linkCode] principal={} outcome=SUCCESS", caller)
            ResponseEntity.ok(qrCodeService.linkUser(linkRequest))
        }
    }

    @GetMapping("/linkCode/{code}")
    fun getLinkCodeUser(@PathVariable code: String): LinkCodeUser? {
        return qrCodeService.getLinkedUser(code)
    }

    fun generateUniqueCode(): String {
        val characters = "ABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789"
        val sb = StringBuilder()
        while (sb.length < 5) {
            sb.append(characters[random.nextInt(characters.length)])
        }
        return sb.substring(0, 5).uppercase(Locale.getDefault())
    }
}
