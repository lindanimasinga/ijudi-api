package io.curiousoft.izinga.messaging.logging;

import okhttp3.logging.HttpLoggingInterceptor;
import org.slf4j.Logger;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Custom {@link HttpLoggingInterceptor.Logger} used by both
 * {@code WhatsAppFactory} and {@code ZoomSMSFactory}.
 *
 * <p>Each log line produced by {@link okhttp3.logging.HttpLoggingInterceptor} passes
 * through this logger, which applies two transformations before forwarding to SLF4J at INFO:
 *
 * <ol>
 *   <li><b>Query-parameter redaction</b>: replaces the VALUE of any query parameter whose name
 *       (case-insensitive) matches {@code token}, {@code access_token}, {@code api_key},
 *       {@code apikey}, {@code key}, {@code secret}, {@code password}, or {@code email} with
 *       {@code [REDACTED]}.  The parameter name is preserved; the actual HTTP request URL is
 *       never modified.</li>
 *   <li><b>Phone-number masking</b>: replaces any run of 9 or more consecutive digits,
 *       optionally preceded by {@code +}, with {@code ...} followed by the last 4 digits
 *       (e.g. {@code +27831234847} → {@code ...4847}).  Applied to every log line so that
 *       phone numbers embedded in request/response bodies are never stored in CloudWatch.
 *       The pattern does NOT mangle wamid strings (e.g.
 *       {@code wamid.HBgLNDI3ODMxMjM0ODQ3}) because base64 characters are interspersed
 *       with letters and never produce a run of 9+ consecutive digits.</li>
 * </ol>
 *
 * <p>Sensitive request/response headers (Authorization, Cookie, etc.) are handled separately
 * by {@link HttpLoggingInterceptor#redactHeader(String)} which replaces their values with
 * {@code ██} before the line reaches this logger, so no token value ever arrives here.
 *
 * <p>CEO decision 2026-12-12: request and response bodies are logged at INFO (not DEBUG).
 * The masking above ensures user phone numbers and URL credentials do not appear in
 * prod CloudWatch even though bodies are present.
 */
public final class MaskingHttpLogger implements HttpLoggingInterceptor.Logger {

    /**
     * Regex matching a query-parameter assignment where the name is a known secret.
     * Group 1 = separator ({@code ?} or {@code &}),
     * Group 2 = parameter name,
     * Group 3 = parameter value (up to next {@code &}, whitespace, or {@code #}).
     */
    static final Pattern QUERY_PARAM_PATTERN = Pattern.compile(
            "(?i)([?&])(token|access_token|api_key|apikey|key|secret|password|email)=([^&\\s#]*)");

    /**
     * Regex matching a run of 9+ consecutive digits, optionally preceded by a literal {@code +}.
     * Base64 characters in wamid values are interspersed with letters and therefore never trigger
     * this pattern.
     */
    static final Pattern PHONE_PATTERN = Pattern.compile("\\+?\\d{9,}");

    private final Logger delegate;

    public MaskingHttpLogger(Logger delegate) {
        this.delegate = delegate;
    }

    /**
     * Called by {@link HttpLoggingInterceptor} for every output line.
     * Applies query-param redaction then phone masking before forwarding to SLF4J at INFO.
     */
    @Override
    public void log(String message) {
        delegate.info(maskPhoneNumbers(redactQueryParams(message)));
    }

    /**
     * Replaces the VALUE of any secret query parameter in {@code line} with {@code [REDACTED]}.
     * The parameter name and URL structure are preserved.  Has no effect on lines that contain
     * no query parameters.
     *
     * @param line a single log line from {@link HttpLoggingInterceptor}; never {@code null}
     * @return the line with secret param values replaced
     */
    public static String redactQueryParams(String line) {
        Matcher m = QUERY_PARAM_PATTERN.matcher(line);
        return m.replaceAll(match -> match.group(1) + match.group(2) + "=[REDACTED]");
    }

    /**
     * Replaces every run of 9+ consecutive digits (optionally preceded by {@code +}) with
     * {@code ...} followed by the last 4 digits.
     *
     * <p>Examples:
     * <ul>
     *   <li>{@code +27831234847} → {@code ...4847}</li>
     *   <li>{@code 0831234847} → {@code ...4847}</li>
     *   <li>{@code 831234847} → {@code ...4847}</li>
     *   <li>{@code wamid.HBgLNDI3ODMxMjM0ODQ3} → unchanged (no 9-digit run)</li>
     *   <li>Short strings without a 9+ digit run → unchanged</li>
     * </ul>
     *
     * @param line a single log line; may be {@code null} (returned as empty string)
     * @return the line with phone numbers masked
     */
    public static String maskPhoneNumbers(String line) {
        if (line == null) return "";
        Matcher m = PHONE_PATTERN.matcher(line);
        return m.replaceAll(match -> {
            String s = match.group();
            return "..." + s.substring(s.length() - 4);
        });
    }
}
