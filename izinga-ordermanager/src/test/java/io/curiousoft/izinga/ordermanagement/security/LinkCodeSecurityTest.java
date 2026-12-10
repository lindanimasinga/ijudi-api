package io.curiousoft.izinga.ordermanagement.security;

// ── Application repositories — @MockBean prevents MongoRepositoryFactoryBean startup ─────────
import io.curiousoft.izinga.commons.order.OrderRepository;
import io.curiousoft.izinga.commons.referral.FoodCustomerReferralCommissionRepo;
import io.curiousoft.izinga.commons.referral.FurnitureCustomerReferralCommissionRepo;
import io.curiousoft.izinga.commons.referral.StorePartnerStage1CommissionRepo;
import io.curiousoft.izinga.commons.referral.StorePartnerStage2CommissionRepo;
import io.curiousoft.izinga.commons.repo.DeviceRepository;
import io.curiousoft.izinga.commons.repo.IcaAcceptanceLogRepo;
// ProfileRepo<U> is a generic base interface on develop that lacks @NoRepositoryBean.
// Spring Data MongoDB 4.3.6 tries to create a MongoRepositoryFactoryBean for it, which fails
// in @WebMvcTest with "Expected lazy evaluation to yield a non-null value" at getProjectionFactory().
// The raw-type @MockBean below prevents the factory bean from being created.
// See: izinga-commons ProfileRepo.kt — @NoRepositoryBean should be added in a separate PR
// (tracked as IZINGA-ARCH: ProfileRepo missing @NoRepositoryBean).
import io.curiousoft.izinga.commons.repo.ProfileRepo;
import io.curiousoft.izinga.commons.repo.PromotionRepo;
import io.curiousoft.izinga.commons.repo.RestrictedRegionRepo;
import io.curiousoft.izinga.commons.repo.StoreDriverInvitationRepo;
import io.curiousoft.izinga.commons.repo.StoreRepository;
import io.curiousoft.izinga.commons.repo.UserProfileRepo;
import io.curiousoft.izinga.commons.security.AgentIdentityAuditLogRepository;
import io.curiousoft.izinga.messaging.aiAgent.config.AiAgentConfigRepository;
import io.curiousoft.izinga.messaging.aiAgent.conversation.ConversationHistoryRepository;
import io.curiousoft.izinga.messaging.repo.WhatsappSessionRepo;
import io.curiousoft.izinga.messaging.security.StoreScopeJwtService;
import io.curiousoft.izinga.messaging.whatsapp.PayoutNotificationCooldownRepository;
import io.curiousoft.izinga.messaging.whatsapp.lines.WhatsappLineAuditRepository;
import io.curiousoft.izinga.messaging.whatsapp.lines.WhatsappLineRepository;
import io.curiousoft.izinga.ordermanagement.auth.WhatsAppOtpRepository;
import io.curiousoft.izinga.ordermanagement.cancellation.CancellationAuditRepository;
import io.curiousoft.izinga.ordermanagement.cancellation.CancellationPolicyRepository;
import io.curiousoft.izinga.ordermanagement.leads.LeadRepository;
import io.curiousoft.izinga.ordermanagement.orders.quote.OrderQuoteRepository;
import io.curiousoft.izinga.ordermanagement.shoppinglist.ShoppingListRepository;
import io.curiousoft.izinga.ordermanagement.stores.StoreAgreementAuditRepository;
import io.curiousoft.izinga.ordermanagement.stores.StoreTierChangeAuditRepository;
import io.curiousoft.izinga.payfast.repo.MerchantSubscriptionRepository;
import io.curiousoft.izinga.qrcodegenerator.promocodes.repo.PromoCodeRepository;
import io.curiousoft.izinga.qrcodegenerator.promocodes.repo.RedeemedCodeRepository;
import io.curiousoft.izinga.qrcodegenerator.tips.LinkCodeUser;
import io.curiousoft.izinga.qrcodegenerator.tips.LinkCodeUserRepository;
import io.curiousoft.izinga.qrcodegenerator.tips.QRCodeService;
import io.curiousoft.izinga.qrcodegenerator.tips.controller.QRCodeController;
import io.curiousoft.izinga.recon.bank.BankConfigRepository;
import io.curiousoft.izinga.recon.payout.repo.AmbassadorPayoutRepository;
import io.curiousoft.izinga.recon.payout.repo.MessengerPayoutRepository;
import io.curiousoft.izinga.recon.payout.repo.PayoutRepository;
import io.curiousoft.izinga.recon.payout.repo.ReferralPartnerPayoutRepository;
import io.curiousoft.izinga.recon.payout.repo.ShopPayoutRepository;
import io.curiousoft.izinga.usermanagement.userconfig.UserConfigRepo;
import io.curiousoft.izinga.usermanagement.users.DocumentUploadSessionRepo;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.convert.MongoConverter;
import org.springframework.data.mongodb.core.mapping.MongoMappingContext;
import org.springframework.http.MediaType;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.BadJwtException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Instant;
import java.util.Collections;
import java.util.List;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Security filter-chain + ownership integration tests for POST /linkCode (SEC-LC-01).
 *
 * This test class imports the REAL SecurityConfig so assertions genuinely exercise the
 * production matcher ordering and ownership-enforcement logic.
 *
 * <p>Infrastructure design — identical to GenerateQRCodesSecurityTest:</p>
 * <p>IjudiApplication has explicit @EnableMongoRepositories (all modules) and
 * @EnableMongoAuditing. @WebMvcTest strips auto-configuration but those class-level
 * annotations still run when IjudiApplication is the auto-detected @SpringBootConfiguration.
 * To satisfy them without a live MongoDB connection, an inner @TestConfiguration provides:
 * <ul>
 *   <li>mongoMappingContext — @EnableMongoAuditing needs it by exact bean name</li>
 *   <li>mongoTemplate — @EnableMongoRepositories wires repositories via MongoRepositoryFactory
 *       whose constructor calls template.getConverter().getMappingContext() and whose
 *       getEntityInformation() calls mappingContext.getPersistentEntity(domainClass). Both must
 *       return non-null mocks so the factory can build proxy beans without connecting to
 *       MongoDB. Repository methods are never invoked in these security tests.</li>
 * </ul>
 * ApiVersionRewriteFilter is mocked (not the real bean) because MockMvc does not execute
 * servlet forwards regardless — the mock simply passes the request along without forwarding,
 * so T-16/T-17 assert only that the security chain admits the request (not 401).</p>
 *
 * <p>Test cases:</p>
 * <ul>
 *   <li>T-01: anonymous POST /linkCode → 401, no save</li>
 *   <li>T-02: invalid/expired bearer token POST /linkCode → 401, no save</li>
 *   <li>T-03: self (name == userId, name != subject), unlinked → 200, saved</li>
 *   <li>T-04: authenticated different user → 403, no save</li>
 *   <li>T-05: ROLE_ADMIN linking another userId → 200, saved</li>
 *   <li>T-06: ROLE_STORE_ADMIN linking another → 403, no save</li>
 *   <li>T-07: ROLE_MESSENGER_ADMIN linking another → 403, no save</li>
 *   <li>T-08: self, code already linked → 400, body exactly "Code already linked", no save</li>
 *   <li>T-09a: OTP-driver regression: name == subject, profile EXISTS → 200, saved</li>
 *   <li>T-09b: profile-existence check: name == subject, NO profile → 403, no save</li>
 *   <li>T-09c: ADMIN links to non-existent userId → 400 "User not found" (not "Code already linked"), no save</li>
 *   <li>T-11: blank linkCode → 400 (bean validation), no save</li>
 *   <li>T-12: blank userId → 400 (bean validation), no save</li>
 *   <li>T-14: anonymous GET /linkCode/ABCDE → not 401/403 (intentionally public)</li>
 *   <li>T-15: anonymous POST /v2/linkCode → 401, no save</li>
 *   <li>T-16: authenticated POST /v2/linkCode → not 401 (security chain admits it)</li>
 *   <li>T-17: authenticated POST /v2/linkCode ADMIN → not 401</li>
 * </ul>
 *
 * <p>Merge note: When feature/qr-card-theme is merged, test SEC-QR-R2 in
 * GenerateQRCodesSecurityTest must be updated — anonymous POST /linkCode now returns 401,
 * not 400/200.</p>
 */
@WebMvcTest(controllers = {QRCodeController.class})
@Import({SecurityConfig.class})
class LinkCodeSecurityTest {

    @Autowired
    private MockMvc mockMvc;

    // ── Security infrastructure mocks ─────────────────────────────────────────────────

    /**
     * JwtDecoder is required by the oauth2 resource server configuration.
     * Without a mock, Spring Boot auto-config would attempt a network fetch of the JWKS
     * endpoint from the issuer URI, which must not happen in unit tests.
     * Default Mockito mock returns null; T-02 configures it to throw BadJwtException.
     */
    @MockBean
    private JwtDecoder jwtDecoder;

    /**
     * SecurityConfig takes FirebaseJwtAuthenticationConverter as a constructor argument.
     * Mocking it here satisfies that dependency without pulling in UserProfileService
     * and all its transitive dependencies.
     */
    @MockBean
    private FirebaseJwtAuthenticationConverter jwtAuthenticationConverter;

    /**
     * SecurityConfig takes ApiVersionRewriteFilter as a constructor argument (the filter
     * is auto-registered separately; this mock satisfies the constructor injection only).
     * MockMvc does not execute servlet forwards in any case, so mocking the filter
     * does not change observable test behaviour for /v2/ paths.
     */
    @MockBean
    private ApiVersionRewriteFilter apiVersionRewriteFilter;

    /**
     * StoreScopeValidationFilter requires StoreScopeJwtService. The filter only activates for
     * /mcp/** paths (shouldNotFilter returns true for /linkCode), so this mock is a dependency
     * stub only — it is never called by the tests in this class.
     */
    @MockBean
    private StoreScopeJwtService storeScopeJwtService;

    /** QRCodeController dependency. */
    @MockBean
    private QRCodeService qrCodeService;

    // ── MongoDB repository mocks ────────────────────────────────────────────────────────
    // IjudiApplication's @EnableMongoRepositories spans 8 package roots (40+ interfaces).
    // @WebMvcTest strips auto-configurations but NOT explicit @Enable* annotations.
    // @MockBean for each interface prevents MongoRepositoryFactoryBean from being created;
    // the mock bean is used directly instead of going through the factory lifecycle.
    // This is the identical approach used in GenerateQRCodesSecurityTest.
    // ProfileRepo<U> lacks @NoRepositoryBean on develop, so Spring Data MongoDB 4.3.6 tries to
    // create a MongoRepositoryFactoryBean for it and fails at getProjectionFactory() with
    // "Expected lazy evaluation to yield a non-null value". Using name= targets only this bean;
    // a bare raw-type @MockBean would match storeRepository + userProfileRepo too, causing
    // "expected single matching bean, found [profileRepo, storeRepository, userProfileRepo]".
    // Fix tracked as: IZINGA-ARCH: ProfileRepo.kt missing @NoRepositoryBean (separate PR).
    @SuppressWarnings("rawtypes") @MockBean(name = "profileRepo") private ProfileRepo profileRepo;
    @MockBean private OrderRepository orderRepository;
    @MockBean private FoodCustomerReferralCommissionRepo foodCustomerReferralCommissionRepo;
    @MockBean private FurnitureCustomerReferralCommissionRepo furnitureCustomerReferralCommissionRepo;
    @MockBean private StorePartnerStage1CommissionRepo storePartnerStage1CommissionRepo;
    @MockBean private StorePartnerStage2CommissionRepo storePartnerStage2CommissionRepo;
    @MockBean private DeviceRepository deviceRepository;
    @MockBean private IcaAcceptanceLogRepo icaAcceptanceLogRepo;
    @MockBean private PromotionRepo promotionRepo;
    @MockBean private RestrictedRegionRepo restrictedRegionRepo;
    @MockBean private StoreDriverInvitationRepo storeDriverInvitationRepo;
    @MockBean private StoreRepository storeRepository;
    @MockBean private UserProfileRepo userProfileRepo;
    @MockBean private AgentIdentityAuditLogRepository agentIdentityAuditLogRepository;
    @MockBean private AiAgentConfigRepository aiAgentConfigRepository;
    @MockBean private ConversationHistoryRepository conversationHistoryRepository;
    @MockBean private WhatsappSessionRepo whatsappSessionRepo;
    @MockBean private PayoutNotificationCooldownRepository payoutNotificationCooldownRepository;
    @MockBean private WhatsappLineAuditRepository whatsappLineAuditRepository;
    @MockBean private WhatsappLineRepository whatsappLineRepository;
    @MockBean private WhatsAppOtpRepository whatsAppOtpRepository;
    @MockBean private CancellationAuditRepository cancellationAuditRepository;
    @MockBean private CancellationPolicyRepository cancellationPolicyRepository;
    @MockBean private LeadRepository leadRepository;
    @MockBean private OrderQuoteRepository orderQuoteRepository;
    @MockBean private ShoppingListRepository shoppingListRepository;
    @MockBean private StoreAgreementAuditRepository storeAgreementAuditRepository;
    @MockBean private StoreTierChangeAuditRepository storeTierChangeAuditRepository;
    @MockBean private MerchantSubscriptionRepository merchantSubscriptionRepository;
    @MockBean private PromoCodeRepository promoCodeRepository;
    @MockBean private RedeemedCodeRepository redeemedCodeRepository;
    @MockBean private LinkCodeUserRepository linkCodeUserRepository;
    @MockBean private BankConfigRepository bankConfigRepository;
    @MockBean private AmbassadorPayoutRepository ambassadorPayoutRepository;
    @MockBean private MessengerPayoutRepository messengerPayoutRepository;
    @MockBean private PayoutRepository payoutRepository;
    @MockBean private ReferralPartnerPayoutRepository referralPartnerPayoutRepository;
    @MockBean private ShopPayoutRepository shopPayoutRepository;
    @MockBean private UserConfigRepo userConfigRepo;
    @MockBean private DocumentUploadSessionRepo documentUploadSessionRepo;

    /**
     * IjudiApplication has both @EnableMongoAuditing and @EnableMongoRepositories.
     * @WebMvcTest strips auto-configuration but those explicit annotations still run.
     *
     * Strategy (identical to GenerateQRCodesSecurityTest):
     *
     * 1. mongoMappingContext — @EnableMongoAuditing needs it by exact bean name.
     *    A REAL MongoMappingContext with an empty initial entity set is used so that
     *    MongoRepositoryFactory.getEntityInformation() can resolve every domain class
     *    via classpath metadata scanning, without a live MongoDB connection.
     *
     * 2. mongoTemplate — @EnableMongoRepositories wires repositories via MongoRepositoryFactory
     *    whose constructor calls template.getConverter().getMappingContext(). The factory uses
     *    the SAME real MongoMappingContext bean, satisfying getPersistentEntity() lookups.
     *    Repository methods are never called in these security tests.
     */
    @TestConfiguration
    static class MongoInfrastructureMocks {

        @Bean(name = "mongoMappingContext")
        MongoMappingContext mongoMappingContext() throws Exception {
            MongoMappingContext ctx = new MongoMappingContext();
            ctx.setInitialEntitySet(Collections.emptySet());
            ctx.afterPropertiesSet();
            return ctx;
        }

        /**
         * Mock MongoTemplate whose converter returns the SAME real MongoMappingContext bean.
         * getMappingContext() returns a wildcard generic; doReturn() bypasses the javac check.
         */
        @Bean(name = "mongoTemplate")
        MongoTemplate mongoTemplate(MongoMappingContext mongoMappingContext) {
            MongoConverter converter = mock(MongoConverter.class);
            doReturn(mongoMappingContext).when(converter).getMappingContext();
            MongoTemplate template = mock(MongoTemplate.class);
            when(template.getConverter()).thenReturn(converter);
            return template;
        }
    }

    // ── Helpers ───────────────────────────────────────────────────────────────────────

    /** Build a minimal Jwt with the given subject. */
    private static Jwt buildJwt(String subject) {
        return Jwt.withTokenValue("test-token")
                .header("alg", "RS256")
                .subject(subject)
                .issuedAt(Instant.now())
                .expiresAt(Instant.now().plusSeconds(3600))
                .build();
    }

    /**
     * Build a JwtAuthenticationToken with an explicit principal name (may differ from subject).
     * This mirrors what FirebaseJwtAuthenticationConverter does in production:
     * principalName = profile.getId() when a profile exists, else jwt.getSubject() as fallback.
     */
    private static JwtAuthenticationToken jwtAuth(Jwt jwt, String principalName, String... roles) {
        List<SimpleGrantedAuthority> authorities = java.util.Arrays.stream(roles)
                .map(r -> new SimpleGrantedAuthority("ROLE_" + r))
                .collect(java.util.stream.Collectors.toList());
        return new JwtAuthenticationToken(jwt, authorities, principalName);
    }

    @BeforeEach
    void stubService() throws Exception {
        // ApiVersionRewriteFilter is a Servlet filter (@Component). @MockBean creates a Mockito
        // mock whose doFilter() does nothing by default — it does NOT call chain.doFilter(), so
        // the DispatcherServlet is never reached and all requests return 200 (empty).
        // This doAnswer passes every request straight through so the controller IS invoked.
        doAnswer(inv -> {
            ((FilterChain) inv.getArgument(2)).doFilter(
                    (ServletRequest)  inv.getArgument(0),
                    (ServletResponse) inv.getArgument(1));
            return null;
        }).when(apiVersionRewriteFilter).doFilter(any(ServletRequest.class), any(ServletResponse.class), any(FilterChain.class));

        // linkUser stub: returns a saved LinkCodeUser. Only called in success paths.
        lenient().when(qrCodeService.linkUser(any()))
                .thenReturn(new LinkCodeUser("user-profile-uuid", "ABCDE"));
        // getLinkedUser: returns null by default (unlinked). T-08 configures it to return non-null.
        lenient().when(qrCodeService.getLinkedUser(anyString())).thenReturn(null);
        // userProfileRepo.existsById: returns true by default (target user has a real profile).
        // Individual tests override for the no-profile / non-existent-user scenarios.
        lenient().when(userProfileRepo.existsById(anyString())).thenReturn(true);
    }

    // ── T-01: anonymous POST /linkCode → 401 ──────────────────────────────────────────

    @Test
    void T01_anonymous_post_linkCode_returns_401_and_does_not_save() throws Exception {
        mockMvc.perform(post("/linkCode")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"userId\":\"user1\",\"linkCode\":\"ABCDE\"}"))
                .andExpect(status().isUnauthorized());

        verify(qrCodeService, never()).linkUser(any());
    }

    // ── T-02: invalid/expired bearer token → 401 ──────────────────────────────────────

    @Test
    void T02_invalid_bearer_token_post_linkCode_returns_401_and_does_not_save() throws Exception {
        when(jwtDecoder.decode(anyString())).thenThrow(new BadJwtException("Token expired"));

        mockMvc.perform(post("/linkCode")
                        .header("Authorization", "Bearer invalid-or-expired-token")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"userId\":\"user1\",\"linkCode\":\"ABCDE\"}"))
                .andExpect(status().isUnauthorized());

        verify(qrCodeService, never()).linkUser(any());
    }

    // ── T-03: self (name == userId, name != subject), unlinked → 200 ─────────────────

    /**
     * Happy-path: caller owns the userId in the request. Principal name is the iZinga profile
     * UUID (different from the Firebase uid = subject), confirming a real profile exists.
     * Service returns the saved entity; test verifies status 200 AND that linkUser was called.
     */
    @Test
    void T03_self_own_userId_unlinked_returns_200_and_saves() throws Exception {
        // name = profile UUID (differs from Firebase uid)
        Jwt jwt = buildJwt("firebase-uid-different");
        JwtAuthenticationToken auth = jwtAuth(jwt, "user-profile-uuid", "CUSTOMER");

        mockMvc.perform(post("/linkCode")
                        .with(authentication(auth))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"userId\":\"user-profile-uuid\",\"linkCode\":\"ABCDE\"}"))
                .andExpect(status().isOk());

        verify(qrCodeService).linkUser(any());
    }

    // ── T-04: authenticated different user → 403 ─────────────────────────────────────

    @Test
    void T04_different_user_post_linkCode_returns_403_and_does_not_save() throws Exception {
        Jwt jwt = buildJwt("firebase-uid-other");
        JwtAuthenticationToken auth = jwtAuth(jwt, "user-a", "CUSTOMER");

        mockMvc.perform(post("/linkCode")
                        .with(authentication(auth))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"userId\":\"user-b\",\"linkCode\":\"ABCDE\"}"))
                .andExpect(status().isForbidden());

        verify(qrCodeService, never()).linkUser(any());
    }

    // ── T-05: ROLE_ADMIN linking another userId → 200 ────────────────────────────────

    @Test
    void T05_admin_linking_another_userId_returns_200_and_saves() throws Exception {
        Jwt jwt = buildJwt("admin-firebase-uid");
        JwtAuthenticationToken auth = jwtAuth(jwt, "admin-profile-uuid", "ADMIN");

        mockMvc.perform(post("/linkCode")
                        .with(authentication(auth))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"userId\":\"some-other-user\",\"linkCode\":\"ABCDE\"}"))
                .andExpect(status().isOk());

        verify(qrCodeService).linkUser(any());
    }

    // ── T-06: ROLE_STORE_ADMIN linking another → 403 ─────────────────────────────────

    @Test
    void T06_store_admin_linking_another_returns_403_and_does_not_save() throws Exception {
        Jwt jwt = buildJwt("store-admin-firebase-uid");
        JwtAuthenticationToken auth = jwtAuth(jwt, "store-admin-uuid", "STORE_ADMIN");

        mockMvc.perform(post("/linkCode")
                        .with(authentication(auth))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"userId\":\"some-other-user\",\"linkCode\":\"ABCDE\"}"))
                .andExpect(status().isForbidden());

        verify(qrCodeService, never()).linkUser(any());
    }

    // ── T-07: ROLE_MESSENGER_ADMIN linking another → 403 ─────────────────────────────

    @Test
    void T07_messenger_admin_linking_another_returns_403_and_does_not_save() throws Exception {
        Jwt jwt = buildJwt("messenger-admin-firebase-uid");
        JwtAuthenticationToken auth = jwtAuth(jwt, "messenger-admin-uuid", "MESSENGER_ADMIN");

        mockMvc.perform(post("/linkCode")
                        .with(authentication(auth))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"userId\":\"some-other-user\",\"linkCode\":\"ABCDE\"}"))
                .andExpect(status().isForbidden());

        verify(qrCodeService, never()).linkUser(any());
    }

    // ── T-08: self, code already linked → 400 "Code already linked" ──────────────────

    /**
     * The frontend identifies "already linked to another account" solely from the plain-text
     * body "Code already linked". This test asserts that exact text so a future refactor
     * does not silently break the frontend's conditional display logic.
     * The new validation 400 (blank fields) must NOT contain this phrase.
     */
    @Test
    void T08_self_code_already_linked_returns_400_body_Code_already_linked_and_does_not_save() throws Exception {
        // getLinkedUser returns a non-null existing link
        when(qrCodeService.getLinkedUser(anyString()))
                .thenReturn(new LinkCodeUser("user-profile-uuid", "ABCDE"));

        Jwt jwt = buildJwt("firebase-uid-different");
        JwtAuthenticationToken auth = jwtAuth(jwt, "user-profile-uuid", "CUSTOMER");

        mockMvc.perform(post("/linkCode")
                        .with(authentication(auth))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"userId\":\"user-profile-uuid\",\"linkCode\":\"ABCDE\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(content().string("Code already linked"));

        verify(qrCodeService, never()).linkUser(any());
    }

    // ── T-09a: OTP-driver regression — name == subject, profile EXISTS → 200 ───────────

    /**
     * WhatsAppOtpService.createUserProfile sets profile.id = uuid (a UUID.randomUUID() that
     * is ALSO the Firebase uid for OTP users). Therefore for a legitimately registered OTP
     * driver, FirebaseJwtAuthenticationConverter resolves principalName = profile.getId() = uid,
     * so jwtAuth.name == jwtAuth.token.subject is TRUE. The old uid-equality guard in commit
     * 59cdcaa4 incorrectly returned 403 for this caller. This test is the regression guard:
     * name == subject with a real profile must succeed.
     */
    @Test
    void T09a_otp_driver_name_equals_subject_profile_exists_returns_200_and_saves() throws Exception {
        // OTP driver: profile.id == firebase uid (WhatsAppOtpService sets profile.setId(uid))
        String otpDriverUid = "otp-driver-firebase-uid-uuid";
        Jwt jwt = buildJwt(otpDriverUid);
        // name == subject (the OTP-driver scenario); profile EXISTS (default stub returns true)
        JwtAuthenticationToken auth = new JwtAuthenticationToken(
                jwt, List.of(new SimpleGrantedAuthority("ROLE_MESSENGER")), otpDriverUid);

        mockMvc.perform(post("/linkCode")
                        .with(authentication(auth))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"userId\":\"otp-driver-firebase-uid-uuid\",\"linkCode\":\"ABCDE\"}"))
                .andExpect(status().isOk());

        verify(qrCodeService).linkUser(any());
    }

    // ── T-09b: profile-existence check — name == subject, NO profile → 403 ─────────────

    /**
     * A truly profile-less caller (not registered via OTP or standard flow) uses their raw
     * Firebase uid as principal name. No profile found → existsById returns false → 403.
     * This is the correct check: a repository lookup, not a uid-equality test.
     */
    @Test
    void T09b_profileless_caller_name_equals_subject_no_profile_returns_403_and_does_not_save() throws Exception {
        String profilelessUid = "profileless-firebase-uid-xyz";
        // Override default stub: this user has NO profile
        when(userProfileRepo.existsById(profilelessUid)).thenReturn(false);

        Jwt jwt = buildJwt(profilelessUid);
        JwtAuthenticationToken auth = new JwtAuthenticationToken(jwt, List.of(), profilelessUid);

        mockMvc.perform(post("/linkCode")
                        .with(authentication(auth))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"userId\":\"profileless-firebase-uid-xyz\",\"linkCode\":\"ABCDE\"}"))
                .andExpect(status().isForbidden());

        verify(qrCodeService, never()).linkUser(any());
    }

    // ── T-09c: ADMIN links to non-existent userId → 400 "User not found" ────────────────

    /**
     * An ADMIN can bypass ownership but the target userId must still exist as a real profile.
     * No profile → 400 with body "User not found" (admin-visible diagnostic, not a PII disclosure).
     * The body must NOT contain "Code already linked" to avoid frontend misidentification.
     */
    @Test
    void T09c_admin_linking_nonexistent_userId_returns_400_body_User_not_found_and_does_not_save() throws Exception {
        String ghostUserId = "ghost-user-id-does-not-exist";
        // Override default stub: this userId has NO profile
        when(userProfileRepo.existsById(ghostUserId)).thenReturn(false);

        Jwt jwt = buildJwt("admin-firebase-uid-2");
        JwtAuthenticationToken auth = jwtAuth(jwt, "admin-profile-uuid-2", "ADMIN");

        mockMvc.perform(post("/linkCode")
                        .with(authentication(auth))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"userId\":\"ghost-user-id-does-not-exist\",\"linkCode\":\"ABCDE\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(content().string("User not found"));

        verify(qrCodeService, never()).linkUser(any());
    }

    // ── T-11: blank linkCode → 400 (bean validation, @field:NotBlank) ────────────────

    @Test
    void T11_blank_linkCode_returns_400_and_does_not_save() throws Exception {
        Jwt jwt = buildJwt("firebase-uid-other");
        JwtAuthenticationToken auth = jwtAuth(jwt, "user-profile-uuid", "CUSTOMER");

        mockMvc.perform(post("/linkCode")
                        .with(authentication(auth))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"userId\":\"user-profile-uuid\",\"linkCode\":\" \"}"))
                .andExpect(status().isBadRequest());

        verify(qrCodeService, never()).linkUser(any());
    }

    // ── T-12: blank userId → 400 (bean validation, @field:NotBlank) ──────────────────

    @Test
    void T12_blank_userId_returns_400_and_does_not_save() throws Exception {
        Jwt jwt = buildJwt("firebase-uid-other");
        JwtAuthenticationToken auth = jwtAuth(jwt, "user-profile-uuid", "CUSTOMER");

        mockMvc.perform(post("/linkCode")
                        .with(authentication(auth))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"userId\":\"\",\"linkCode\":\"ABCDE\"}"))
                .andExpect(status().isBadRequest());

        verify(qrCodeService, never()).linkUser(any());
    }

    // ── T-14: anonymous GET /linkCode/{code} → not 401/403 (intentionally public) ────

    @Test
    void T14_anonymous_get_linkCode_code_is_not_401_or_403() throws Exception {
        mockMvc.perform(get("/linkCode/ABCDE"))
                .andExpect(result -> {
                    int status = result.getResponse().getStatus();
                    if (status == 401 || status == 403) {
                        throw new AssertionError(
                                "GET /linkCode/{code} must be public but got HTTP " + status);
                    }
                });
    }

    // ── T-15: anonymous POST /v2/linkCode → 401 ──────────────────────────────────────

    @Test
    void T15_anonymous_post_v2_linkCode_returns_401() throws Exception {
        mockMvc.perform(post("/v2/linkCode")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"userId\":\"user1\",\"linkCode\":\"ABCDE\"}"))
                .andExpect(status().isUnauthorized());

        verify(qrCodeService, never()).linkUser(any());
    }

    // ── T-16: authenticated POST /v2/linkCode → security chain admits it (not 401) ───

    /**
     * With ApiVersionRewriteFilter mocked, MockMvc does not execute the servlet forward
     * (/v2/linkCode → /linkCode). The important invariant is that the SECURITY chain
     * admits an authenticated request to /v2/linkCode — it must not return 401.
     * (The /v2/linkCode matcher in SecurityConfig ensures this.)
     * Ownership enforcement then runs inside the forwarded handler in production.
     */
    @Test
    void T16_authenticated_post_v2_linkCode_is_not_401() throws Exception {
        Jwt jwt = buildJwt("firebase-uid-other");
        JwtAuthenticationToken auth = jwtAuth(jwt, "user-profile-uuid", "CUSTOMER");

        mockMvc.perform(post("/v2/linkCode")
                        .with(authentication(auth))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"userId\":\"user-profile-uuid\",\"linkCode\":\"ABCDE\"}"))
                .andExpect(result -> {
                    int status = result.getResponse().getStatus();
                    if (status == 401) {
                        throw new AssertionError(
                                "Authenticated POST /v2/linkCode must not return 401 but got HTTP " + status);
                    }
                });
    }

    // ── T-17: ADMIN authenticated POST /v2/linkCode → not 401 ─────────────────────────

    /**
     * Verifies the security chain does NOT return 401 for an authenticated ADMIN request to
     * /v2/linkCode. Ownership check and actual service call happen after the security layer.
     */
    @Test
    void T17_admin_authenticated_post_v2_linkCode_is_not_401() throws Exception {
        Jwt jwt = buildJwt("admin-firebase-uid");
        JwtAuthenticationToken auth = jwtAuth(jwt, "admin-profile-uuid", "ADMIN");

        mockMvc.perform(post("/v2/linkCode")
                        .with(authentication(auth))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"userId\":\"some-user\",\"linkCode\":\"ABCDE\"}"))
                .andExpect(result -> {
                    int status = result.getResponse().getStatus();
                    if (status == 401) {
                        throw new AssertionError(
                                "Authenticated ADMIN POST /v2/linkCode must not return 401 but got HTTP " + status);
                    }
                });
    }
}
