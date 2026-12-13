package io.curiousoft.izinga.messaging.logging;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Unit tests for {@link MaskingHttpLogger} static helper methods.
 *
 * <p>Covers REQ-02 (query-parameter redaction), REQ-04 (phone-number masking),
 * and the wamid guard (CEO decision 2026-12-12).
 *
 * <p>Uses JUnit 5 (izinga-messaging module convention).
 */
class MaskingHttpLoggerTest {

    // ── redactQueryParams ─────────────────────────────────────────────────────

    @Test
    void testRedactQueryParams_token() {
        String line = "--> POST https://www.zoomconnect.com/app/api/rest/v1/sms/send?token=abc123&other=value";
        String result = MaskingHttpLogger.redactQueryParams(line);
        assertFalse(result.contains("abc123"), "token value must be redacted");
        assertTrue(result.contains("token=[REDACTED]"), "token param must be replaced with [REDACTED]");
        assertTrue(result.contains("other=value"), "non-secret params must be unchanged");
    }

    @Test
    void testRedactQueryParams_email() {
        String line = "--> POST https://www.zoomconnect.com/sms/send?email=user@example.com&token=abc123";
        String result = MaskingHttpLogger.redactQueryParams(line);
        assertFalse(result.contains("user@example.com"), "email value must be redacted");
        assertTrue(result.contains("email=[REDACTED]"), "email param must be replaced with [REDACTED]");
        assertFalse(result.contains("abc123"), "token value must also be redacted");
        assertTrue(result.contains("token=[REDACTED]"), "token param must be replaced with [REDACTED]");
    }

    @Test
    void testRedactQueryParams_accessToken() {
        String line = "https://api.example.com/data?access_token=secret-value";
        String result = MaskingHttpLogger.redactQueryParams(line);
        assertFalse(result.contains("secret-value"), "access_token value must be redacted");
        assertTrue(result.contains("access_token=[REDACTED]"));
    }

    @Test
    void testRedactQueryParams_apiKey() {
        String line = "https://api.example.com/data?api_key=my-key-123";
        String result = MaskingHttpLogger.redactQueryParams(line);
        assertFalse(result.contains("my-key-123"), "api_key value must be redacted");
        assertTrue(result.contains("api_key=[REDACTED]"));
    }

    @Test
    void testRedactQueryParams_apikey_caseInsensitive() {
        // Both 'apikey' and 'APIKEY' must be matched case-insensitively
        String line = "https://api.example.com/data?APIKEY=my-key-456";
        String result = MaskingHttpLogger.redactQueryParams(line);
        assertFalse(result.contains("my-key-456"), "APIKEY value must be redacted");
        assertTrue(result.contains("APIKEY=[REDACTED]"));
    }

    @Test
    void testRedactQueryParams_key() {
        String line = "https://api.example.com/data?key=supersecretkey";
        String result = MaskingHttpLogger.redactQueryParams(line);
        assertFalse(result.contains("supersecretkey"), "key value must be redacted");
        assertTrue(result.contains("key=[REDACTED]"));
    }

    @Test
    void testRedactQueryParams_secret() {
        String line = "https://api.example.com/oauth?secret=topsecret";
        String result = MaskingHttpLogger.redactQueryParams(line);
        assertFalse(result.contains("topsecret"), "secret value must be redacted");
        assertTrue(result.contains("secret=[REDACTED]"));
    }

    @Test
    void testRedactQueryParams_password() {
        String line = "https://api.example.com/login?password=hunter2";
        String result = MaskingHttpLogger.redactQueryParams(line);
        assertFalse(result.contains("hunter2"), "password value must be redacted");
        assertTrue(result.contains("password=[REDACTED]"));
    }

    @Test
    void testRedactQueryParams_noSensitiveParams_unchanged() {
        String line = "--> POST https://graph.facebook.com/v23.0/123/messages (256-byte body)";
        String result = MaskingHttpLogger.redactQueryParams(line);
        assertEquals(line, result, "line with no secret params must be returned unchanged");
    }

    @Test
    void testRedactQueryParams_emptyLine() {
        assertEquals("", MaskingHttpLogger.redactQueryParams(""));
    }

    // ── maskPhoneNumbers ──────────────────────────────────────────────────────

    @Test
    void testMaskPhoneNumbers_plus27Prefix() {
        // +27831234847 is 12 chars (+ + 11 digits) → last 4 = 4847
        String result = MaskingHttpLogger.maskPhoneNumbers("+27831234847");
        assertEquals("...4847", result, "+27-prefixed phone must be masked to ...last4");
    }

    @Test
    void testMaskPhoneNumbers_zeroPrefix() {
        // 0831234847 is 10 digits → last 4 = 4847
        String result = MaskingHttpLogger.maskPhoneNumbers("0831234847");
        assertEquals("...4847", result, "0-prefixed phone must be masked to ...last4");
    }

    @Test
    void testMaskPhoneNumbers_bareNineDigits() {
        // 831234847 is exactly 9 digits → last 4 = 4847
        String result = MaskingHttpLogger.maskPhoneNumbers("831234847");
        assertEquals("...4847", result, "9-digit bare phone must be masked");
    }

    @Test
    void testMaskPhoneNumbers_phoneInJson() {
        String body = "{\"to\":\"+27831234847\",\"type\":\"text\",\"text\":{\"body\":\"Hello\"}}";
        String result = MaskingHttpLogger.maskPhoneNumbers(body);
        assertFalse(result.contains("27831234847"), "phone in JSON body must be masked");
        assertTrue(result.contains("...4847"), "masked value must be ...4847");
        // Non-phone parts must be unchanged
        assertTrue(result.contains("\"to\":"), "JSON key must be preserved");
        assertTrue(result.contains("Hello"), "non-phone text must be preserved");
    }

    @Test
    void testMaskPhoneNumbers_noPhones_unchanged() {
        // AC-07: string containing no run of 9+ digits is returned unchanged
        String line = "Authorization: ██";
        String result = MaskingHttpLogger.maskPhoneNumbers(line);
        assertEquals(line, result, "line with no 9+ digit run must be returned unchanged");
    }

    @Test
    void testMaskPhoneNumbers_shortRun_unchanged() {
        // 8 consecutive digits — below the 9-digit threshold
        String line = "ref=12345678";
        assertEquals(line, MaskingHttpLogger.maskPhoneNumbers(line), "8-digit run must NOT be masked");
    }

    @Test
    void testMaskPhoneNumbers_wamidNotMangled() {
        // A realistic Meta wamid contains base64 chars interspersed with letters —
        // no run of 9+ consecutive digits; it must pass through unchanged.
        String wamid = "wamid.HBgLNDI3ODMxMjM0ODQ3FgIyEzgxMjM0ODQ3";
        String body = "{\"messages\":[{\"id\":\"" + wamid + "\"}]}";
        String result = MaskingHttpLogger.maskPhoneNumbers(body);
        assertTrue(result.contains(wamid),
                "wamid must NOT be mangled — base64 chars break any 9-digit run: wamid=" + wamid);
    }

    @Test
    void testMaskPhoneNumbers_waidMaskedButWamidUnchanged() {
        // wa_id is a real phone number (11 digits) — must be masked.
        // wamid is base64 — must not be mangled.
        String body = "{\"contacts\":[{\"wa_id\":\"27831234847\"}],"
                + "\"messages\":[{\"id\":\"wamid.HBgLNDI3ODMxMjM0ODQ3FgIyEzgxMjM0ODQ3\"}]}";
        String result = MaskingHttpLogger.maskPhoneNumbers(body);

        // wa_id phone masked
        assertFalse(result.contains("27831234847"), "wa_id phone must be masked");
        assertTrue(result.contains("...4847"), "wa_id must become ...4847");

        // wamid untouched
        assertTrue(result.contains("wamid.HBgLNDI3ODMxMjM0ODQ3FgIyEzgxMjM0ODQ3"),
                "wamid must NOT be mangled");
    }

    @Test
    void testMaskPhoneNumbers_nullInput_returnsEmpty() {
        assertEquals("", MaskingHttpLogger.maskPhoneNumbers(null));
    }

    // ── log() integration: both transforms applied in sequence ────────────────

    @Test
    void testLog_appliesQueryRedactionThenPhoneMasking() {
        // Test that redactQueryParams and maskPhoneNumbers compose correctly —
        // the same chain log() uses internally.
        String line = "--> POST https://www.zoomconnect.com/sms/send?token=abc123&to=27831234847";
        String afterParams = MaskingHttpLogger.redactQueryParams(line);
        String out = MaskingHttpLogger.maskPhoneNumbers(afterParams);

        assertFalse(out.contains("abc123"), "token value must be redacted");
        assertTrue(out.contains("token=[REDACTED]"), "token must show [REDACTED]");
        assertFalse(out.contains("27831234847"), "phone must be masked");
        assertTrue(out.contains("...4847"), "phone must show ...4847");
    }

    @Test
    void testLog_delegatesToSlf4jAtInfo() {
        // Verify that log(message) forwards the processed line to the delegate at INFO level.
        org.slf4j.Logger mockDelegate = org.mockito.Mockito.mock(org.slf4j.Logger.class);
        MaskingHttpLogger maskingLogger = new MaskingHttpLogger(mockDelegate);

        maskingLogger.log("plain log line with no secrets");

        org.mockito.Mockito.verify(mockDelegate).info("plain log line with no secrets");
    }
}
