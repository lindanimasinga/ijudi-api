package io.curiousoft.izinga.messaging.whatsapp;

import io.curiousoft.izinga.messaging.logging.MaskingHttpLogger;
import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.logging.HttpLoggingInterceptor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import retrofit2.Retrofit;
import retrofit2.converter.gson.GsonConverterFactory;

import java.util.concurrent.TimeUnit;

/**
 * Builds a Retrofit-backed {@link WhatsAppService}.
 *
 * <p>The OkHttp client adds two interceptors in order:
 * <ol>
 *   <li><b>Auth / host interceptor</b> – rewrites the host to {@code graph.facebook.com}
 *       and adds the {@code Authorization: Bearer …} header.  This interceptor modifies
 *       the outbound request; its changes are therefore visible to the logger.</li>
 *   <li><b>Logging interceptor</b> ({@link HttpLoggingInterceptor} at {@code Level.BODY}) –
 *       added AFTER the auth interceptor so it logs the final request (with the Authorization
 *       header present).  Sensitive header values are masked by {@code redactHeader};
 *       secret query parameters and phone numbers are masked by {@link MaskingHttpLogger}.
 *       Response bodies are logged at INFO (CEO decision 2026-12-12) with phone numbers
 *       masked.  Sending behaviour and response-body readability for Retrofit are unaffected:
 *       {@link HttpLoggingInterceptor} uses a non-consuming peek for body logging.</li>
 * </ol>
 */
public final class WhatsAppFactory {

    private static final Logger LOGGER = LoggerFactory.getLogger(WhatsAppFactory.class);

    public static WhatsAppService createWhatsappService(String token) {
        OkHttpClient.Builder builder = new OkHttpClient.Builder();
        builder.readTimeout(30, TimeUnit.SECONDS);
        builder.connectTimeout(30, TimeUnit.SECONDS);

        // Interceptor 1: rewrite host to graph.facebook.com and add Authorization header.
        builder.addInterceptor(chain -> chain.proceed(chain.request()
                .newBuilder()
                .url(new HttpUrl.Builder()
                        .scheme("https")
                        .host("graph.facebook.com")
                        .encodedPath(chain.request().url().encodedPath())
                        .build())
                .addHeader("Authorization", "Bearer " + token)
                .addHeader("Content-Type", "application/json")
                .build())
        );

        // Interceptor 2: logging.  Added AFTER auth interceptor so it sees the final request.
        builder.addInterceptor(buildLoggingInterceptor(LOGGER));

        OkHttpClient client = builder.build();
        return new Retrofit.Builder()
                .client(client)
                .addConverterFactory(GsonConverterFactory.create())
                .baseUrl("https://graph.facebook.com/v23.0/")
                .build()
                .create(WhatsAppService.class);
    }

    /**
     * Builds the shared logging interceptor.
     * Package-private to allow direct use in tests (interceptor-level MockWebServer / chain tests).
     *
     * @param logger the SLF4J logger to forward lines to; named after the caller class so that
     *               existing log-level configuration applies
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
