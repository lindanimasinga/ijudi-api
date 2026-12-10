package io.curiousoft.izinga.qrcodegenerator.tips

import io.curiousoft.izinga.qrcodegenerator.tips.controller.LinkCodeUserRequest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.ArgumentCaptor
import org.mockito.InjectMocks
import org.mockito.Mock
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import org.mockito.junit.jupiter.MockitoExtension

/**
 * Unit tests for linkCode normalisation in QRCodeService.
 *
 * Both [QRCodeService.getLinkedUser] and [QRCodeService.linkUser] must normalise the
 * incoming linkCode with trim() + uppercase(Locale.ROOT) before passing it to the
 * repository. This closes the case-variant shadow-binding hole: two codes that differ
 * only in case or leading/trailing whitespace are treated as the same code.
 *
 * Tests:
 *   T-10 : lowercase + padded input is normalised to trimmed uppercase in both getLinkedUser
 *          and linkUser.
 *   T-10b: getLinkedUser(" abc12 ") queries with "ABC12" (trimmed, uppercased).
 *   T-10c: linkUser() persists the normalised linkCode ("ABC12"), not the raw input.
 */
@ExtendWith(MockitoExtension::class)
class QRCodeServiceLinkCodeTest {

    @Mock
    private lateinit var linkCodeUserRepo: LinkCodeUserRepository

    @InjectMocks
    private lateinit var qrCodeService: QRCodeService

    // ── T-10b: getLinkedUser normalises the lookup key ────────────────────────────────

    /**
     * T-10: lowercase and padded input is looked up as trimmed uppercase.
     * getLinkedUser(" abc12 ") must query the repository with "ABC12".
     */
    @Test
    fun `T10b getLinkedUser normalises lowercase padded input to trimmed uppercase`() {
        val normalised = "ABC12"
        `when`(linkCodeUserRepo.findByLinkCode(normalised)).thenReturn(null)

        qrCodeService.getLinkedUser(" abc12 ")

        verify(linkCodeUserRepo).findByLinkCode(normalised)
    }

    /**
     * T-10 variant: uppercase with padding is also normalised (idempotent for already-uppercase).
     */
    @Test
    fun `T10 getLinkedUser normalises already-uppercase padded input`() {
        val normalised = "ABC12"
        `when`(linkCodeUserRepo.findByLinkCode(normalised)).thenReturn(null)

        qrCodeService.getLinkedUser("  ABC12  ")

        verify(linkCodeUserRepo).findByLinkCode(normalised)
    }

    // ── T-10c: linkUser persists normalised linkCode ──────────────────────────────────

    /**
     * T-10c: linkUser() persists the normalised (trimmed, uppercased) linkCode,
     * not the raw value from the request.
     */
    @Test
    fun `T10c linkUser persists normalised linkCode not raw input`() {
        val rawRequest = LinkCodeUserRequest("user-id", " abc12 ")
        val expectedNormalised = "ABC12"
        val savedEntity = LinkCodeUser("user-id", expectedNormalised)
        `when`(linkCodeUserRepo.save(org.mockito.ArgumentMatchers.any<LinkCodeUser>()))
            .thenReturn(savedEntity)

        qrCodeService.linkUser(rawRequest)

        val captor = ArgumentCaptor.forClass(LinkCodeUser::class.java)
        verify(linkCodeUserRepo).save(captor.capture())
        assertEquals(expectedNormalised, captor.value.linkCode,
            "Persisted linkCode must be trimmed and uppercased")
        assertEquals("user-id", captor.value.userId,
            "userId must be preserved as-is")
    }

    /**
     * T-10c variant: mixed-case linkCode is normalised to uppercase.
     */
    @Test
    fun `T10c linkUser normalises mixed-case linkCode to uppercase`() {
        val rawRequest = LinkCodeUserRequest("user-id", "AbCdE")
        val expectedNormalised = "ABCDE"
        val savedEntity = LinkCodeUser("user-id", expectedNormalised)
        `when`(linkCodeUserRepo.save(org.mockito.ArgumentMatchers.any<LinkCodeUser>()))
            .thenReturn(savedEntity)

        qrCodeService.linkUser(rawRequest)

        val captor = ArgumentCaptor.forClass(LinkCodeUser::class.java)
        verify(linkCodeUserRepo).save(captor.capture())
        assertEquals(expectedNormalised, captor.value.linkCode)
    }
}
