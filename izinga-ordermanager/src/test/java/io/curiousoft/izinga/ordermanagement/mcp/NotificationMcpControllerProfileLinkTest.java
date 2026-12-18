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
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * ADR-029 amendment: Unit tests for {@code send_profile_link_notification} in
 * {@link NotificationMcpController}.
 *
 * <p>Covers all routing branches (100% branch coverage):
 * <ul>
 *   <li>SEC-MCP-01 null-audience hard reject</li>
 *   <li>No caller phone in token → PROFILE_NOT_FOUND</li>
 *   <li>No matching profile → PROFILE_NOT_FOUND</li>
 *   <li>MESSENGER (non-Trolley) → izinga_driver_profile_link</li>
 *   <li>MESSENGER + "Trolley Assistant" description → izinga_earn_profile_link</li>
 *   <li>MESSENGER + "TROLLEY_ASSISATNT" (sic) description → izinga_earn_profile_link</li>
 *   <li>MESSENGER + "TROLLEY_ASSISTANT" (corrected spelling) → izinga_earn_profile_link</li>
 *   <li>MESSENGER + null description → izinga_driver_profile_link (not a Trolley Assistant)</li>
 *   <li>MESSENGER_ADMIN → izinga_driver_profile_link</li>
 *   <li>AMBASSADOR → izinga_ambassador_profile_link</li>
 *   <li>CUSTOMER → izinga_earn_profile_link</li>
 *   <li>ADMIN (C-01: earn per CEO decision) → izinga_earn_profile_link</li>
 *   <li>Cooldown active → COOLDOWN string returned</li>
 *   <li>Service send failure → SEND_FAILED string returned</li>
 *   <li>Success → "Profile link sent."</li>
 * </ul>
 * </p>
 *
 * <p>C-04 invariant: no raw phone number appears in any return value or agent-visible exception.</p>
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class NotificationMcpControllerProfileLinkTest {

    private static final String CALLER_PHONE = "+27821234567";
    private static final long COOLDOWN_MILLIS = 600_000L;

    @Mock private WhatsappNotificationService whatsappNotificationService;
    @Mock private McpCaller mcpCaller;
    @Mock private AgentIdentityAuditService agentIdentityAuditService;

    /** Constructed manually — 4th param is a primitive long, not injectable by Mockito. */
    private NotificationMcpController controller;

    @BeforeEach
    void setUp() {
        controller = new NotificationMcpController(
                whatsappNotificationService, mcpCaller, agentIdentityAuditService, COOLDOWN_MILLIS);
        // Default: authenticated DRIVER caller with a phone
        CallerIdentityContext.setMcpRequest(true);
        StoreScopeContext.setAudience(Audience.DRIVER);
        when(mcpCaller.getCallerPhone()).thenReturn(CALLER_PHONE);
        when(mcpCaller.getAudience()).thenReturn(Audience.DRIVER);
        when(mcpCaller.getPermittedStoreId()).thenReturn(null);
    }

    @AfterEach
    void clearContext() {
        StoreScopeContext.clear();
        CallerIdentityContext.clear();
    }

    // ==================================================================================
    // SEC-MCP-01 — null-audience hard reject
    // ==================================================================================

    @Test
    void sendProfileLinkNotification_nullAudience_firesGateAndThrows() {
        CallerIdentityContext.setMcpRequest(true);
        StoreScopeContext.setAudience(null); // tokenless — no scope token

        assertThatThrownBy(() -> controller.sendProfileLinkNotification())
                .isInstanceOf(CallerIdentityViolationException.class)
                .hasMessage(NotificationMcpController.UNAUTHENTICATED_MESSAGE);

        // Audit recorded before throw
        verify(agentIdentityAuditService).recordViolation(
                isNull(),           // callerPhone=null (no token)
                isNull(),           // resourceId=null (no recipient arg on this tool)
                eq(AgentIdentityAuditLog.ViolationType.AUDIENCE_VIOLATION),
                eq("send_profile_link_notification"),
                eq("UNKNOWN"),
                isNull(),
                isNull());

        // WhatsApp service must NEVER be reached when the gate fires
        verify(whatsappNotificationService, never())
                .sendProfileLink(any(), any(), any(), any(), anyLong());
    }

    // ==================================================================================
    // PROFILE_NOT_FOUND paths
    // ==================================================================================

    @Test
    void sendProfileLinkNotification_noCallerPhone_returnsProfileNotFound() {
        when(mcpCaller.getCallerPhone()).thenReturn(null);

        String result = controller.sendProfileLinkNotification();

        assertThat(result).startsWith("PROFILE_NOT_FOUND:");
        // C-04: no phone in result
        assertThat(result).doesNotContain(CALLER_PHONE);
        verify(whatsappNotificationService, never())
                .sendProfileLink(any(), any(), any(), any(), anyLong());
    }

    @Test
    void sendProfileLinkNotification_profileNotResolved_returnsProfileNotFound() {
        when(mcpCaller.resolveCallerProfile()).thenReturn(null);

        String result = controller.sendProfileLinkNotification();

        assertThat(result).startsWith("PROFILE_NOT_FOUND:");
        // C-04: no raw phone in return value
        assertThat(result).doesNotContain(CALLER_PHONE);
        verify(whatsappNotificationService, never())
                .sendProfileLink(any(), any(), any(), any(), anyLong());
    }

    // ==================================================================================
    // Routing — MESSENGER (driver template) and Trolley Assistant (earn template)
    // ==================================================================================

    @Test
    void sendProfileLinkNotification_messengerNonTrolley_sendsDriverTemplate() {
        UserProfile profile = profileWithRole(ProfileRoles.MESSENGER, "Bike Delivery Driver");
        when(mcpCaller.resolveCallerProfile()).thenReturn(profile);
        when(whatsappNotificationService.sendProfileLink(
                eq(CALLER_PHONE), eq(NotificationMcpController.TEMPLATE_DRIVER_PROFILE),
                eq(Audience.DRIVER), isNull(), eq(COOLDOWN_MILLIS)))
                .thenReturn(WhatsappNotificationService.ProfileLinkOutcome.SENT);

        String result = controller.sendProfileLinkNotification();

        assertThat(result).isEqualTo("Profile link sent.");
        verify(whatsappNotificationService).sendProfileLink(
                CALLER_PHONE, NotificationMcpController.TEMPLATE_DRIVER_PROFILE,
                Audience.DRIVER, null, COOLDOWN_MILLIS);
    }

    @Test
    void sendProfileLinkNotification_messengerTrolleyAssistantLabel_sendsEarnTemplate() {
        UserProfile profile = profileWithRole(ProfileRoles.MESSENGER, "Trolley Assistant");
        when(mcpCaller.resolveCallerProfile()).thenReturn(profile);
        when(whatsappNotificationService.sendProfileLink(
                eq(CALLER_PHONE), eq(NotificationMcpController.TEMPLATE_EARN_PROFILE),
                eq(Audience.DRIVER), isNull(), eq(COOLDOWN_MILLIS)))
                .thenReturn(WhatsappNotificationService.ProfileLinkOutcome.SENT);

        String result = controller.sendProfileLinkNotification();

        assertThat(result).isEqualTo("Profile link sent.");
        verify(whatsappNotificationService).sendProfileLink(
                CALLER_PHONE, NotificationMcpController.TEMPLATE_EARN_PROFILE,
                Audience.DRIVER, null, COOLDOWN_MILLIS);
    }

    /** C-03: sic name "TROLLEY_ASSISATNT" (typo in DB) must also trigger earn template. */
    @Test
    void sendProfileLinkNotification_messengerTrolleyAssistantSicName_sendsEarnTemplate() {
        UserProfile profile = profileWithRole(ProfileRoles.MESSENGER, "TROLLEY_ASSISATNT");
        when(mcpCaller.resolveCallerProfile()).thenReturn(profile);
        when(whatsappNotificationService.sendProfileLink(
                any(), eq(NotificationMcpController.TEMPLATE_EARN_PROFILE),
                any(), any(), anyLong()))
                .thenReturn(WhatsappNotificationService.ProfileLinkOutcome.SENT);

        String result = controller.sendProfileLinkNotification();

        assertThat(result).isEqualTo("Profile link sent.");
        verify(whatsappNotificationService).sendProfileLink(
                CALLER_PHONE, NotificationMcpController.TEMPLATE_EARN_PROFILE,
                Audience.DRIVER, null, COOLDOWN_MILLIS);
    }

    /** C-03: correctly-spelled "TROLLEY_ASSISTANT" (forward-compat) must also trigger earn template. */
    @Test
    void sendProfileLinkNotification_messengerTrolleyAssistantCorrectSpelling_sendsEarnTemplate() {
        UserProfile profile = profileWithRole(ProfileRoles.MESSENGER, "TROLLEY_ASSISTANT");
        when(mcpCaller.resolveCallerProfile()).thenReturn(profile);
        when(whatsappNotificationService.sendProfileLink(
                any(), eq(NotificationMcpController.TEMPLATE_EARN_PROFILE),
                any(), any(), anyLong()))
                .thenReturn(WhatsappNotificationService.ProfileLinkOutcome.SENT);

        String result = controller.sendProfileLinkNotification();

        assertThat(result).isEqualTo("Profile link sent.");
    }

    /** Case-insensitive match: "trolley assistant" (all lower-case) must also match. */
    @Test
    void sendProfileLinkNotification_messengerTrolleyAssistantCaseInsensitive_sendsEarnTemplate() {
        UserProfile profile = profileWithRole(ProfileRoles.MESSENGER, "trolley assistant");
        when(mcpCaller.resolveCallerProfile()).thenReturn(profile);
        when(whatsappNotificationService.sendProfileLink(
                any(), eq(NotificationMcpController.TEMPLATE_EARN_PROFILE),
                any(), any(), anyLong()))
                .thenReturn(WhatsappNotificationService.ProfileLinkOutcome.SENT);

        String result = controller.sendProfileLinkNotification();

        assertThat(result).isEqualTo("Profile link sent.");
    }

    /** MESSENGER with null description → not a Trolley Assistant → driver template. */
    @Test
    void sendProfileLinkNotification_messengerNullDescription_sendsDriverTemplate() {
        UserProfile profile = profileWithRole(ProfileRoles.MESSENGER, null);
        when(mcpCaller.resolveCallerProfile()).thenReturn(profile);
        when(whatsappNotificationService.sendProfileLink(
                any(), eq(NotificationMcpController.TEMPLATE_DRIVER_PROFILE),
                any(), any(), anyLong()))
                .thenReturn(WhatsappNotificationService.ProfileLinkOutcome.SENT);

        String result = controller.sendProfileLinkNotification();

        assertThat(result).isEqualTo("Profile link sent.");
        verify(whatsappNotificationService).sendProfileLink(
                CALLER_PHONE, NotificationMcpController.TEMPLATE_DRIVER_PROFILE,
                Audience.DRIVER, null, COOLDOWN_MILLIS);
    }

    // ==================================================================================
    // Routing — MESSENGER_ADMIN, AMBASSADOR, CUSTOMER, ADMIN
    // ==================================================================================

    @Test
    void sendProfileLinkNotification_messengerAdmin_sendsDriverTemplate() {
        UserProfile profile = profileWithRole(ProfileRoles.MESSENGER_ADMIN, null);
        when(mcpCaller.resolveCallerProfile()).thenReturn(profile);
        when(whatsappNotificationService.sendProfileLink(
                any(), eq(NotificationMcpController.TEMPLATE_DRIVER_PROFILE),
                any(), any(), anyLong()))
                .thenReturn(WhatsappNotificationService.ProfileLinkOutcome.SENT);

        String result = controller.sendProfileLinkNotification();

        assertThat(result).isEqualTo("Profile link sent.");
        verify(whatsappNotificationService).sendProfileLink(
                CALLER_PHONE, NotificationMcpController.TEMPLATE_DRIVER_PROFILE,
                Audience.DRIVER, null, COOLDOWN_MILLIS);
    }

    @Test
    void sendProfileLinkNotification_ambassador_sendsAmbassadorTemplate() {
        UserProfile profile = profileWithRole(ProfileRoles.AMBASSADOR, null);
        when(mcpCaller.resolveCallerProfile()).thenReturn(profile);
        when(whatsappNotificationService.sendProfileLink(
                any(), eq(NotificationMcpController.TEMPLATE_AMBASSADOR_PROFILE),
                any(), any(), anyLong()))
                .thenReturn(WhatsappNotificationService.ProfileLinkOutcome.SENT);

        String result = controller.sendProfileLinkNotification();

        assertThat(result).isEqualTo("Profile link sent.");
        verify(whatsappNotificationService).sendProfileLink(
                CALLER_PHONE, NotificationMcpController.TEMPLATE_AMBASSADOR_PROFILE,
                Audience.DRIVER, null, COOLDOWN_MILLIS);
    }

    @Test
    void sendProfileLinkNotification_customer_sendsEarnTemplate() {
        UserProfile profile = profileWithRole(ProfileRoles.CUSTOMER, null);
        when(mcpCaller.resolveCallerProfile()).thenReturn(profile);
        when(whatsappNotificationService.sendProfileLink(
                any(), eq(NotificationMcpController.TEMPLATE_EARN_PROFILE),
                any(), any(), anyLong()))
                .thenReturn(WhatsappNotificationService.ProfileLinkOutcome.SENT);

        String result = controller.sendProfileLinkNotification();

        assertThat(result).isEqualTo("Profile link sent.");
        verify(whatsappNotificationService).sendProfileLink(
                CALLER_PHONE, NotificationMcpController.TEMPLATE_EARN_PROFILE,
                Audience.DRIVER, null, COOLDOWN_MILLIS);
    }

    /** C-01: ADMIN → earn per CEO decision. */
    @Test
    void sendProfileLinkNotification_admin_sendsEarnTemplate() {
        UserProfile profile = profileWithRole(ProfileRoles.ADMIN, null);
        when(mcpCaller.resolveCallerProfile()).thenReturn(profile);
        when(whatsappNotificationService.sendProfileLink(
                any(), eq(NotificationMcpController.TEMPLATE_EARN_PROFILE),
                any(), any(), anyLong()))
                .thenReturn(WhatsappNotificationService.ProfileLinkOutcome.SENT);

        String result = controller.sendProfileLinkNotification();

        assertThat(result).isEqualTo("Profile link sent.");
        verify(whatsappNotificationService).sendProfileLink(
                CALLER_PHONE, NotificationMcpController.TEMPLATE_EARN_PROFILE,
                Audience.DRIVER, null, COOLDOWN_MILLIS);
    }

    // ==================================================================================
    // Cooldown and failure outcomes
    // ==================================================================================

    /** C-05: when service returns COOLDOWN, tool returns COOLDOWN string without raw phone. */
    @Test
    void sendProfileLinkNotification_cooldownActive_returnsCooldownString() {
        UserProfile profile = profileWithRole(ProfileRoles.MESSENGER, "Driver");
        when(mcpCaller.resolveCallerProfile()).thenReturn(profile);
        when(whatsappNotificationService.sendProfileLink(any(), any(), any(), any(), anyLong()))
                .thenReturn(WhatsappNotificationService.ProfileLinkOutcome.COOLDOWN);

        String result = controller.sendProfileLinkNotification();

        assertThat(result).startsWith("COOLDOWN:");
        // C-04: no raw phone in result
        assertThat(result).doesNotContain(CALLER_PHONE);
    }

    /** When service reports FAILED, tool returns SEND_FAILED string without raw phone. */
    @Test
    void sendProfileLinkNotification_sendFailed_returnsSendFailedString() {
        UserProfile profile = profileWithRole(ProfileRoles.MESSENGER, "Driver");
        when(mcpCaller.resolveCallerProfile()).thenReturn(profile);
        when(whatsappNotificationService.sendProfileLink(any(), any(), any(), any(), anyLong()))
                .thenReturn(WhatsappNotificationService.ProfileLinkOutcome.FAILED);

        String result = controller.sendProfileLinkNotification();

        assertThat(result).startsWith("SEND_FAILED:");
        // C-04: no raw phone in result
        assertThat(result).doesNotContain(CALLER_PHONE);
    }

    // ==================================================================================
    // isTrolleyAssistant — static helper (C-03 coverage)
    // ==================================================================================

    @Test
    void isTrolleyAssistant_nullProfile_returnsFalse() {
        assertThat(NotificationMcpController.isTrolleyAssistant(null)).isFalse();
    }

    @Test
    void isTrolleyAssistant_nullDescription_returnsFalse() {
        assertThat(NotificationMcpController.isTrolleyAssistant(
                profileWithRole(ProfileRoles.MESSENGER, null))).isFalse();
    }

    @Test
    void isTrolleyAssistant_labelMatch_returnsTrue() {
        assertThat(NotificationMcpController.isTrolleyAssistant(
                profileWithRole(ProfileRoles.MESSENGER, "Trolley Assistant"))).isTrue();
    }

    @Test
    void isTrolleyAssistant_sicNameMatch_returnsTrue() {
        assertThat(NotificationMcpController.isTrolleyAssistant(
                profileWithRole(ProfileRoles.MESSENGER, "TROLLEY_ASSISATNT"))).isTrue();
    }

    @Test
    void isTrolleyAssistant_correctNameMatch_returnsTrue() {
        assertThat(NotificationMcpController.isTrolleyAssistant(
                profileWithRole(ProfileRoles.MESSENGER, "TROLLEY_ASSISTANT"))).isTrue();
    }

    @Test
    void isTrolleyAssistant_caseInsensitive_returnsTrue() {
        assertThat(NotificationMcpController.isTrolleyAssistant(
                profileWithRole(ProfileRoles.MESSENGER, "trolley assistant"))).isTrue();
    }

    @Test
    void isTrolleyAssistant_unrelatedDescription_returnsFalse() {
        assertThat(NotificationMcpController.isTrolleyAssistant(
                profileWithRole(ProfileRoles.MESSENGER, "Bike Delivery Driver"))).isFalse();
    }

    // ==================================================================================
    // Helper
    // ==================================================================================

    private static UserProfile profileWithRole(ProfileRoles role, String description) {
        UserProfile p = mock(UserProfile.class);
        when(p.getRole()).thenReturn(role);
        when(p.getDescription()).thenReturn(description);
        return p;
    }
}
