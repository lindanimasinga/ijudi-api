package io.curiousoft.izinga.messaging.whatsapp;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.curiousoft.izinga.commons.model.BankAccType;
import io.curiousoft.izinga.commons.model.Order;
import io.curiousoft.izinga.commons.model.ProfileRoles;
import io.curiousoft.izinga.commons.model.UserProfile;
import io.curiousoft.izinga.messaging.whatsapp.lines.Audience;
import io.curiousoft.izinga.messaging.whatsapp.lines.WhatsappSenderResolver;
import io.curiousoft.izinga.messaging.whatsapp.templates.WhatsappTemplateRequest;
import io.curiousoft.izinga.messaging.whatsapp.templates.WhatsappTemplateResponse;
import io.curiousoft.izinga.messaging.whatsapp.templates.WhatsappTextRequest;
import io.curiousoft.izinga.messaging.whatsapp.templates.WhatsappTextResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.DuplicateKeyException;
import okhttp3.MediaType;
import okhttp3.ResponseBody;
import retrofit2.Call;
import retrofit2.Response;

import java.io.IOException;
import java.util.Date;
import java.util.Optional;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class WhatsappNotificationServiceTest {

    @Mock
    private WhatsAppService whatsAppService;

    @Mock
    private WhatsappConfig whatsappConfig;

    @Mock
    private WhatsappSenderResolver senderResolver;

    /** ADR-028: cooldown repository mock for throttle tests. */
    @Mock
    private PayoutNotificationCooldownRepository cooldownRepo;

    @SuppressWarnings("unchecked")
    private final Call<WhatsappTemplateResponse> callMock = mock(Call.class);

    /** Service under test — cooldown repository is null (no-throttle mode). */
    private WhatsappNotificationService service;

    /** Service under test — cooldown repository is wired (throttle mode for ADR-028 tests). */
    private WhatsappNotificationService serviceWithCooldown;

    @BeforeEach
    void setUp() throws IOException {
        // REQ-08: service uses senderResolver, not whatsappConfig.phoneId() directly.
        // lenient() prevents UnnecessaryStubbingException in tests whose code paths exit
        // before reaching senderResolver.resolve (e.g. blank-mobile early-return tests).
        lenient().when(senderResolver.resolve(any(Audience.class), any())).thenReturn("testPhoneId");
        // Default callMock.execute() returns a successful Retrofit response so that tests which
        // only care about the request structure do not hit the error branch inadvertently.
        // doReturn() form avoids the compiler's checked-exception complaint from Call.execute().
        lenient().doReturn(Response.success(new WhatsappTemplateResponse())).when(callMock).execute();
        // ADR-028: pass null for cooldown repo — existing tests run with no-throttle mode.
        service = new WhatsappNotificationService(whatsAppService, whatsappConfig, new ObjectMapper(), "https://video.url", senderResolver, null);
        // ADR-028: service with wired cooldown repo for throttle tests.
        serviceWithCooldown = new WhatsappNotificationService(whatsAppService, whatsappConfig, new ObjectMapper(), "https://video.url", senderResolver, cooldownRepo);
    }

    private UserProfile customerProfile(String name, String mobile) {
        return new UserProfile(name, UserProfile.SignUpReason.BUY, "Address", "img", mobile, ProfileRoles.CUSTOMER);
    }

    private Order orderWithId(String id) {
        Order order = new Order();
        order.setId(id);
        return order;
    }

    // ─── notifyDriverArrivedForPickup ────────────────────────────────────────

    @Test
    void notifyDriverArrivedForPickup_sendsPickupTemplateWithCorrectRecipientAndParams() throws IOException {
        Order order = orderWithId("order123");
        UserProfile customer = customerProfile("John Doe", "0821234567");
        when(whatsAppService.sendMessage(anyString(), any())).thenReturn(callMock);

        service.notifyDriverArrivedForPickup(order, customer);

        ArgumentCaptor<WhatsappTemplateRequest> captor = ArgumentCaptor.forClass(WhatsappTemplateRequest.class);
        verify(whatsAppService).sendMessage(eq("testPhoneId"), captor.capture());
        verify(callMock).execute();

        WhatsappTemplateRequest request = captor.getValue();
        assertEquals("+27821234567", request.getTo());
        assertEquals("driver_arrived_pickup", request.getTemplate().getName());
        var bodyComp = request.getTemplate().getComponents().get(0);
        assertEquals(WhatsappTemplateRequest.ComponentType.BODY, bodyComp.getType());
        assertEquals("John Doe", bodyComp.getParameters().get(0).getText());
        assertEquals("order123", bodyComp.getParameters().get(1).getText());

        var buttonComp = request.getTemplate().getComponents().get(1);
        assertEquals(WhatsappTemplateRequest.ComponentType.BUTTON, buttonComp.getType());
        assertEquals(WhatsappTemplateRequest.ButtonSubType.URL, buttonComp.getSub_type());
        assertEquals(0, buttonComp.getIndex());
        assertEquals("order123", buttonComp.getParameters().get(0).getText());
    }

    @Test
    void notifyDriverArrivedForPickup_normalizesZeroPrefixMobileNumber() throws IOException {
        Order order = orderWithId("order123");
        UserProfile customer = customerProfile("Jane", "0839991234");
        when(whatsAppService.sendMessage(anyString(), any())).thenReturn(callMock);

        service.notifyDriverArrivedForPickup(order, customer);

        ArgumentCaptor<WhatsappTemplateRequest> captor = ArgumentCaptor.forClass(WhatsappTemplateRequest.class);
        verify(whatsAppService).sendMessage(anyString(), captor.capture());
        assertEquals("+27839991234", captor.getValue().getTo());
    }

    @Test
    void notifyDriverArrivedForPickup_usesFallbackNameWhenCustomerNameIsNull() throws IOException {
        Order order = orderWithId("order123");
        UserProfile customer = customerProfile(null, "+27821234567");
        when(whatsAppService.sendMessage(anyString(), any())).thenReturn(callMock);

        service.notifyDriverArrivedForPickup(order, customer);

        ArgumentCaptor<WhatsappTemplateRequest> captor = ArgumentCaptor.forClass(WhatsappTemplateRequest.class);
        verify(whatsAppService).sendMessage(anyString(), captor.capture());
        var bodyComp = captor.getValue().getTemplate().getComponents().get(0);
        assertEquals("Customer", bodyComp.getParameters().get(0).getText());
    }

    @Test
    void notifyDriverArrivedForPickup_handlesCustomerNameWithJsonSpecialCharacters() throws IOException {
        Order order = orderWithId("order123");
        UserProfile customer = customerProfile("John \"Danger\" O'Brien\\Jr", "0821234567");
        when(whatsAppService.sendMessage(anyString(), any())).thenReturn(callMock);

        // Must not throw due to JSON injection
        assertDoesNotThrow(() -> service.notifyDriverArrivedForPickup(order, customer));
        verify(callMock).execute();

        ArgumentCaptor<WhatsappTemplateRequest> captor = ArgumentCaptor.forClass(WhatsappTemplateRequest.class);
        verify(whatsAppService).sendMessage(anyString(), captor.capture());
        var bodyComp = captor.getValue().getTemplate().getComponents().get(0);
        assertEquals("John \"Danger\" O'Brien\\Jr", bodyComp.getParameters().get(0).getText());
    }

    // ─── notifyDriverArrivedForDropOff ───────────────────────────────────────

    @Test
    void notifyDriverArrivedForDropOff_sendsDropOffTemplateWithCorrectRecipientAndParams() throws IOException {
        Order order = orderWithId("order456");
        UserProfile customer = customerProfile("Jane Doe", "0829876543");
        when(whatsAppService.sendMessage(anyString(), any())).thenReturn(callMock);

        service.notifyDriverArrivedForDropOff(order, customer);

        ArgumentCaptor<WhatsappTemplateRequest> captor = ArgumentCaptor.forClass(WhatsappTemplateRequest.class);
        verify(whatsAppService).sendMessage(eq("testPhoneId"), captor.capture());
        verify(callMock).execute();

        WhatsappTemplateRequest request = captor.getValue();
        assertEquals("+27829876543", request.getTo());
        assertEquals("driver_arrived_dropoff", request.getTemplate().getName());
        var bodyComp = request.getTemplate().getComponents().get(0);
        assertEquals(WhatsappTemplateRequest.ComponentType.BODY, bodyComp.getType());
        assertEquals("Jane Doe", bodyComp.getParameters().get(0).getText());
        assertEquals("order456", bodyComp.getParameters().get(1).getText());
    }

    @Test
    void notifyDriverArrivedForDropOff_normalizesZeroPrefixMobileNumber() throws IOException {
        Order order = orderWithId("order456");
        UserProfile customer = customerProfile("Jane", "0829876543");
        when(whatsAppService.sendMessage(anyString(), any())).thenReturn(callMock);

        service.notifyDriverArrivedForDropOff(order, customer);

        ArgumentCaptor<WhatsappTemplateRequest> captor = ArgumentCaptor.forClass(WhatsappTemplateRequest.class);
        verify(whatsAppService).sendMessage(anyString(), captor.capture());
        assertEquals("+27829876543", captor.getValue().getTo());
    }

    @Test
    void notifyDriverArrivedForDropOff_usesFallbackNameWhenCustomerNameIsNull() throws IOException {
        Order order = orderWithId("order456");
        UserProfile customer = customerProfile(null, "+27829876543");
        when(whatsAppService.sendMessage(anyString(), any())).thenReturn(callMock);

        service.notifyDriverArrivedForDropOff(order, customer);

        ArgumentCaptor<WhatsappTemplateRequest> captor = ArgumentCaptor.forClass(WhatsappTemplateRequest.class);
        verify(whatsAppService).sendMessage(anyString(), captor.capture());
        var bodyComp = captor.getValue().getTemplate().getComponents().get(0);
        assertEquals("Customer", bodyComp.getParameters().get(0).getText());
    }

    @Test
    void notifyDriverArrivedForDropOff_handlesCustomerNameWithJsonSpecialCharacters() throws IOException {
        Order order = orderWithId("order456");
        UserProfile customer = customerProfile("Jane \"The\" Smith\\Doe", "0829876543");
        when(whatsAppService.sendMessage(anyString(), any())).thenReturn(callMock);

        assertDoesNotThrow(() -> service.notifyDriverArrivedForDropOff(order, customer));
        verify(callMock).execute();

        ArgumentCaptor<WhatsappTemplateRequest> captor = ArgumentCaptor.forClass(WhatsappTemplateRequest.class);
        verify(whatsAppService).sendMessage(anyString(), captor.capture());
        var bodyComp = captor.getValue().getTemplate().getComponents().get(0);
        assertEquals("Jane \"The\" Smith\\Doe", bodyComp.getParameters().get(0).getText());
    }

    // ─── REQ-23: outbound reply uses the inbound line's audience/storeId ────────

    @SuppressWarnings("unchecked")
    @Test
    void sendMessage_twoArgOverload_resolvesCustomerAudienceForLegacyBehavior() throws IOException {
        Call<WhatsappTextResponse> textCallMock = mock(Call.class);
        when(whatsAppService.sendTextMessage(anyString(), any())).thenReturn(textCallMock);

        service.sendMessage("0821234567", "hello");

        verify(senderResolver).resolve(Audience.CUSTOMER, null);
    }

    @SuppressWarnings("unchecked")
    @Test
    void sendMessage_audienceOverload_resolvesStoreAudienceWithStoreId_notCustomerDefault() throws IOException {
        Call<WhatsappTextResponse> textCallMock = mock(Call.class);
        when(whatsAppService.sendTextMessage(anyString(), any())).thenReturn(textCallMock);

        service.sendMessage("0821234567", "Hi from RxNova24", Audience.STORE, "store-123");

        ArgumentCaptor<WhatsappTextRequest> captor = ArgumentCaptor.forClass(WhatsappTextRequest.class);
        verify(senderResolver).resolve(Audience.STORE, "store-123");
        verify(senderResolver, never()).resolve(eq(Audience.CUSTOMER), any());
        verify(whatsAppService).sendTextMessage(eq("testPhoneId"), captor.capture());
        assertEquals("Hi from RxNova24", captor.getValue().getText().getBody());
    }

    @Test
    void sendLandingOptions_threeArgOverload_resolvesCustomerAudienceForLegacyBehavior() throws IOException {
        when(whatsAppService.sendMessage(anyString(), any())).thenReturn(callMock);

        service.sendLandingOptions("0821234567", "Jane", customerProfile("Jane", "0821234567"));

        verify(senderResolver).resolve(Audience.CUSTOMER, null);
    }

    @Test
    void sendLandingOptions_audienceOverload_resolvesStoreAudienceWithStoreId_notCustomerDefault() throws IOException {
        when(whatsAppService.sendMessage(anyString(), any())).thenReturn(callMock);

        service.sendLandingOptions("0821234567", "Jane", customerProfile("Jane", "0821234567"),
                Audience.STORE, "store-123");

        verify(senderResolver).resolve(Audience.STORE, "store-123");
        verify(senderResolver, never()).resolve(eq(Audience.CUSTOMER), any());
        verify(whatsAppService).sendMessage(eq("testPhoneId"), any());
    }

    // ─── REQ-24: per-store landing template ──────────────────────────────────

    @Test
    void sendLandingOptions_fiveArgOverload_usesGenericTemplateForLegacyBehavior() throws IOException {
        when(whatsAppService.sendMessage(anyString(), any())).thenReturn(callMock);

        service.sendLandingOptions("0821234567", "Jane", customerProfile("Jane", "0821234567"),
                Audience.STORE, "store-123");

        ArgumentCaptor<WhatsappTemplateRequest> captor = ArgumentCaptor.forClass(WhatsappTemplateRequest.class);
        verify(whatsAppService).sendMessage(anyString(), captor.capture());
        assertEquals("izinga_landing_options", captor.getValue().getTemplate().getName());
    }

    @Test
    void sendLandingOptions_blankTemplateName_fallsBackToGenericTemplate() throws IOException {
        when(whatsAppService.sendMessage(anyString(), any())).thenReturn(callMock);

        service.sendLandingOptions("0821234567", "Jane", customerProfile("Jane", "0821234567"),
                Audience.STORE, "store-123", "  ");

        ArgumentCaptor<WhatsappTemplateRequest> captor = ArgumentCaptor.forClass(WhatsappTemplateRequest.class);
        verify(whatsAppService).sendMessage(anyString(), captor.capture());
        assertEquals("izinga_landing_options", captor.getValue().getTemplate().getName());
    }

    @Test
    void sendLandingOptions_storeTemplateName_usesStoreSpecificTemplate_notGenericIzingaOne() throws IOException {
        when(whatsAppService.sendMessage(anyString(), any())).thenReturn(callMock);

        service.sendLandingOptions("0821234567", "Jane", customerProfile("Jane", "0821234567"),
                Audience.STORE, "store-123", "rxnova24_landing_options");

        ArgumentCaptor<WhatsappTemplateRequest> captor = ArgumentCaptor.forClass(WhatsappTemplateRequest.class);
        verify(whatsAppService).sendMessage(eq("testPhoneId"), captor.capture());
        assertEquals("rxnova24_landing_options", captor.getValue().getTemplate().getName());
        var bodyComp = captor.getValue().getTemplate().getComponents().get(0);
        assertEquals("Jane", bodyComp.getParameters().get(0).getText());
    }

    // ─── notifyDriverMissingBankDetails (BUG-3) ──────────────────────────────

    @Test
    void notifyDriverMissingBankDetails_blankMobile_returnsWithoutSending() {
        // Branch 1a: blank string — guard fires, early return, no outbound call
        assertDoesNotThrow(() -> service.notifyDriverMissingBankDetails("", "Sipho", "recipient-1"));
        verify(whatsAppService, never()).sendMessage(anyString(), any());

        // Branch 1b: null — isBlank() throws NPE inside try/catch, also no outbound call
        assertDoesNotThrow(() -> service.notifyDriverMissingBankDetails(null, "Sipho", "recipient-1"));
        verify(whatsAppService, never()).sendMessage(anyString(), any());
    }

    @Test
    void notifyDriverMissingBankDetails_validMobile_postsTemplate() throws IOException {
        when(whatsAppService.sendMessage(anyString(), any())).thenReturn(callMock);

        service.notifyDriverMissingBankDetails("0821234567", "Sipho", "messenger-id-1");

        ArgumentCaptor<WhatsappTemplateRequest> captor = ArgumentCaptor.forClass(WhatsappTemplateRequest.class);
        verify(whatsAppService).sendMessage(eq("testPhoneId"), captor.capture());
        verify(callMock).execute();

        WhatsappTemplateRequest request = captor.getValue();
        // 0-prefix normalised to +27
        assertEquals("+27821234567", request.getTo());
        assertEquals("driver_missing_bank_details", request.getTemplate().getName());
        assertEquals("en", request.getTemplate().getLanguage().getCode());
        var bodyComp = request.getTemplate().getComponents().get(0);
        assertEquals(WhatsappTemplateRequest.ComponentType.BODY, bodyComp.getType());
        assertEquals("Sipho", bodyComp.getParameters().get(0).getText());
        verify(senderResolver).resolve(Audience.DRIVER, null);
    }

    @Test
    void notifyDriverMissingBankDetails_driverNameWithJsonSpecialChars_sendsNotificationWithNamePreserved() throws IOException {
        when(whatsAppService.sendMessage(anyString(), any())).thenReturn(callMock);

        assertDoesNotThrow(() -> service.notifyDriverMissingBankDetails("0821234567", "John \"Danger\" O'Brien\\Jr", "messenger-id-2"));
        verify(callMock).execute();

        ArgumentCaptor<WhatsappTemplateRequest> captor = ArgumentCaptor.forClass(WhatsappTemplateRequest.class);
        verify(whatsAppService).sendMessage(anyString(), captor.capture());
        var bodyComp = captor.getValue().getTemplate().getComponents().get(0);
        assertEquals("John \"Danger\" O'Brien\\Jr", bodyComp.getParameters().get(0).getText());
    }

    @Test
    void notifyDriverMissingBankDetails_senderThrows_doesNotRethrow() {
        when(whatsAppService.sendMessage(anyString(), any())).thenThrow(new RuntimeException("simulated network error"));
        assertDoesNotThrow(() -> service.notifyDriverMissingBankDetails("0821234567", "Sipho", "messenger-id-3"));
    }

    // ─── notifyStoreMissingBankDetails (GAP-7) ───────────────────────────────

    @Test
    void notifyStoreMissingBankDetails_blankMobile_returnsWithoutSending() {
        // Branch 1a: blank string
        assertDoesNotThrow(() -> service.notifyStoreMissingBankDetails("", "Acme Store", "store-1"));
        verify(whatsAppService, never()).sendMessage(anyString(), any());

        // Branch 1b: null — NPE caught, still no outbound call
        assertDoesNotThrow(() -> service.notifyStoreMissingBankDetails(null, "Acme Store", "store-1"));
        verify(whatsAppService, never()).sendMessage(anyString(), any());
    }

    @Test
    void notifyStoreMissingBankDetails_validMobile_postsTemplate() throws IOException {
        when(whatsAppService.sendMessage(anyString(), any())).thenReturn(callMock);

        service.notifyStoreMissingBankDetails("0829876543", "Acme Store", "store-id-1");

        ArgumentCaptor<WhatsappTemplateRequest> captor = ArgumentCaptor.forClass(WhatsappTemplateRequest.class);
        verify(whatsAppService).sendMessage(eq("testPhoneId"), captor.capture());
        verify(callMock).execute();

        WhatsappTemplateRequest request = captor.getValue();
        // 0-prefix normalised to +27
        assertEquals("+27829876543", request.getTo());
        assertEquals("store_missing_bank_details", request.getTemplate().getName());
        assertEquals("en", request.getTemplate().getLanguage().getCode());
        var bodyComp = request.getTemplate().getComponents().get(0);
        assertEquals(WhatsappTemplateRequest.ComponentType.BODY, bodyComp.getType());
        assertEquals("Acme Store", bodyComp.getParameters().get(0).getText());

        // Store notification uses CUSTOMER audience (not DRIVER)
        verify(senderResolver).resolve(Audience.CUSTOMER, null);
    }

    @Test
    void notifyStoreMissingBankDetails_storeNameWithJsonSpecialChars_sendsNotificationWithNamePreserved() throws IOException {
        when(whatsAppService.sendMessage(anyString(), any())).thenReturn(callMock);

        assertDoesNotThrow(() -> service.notifyStoreMissingBankDetails("0829876543", "Bob's \"BBQ\" Shop\\Ltd", "store-id-2"));
        verify(callMock).execute();

        ArgumentCaptor<WhatsappTemplateRequest> captor = ArgumentCaptor.forClass(WhatsappTemplateRequest.class);
        verify(whatsAppService).sendMessage(anyString(), captor.capture());
        var bodyComp = captor.getValue().getTemplate().getComponents().get(0);
        assertEquals("Bob's \"BBQ\" Shop\\Ltd", bodyComp.getParameters().get(0).getText());
    }

    @Test
    void notifyStoreMissingBankDetails_senderThrows_doesNotRethrow() {
        when(whatsAppService.sendMessage(anyString(), any())).thenThrow(new RuntimeException("simulated network error"));
        assertDoesNotThrow(() -> service.notifyStoreMissingBankDetails("0829876543", "Acme Store", "store-id-3"));
    }

    // ─── sendShopOptions (ADR-029) ───────────────────────────────────────────

    /**
     * AC-09 (happy path): sendShopOptions sends the izinga_shop_options template using the
     * CUSTOMER audience line, and returns true on success.
     */
    @Test
    void sendShopOptions_happyPath_sendsIzingaShopOptionsTemplateAndReturnsNormally() throws IOException {
        when(whatsAppService.sendMessage(anyString(), any())).thenReturn(callMock);

        boolean result = service.sendShopOptions("+27821234567", "Test User");

        assertTrue(result, "sendShopOptions must return true when the Meta API call succeeds");
        verify(senderResolver).resolve(Audience.CUSTOMER, null);
        ArgumentCaptor<WhatsappTemplateRequest> captor = ArgumentCaptor.forClass(WhatsappTemplateRequest.class);
        verify(whatsAppService).sendMessage(eq("testPhoneId"), captor.capture());
        assertEquals("izinga_shop_options", captor.getValue().getTemplate().getName());
        assertEquals("+27821234567", captor.getValue().getTo());
    }

    /**
     * AC-09 (IOException path): When the WhatsApp send call throws IOException (e.g. network
     * error, unapproved Meta template), sendShopOptions absorbs the exception, does NOT rethrow,
     * and returns false to signal the absorbed failure to the caller.
     * This is the designed degradation path.
     */
    @Test
    void sendShopOptions_whatsappSendThrowsIOException_absorbsExceptionAndDoesNotRethrow() throws IOException {
        when(whatsAppService.sendMessage(anyString(), any())).thenReturn(callMock);
        when(callMock.execute()).thenThrow(new IOException("Meta API: template not approved"));

        boolean result = service.sendShopOptions("+27821234567", "Test User");

        assertFalse(result, "sendShopOptions must return false when IOException is absorbed (AC-09 degraded-outcome signal)");
    }

    /**
     * Regression test (AC-09 DataAccessException path): proves that
     * {@code sendShopOptions} absorbs an unchecked {@code DataAccessException} thrown by
     * {@code senderResolver.resolve()} (e.g. MongoDB connectivity failure, timeout) and
     * returns {@code false} without propagating the exception to the agent.
     *
     * <p>This test was written as a failing sentinel while the defect was open (ADR-029 Defect 1).
     * The fix broadened the catch block from {@code IOException} to {@code Exception}, so
     * {@code DataAccessException} — which extends {@code RuntimeException}, not {@code IOException}
     * — is now absorbed. <strong>Narrowing the catch back to {@code IOException} will cause this
     * test to fail</strong>, confirming that the fix is still in place.</p>
     */
    @Test
    void sendShopOptions_senderResolverThrowsDataAccessException_absorbsExceptionAndDoesNotRethrow() {
        // Simulate MongoDB connectivity failure during sender resolution (e.g. timeout, unavailable)
        when(senderResolver.resolve(any(Audience.class), any()))
                .thenThrow(new DataAccessResourceFailureException("MongoDB timeout: senderResolver.resolve"));

        // AC-09 requires graceful degradation — the agent must NOT see this exception.
        // Currently FAILS: DataAccessException is not caught by catch (IOException e).
        // Fix: broaden catch to catch (Exception e) or add a separate catch (RuntimeException e) block.
        boolean result = service.sendShopOptions("+27821234567", "Test User");

        assertFalse(result,
                "AC-09: sendShopOptions must absorb DataAccessException from senderResolver.resolve() " +
                "and return false. The agent must never see this exception.");
    }

    /**
     * AC-09 (null mobileNumber): When mobileNumber is null, the null guard returns false
     * immediately (mirrors sibling sendCrimnalCheckConsent). No downstream call is made.
     */
    @Test
    void sendShopOptions_nullMobileNumber_doesNotThrowNullPointerException() {
        // null/blank guard: returns false immediately, no downstream call
        boolean result = service.sendShopOptions(null, null);

        assertFalse(result, "sendShopOptions must return false for null mobileNumber (null guard)");
        verify(senderResolver, never()).resolve(any(), any());
    }

    // ─── ADR-028: Throttle / acquireCooldown tests ───────────────────────────

    @Test
    void acquireCooldown_firstCall_insertsAndSendsNotification() throws IOException {
        // insert succeeds → cooldown acquired → notification is sent
        when(cooldownRepo.insert(any(PayoutNotificationCooldown.class)))
                .thenReturn(new PayoutNotificationCooldown("messenger-t1:DRIVER_MISSING_BANK", new Date()));
        when(whatsAppService.sendMessage(anyString(), any())).thenReturn(callMock);

        serviceWithCooldown.notifyDriverMissingBankDetails("0821234567", "Sipho", "messenger-t1");

        verify(cooldownRepo).insert(any(PayoutNotificationCooldown.class));
        verify(whatsAppService).sendMessage(anyString(), any());
    }

    @Test
    void acquireCooldown_secondCallWithinCooldown_suppressesNotification() {
        // insert throws DuplicateKeyException, existing record is fresh (<24h) → suppressed
        when(cooldownRepo.insert(any(PayoutNotificationCooldown.class)))
                .thenThrow(new DuplicateKeyException("dup"));
        var freshRecord = new PayoutNotificationCooldown(
                "messenger-t2:DRIVER_MISSING_BANK",
                new Date(System.currentTimeMillis() - TimeUnit.HOURS.toMillis(1)) // 1h ago — fresh
        );
        when(cooldownRepo.findById("messenger-t2:DRIVER_MISSING_BANK"))
                .thenReturn(Optional.of(freshRecord));

        serviceWithCooldown.notifyDriverMissingBankDetails("0821234567", "Sipho", "messenger-t2");

        // Notification must NOT be sent
        verify(whatsAppService, never()).sendMessage(anyString(), any());
    }

    @Test
    void acquireCooldown_staleCooldownRecord_overwritesAndSendsNotification() throws IOException {
        // insert throws DuplicateKeyException, existing record is stale (≥24h) → overwrite → send
        when(cooldownRepo.insert(any(PayoutNotificationCooldown.class)))
                .thenThrow(new DuplicateKeyException("dup"));
        var staleRecord = new PayoutNotificationCooldown(
                "messenger-t3:DRIVER_MISSING_BANK",
                new Date(System.currentTimeMillis() - TimeUnit.HOURS.toMillis(25)) // 25h ago — stale
        );
        when(cooldownRepo.findById("messenger-t3:DRIVER_MISSING_BANK"))
                .thenReturn(Optional.of(staleRecord));
        when(cooldownRepo.save(any(PayoutNotificationCooldown.class)))
                .thenReturn(new PayoutNotificationCooldown("messenger-t3:DRIVER_MISSING_BANK", new Date()));
        when(whatsAppService.sendMessage(anyString(), any())).thenReturn(callMock);

        serviceWithCooldown.notifyDriverMissingBankDetails("0821234567", "Sipho", "messenger-t3");

        verify(cooldownRepo).save(any(PayoutNotificationCooldown.class));
        verify(whatsAppService).sendMessage(anyString(), any());
    }

    @Test
    void acquireCooldown_twoDistinctRecipients_bothNotificationsAreSent() throws IOException {
        // Two different recipients → distinct cooldown keys → both inserts succeed → both send
        when(cooldownRepo.insert(any(PayoutNotificationCooldown.class)))
                .thenReturn(new PayoutNotificationCooldown("", new Date()));
        when(whatsAppService.sendMessage(anyString(), any())).thenReturn(callMock);

        serviceWithCooldown.notifyDriverMissingBankDetails("0821234567", "Sipho", "messenger-t4a");
        serviceWithCooldown.notifyDriverMissingBankDetails("0829876543", "Thabo", "messenger-t4b");

        verify(whatsAppService, times(2)).sendMessage(anyString(), any());
    }

    @Test
    void acquireCooldown_sameRecipientTwice_secondCallIsSuppressedWhenCooldownActive() {
        // Same recipient, second call within 24h → suppressed
        // First call: insert succeeds
        when(cooldownRepo.insert(any(PayoutNotificationCooldown.class)))
                .thenReturn(new PayoutNotificationCooldown("messenger-t5:DRIVER_MISSING_BANK", new Date()))
                .thenThrow(new DuplicateKeyException("dup"));
        var freshRecord = new PayoutNotificationCooldown(
                "messenger-t5:DRIVER_MISSING_BANK",
                new Date() // just created
        );
        when(cooldownRepo.findById("messenger-t5:DRIVER_MISSING_BANK"))
                .thenReturn(Optional.of(freshRecord));
        lenient().when(whatsAppService.sendMessage(anyString(), any())).thenReturn(callMock);

        serviceWithCooldown.notifyDriverMissingBankDetails("0821234567", "Sipho", "messenger-t5");
        serviceWithCooldown.notifyDriverMissingBankDetails("0821234567", "Sipho", "messenger-t5");

        // Only one notification should have been sent
        verify(whatsAppService, times(1)).sendMessage(anyString(), any());
    }

    // ─── notifyDriverPayoutCompleted (FEAT-001) ──────────────────────────────

    @Test
    void notifyDriverPayoutCompleted_blankMobile_returnsWithoutSending() {
        // Branch 1a: blank string — guard fires, early return, no outbound call
        assertDoesNotThrow(() -> service.notifyDriverPayoutCompleted("", "Sipho", java.math.BigDecimal.valueOf(103.00), "payout-001", BankAccType.CHEQUE));
        verify(whatsAppService, never()).sendMessage(anyString(), any());

        // Branch 1b: null — NPE caught inside try/catch (after blank guard check), no outbound call
        assertDoesNotThrow(() -> service.notifyDriverPayoutCompleted(null, "Sipho", java.math.BigDecimal.valueOf(103.00), "payout-001", BankAccType.CHEQUE));
        verify(whatsAppService, never()).sendMessage(anyString(), any());
    }

    @Test
    void notifyDriverPayoutCompleted_validMobile_postsTemplateWithNameAndAmount() throws java.io.IOException {
        when(whatsAppService.sendMessage(anyString(), any())).thenReturn(callMock);

        service.notifyDriverPayoutCompleted("0821234567", "Sipho Dlamini", java.math.BigDecimal.valueOf(103.50), "payout-p1", BankAccType.CHEQUE);

        ArgumentCaptor<WhatsappTemplateRequest> captor = ArgumentCaptor.forClass(WhatsappTemplateRequest.class);
        verify(whatsAppService).sendMessage(eq("testPhoneId"), captor.capture());
        verify(callMock).execute();

        WhatsappTemplateRequest request = captor.getValue();
        // 0-prefix normalised to +27
        assertEquals("+27821234567", request.getTo());
        assertEquals("driver_payout_completed_v2", request.getTemplate().getName());
        assertEquals("en", request.getTemplate().getLanguage().getCode());
        var bodyComp = request.getTemplate().getComponents().get(0);
        assertEquals(WhatsappTemplateRequest.ComponentType.BODY, bodyComp.getType());
        // {{1}} = driver name
        assertEquals("Sipho Dlamini", bodyComp.getParameters().get(0).getText());
        // {{2}} = amount formatted to 2 decimal places
        assertEquals("103.50", bodyComp.getParameters().get(1).getText());
        // Uses DRIVER audience
        verify(senderResolver).resolve(Audience.DRIVER, null);
    }

    @Test
    void notifyDriverPayoutCompleted_normalizesZeroPrefixMobileNumber() throws java.io.IOException {
        when(whatsAppService.sendMessage(anyString(), any())).thenReturn(callMock);

        service.notifyDriverPayoutCompleted("0829991234", "Driver", java.math.BigDecimal.valueOf(50.00), "payout-p2", BankAccType.CHEQUE);

        ArgumentCaptor<WhatsappTemplateRequest> captor = ArgumentCaptor.forClass(WhatsappTemplateRequest.class);
        verify(whatsAppService).sendMessage(anyString(), captor.capture());
        assertEquals("+27829991234", captor.getValue().getTo());
    }

    @Test
    void notifyDriverPayoutCompleted_fallbackDriverName_whenNameIsBlankOrNull() throws java.io.IOException {
        when(whatsAppService.sendMessage(anyString(), any())).thenReturn(callMock);

        service.notifyDriverPayoutCompleted("0821234567", "", java.math.BigDecimal.valueOf(75.00), "payout-p3", BankAccType.CHEQUE);

        ArgumentCaptor<WhatsappTemplateRequest> captor = ArgumentCaptor.forClass(WhatsappTemplateRequest.class);
        verify(whatsAppService).sendMessage(anyString(), captor.capture());
        var bodyComp = captor.getValue().getTemplate().getComponents().get(0);
        assertEquals("Driver", bodyComp.getParameters().get(0).getText());
    }

    @Test
    void notifyDriverPayoutCompleted_amountFormattedToTwoDecimalPlaces() throws java.io.IOException {
        when(whatsAppService.sendMessage(anyString(), any())).thenReturn(callMock);

        // Integer amount should be formatted with .00
        service.notifyDriverPayoutCompleted("0821234567", "Thabo", java.math.BigDecimal.valueOf(200), "payout-p4", BankAccType.CHEQUE);

        ArgumentCaptor<WhatsappTemplateRequest> captor = ArgumentCaptor.forClass(WhatsappTemplateRequest.class);
        verify(whatsAppService).sendMessage(anyString(), captor.capture());
        var bodyComp = captor.getValue().getTemplate().getComponents().get(0);
        assertEquals("200.00", bodyComp.getParameters().get(1).getText());
    }

    @Test
    void notifyDriverPayoutCompleted_senderThrows_doesNotRethrow() {
        when(whatsAppService.sendMessage(anyString(), any())).thenThrow(new RuntimeException("simulated network error"));
        assertDoesNotThrow(() -> service.notifyDriverPayoutCompleted("0821234567", "Sipho", java.math.BigDecimal.valueOf(103.00), "payout-p5", BankAccType.CHEQUE));
    }

    @Test
    void notifyDriverPayoutCompleted_cooldownActive_suppressesNotification() {
        // insert throws DuplicateKeyException, existing record is fresh (<24h) → suppressed
        when(cooldownRepo.insert(any(PayoutNotificationCooldown.class)))
                .thenThrow(new DuplicateKeyException("dup"));
        var freshRecord = new PayoutNotificationCooldown(
                "payout-p6:DRIVER_PAYOUT_COMPLETED",
                new Date(System.currentTimeMillis() - java.util.concurrent.TimeUnit.HOURS.toMillis(1)) // 1h ago — fresh
        );
        when(cooldownRepo.findById("payout-p6:DRIVER_PAYOUT_COMPLETED"))
                .thenReturn(Optional.of(freshRecord));

        serviceWithCooldown.notifyDriverPayoutCompleted("0821234567", "Sipho", java.math.BigDecimal.valueOf(103.00), "payout-p6", BankAccType.CHEQUE);

        // Notification must NOT be sent
        verify(whatsAppService, never()).sendMessage(anyString(), any());
    }

    @Test
    void notifyDriverPayoutCompleted_cooldownAcquired_sendsNotification() throws java.io.IOException {
        // insert succeeds → cooldown acquired → notification is sent
        when(cooldownRepo.insert(any(PayoutNotificationCooldown.class)))
                .thenReturn(new PayoutNotificationCooldown("payout-p7:DRIVER_PAYOUT_COMPLETED", new Date()));
        when(whatsAppService.sendMessage(anyString(), any())).thenReturn(callMock);

        serviceWithCooldown.notifyDriverPayoutCompleted("0821234567", "Sipho", java.math.BigDecimal.valueOf(103.00), "payout-p7", BankAccType.CHEQUE);

        verify(cooldownRepo).insert(any(PayoutNotificationCooldown.class));
        verify(whatsAppService).sendMessage(anyString(), any());
    }

    @Test
    void notifyDriverPayoutCompleted_twoDistinctPayouts_bothNotificationsAreSent() throws java.io.IOException {
        // Two different payout IDs → distinct cooldown keys → both inserts succeed → both send
        when(cooldownRepo.insert(any(PayoutNotificationCooldown.class)))
                .thenReturn(new PayoutNotificationCooldown("", new Date()));
        when(whatsAppService.sendMessage(anyString(), any())).thenReturn(callMock);

        serviceWithCooldown.notifyDriverPayoutCompleted("0821234567", "Sipho", java.math.BigDecimal.valueOf(103.00), "payout-p8a", BankAccType.CHEQUE);
        serviceWithCooldown.notifyDriverPayoutCompleted("0821234567", "Sipho", java.math.BigDecimal.valueOf(75.00), "payout-p8b", BankAccType.CHEQUE);

        // Both notifications sent — per-payout cooldown key means same driver gets both
        verify(whatsAppService, times(2)).sendMessage(anyString(), any());
    }

    @Test
    void notifyDriverPayoutCompleted_metaApiReturnsErrorResponse_doesNotThrowAndStillCallsExecute() throws IOException {
        // Cover the new success-logging fix branch: Meta returns a non-2xx HTTP response
        // (e.g. 400 "template not found") — no exception must escape and execute() must be called.
        when(whatsAppService.sendMessage(anyString(), any())).thenReturn(callMock);
        var errorBody = ResponseBody.create(MediaType.parse("application/json"),
                "{\"error\":{\"message\":\"Template not found\",\"code\":132001}}");
        when(callMock.execute()).thenReturn(Response.error(400, errorBody));

        assertDoesNotThrow(() -> service.notifyDriverPayoutCompleted(
                "0821234567", "Sipho", java.math.BigDecimal.valueOf(103.00), "payout-p9", BankAccType.CHEQUE));

        // The send was still attempted and execute() was called
        verify(whatsAppService).sendMessage(anyString(), any());
        verify(callMock).execute();
    }

    // ==================================================================================
    // normalizePhoneForCooldownKey (C-04 / C-05)
    // ==================================================================================

    @Test
    void normalizePhoneForCooldownKey_null_returnsEmptyString() {
        assertEquals("", WhatsappNotificationService.normalizePhoneForCooldownKey(null));
    }

    @Test
    void normalizePhoneForCooldownKey_e164_returnsLast9Digits() {
        assertEquals("821234567", WhatsappNotificationService.normalizePhoneForCooldownKey("+27821234567"));
    }

    @Test
    void normalizePhoneForCooldownKey_localPrefix_returnsLast9Digits() {
        assertEquals("821234567", WhatsappNotificationService.normalizePhoneForCooldownKey("0821234567"));
    }

    @Test
    void normalizePhoneForCooldownKey_27Prefix_returnsLast9Digits() {
        assertEquals("821234567", WhatsappNotificationService.normalizePhoneForCooldownKey("27821234567"));
    }

    @Test
    void normalizePhoneForCooldownKey_lessThan9Digits_returnsAll() {
        // Short input: 8 digits → returns all 8
        assertEquals("12345678", WhatsappNotificationService.normalizePhoneForCooldownKey("12345678"));
    }

    @Test
    void normalizePhoneForCooldownKey_mixedNonDigits_stripsAndTakesLast9() {
        assertEquals("821234567", WhatsappNotificationService.normalizePhoneForCooldownKey("+27-82-123-4567"));
    }

    // ==================================================================================
    // sendProfileLink (C-05 / ADR-029 amendment)
    // ==================================================================================

    @Test
    void sendProfileLink_nullCooldownRepo_cooldownAcquiredAlways_andSends() throws IOException {
        // service (null cooldownRepo) → acquireCooldown is a no-op → SENT
        when(whatsAppService.sendMessage(anyString(), any())).thenReturn(callMock);

        WhatsappNotificationService.ProfileLinkOutcome result = service.sendProfileLink(
                "+27821234567", "izinga_earn_profile_link", Audience.DRIVER, null, 600_000L);

        assertEquals(WhatsappNotificationService.ProfileLinkOutcome.SENT, result);
        verify(whatsAppService).sendMessage(anyString(), any());
    }

    @Test
    void sendProfileLink_cooldownRepoWired_insertSucceeds_returnsSent() throws IOException {
        when(cooldownRepo.insert(any(PayoutNotificationCooldown.class)))
                .thenReturn(new PayoutNotificationCooldown("PROFILE_LINK:821234567", new Date()));
        when(whatsAppService.sendMessage(anyString(), any())).thenReturn(callMock);

        WhatsappNotificationService.ProfileLinkOutcome result = serviceWithCooldown.sendProfileLink(
                "+27821234567", "izinga_earn_profile_link", Audience.DRIVER, null, 600_000L);

        assertEquals(WhatsappNotificationService.ProfileLinkOutcome.SENT, result);
        verify(whatsAppService).sendMessage(anyString(), any());
    }

    @Test
    void sendProfileLink_cooldownActive_returnsCooldown() {
        // Insert throws DuplicateKeyException AND the found record is fresh (< window)
        when(cooldownRepo.insert(any(PayoutNotificationCooldown.class)))
                .thenThrow(new DuplicateKeyException("dup"));
        var freshRecord = new PayoutNotificationCooldown(
                "PROFILE_LINK:821234567",
                new Date(System.currentTimeMillis() - 60_000L) // 1 min ago — fresh within 10-min window
        );
        when(cooldownRepo.findById("PROFILE_LINK:821234567")).thenReturn(Optional.of(freshRecord));

        WhatsappNotificationService.ProfileLinkOutcome result = serviceWithCooldown.sendProfileLink(
                "+27821234567", "izinga_earn_profile_link", Audience.DRIVER, null, 600_000L);

        assertEquals(WhatsappNotificationService.ProfileLinkOutcome.COOLDOWN, result);
        verify(whatsAppService, never()).sendMessage(anyString(), any());
    }

    @Test
    void sendProfileLink_whatsappSendThrows_returnsFailed_andReleasesCooldown() throws IOException {
        // NOTE-01: on send failure the cooldown entry must be deleted so the caller can retry.
        when(cooldownRepo.insert(any(PayoutNotificationCooldown.class)))
                .thenReturn(new PayoutNotificationCooldown("PROFILE_LINK:821234567", new Date()));
        when(whatsAppService.sendMessage(anyString(), any())).thenReturn(callMock);
        // Use doThrow to avoid calling the checked-exception method during stub setup
        doThrow(new IOException("network timeout")).when(callMock).execute();

        WhatsappNotificationService.ProfileLinkOutcome result = serviceWithCooldown.sendProfileLink(
                "+27821234567", "izinga_earn_profile_link", Audience.DRIVER, null, 600_000L);

        assertEquals(WhatsappNotificationService.ProfileLinkOutcome.FAILED, result);
        // NOTE-01: cooldown must be released (deleted) so the caller can retry immediately.
        verify(cooldownRepo).deleteById("PROFILE_LINK:821234567");
    }

    /**
     * NOTE-01: after a failed send (cooldown released), a second call must attempt the send again
     * rather than returning COOLDOWN.
     */
    @Test
    void sendProfileLink_failedSend_secondCallAttemptsSendAgain() throws IOException {
        // First insert succeeds → cooldown acquired; execute() throws → cooldown deleted
        when(cooldownRepo.insert(any(PayoutNotificationCooldown.class)))
                .thenReturn(new PayoutNotificationCooldown("PROFILE_LINK:821234567", new Date()));
        when(whatsAppService.sendMessage(anyString(), any())).thenReturn(callMock);
        // Use doThrow to safely stub a checked-exception method
        doThrow(new IOException("first attempt fails")).when(callMock).execute();

        WhatsappNotificationService.ProfileLinkOutcome first = serviceWithCooldown.sendProfileLink(
                "+27821234567", "izinga_earn_profile_link", Audience.DRIVER, null, 600_000L);
        assertEquals(WhatsappNotificationService.ProfileLinkOutcome.FAILED, first);
        verify(cooldownRepo).deleteById("PROFILE_LINK:821234567");

        // Second call: insert succeeds again (cooldown was released) → execute() succeeds → SENT
        // Use doReturn to safely re-stub after a doThrow
        doReturn(Response.success(new WhatsappTemplateResponse())).when(callMock).execute();

        WhatsappNotificationService.ProfileLinkOutcome second = serviceWithCooldown.sendProfileLink(
                "+27821234567", "izinga_earn_profile_link", Audience.DRIVER, null, 600_000L);
        assertEquals(WhatsappNotificationService.ProfileLinkOutcome.SENT, second);
        // insert called twice (once per attempt)
        verify(cooldownRepo, times(2)).insert(any(PayoutNotificationCooldown.class));
    }

    /**
     * NOTE-01: after a successful send, the cooldown entry is kept — a second call within the
     * window must return COOLDOWN (no double-send).
     */
    @Test
    void sendProfileLink_successfulSend_secondCallReturnsCooldown() throws IOException {
        // First call: insert succeeds → send succeeds → SENT; cooldown kept
        when(cooldownRepo.insert(any(PayoutNotificationCooldown.class)))
                .thenReturn(new PayoutNotificationCooldown("PROFILE_LINK:821234567", new Date()));
        when(whatsAppService.sendMessage(anyString(), any())).thenReturn(callMock);

        WhatsappNotificationService.ProfileLinkOutcome first = serviceWithCooldown.sendProfileLink(
                "+27821234567", "izinga_earn_profile_link", Audience.DRIVER, null, 600_000L);
        assertEquals(WhatsappNotificationService.ProfileLinkOutcome.SENT, first);
        verify(cooldownRepo, never()).deleteById(anyString());

        // Second call: insert throws DuplicateKeyException AND found record is fresh → COOLDOWN
        when(cooldownRepo.insert(any(PayoutNotificationCooldown.class)))
                .thenThrow(new DuplicateKeyException("dup"));
        var freshRecord = new PayoutNotificationCooldown(
                "PROFILE_LINK:821234567",
                new Date(System.currentTimeMillis() - 30_000L) // 30s ago — well within 10-min window
        );
        when(cooldownRepo.findById("PROFILE_LINK:821234567")).thenReturn(Optional.of(freshRecord));

        WhatsappNotificationService.ProfileLinkOutcome second = serviceWithCooldown.sendProfileLink(
                "+27821234567", "izinga_earn_profile_link", Audience.DRIVER, null, 600_000L);
        assertEquals(WhatsappNotificationService.ProfileLinkOutcome.COOLDOWN, second);
        // WhatsApp service called only once — the second request was suppressed
        verify(whatsAppService, times(1)).sendMessage(anyString(), any());
    }

    @Test
    void sendProfileLink_senderResolverUsesAudienceAndStoreId() throws IOException {
        when(cooldownRepo.insert(any(PayoutNotificationCooldown.class)))
                .thenReturn(new PayoutNotificationCooldown("PROFILE_LINK:821234567", new Date()));
        when(whatsAppService.sendMessage(anyString(), any())).thenReturn(callMock);

        serviceWithCooldown.sendProfileLink(
                "+27821234567", "izinga_earn_profile_link", Audience.STORE, "store-99", 600_000L);

        verify(senderResolver).resolve(Audience.STORE, "store-99");
    }

    // ==================================================================================
    // sendProfileLink — HTTP response checking (BUG: Retrofit execute() silent on 4xx/5xx)
    // ==================================================================================

    /**
     * Meta returns HTTP 400 (wrong template name, language, number not on WhatsApp, etc.).
     * The method must return FAILED and release the cooldown so the caller can retry immediately.
     */
    @Test
    void sendProfileLink_meta400Response_returnsFailed_andReleasesCooldown() throws IOException {
        when(cooldownRepo.insert(any(PayoutNotificationCooldown.class)))
                .thenReturn(new PayoutNotificationCooldown("PROFILE_LINK:821234567", new Date()));
        when(whatsAppService.sendMessage(anyString(), any())).thenReturn(callMock);
        var errorBody = ResponseBody.create(MediaType.parse("application/json"),
                "{\"error\":{\"message\":\"Template not found\",\"code\":132001}}");
        doReturn(Response.error(400, errorBody)).when(callMock).execute();

        WhatsappNotificationService.ProfileLinkOutcome result = serviceWithCooldown.sendProfileLink(
                "+27821234567", "izinga_earn_profile_link", Audience.DRIVER, null, 600_000L);

        assertEquals(WhatsappNotificationService.ProfileLinkOutcome.FAILED, result);
        // Cooldown must be released so the caller can retry
        verify(cooldownRepo).deleteById("PROFILE_LINK:821234567");
    }

    /**
     * After a Meta 400 (cooldown released), a second call must attempt the send again —
     * not return COOLDOWN.
     */
    @Test
    void sendProfileLink_meta400_secondCallAttemptsSendAgain() throws IOException {
        when(cooldownRepo.insert(any(PayoutNotificationCooldown.class)))
                .thenReturn(new PayoutNotificationCooldown("PROFILE_LINK:821234567", new Date()));
        when(whatsAppService.sendMessage(anyString(), any())).thenReturn(callMock);
        var errorBody = ResponseBody.create(MediaType.parse("application/json"), "{\"error\":{\"code\":132001}}");
        doReturn(Response.error(400, errorBody)).when(callMock).execute();

        WhatsappNotificationService.ProfileLinkOutcome first = serviceWithCooldown.sendProfileLink(
                "+27821234567", "izinga_earn_profile_link", Audience.DRIVER, null, 600_000L);
        assertEquals(WhatsappNotificationService.ProfileLinkOutcome.FAILED, first);
        verify(cooldownRepo).deleteById("PROFILE_LINK:821234567");

        // Second call: insert succeeds again (cooldown was released) → 200 → SENT
        var body = new WhatsappTemplateResponse();
        body.setMessages(java.util.List.of(new WhatsappTemplateResponse.Message("wamid.ABC123")));
        doReturn(Response.success(body)).when(callMock).execute();

        WhatsappNotificationService.ProfileLinkOutcome second = serviceWithCooldown.sendProfileLink(
                "+27821234567", "izinga_earn_profile_link", Audience.DRIVER, null, 600_000L);
        assertEquals(WhatsappNotificationService.ProfileLinkOutcome.SENT, second);
        // insert was called twice — once per attempt
        verify(cooldownRepo, times(2)).insert(any(PayoutNotificationCooldown.class));
    }

    /**
     * HTTP 200 response with a non-empty messages list — the wamid must be extracted
     * null-safely and SENT returned.
     */
    @Test
    void sendProfileLink_success200WithWamid_returnsSent() throws IOException {
        when(cooldownRepo.insert(any(PayoutNotificationCooldown.class)))
                .thenReturn(new PayoutNotificationCooldown("PROFILE_LINK:821234567", new Date()));
        when(whatsAppService.sendMessage(anyString(), any())).thenReturn(callMock);
        var body = new WhatsappTemplateResponse();
        body.setMessages(java.util.List.of(new WhatsappTemplateResponse.Message("wamid.XYZ789")));
        doReturn(Response.success(body)).when(callMock).execute();

        WhatsappNotificationService.ProfileLinkOutcome result = serviceWithCooldown.sendProfileLink(
                "+27821234567", "izinga_earn_profile_link", Audience.DRIVER, null, 600_000L);

        assertEquals(WhatsappNotificationService.ProfileLinkOutcome.SENT, result);
        // Cooldown must NOT be released on success
        verify(cooldownRepo, never()).deleteById(anyString());
    }

    /**
     * HTTP 200 response with null/empty body — must still return SENT without throwing NPE.
     */
    @Test
    void sendProfileLink_success200NullBody_returnsSent_noNpe() throws IOException {
        when(cooldownRepo.insert(any(PayoutNotificationCooldown.class)))
                .thenReturn(new PayoutNotificationCooldown("PROFILE_LINK:821234567", new Date()));
        when(whatsAppService.sendMessage(anyString(), any())).thenReturn(callMock);
        // Response.success(null) → body() returns null
        doReturn(Response.success(null)).when(callMock).execute();

        WhatsappNotificationService.ProfileLinkOutcome result = serviceWithCooldown.sendProfileLink(
                "+27821234567", "izinga_earn_profile_link", Audience.DRIVER, null, 600_000L);

        // Should not throw and must return SENT (a null body is still a successful HTTP response)
        assertEquals(WhatsappNotificationService.ProfileLinkOutcome.SENT, result);
        verify(cooldownRepo, never()).deleteById(anyString());
    }

    // ─── ADR-038 / EWALLET-HELP-01: eWallet template dispatch ──────────────────

    /**
     * AC-01-01 / ADR-038: When bankAccType is EWALLET, the ewallet template is dispatched
     * (not v2). Template name must be driver_payout_completed_ewallet, language en, BODY
     * component only (no BUTTON component).
     */
    @Test
    void notifyDriverPayoutCompleted_ewalletType_dispatchesEwalletTemplate_notV2() throws IOException {
        when(whatsAppService.sendMessage(anyString(), any())).thenReturn(callMock);

        service.notifyDriverPayoutCompleted("0821234567", "Sipho", java.math.BigDecimal.valueOf(250.00), "payout-ew1", BankAccType.EWALLET);

        ArgumentCaptor<WhatsappTemplateRequest> captor = ArgumentCaptor.forClass(WhatsappTemplateRequest.class);
        verify(whatsAppService).sendMessage(eq("testPhoneId"), captor.capture());
        verify(callMock).execute();

        WhatsappTemplateRequest request = captor.getValue();
        assertEquals("+27821234567", request.getTo());
        assertEquals("driver_payout_completed_ewallet", request.getTemplate().getName());
        assertEquals("en", request.getTemplate().getLanguage().getCode());

        // BODY only — no BUTTON component (Meta 132000 rejection if button is sent)
        var components = request.getTemplate().getComponents();
        assertEquals(1, components.size(), "eWallet template must have BODY component only — no BUTTON");
        var bodyComp = components.get(0);
        assertEquals(WhatsappTemplateRequest.ComponentType.BODY, bodyComp.getType());
        assertEquals("Sipho", bodyComp.getParameters().get(0).getText());
        assertEquals("250.00", bodyComp.getParameters().get(1).getText());

        verify(senderResolver).resolve(Audience.DRIVER, null);
    }

    /**
     * AC-01-02 / ADR-038: When bankAccType is CHEQUE (non-EWALLET), v2 template is dispatched
     * and the ewallet template is not used.
     */
    @Test
    void notifyDriverPayoutCompleted_nonEwalletType_dispatchesV2Template() throws IOException {
        when(whatsAppService.sendMessage(anyString(), any())).thenReturn(callMock);

        service.notifyDriverPayoutCompleted("0821234567", "Thabo", java.math.BigDecimal.valueOf(180.00), "payout-ew2", BankAccType.CHEQUE);

        ArgumentCaptor<WhatsappTemplateRequest> captor = ArgumentCaptor.forClass(WhatsappTemplateRequest.class);
        verify(whatsAppService).sendMessage(anyString(), captor.capture());

        assertEquals("driver_payout_completed_v2", captor.getValue().getTemplate().getName(),
                "CHEQUE type must dispatch v2, not ewallet template");
    }

    /**
     * ADR-038: SAVINGS type also dispatches v2 (non-eWallet path).
     */
    @Test
    void notifyDriverPayoutCompleted_savingsType_dispatchesV2Template() throws IOException {
        when(whatsAppService.sendMessage(anyString(), any())).thenReturn(callMock);

        service.notifyDriverPayoutCompleted("0821234567", "Nomsa", java.math.BigDecimal.valueOf(90.00), "payout-ew3", BankAccType.SAVINGS);

        ArgumentCaptor<WhatsappTemplateRequest> captor = ArgumentCaptor.forClass(WhatsappTemplateRequest.class);
        verify(whatsAppService).sendMessage(anyString(), captor.capture());

        assertEquals("driver_payout_completed_v2", captor.getValue().getTemplate().getName());
    }

    /**
     * AC-01-03 / ADR-038: When EWALLET template returns non-2xx (e.g. not yet Active in Meta),
     * the service logs the error and falls back to sending v2. No exception propagates.
     */
    @SuppressWarnings("unchecked")
    @Test
    void notifyDriverPayoutCompleted_ewalletTemplateNon2xx_fallsBackToV2() throws IOException {
        // First call (eWallet template) returns non-2xx; second call (v2 fallback) returns success.
        Call<WhatsappTemplateResponse> ewalletCall = mock(Call.class);
        Call<WhatsappTemplateResponse> v2Call = mock(Call.class);

        var ewalletErrorBody = ResponseBody.create(MediaType.parse("application/json"),
                "{\"error\":{\"message\":\"Template does not exist\",\"code\":132001}}");
        when(ewalletCall.execute()).thenReturn(Response.error(400, ewalletErrorBody));
        when(v2Call.execute()).thenReturn(Response.success(new WhatsappTemplateResponse()));

        // First sendMessage call → eWallet template; second → v2 fallback
        when(whatsAppService.sendMessage(anyString(), any())).thenReturn(ewalletCall).thenReturn(v2Call);

        assertDoesNotThrow(() -> service.notifyDriverPayoutCompleted(
                "0821234567", "Sipho", java.math.BigDecimal.valueOf(103.00), "payout-ew4", BankAccType.EWALLET));

        // Both calls must have been made: eWallet attempt + v2 fallback
        verify(whatsAppService, times(2)).sendMessage(anyString(), any());
        verify(ewalletCall).execute();
        verify(v2Call).execute();

        // The fallback call must have used v2 template name
        ArgumentCaptor<WhatsappTemplateRequest> captor = ArgumentCaptor.forClass(WhatsappTemplateRequest.class);
        verify(whatsAppService, times(2)).sendMessage(anyString(), captor.capture());
        var allRequests = captor.getAllValues();
        assertEquals("driver_payout_completed_ewallet", allRequests.get(0).getTemplate().getName(),
                "First attempt must be the eWallet template");
        assertEquals("driver_payout_completed_v2", allRequests.get(1).getTemplate().getName(),
                "Second attempt (fallback) must be v2");
    }

    /**
     * ADR-038: When EWALLET template call throws IOException (ambiguous — Meta may have accepted),
     * the service logs and returns WITHOUT falling back to v2. Only one sendMessage call is made.
     */
    @SuppressWarnings("unchecked")
    @Test
    void notifyDriverPayoutCompleted_ewalletTemplateIOException_noFallback() throws IOException {
        Call<WhatsappTemplateResponse> ewalletCall = mock(Call.class);
        when(ewalletCall.execute()).thenThrow(new IOException("connection reset"));
        when(whatsAppService.sendMessage(anyString(), any())).thenReturn(ewalletCall);

        assertDoesNotThrow(() -> service.notifyDriverPayoutCompleted(
                "0821234567", "Sipho", java.math.BigDecimal.valueOf(103.00), "payout-ew5", BankAccType.EWALLET));

        // Only one sendMessage call was made — no v2 fallback after IOException
        verify(whatsAppService, times(1)).sendMessage(anyString(), any());
        verify(ewalletCall).execute();
    }
}
