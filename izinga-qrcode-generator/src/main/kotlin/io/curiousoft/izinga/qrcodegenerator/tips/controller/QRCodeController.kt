package io.curiousoft.izinga.qrcodegenerator.tips.controller

import io.curiousoft.izinga.commons.repo.UserProfileRepo
import io.curiousoft.izinga.qrcodegenerator.tips.CardTheme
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
import org.springframework.web.server.ResponseStatusException
import java.io.ByteArrayOutputStream
import java.security.SecureRandom
import java.util.zip.ZipEntry
import jakarta.validation.Valid
import org.slf4j.LoggerFactory
import org.springframework.security.core.Authentication
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken

@RestController
class QRCodeController(
    @Autowired private val qrCodeService: QRCodeService,
    @Autowired private val userProfileRepo: UserProfileRepo
) {
    private val random = SecureRandom()

    companion object {
        private val log = LoggerFactory.getLogger(QRCodeController::class.java)
    }

    @GetMapping("/generateQRCodes")
    fun generateQRCodes(
        @RequestParam batchSize: Int,
        @RequestParam(required = false) heading: String?,
        @RequestParam(required = false) izingaLogo: Boolean? = true,
        @RequestParam(required = false) theme: String? = null
    ): ResponseEntity<InputStreamResource> {

        // Validate batchSize before generating anything
        if (batchSize < 1 || batchSize > 100) {
            throw ResponseStatusException(HttpStatus.BAD_REQUEST, "batchSize must be between 1 and 100")
        }

        // Resolve theme — omitted means DARK (backward-compatible)
        val resolvedTheme: CardTheme = when {
            theme == null -> CardTheme.DARK
            theme.uppercase(Locale.ROOT) == "DARK" -> CardTheme.DARK
            theme.uppercase(Locale.ROOT) == "LIGHT" -> CardTheme.LIGHT
            else -> throw ResponseStatusException(HttpStatus.BAD_REQUEST, "theme must be DARK or LIGHT")
        }

        // Build zip suffix for the filename inside the archive
        val fileSuffix = when (resolvedTheme) {
            CardTheme.DARK -> if (theme == null) "" else "_dark"
            CardTheme.LIGHT -> "_light"
        }

        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos).use { zos ->
            IntStream.range(0, batchSize).forEach { i: Int ->
                val label = generateUniqueCode()
                val uniqueUrl = "https://tips.izinga.co.za/tip?linkCode=${label}"
                val qrCodeImage = qrCodeService.generateQRCodeImage(heading, uniqueUrl, label, 450, 450, resolvedTheme)
                val entry = ZipEntry("QRCode_${i + 1}${fileSuffix}.png")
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
     *   d. Profile-existence check (SEC-LC-03): linkRequest.userId must refer to a real iZinga
     *      profile. This prevents binding a tip card to any id that has no profile, regardless of
     *      what the JWT contains.
     *      NOTE: the uid-equality guard (name == subject) that existed in commit 59cdcaa4 was
     *      incorrect — WhatsAppOtpService.createUserProfile sets profile.id = uuid (a
     *      UUID.randomUUID()), which is ALSO the Firebase uid for OTP users, so name == subject
     *      is true for real OTP-registered drivers. The authoritative check is a repository lookup.
     *      Non-admin, no profile → 403 (generic empty body).
     *      Admin, no profile → 400 "User not found".
     *   e. Already-linked check: if the code is already bound → 400 "Code already linked".
     *      Otherwise → 200 with the saved LinkCodeUser.
     *
     * Logging: INFO on every POST /linkCode attempt. Outcome tokens:
     *   SUCCESS | FORBIDDEN_WRONG_OWNER | FORBIDDEN_NO_PROFILE | USER_NOT_FOUND |
     *   ALREADY_LINKED | INVALID_INPUT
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

        // d. Profile-existence check (SEC-LC-03): the target userId must correspond to a real
        // iZinga profile. This prevents tip-card binding to a userId with no profile, regardless
        // of what the JWT looks like. For OTP drivers WhatsAppOtpService sets profile.id = uid,
        // so the old name == subject test was always true for them — replaced by this lookup.
        if (!userProfileRepo.existsById(linkRequest.userId)) {
            if (isAdmin) {
                log.info("[linkCode] principal={} outcome=USER_NOT_FOUND", caller)
                return ResponseEntity.badRequest().body("User not found")
            } else {
                log.info("[linkCode] principal={} outcome=FORBIDDEN_NO_PROFILE", caller)
                return ResponseEntity.status(HttpStatus.FORBIDDEN).build()
            }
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
