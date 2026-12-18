package io.curiousoft.izinga.messaging.whatsapp;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import okhttp3.*;
import okhttp3.logging.HttpLoggingInterceptor;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Interceptor-level integration test for {@link WhatsAppFactory}.
 *
 * <p>Uses MockWebServer to capture outbound requests and a Logback {@link ListAppender} to
 * capture log output.  Verifies:
 * <ul>
 *   <li>AC-01 / AC-08: no log event at any level contains the bearer token literal.</li>
 *   <li>AC-08: the actual HTTP request received by the server carries the full
 *       {@code Authorization} header value.</li>
 *   <li>AC-10: the response body is fully readable by the caller after the interceptor runs.</li>
 * </ul>
 */
class WhatsAppFactoryInterceptorTest {

    /** Fake bearer token used in tests — must never appear in any log event. */
    private static final String FAKE_TOKEN = "test-token-EyJhbGciOiJIUzI1NiJ9-123";

    private MockWebServer server;
    private ListAppender<ILoggingEvent> listAppender;
    private Logger factoryLogger;

    @BeforeEach
    void setUp() throws IOException {
        server = new MockWebServer();
        server.start();

        // Attach a ListAppender to the WhatsAppFactory logger so we can inspect every line.
        factoryLogger = (Logger) LoggerFactory.getLogger(WhatsAppFactory.class);
        listAppender = new ListAppender<>();
        listAppender.start();
        factoryLogger.addAppender(listAppender);
        factoryLogger.setLevel(Level.ALL); // capture DEBUG and above during the test
    }

    @AfterEach
    void tearDown() throws IOException {
        factoryLogger.detachAppender(listAppender);
        server.shutdown();
    }

    // ── AC-01 / AC-08: token never reaches logs; server receives full token ──

    /**
     * AC-01 / AC-08: When the logging interceptor processes a WhatsApp request, the bearer
     * token value must NOT appear in any log event at any level, while MockWebServer confirms
     * the outgoing request carries the full {@code Authorization} header.
     */
    @Test
    void testTokenNotLoggedButSentToServer() throws Exception {
        // Enqueue a fake 200 response from "Meta"
        server.enqueue(new MockResponse()
                .setResponseCode(200)
                .setBody("{\"messages\":[{\"id\":\"wamid.HBgLNDI3ODMxMjM0ODQ3FgIyEzgxMjM0ODQ3\"}],"
                        + "\"contacts\":[{\"wa_id\":\"27831234847\",\"input\":\"+27831234847\"}]}")
                .addHeader("Content-Type", "application/json"));

        // Build an OkHttpClient using the same logging interceptor as the factory.
        // We inject a custom Authorization header manually (as the factory's auth interceptor would).
        HttpLoggingInterceptor loggingInterceptor = WhatsAppFactory.buildLoggingInterceptor(
                LoggerFactory.getLogger(WhatsAppFactory.class));

        OkHttpClient client = new OkHttpClient.Builder()
                .addInterceptor(loggingInterceptor)
                .build();

        String requestBody = "{\"messaging_product\":\"whatsapp\",\"to\":\"+27831234847\","
                + "\"type\":\"text\",\"text\":{\"body\":\"Hello driver\"}}";

        Request request = new Request.Builder()
                .url(server.url("/v23.0/117013428039454/messages"))
                .addHeader("Authorization", "Bearer " + FAKE_TOKEN)
                .addHeader("Content-Type", "application/json")
                .post(RequestBody.create(requestBody, MediaType.parse("application/json")))
                .build();

        try (Response response = client.newCall(request).execute()) {
            // AC-10: response body must be readable after the interceptor runs
            assertNotNull(response.body(), "Response body must not be null");
            String body = response.body().string();
            assertFalse(body.isEmpty(), "Response body must be readable and non-empty after interceptor");
            assertTrue(body.contains("wamid"), "Response body content must be preserved");
        }

        // AC-08b: server received the request with the FULL Authorization header
        RecordedRequest recorded = server.takeRequest();
        String authHeader = recorded.getHeader("Authorization");
        assertNotNull(authHeader, "Authorization header must be present on the outgoing request");
        assertEquals("Bearer " + FAKE_TOKEN, authHeader,
                "Authorization header value must be sent in full (not redacted at the wire level)");

        // AC-01 / AC-08a: no log event at any level contains the token literal
        List<ILoggingEvent> events = listAppender.list;
        assertFalse(events.isEmpty(), "At least one log event must have been produced");

        for (ILoggingEvent event : events) {
            String msg = event.getFormattedMessage();
            assertFalse(msg.contains(FAKE_TOKEN),
                    "Log event must NOT contain the token literal; found in: " + msg);
        }
    }

    // ── AC-05 / CEO phone-masking: wamid untouched, wa_id masked ─────────────

    /**
     * CEO decision 2026-12-12: response body is logged at INFO with phone numbers masked.
     * The wa_id (a real phone number) must be masked; the wamid (base64) must be untouched.
     */
    @Test
    void testResponseBody_wamidUntouched_waidMasked() throws Exception {
        String responseJson = "{\"messages\":[{\"id\":\"wamid.HBgLNDI3ODMxMjM0ODQ3FgIyEzgxMjM0ODQ3\"}],"
                + "\"contacts\":[{\"wa_id\":\"27831234847\"}]}";

        server.enqueue(new MockResponse()
                .setResponseCode(200)
                .setBody(responseJson)
                .addHeader("Content-Type", "application/json"));

        HttpLoggingInterceptor loggingInterceptor = WhatsAppFactory.buildLoggingInterceptor(
                LoggerFactory.getLogger(WhatsAppFactory.class));
        OkHttpClient client = new OkHttpClient.Builder()
                .addInterceptor(loggingInterceptor)
                .build();

        Request request = new Request.Builder()
                .url(server.url("/v23.0/12345/messages"))
                .addHeader("Authorization", "Bearer " + FAKE_TOKEN)
                .addHeader("Content-Type", "application/json")
                .post(RequestBody.create("{}", MediaType.parse("application/json")))
                .build();

        try (Response response = client.newCall(request).execute()) {
            response.body().string(); // consume to ensure readable
        }

        // Inspect logged lines for phone masking behavior
        List<ILoggingEvent> events = listAppender.list;
        String allLogs = events.stream()
                .map(ILoggingEvent::getFormattedMessage)
                .reduce("", (a, b) -> a + "\n" + b);

        // wamid must be unchanged in logs (base64, no 9-digit run)
        assertTrue(allLogs.contains("wamid.HBgLNDI3ODMxMjM0ODQ3FgIyEzgxMjM0ODQ3"),
                "wamid must NOT be mangled in logs; full log:\n" + allLogs);

        // wa_id (11 digits) must be masked
        assertFalse(allLogs.contains("27831234847"),
                "wa_id phone number must be masked in logs; full log:\n" + allLogs);
        assertTrue(allLogs.contains("...4847"),
                "wa_id must appear as ...4847 in logs; full log:\n" + allLogs);
    }
}
