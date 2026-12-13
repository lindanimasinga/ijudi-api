package io.curiousoft.izinga.messaging.zoomconnectsms;

import io.curiousoft.izinga.messaging.logging.MaskingHttpLogger;
import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import okhttp3.logging.HttpLoggingInterceptor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import retrofit2.Retrofit;
import retrofit2.converter.gson.GsonConverterFactory;

import java.util.concurrent.TimeUnit;

/**
 * Builds a Retrofit-backed {@link ZoomSMSService}.
 *
 * <p>The OkHttp client adds two interceptors in order:
 * <ol>
 *   <li><b>URL-rewriting interceptor</b> – rewrites the host to {@code www.zoomconnect.com}
 *       and appends the {@code email} and {@code token} query parameters.  The actual HTTP
 *       request is sent with these credentials in the URL.</li>
 *   <li><b>Logging interceptor</b> ({@link HttpLoggingInterceptor} at {@code Level.BODY}) –
 *       added AFTER the URL-rewriting interceptor so it logs the final request (with token and
 *       email visible in the URL).  {@link MaskingHttpLogger} replaces the values of those
 *       query parameters with {@code [REDACTED]} in every log line before writing to SLF4J.
 *       Sensitive header values are masked by {@code redactHeader}.  Response bodies are
 *       logged at INFO (CEO decision 2026-12-12) with phone numbers masked.  Sending
 *       behaviour and response-body readability for Retrofit are unaffected.</li>
 * </ol>
 */
public final class ZoomSMSFactory {

    private static final Logger LOGGER = LoggerFactory.getLogger(ZoomSMSFactory.class);

    public static ZoomSMSService createZoomSMSService(String email, String token) {
        OkHttpClient.Builder builder = new OkHttpClient.Builder();
        builder.readTimeout(20, TimeUnit.SECONDS);
        builder.connectTimeout(20, TimeUnit.SECONDS);

        // Interceptor 1: rewrite host to www.zoomconnect.com and append credentials.
        builder.addInterceptor(chain -> chain.proceed(chain.request()
                .newBuilder()
                .url(new HttpUrl.Builder()
                        .scheme("https")
                        .host("www.zoomconnect.com")
                        .encodedPath(chain.request().url().encodedPath())
                        .addQueryParameter("email", email)
                        .addQueryParameter("token", token)
                        .build())
                .build())
        );

        // Interceptor 2: logging.  Added AFTER URL-rewriting interceptor so it sees the final URL.
        builder.addInterceptor(buildLoggingInterceptor(LOGGER));

        OkHttpClient client = builder.build();
        return new Retrofit.Builder()
                .client(client)
                .baseUrl(ZoomSMSService.ZOOM_API_URL)
                .addConverterFactory(GsonConverterFactory.create())
                .build()
                .create(ZoomSMSService.class);
    }

    /**
     * Builds the shared logging interceptor.
     * Package-private to allow direct use in tests (interceptor-level MockWebServer / chain tests).
     *
     * @param logger the SLF4J logger to forward lines to
     */
    static HttpLoggingInterceptor buildLoggingInterceptor(Logger logger) {
        HttpLoggingInterceptor interceptor = new HttpLoggingInterceptor(new MaskingHttpLogger(logger));
        interceptor.setLevel(HttpLoggingInterceptor.Level.BODY);
        // Mask sensitive request and response header values with "██" before they reach
        // MaskingHttpLogger.  The header names are still visible in the log.
        interceptor.redactHeader("Authorization");
        interceptor.redactHeader("Cookie");
        interceptor.redactHeader("Set-Cookie");
        interceptor.redactHeader("X-Auth-Token");
        interceptor.redactHeader("X-Api-Key");
        interceptor.redactHeader("Api-Key");
        interceptor.redactHeader("Apikey");
        interceptor.redactHeader("Token");
        return interceptor;
    }
}
