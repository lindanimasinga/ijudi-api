package io.curiousoft.izinga.messaging.zoomconnectsms;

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
 * Interceptor-level integration test for {@link ZoomSMSFactory}.
 *
 * <p>Uses MockWebServer to capture outbound requests and a Logback {@link ListAppender} to
 * capture log output.  Verifies:
 * <ul>
 *   <li>AC-03 / AC-09: the ZoomConnect token and email values are redacted in all log events.</li>
 *   <li>AC-09: the actual HTTP request received by the server carries the original
 *       {@code token} and {@code email} query parameters unchanged.</li>
 *   <li>AC-10: the response body is fully readable by the caller after the interceptor runs.</li>
 * </ul>
 */
class ZoomSMSFactoryInterceptorTest {

    /** Fake credentials used in tests — must never appear in any log event. */
    private static final String FAKE_TOKEN = "zoom-token-XYZ789-test";
    private static final String FAKE_EMAIL = "noreply-test@izinga.co.za";

    private MockWebServer server;
    private ListAppender<ILoggingEvent> listAppender;
    private Logger factoryLogger;

    @BeforeEach
    void setUp() throws IOException {
        server = new MockWebServer();
        server.start();

        factoryLogger = (Logger) LoggerFactory.getLogger(ZoomSMSFactory.class);
        listAppender = new ListAppender<>();
        listAppender.start();
        factoryLogger.addAppender(listAppender);
        factoryLogger.setLevel(Level.ALL);
    }

    @AfterEach
    void tearDown() throws IOException {
        factoryLogger.detachAppender(listAppender);
        server.shutdown();
    }

    /**
     * AC-03 / AC-09: token and email values must NOT appear in any log event; MockWebServer
     * confirms the request was sent with the original query parameters intact.
     */
    @Test
    void testTokenAndEmailNotLoggedButSentToServer() throws Exception {
        server.enqueue(new MockResponse()
                .setResponseCode(200)
                .setBody("{\"success\":true}")
                .addHeader("Content-Type", "application/json"));

        // Build the logging interceptor directly (same as factory would use).
        HttpLoggingInterceptor loggingInterceptor = ZoomSMSFactory.buildLoggingInterceptor(
                LoggerFactory.getLogger(ZoomSMSFactory.class));

        OkHttpClient client = new OkHttpClient.Builder()
                .addInterceptor(loggingInterceptor)
                .build();

        // Build a request URL that includes token and email params (as the factory's
        // URL-rewriting interceptor would add them).
        HttpUrl url = server.url("/app/api/rest/v1/sms/send").newBuilder()
                .addQueryParameter("token", FAKE_TOKEN)
                .addQueryParameter("email", FAKE_EMAIL)
                .build();

        String requestBody = "{\"message\":\"Hello +27831234847\",\"toNumber\":\"+27831234847\"}";
        Request request = new Request.Builder()
                .url(url)
                .addHeader("Content-Type", "application/json")
                .post(RequestBody.create(requestBody, MediaType.parse("application/json")))
                .build();

        try (Response response = client.newCall(request).execute()) {
            // AC-10: response body must remain readable after the interceptor runs
            assertNotNull(response.body(), "Response body must not be null");
            String body = response.body().string();
            assertFalse(body.isEmpty(), "Response body must be non-empty and readable after interceptor");
            assertTrue(body.contains("success"), "Response body content must be preserved");
        }

        // AC-09b: server received the request with the original query params intact.
        // RecordedRequest.getPath() returns the percent-encoded path; decode before asserting
        // so that the @ in the email address (encoded as %40) matches correctly.
        RecordedRequest recorded = server.takeRequest();
        String receivedPath = recorded.getPath();
        assertNotNull(receivedPath, "Recorded request path must not be null");
        String decodedPath = java.net.URLDecoder.decode(receivedPath, java.nio.charset.StandardCharsets.UTF_8);
        assertTrue(decodedPath.contains("token=" + FAKE_TOKEN),
                "Full token value must be present in the actual HTTP request to ZoomConnect; decodedPath=" + decodedPath);
        assertTrue(decodedPath.contains("email=" + FAKE_EMAIL),
                "Full email value must be present in the actual HTTP request to ZoomConnect; decodedPath=" + decodedPath);

        // AC-03 / AC-09a: no log event at any level contains the token or email literal
        List<ILoggingEvent> events = listAppender.list;
        assertFalse(events.isEmpty(), "At least one log event must have been produced");

        for (ILoggingEvent event : events) {
            String msg = event.getFormattedMessage();
            assertFalse(msg.contains(FAKE_TOKEN),
                    "Log event must NOT contain the token literal; found in: " + msg);
            assertFalse(msg.contains(FAKE_EMAIL),
                    "Log event must NOT contain the email literal; found in: " + msg);
        }
    }

    /**
     * AC-06 / phone-masking: phone numbers in the request body must be masked in logs;
     * the actual bytes sent to ZoomConnect must carry the original phone number.
     */
    @Test
    void testPhoneInBodyMaskedInLogsButSentUnchanged() throws Exception {
        server.enqueue(new MockResponse().setResponseCode(200).setBody("{\"success\":true}"));

        HttpLoggingInterceptor loggingInterceptor = ZoomSMSFactory.buildLoggingInterceptor(
                LoggerFactory.getLogger(ZoomSMSFactory.class));
        OkHttpClient client = new OkHttpClient.Builder()
                .addInterceptor(loggingInterceptor)
                .build();

        HttpUrl url = server.url("/app/api/rest/v1/sms/send").newBuilder()
                .addQueryParameter("token", FAKE_TOKEN)
                .addQueryParameter("email", FAKE_EMAIL)
                .build();

        String phoneInBody = "+27831234847";
        String requestBody = "{\"message\":\"Your order is ready\",\"toNumber\":\"" + phoneInBody + "\"}";
        Request request = new Request.Builder()
                .url(url)
                .post(RequestBody.create(requestBody, MediaType.parse("application/json")))
                .build();

        try (Response response = client.newCall(request).execute()) {
            response.body().string();
        }

        // Server received the request with the original phone number in the body
        RecordedRequest recorded = server.takeRequest();
        String sentBody = recorded.getBody().readUtf8();
        assertTrue(sentBody.contains(phoneInBody),
                "Original phone number must be in the bytes sent to server; body=" + sentBody);

        // But logs must show the masked version
        List<ILoggingEvent> events = listAppender.list;
        String allLogs = events.stream()
                .map(ILoggingEvent::getFormattedMessage)
                .reduce("", (a, b) -> a + "\n" + b);

        assertFalse(allLogs.contains("27831234847"),
                "Full phone number must NOT appear in logs; full log:\n" + allLogs);
        assertTrue(allLogs.contains("...4847"),
                "Masked phone number (...4847) must appear in logs; full log:\n" + allLogs);
    }
}
