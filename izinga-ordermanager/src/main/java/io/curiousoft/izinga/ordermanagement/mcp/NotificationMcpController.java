package io.curiousoft.izinga.ordermanagement.mcp;

import io.curiousoft.izinga.commons.model.ProfileRoles;
import io.curiousoft.izinga.commons.model.UserProfile;
import io.curiousoft.izinga.commons.security.AgentIdentityAuditLog;
import io.curiousoft.izinga.commons.security.AgentIdentityAuditService;
import io.curiousoft.izinga.commons.security.CallerIdentityContext;
import io.curiousoft.izinga.commons.security.CallerIdentityViolationException;
import io.curiousoft.izinga.messaging.whatsapp.WhatsappNotificationService;
import io.curiousoft.izinga.messaging.whatsapp.lines.Audience;
import io.curiousoft.izinga.ordermanagement.security.StoreScopeContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.beans.factory.annotation.Value;

/**
 * ADR-029: MCP controller for WhatsApp outbound notification tools.
 *
 * <p>Owns three tools:
 * <ul>
 *   <li>{@code send_landing_options_notification} — requires an authenticated scope token;
 *       routes via the caller's audience and permitted store ID so the correct branded
 *       WhatsApp line is used (multi-line support, REQ-23).</li>
 *   <li>{@code send_shop_options_notification} — explicitly public ({@link McpPublicTool});
 *       accepts tokenless calls and always routes via the main customer WhatsApp line.</li>
 *   <li>{@code send_profile_link_notification} — ADR-029 amendment; requires an authenticated
 *       scope token; routes the correct profile portal template to the caller based on their
 *       persisted role. No input parameters — the backend decides the template and destination.</li>
 * </ul>
 * </p>
 *
 * <h3>Gate ordering</h3>
 * <ul>
 *   <li>send_landing_options_notification / send_profile_link_notification: SEC-MCP-01
 *       null-audience hard reject (with audit + throw) before any downstream call.</li>
 *   <li>send_shop_options_notification: {@link McpPublicTool} — no identity gate applied.</li>
 * </ul>
 *
 * <h3>Trolley Assistant detection (C-03)</h3>
 * <p>{@link #TROLLEY_ASSISTANT_KEYS} contains the canonical identifier strings used to detect
 * the Trolley Assistant sub-type within the MESSENGER role. Any MESSENGER whose persisted
 * {@link UserProfile#getDescription()} (case-insensitive) matches one of these keys is treated
 * as a Trolley Assistant and receives the earn-portal link instead of the driver-portal link.</p>
 *
 * <h3>R5 compliance</h3>
 * <p>This class depends on {@link WhatsappNotificationService}, {@link McpCaller}, and
 * {@link AgentIdentityAuditService} (services/components), never on any {@code *Repo} or
 * {@code *Repository} type directly.</p>
 */
@McpToolController
public class NotificationMcpController {

    private static final Logger LOG = LoggerFactory.getLogger(NotificationMcpController.class);

    // ---- Exact refusal message literals (must match CallerIdentityValidator.kt) -----------

    static final String UNAUTHENTICATED_MESSAGE =
        "IDENTITY_REFUSAL: This tool requires an authenticated scope token. " +
        "Unauthenticated or tokenless requests are not permitted on the MCP surface. " +
        "Please contact iZinga support if you need further help.";

    // ---- Template names (ADR-029 amendment) ---------------------------------------------

    /** Profile-link template for MESSENGER and MESSENGER_ADMIN roles (driver portal). */
    static final String TEMPLATE_DRIVER_PROFILE = "izinga_driver_profile_link";

    /** Profile-link template for AMBASSADOR role (ambassador portal). */
    static final String TEMPLATE_AMBASSADOR_PROFILE = "izinga_ambassador_profile_link";

    /** Profile-link template for all other roles (earn portal — CUSTOMER, STORE, STORE_ADMIN,
     *  REFERRAL_PARTNER, ADMIN, and Trolley Assistants). C-01: ADMIN → earn per CEO decision. */
    static final String TEMPLATE_EARN_PROFILE = "izinga_earn_profile_link";

    // ---- C-03: Trolley Assistant shared constant ----------------------------------------

    /**
     * C-03: Canonical keys used to identify Trolley Assistant profiles.
     *
     * <p>Trolley Assistants are {@link ProfileRoles#MESSENGER} role users whose
     * {@link UserProfile#getDescription()} (case-insensitive) matches one of these strings:
     * <ul>
     *   <li>{@code "Trolley Assistant"} — the UserConfig {@code label} value</li>
     *   <li>{@code "TROLLEY_ASSISATNT"} — the UserConfig {@code name} as it exists in the database
     *       (note the typo: "ASSISATNT" not "ASSISTANT")</li>
     *   <li>{@code "TROLLEY_ASSISTANT"} — the correctly spelled variant, also accepted for
     *       forward-compatibility</li>
     * </ul>
     * The match is case-insensitive (see {@link #isTrolleyAssistant(UserProfile)}).</p>
     */
    static final java.util.Set<String> TROLLEY_ASSISTANT_KEYS = java.util.Set.of(
            "Trolley Assistant",
            "TROLLEY_ASSISATNT",
            "TROLLEY_ASSISTANT"
    );

    // ---- Collaborators ------------------------------------------------------------------

    private final WhatsappNotificationService whatsappNotificationService;
    private final McpCaller mcpCaller;
    private final AgentIdentityAuditService agentIdentityAuditService;
    private final long profileLinkCooldownMillis;

    public NotificationMcpController(WhatsappNotificationService whatsappNotificationService,
                                     McpCaller mcpCaller,
                                     AgentIdentityAuditService agentIdentityAuditService,
                                     @Value("${mcp.profile.link.cooldown.millis:600000}") long profileLinkCooldownMillis) {
        this.whatsappNotificationService = whatsappNotificationService;
        this.mcpCaller = mcpCaller;
        this.agentIdentityAuditService = agentIdentityAuditService;
        this.profileLinkCooldownMillis = profileLinkCooldownMillis;
    }

    // ---- send_landing_options_notification ----------------------------------------------

    /**
     * Send a landing options WhatsApp notification to a user.
     *
     * <p>Presents available iZinga service categories to the caller. Routes the message via the
     * caller's current audience and permitted store ID so the correct branded WhatsApp line
     * and template are used (multi-line support, REQ-23 / REQ-24).</p>
     *
     * <p>Gate: SEC-MCP-01 — null audience means no scope token is present. Hard reject before
     * any downstream call so tokenless callers cannot trigger outbound WhatsApp messages.
     * Writes an async audit record then throws.</p>
     *
     * @param mobileNumber recipient's mobile number in international format, e.g. +27821234567
     * @param name         display name of the recipient
     */
    @McpAudience({Audience.CUSTOMER, Audience.DRIVER, Audience.STORE, Audience.ADMIN, Audience.OTP})
    @Tool(name = "send_landing_options_notification",
          description = "Send a landing options WhatsApp notification to a user. " +
                        "Presents available iZinga service categories to the caller. " +
                        "Requires an authenticated scope token.")
    public String sendLandingOptionsNotification(
            @ToolParam(description = "Mobile number of the recipient in international format, e.g. +27821234567")
            String mobileNumber,
            @ToolParam(description = "Display name of the recipient")
            String name) {
        // Gate: SEC-MCP-01 — null audience means no scope token. Hard reject before any downstream
        // call so tokenless callers cannot trigger outbound WhatsApp messages.
        if (CallerIdentityContext.isMcpRequest() && CallerIdentityContext.getAudience() == null) {
            agentIdentityAuditService.recordViolation(
                    StoreScopeContext.getCallerPhone(), mobileNumber,
                    AgentIdentityAuditLog.ViolationType.AUDIENCE_VIOLATION,
                    "send_landing_options_notification", "UNKNOWN", null, null);
            throw new CallerIdentityViolationException(UNAUTHENTICATED_MESSAGE);
        }
        // Route via the caller's audience and permitted storeId so the correct branded WhatsApp
        // line and template are selected (WhatsappSenderResolver.resolve / multi-line, REQ-23).
        whatsappNotificationService.sendLandingOptions(
                mobileNumber, name, null,
                mcpCaller.getAudience(), mcpCaller.getPermittedStoreId());
        LOG.debug("[NotificationMcpController] send_landing_options_notification dispatched to {}", maskPhone(mobileNumber));
        return "Landing options notification sent to " + mobileNumber + ".";
    }

    // ---- send_shop_options_notification -------------------------------------------------

    /**
     * Send a shop options WhatsApp notification to a user.
     *
     * <p>Presents available iZinga shops to the caller using the {@code izinga_shop_options}
     * template on the main customer WhatsApp line. This tool is intentionally public
     * ({@link McpPublicTool}) and accepts tokenless requests because it carries no caller-specific
     * or account-sensitive information — only a generic shop-listing template.</p>
     *
     * <p><strong>Security note:</strong> No identity gate is applied here.
     * {@code GuardedToolCallback} does NOT read the {@link McpPublicTool} annotation at runtime —
     * the public behaviour comes from the deliberate absence of an inline identity gate in this
     * method body. {@link McpPublicTool} is a documentation marker and ArchUnit R7 exemption only.</p>
     *
     * <p><strong>Truthful outcome reporting:</strong> {@link WhatsappNotificationService#sendShopOptions}
     * returns {@code true} if the Meta API call succeeded and {@code false} if any failure was
     * absorbed (unapproved template, MongoDB timeout, network error). The controller returns a
     * distinct message for each outcome so the agent can report accurately to the user.</p>
     *
     * @param mobileNumber recipient's mobile number in international format, e.g. +27821234567
     * @param name         display name of the recipient
     */
    @McpPublicTool
    @McpAudience({Audience.CUSTOMER, Audience.DRIVER, Audience.STORE, Audience.ADMIN, Audience.OTP})
    @Tool(name = "send_shop_options_notification",
          description = "Send a shop options WhatsApp notification to a user. " +
                        "Presents available iZinga shops to the caller. " +
                        "This tool is publicly accessible and does not require an authenticated scope token.")
    public String sendShopOptionsNotification(
            @ToolParam(description = "Mobile number of the recipient in international format, e.g. +27821234567")
            String mobileNumber,
            @ToolParam(description = "Display name of the recipient")
            String name) {
        // @McpPublicTool: intentionally accepts unauthenticated requests.
        // No identity gate. Routes via the main customer line (Audience.CUSTOMER, no store scope).
        boolean sent = whatsappNotificationService.sendShopOptions(mobileNumber, name);
        LOG.debug("[NotificationMcpController] send_shop_options_notification sent={} to {}", sent, maskPhone(mobileNumber));
        if (sent) {
            return "Shop options notification sent to " + mobileNumber + ".";
        }
        return "Shop options notification could not be delivered to " + mobileNumber + " at this time.";
    }

    // ---- send_profile_link_notification -------------------------------------------------

    /**
     * ADR-029 amendment: Send the caller a WhatsApp button linking to their iZinga profile portal.
     *
     * <p>No input parameters — the correct template (and therefore the correct portal URL) is
     * chosen automatically from the caller's persisted profile role:</p>
     * <ul>
     *   <li>{@link ProfileRoles#MESSENGER_ADMIN} → {@value #TEMPLATE_DRIVER_PROFILE}</li>
     *   <li>{@link ProfileRoles#MESSENGER} (non-Trolley) → {@value #TEMPLATE_DRIVER_PROFILE}</li>
     *   <li>{@link ProfileRoles#MESSENGER} (Trolley Assistant) → {@value #TEMPLATE_EARN_PROFILE}</li>
     *   <li>{@link ProfileRoles#AMBASSADOR} → {@value #TEMPLATE_AMBASSADOR_PROFILE}</li>
     *   <li>All others (CUSTOMER, STORE, STORE_ADMIN, REFERRAL_PARTNER, ADMIN) →
     *       {@value #TEMPLATE_EARN_PROFILE}</li>
     * </ul>
     *
     * <p>Gate: SEC-MCP-01 — null audience means no scope token is present. Hard reject before
     * any downstream call.</p>
     *
     * <p>C-05: per-caller cooldown ({@code PROFILE_LINK:<normalised-phone>}) using
     * ADR-028 pattern. Window is {@code mcp.profile.link.cooldown.millis} (default 10 min).
     * CEO to confirm whether 10 min is correct — Security proposed 24 h; noted in PR description.</p>
     *
     * <p>C-04: no raw phone in any agent-visible return string or agent-visible exception.</p>
     */
    @McpAudience({Audience.CUSTOMER, Audience.DRIVER, Audience.STORE, Audience.ADMIN, Audience.OTP})
    @Tool(name = "send_profile_link_notification",
          description = "Send the caller a WhatsApp button linking to their own iZinga profile, payouts " +
                        "and iZinga card. Use when the caller wants to change their profile, view their " +
                        "payout balance, or view their iZinga card. Takes no input — the correct website " +
                        "is chosen automatically. Call at most once per request; never type the URL yourself.")
    public String sendProfileLinkNotification() {
        // Gate: SEC-MCP-01 — null audience means no scope token. Hard reject.
        if (CallerIdentityContext.isMcpRequest() && CallerIdentityContext.getAudience() == null) {
            String callerPhone = StoreScopeContext.getCallerPhone();
            agentIdentityAuditService.recordViolation(
                    callerPhone, null,
                    AgentIdentityAuditLog.ViolationType.AUDIENCE_VIOLATION,
                    "send_profile_link_notification", "UNKNOWN", null, null);
            throw new CallerIdentityViolationException(UNAUTHENTICATED_MESSAGE);
        }

        String callerPhone = mcpCaller.getCallerPhone();
        if (callerPhone == null) {
            // No phone in token — cannot determine target or apply cooldown
            return "PROFILE_NOT_FOUND: caller phone is unavailable.";
        }

        // Resolve persisted profile to determine routing
        UserProfile profile = mcpCaller.resolveCallerProfile();
        if (profile == null) {
            // C-04: no raw phone in return value
            return "PROFILE_NOT_FOUND: no iZinga profile found for this number.";
        }

        // Determine template from profile role
        String templateName = resolveTemplateName(profile);

        // Delegate to service (handles cooldown and WhatsApp call)
        WhatsappNotificationService.ProfileLinkOutcome outcome =
                whatsappNotificationService.sendProfileLink(
                        callerPhone, templateName,
                        mcpCaller.getAudience(), mcpCaller.getPermittedStoreId(),
                        profileLinkCooldownMillis);

        return switch (outcome) {
            case SENT -> "Profile link sent.";
            case COOLDOWN -> "COOLDOWN: a profile link was recently sent. Please try again later.";
            case FAILED -> "SEND_FAILED: the profile link could not be delivered at this time.";
        };
    }

    // ---- Routing helpers ----------------------------------------------------------------

    /**
     * Resolves the WhatsApp template name from the caller's profile role.
     * See class-level Javadoc for the full routing table.
     */
    private String resolveTemplateName(UserProfile profile) {
        ProfileRoles role = profile.getRole();
        if (role == ProfileRoles.MESSENGER_ADMIN) {
            return TEMPLATE_DRIVER_PROFILE;
        }
        if (role == ProfileRoles.MESSENGER) {
            return isTrolleyAssistant(profile) ? TEMPLATE_EARN_PROFILE : TEMPLATE_DRIVER_PROFILE;
        }
        if (role == ProfileRoles.AMBASSADOR) {
            return TEMPLATE_AMBASSADOR_PROFILE;
        }
        // All others: CUSTOMER, STORE, STORE_ADMIN, REFERRAL_PARTNER, ADMIN → earn
        // C-01: ADMIN → earn per CEO decision ("others is earn.izinga.co.za")
        return TEMPLATE_EARN_PROFILE;
    }

    /**
     * C-03: Returns {@code true} when the profile represents a Trolley Assistant.
     *
     * <p>A MESSENGER is a Trolley Assistant when their {@link UserProfile#getDescription()}
     * (case-insensitive trim) equals one of the values in {@link #TROLLEY_ASSISTANT_KEYS}.</p>
     */
    static boolean isTrolleyAssistant(UserProfile profile) {
        if (profile == null || profile.getDescription() == null) return false;
        String desc = profile.getDescription().trim();
        for (String key : TROLLEY_ASSISTANT_KEYS) {
            if (desc.equalsIgnoreCase(key)) return true;
        }
        return false;
    }

    // ---- POPIA log-masking helper --------------------------------------------------------

    /**
     * Masks a phone number to its last 4 digits for logging, in compliance with iZinga POPIA rules.
     * Returns {@code "****"} for null, blank, or strings of 4 characters or fewer.
     *
     * <p>Consistent with the pattern already used in
     * {@code WhatsappNotificationService.sendShopOptions} (SEC-06 / FIX-01 / FIX-02).</p>
     *
     * @param phone the phone number to mask; may be null
     * @return the masked representation, e.g. {@code "...4567"}, or {@code "****"}
     */
    static String maskPhone(String phone) {
        if (phone == null || phone.isBlank()) return "****";
        return phone.length() > 4 ? "..." + phone.substring(phone.length() - 4) : "****";
    }
}
