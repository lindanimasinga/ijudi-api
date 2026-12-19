package io.curiousoft.izinga.usermanagement.users

import com.fasterxml.jackson.databind.ObjectMapper
import io.curiousoft.izinga.commons.model.ProfileRoles
import io.curiousoft.izinga.commons.model.UserProfile
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.InjectMocks
import org.mockito.Mock
import org.mockito.Mockito.`when`
import org.mockito.junit.jupiter.MockitoExtension
import org.springframework.http.HttpStatus

/**
 * SEC-TIP-01 — Unit tests for [PublicTipController].
 *
 * Verifies:
 *  1. 200 lookup by user id — response body has id, name, imageUrl.
 *  2. 200 lookup by SA mobile number — resolved via findUserByPhone.
 *  3. PII safety — serialized JSON does NOT contain bank, mobileNumber, emailAddress, idNumber.
 *  4. 404 for unknown user id.
 *  5. 404 for unknown mobile number.
 *  6. 404 when found user has a null id (defensive guard).
 *
 * Note on the security (permitAll) assertion:
 * The spring-security filter-chain integration test lives in
 * PublicTipControllerSecurityTest (izinga-ordermanager) which imports the REAL SecurityConfig.
 * That test proves GET /public/tip-recipient/{id} is reachable without a Bearer token while
 * GET /user/{id} still returns 401 for anonymous callers.
 */
@ExtendWith(MockitoExtension::class)
class PublicTipControllerTest {

    @Mock
    lateinit var profileService: UserProfileService

    @InjectMocks
    lateinit var controller: PublicTipController

    private val mapper = ObjectMapper()

    // ─── helpers ──────────────────────────────────────────────────────────────

    private fun makeUser(
        id: String = "user-abc-123",
        name: String = "Sipho Nkosi",
        imageUrl: String = "https://cdn.example.com/sipho.jpg",
        mobileNumber: String = "+27831234567",
        email: String? = "sipho@example.com",
        idNumber: String? = "8001015009087"
    ): UserProfile {
        val p = UserProfile(name, UserProfile.SignUpReason.DELIVERY_DRIVER, "123 Main St", imageUrl, mobileNumber, ProfileRoles.MESSENGER)
        p.id = id
        p.emailAddress = email
        p.idNumber = idNumber
        return p
    }

    // ─── 1. Lookup by user id — 200 ──────────────────────────────────────────

    @Test
    fun `findTipRecipient by id returns 200 with id name imageUrl`() {
        val user = makeUser(id = "user-abc-123", name = "Sipho Nkosi", imageUrl = "https://cdn.example.com/sipho.jpg")
        `when`(profileService.find("user-abc-123")).thenReturn(user)

        val response = controller.findTipRecipient("user-abc-123")

        assertEquals(HttpStatus.OK, response.statusCode)
        val body = response.body!!
        assertEquals("user-abc-123", body.id)
        assertEquals("Sipho Nkosi", body.name)
        assertEquals("https://cdn.example.com/sipho.jpg", body.imageUrl)
    }

    // ─── 2. Lookup by mobile number — 200 ────────────────────────────────────

    @Test
    fun `findTipRecipient by SA mobile number routes to findUserByPhone and returns 200`() {
        // "+27831234567" matches the SA mobile regex — must route to findUserByPhone, not find()
        val user = makeUser(id = "user-phone-456", name = "Nomsa Dlamini", imageUrl = "https://cdn.example.com/nomsa.jpg")
        `when`(profileService.findUserByPhone("+27831234567")).thenReturn(user)

        val response = controller.findTipRecipient("+27831234567")

        assertEquals(HttpStatus.OK, response.statusCode)
        val body = response.body!!
        assertEquals("user-phone-456", body.id)
        assertEquals("Nomsa Dlamini", body.name)
        assertEquals("https://cdn.example.com/nomsa.jpg", body.imageUrl)
    }

    @Test
    fun `findTipRecipient by 0-prefix mobile number routes to findUserByPhone`() {
        val user = makeUser(id = "user-local-789", name = "Thabo Mokoena", imageUrl = "https://cdn.example.com/thabo.jpg", mobileNumber = "0831234567")
        `when`(profileService.findUserByPhone("0831234567")).thenReturn(user)

        val response = controller.findTipRecipient("0831234567")

        assertEquals(HttpStatus.OK, response.statusCode)
        assertEquals("user-local-789", response.body!!.id)
    }

    // ─── 3. PII safety ───────────────────────────────────────────────────────

    @Test
    fun `response JSON does not contain mobileNumber emailAddress idNumber or bank`() {
        val user = makeUser(
            id = "pii-test-user",
            name = "Test User",
            imageUrl = "https://cdn.example.com/test.jpg",
            mobileNumber = "+27831234567",
            email = "test@example.com",
            idNumber = "8001015009087"
        )
        `when`(profileService.find("pii-test-user")).thenReturn(user)

        val response = controller.findTipRecipient("pii-test-user")
        assertEquals(HttpStatus.OK, response.statusCode)

        val json = mapper.writeValueAsString(response.body)

        // Must NOT contain any PII fields
        assertFalse(json.contains("mobileNumber"), "JSON must not contain mobileNumber — PII leak: $json")
        assertFalse(json.contains("emailAddress"), "JSON must not contain emailAddress — PII leak: $json")
        assertFalse(json.contains("idNumber"), "JSON must not contain idNumber — PII leak: $json")
        assertFalse(json.contains("bank"), "JSON must not contain bank — PII leak: $json")
        assertFalse(json.contains("address"), "JSON must not contain address — PII leak: $json")
        assertFalse(json.contains("role"), "JSON must not contain role — PII leak: $json")
        assertFalse(json.contains("documents"), "JSON must not contain documents — PII leak: $json")
        assertFalse(json.contains("latitude"), "JSON must not contain latitude — PII leak: $json")
        assertFalse(json.contains("longitude"), "JSON must not contain longitude — PII leak: $json")

        // Must contain exactly these three fields
        assertNotNull(response.body?.id, "id must be present")
        assertNotNull(response.body?.name, "name must be present")
        assertNotNull(response.body?.imageUrl, "imageUrl must be present")
    }

    // ─── 4. 404 for unknown user id ───────────────────────────────────────────

    @Test
    fun `findTipRecipient returns 404 when user not found by id`() {
        `when`(profileService.find("unknown-id")).thenReturn(null)

        val response = controller.findTipRecipient("unknown-id")

        assertEquals(HttpStatus.NOT_FOUND, response.statusCode)
    }

    // ─── 5. 404 for unknown mobile number ────────────────────────────────────

    @Test
    fun `findTipRecipient returns 404 when user not found by mobile number`() {
        `when`(profileService.findUserByPhone("+27839999999")).thenReturn(null)

        val response = controller.findTipRecipient("+27839999999")

        assertEquals(HttpStatus.NOT_FOUND, response.statusCode)
    }

    // ─── 6. Defensive: null id on found user ─────────────────────────────────

    @Test
    fun `findTipRecipient returns 404 when found user has null id`() {
        val user = makeUser(id = "placeholder")
        user.id = null   // simulate a corrupted/incomplete document
        `when`(profileService.find("some-id")).thenReturn(user)

        val response = controller.findTipRecipient("some-id")

        assertEquals(HttpStatus.NOT_FOUND, response.statusCode)
    }

    // ─── 7. Response body is exactly TipRecipientResponse — no extra fields ──

    @Test
    fun `response body serializes to exactly three fields id name imageUrl`() {
        val user = makeUser(id = "shape-test", name = "Shape Test", imageUrl = "https://cdn.example.com/shape.jpg")
        `when`(profileService.find("shape-test")).thenReturn(user)

        val response = controller.findTipRecipient("shape-test")
        val json = mapper.writeValueAsString(response.body)
        val tree = mapper.readTree(json)

        assertEquals(3, tree.size(), "TipRecipientResponse must have exactly 3 fields but was: $json")
        assertNotNull(tree.get("id"), "id field must be present")
        assertNotNull(tree.get("name"), "name field must be present")
        assertNotNull(tree.get("imageUrl"), "imageUrl field must be present")
    }
}
