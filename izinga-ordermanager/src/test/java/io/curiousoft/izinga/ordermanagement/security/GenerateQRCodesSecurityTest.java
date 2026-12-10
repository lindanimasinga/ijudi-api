package io.curiousoft.izinga.ordermanagement.security;

// ── Application repositories — @MockBean prevents MongoRepositoryFactoryBean startup ─────────
import io.curiousoft.izinga.commons.order.OrderRepository;
import io.curiousoft.izinga.commons.referral.FoodCustomerReferralCommissionRepo;
import io.curiousoft.izinga.commons.referral.FurnitureCustomerReferralCommissionRepo;
import io.curiousoft.izinga.commons.referral.StorePartnerStage1CommissionRepo;
import io.curiousoft.izinga.commons.referral.StorePartnerStage2CommissionRepo;
import io.curiousoft.izinga.commons.repo.DeviceRepository;
import io.curiousoft.izinga.commons.repo.IcaAcceptanceLogRepo;
// ProfileRepo<U> is a generic base; StoreRepository and UserProfileRepo extend it and are mocked separately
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
import io.curiousoft.izinga.qrcodegenerator.tips.CardTheme;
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
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.web.servlet.MockMvc;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.util.Collections;
import javax.imageio.ImageIO;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.head;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Security filter-chain integration tests for the /generateQRCodes and /v2/generateQRCodes
 * endpoints.
 *
 * These tests import the REAL SecurityConfig so they exercise the actual matcher ordering
 * and ADMIN-only gate. A test config that re-declares the same rules would prove nothing.
 *
 * Infrastructure design:
 * IjudiApplication has explicit @EnableMongoRepositories (all modules) and @EnableMongoAuditing.
 * @WebMvcTest strips auto-configuration but those class-level annotations still run when
 * IjudiApplication is the auto-detected @SpringBootConfiguration. To satisfy them without a
 * live MongoDB connection, an inner @TestConfiguration provides:
 *   - mongoMappingContext   : @EnableMongoAuditing needs it by exact bean name
 *   - mongoTemplate         : @EnableMongoRepositories wires repositories via MongoRepositoryFactory
 *                             whose constructor calls template.getConverter().getMappingContext()
 *                             and whose getEntityInformation() calls
 *                             mappingContext.getPersistentEntity(domainClass). All three must
 *                             return non-null mocks so the factory can build the proxy beans.
 *                             Repository METHODS are never called in these security tests.
 *
 * Cases:
 *   SEC-QR-01: anonymous GET /generateQRCodes → 401
 *   SEC-QR-02: CUSTOMER GET /generateQRCodes → 403
 *   SEC-QR-03: ADMIN GET /generateQRCodes?batchSize=1 → 200
 *   SEC-QR-04: HEAD /generateQRCodes as CUSTOMER → 403
 *   SEC-QR-05: anonymous GET /v2/generateQRCodes → 401
 *   SEC-QR-06: CUSTOMER GET /v2/generateQRCodes → 403
 *   SEC-QR-07: HEAD /v2/generateQRCodes as CUSTOMER → 403
 *
 * Regression guards — these must NOT become 401/403 after the new matcher:
 *   SEC-QR-R1: anonymous GET /linkCode/TEST1 → not 401 and not 403
 *   SEC-QR-R2: anonymous POST /linkCode → not 401 (endpoint exists, 400/200 OK)
 *   SEC-QR-R3: anonymous GET /v2/store/somestore → not 401
 *
 * Note: MockMvc does not execute servlet forwards, so for /v2/generateQRCodes the security
 * decision is made on the original path before the ApiVersionRewriteFilter can forward it.
 * We assert only the security status for /v2 paths.
 */
@WebMvcTest(controllers = {QRCodeController.class})
@Import({SecurityConfig.class})
class GenerateQRCodesSecurityTest {

    @Autowired
    private MockMvc mockMvc;

    // ── Mocked infrastructure ───────────────────────────────────────────────────────

    /**
     * JwtDecoder is required by the oauth2 resource server configuration.
     * Without a mock, Spring Boot auto-config would attempt a network fetch of the JWKS
     * endpoint from the issuer URI, which must not happen in unit tests.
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
     */
    @MockBean
    private ApiVersionRewriteFilter apiVersionRewriteFilter;

    /**
     * StoreScopeValidationFilter requires StoreScopeJwtService as a constructor argument.
     * Without this mock the ApplicationContext fails to start in @WebMvcTest.
     */
    @MockBean
    private StoreScopeJwtService storeScopeJwtService;

    /** QRCodeController dependency. */
    @MockBean
    private QRCodeService qrCodeService;

    // ── MongoDB repository / repo mocks ────────────────────────────────────────────────────
    // IjudiApplication's @EnableMongoRepositories spans 8 package roots (40 interfaces).
    // @WebMvcTest strips auto-configurations but NOT explicit @Enable* annotations.
    // @MockBean for each interface prevents MongoRepositoryFactoryBean from being created;
    // the mock bean is used directly instead of going through the factory lifecycle.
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
     * @EnableMongoAuditing needs "mongoMappingContext" by exact bean name.
     *
     * @EnableMongoRepositories creates repository proxies via MongoRepositoryFactory.
     * The factory's constructor calls mongoTemplate.getConverter().getMappingContext(), and
     * its getEntityInformation() calls mappingContext.getPersistentEntity(domainClass).
     * All three must return non-null mocks so the factory can build proxy beans without
     * connecting to MongoDB. Repository methods are never invoked in these security tests.
     *
     * Plain @MockBean returns null for all methods. doReturn() bypasses wildcard-generic
     * compile constraints on getMappingContext() and getPersistentEntity().
     */
    @TestConfiguration
    static class MongoInfrastructureMocks {

        /**
         * A REAL (not mocked) MongoMappingContext satisfies two separate needs:
         *
         * 1. @EnableMongoAuditing looks up "mongoMappingContext" by exact bean name at startup.
         * 2. MongoRepositoryFactory calls
         *      mongoTemplate.getConverter().getMappingContext().getPersistentEntity(domainClass)
         *    when building each repository proxy. With a mock MappingContext, Mockito's argument
         *    matcher for getPersistentEntity(Class) was not matching during context startup
         *    (possibly due to wildcard-generic erasure or Mockito version behaviour), so the
         *    factory received null and threw "Entity must not be null".
         *
         * A real MongoMappingContext with an empty initial entity set needs no live MongoDB
         * connection — it only inspects classpath metadata when asked about an entity class.
         * That is exactly what the factory does, and it works without any network calls.
         */
        @Bean(name = "mongoMappingContext")
        MongoMappingContext mongoMappingContext() throws Exception {
            MongoMappingContext ctx = new MongoMappingContext();
            ctx.setInitialEntitySet(Collections.emptySet());
            ctx.afterPropertiesSet();
            return ctx;
        }

        /**
         * Mock MongoTemplate whose converter returns the SAME real MongoMappingContext bean so
         * that MongoRepositoryFactory.getEntityInformation() can resolve every domain class.
         * getMappingContext() returns a wildcard generic; doReturn bypasses the javac check.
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

    // ── Minimal valid PNG for ADMIN 200 test ────────────────────────────────────────

    private static byte[] minimalPng() throws Exception {
        BufferedImage img = new BufferedImage(1, 1, BufferedImage.TYPE_INT_RGB);
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        ImageIO.write(img, "png", baos);
        return baos.toByteArray();
    }

    @BeforeEach
    void stubService() throws Exception {
        lenient().when(qrCodeService.generateQRCodeImage(any(), any(), anyString(), anyInt(), anyInt(), any(CardTheme.class)))
                .thenReturn(minimalPng());
    }

    // ── /generateQRCodes ────────────────────────────────────────────────────────────

    @Test
    void SEC_QR_01_anonymous_get_generateQRCodes_returns_401() throws Exception {
        mockMvc.perform(get("/generateQRCodes").param("batchSize", "1"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    @WithMockUser(roles = {"CUSTOMER"})
    void SEC_QR_02_customer_get_generateQRCodes_returns_403() throws Exception {
        mockMvc.perform(get("/generateQRCodes").param("batchSize", "1"))
                .andExpect(status().isForbidden());
    }

    @Test
    @WithMockUser(roles = {"ADMIN"})
    void SEC_QR_03_admin_get_generateQRCodes_batchSize1_returns_200() throws Exception {
        mockMvc.perform(get("/generateQRCodes").param("batchSize", "1"))
                .andExpect(status().isOk());
    }

    @Test
    @WithMockUser(roles = {"CUSTOMER"})
    void SEC_QR_04_head_generateQRCodes_as_customer_returns_403() throws Exception {
        mockMvc.perform(head("/generateQRCodes").param("batchSize", "1"))
                .andExpect(status().isForbidden());
    }

    // ── /v2/generateQRCodes (security decision only — no servlet forward in MockMvc) ──

    @Test
    void SEC_QR_05_anonymous_get_v2_generateQRCodes_returns_401() throws Exception {
        mockMvc.perform(get("/v2/generateQRCodes").param("batchSize", "1"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    @WithMockUser(roles = {"CUSTOMER"})
    void SEC_QR_06_customer_get_v2_generateQRCodes_returns_403() throws Exception {
        mockMvc.perform(get("/v2/generateQRCodes").param("batchSize", "1"))
                .andExpect(status().isForbidden());
    }

    @Test
    @WithMockUser(roles = {"CUSTOMER"})
    void SEC_QR_07_head_v2_generateQRCodes_as_customer_returns_403() throws Exception {
        mockMvc.perform(head("/v2/generateQRCodes").param("batchSize", "1"))
                .andExpect(status().isForbidden());
    }

    // ── Regression guards — public endpoints must NOT become 401/403 ───────────────

    /**
     * SEC-QR-R1: GET /linkCode/{code} must remain public.
     * The endpoint returns null for an unknown code (service not wired here),
     * but it must pass the security filter — 404 is acceptable, 401/403 is not.
     */
    @Test
    void SEC_QR_R1_anonymous_get_linkCode_is_not_401_or_403() throws Exception {
        mockMvc.perform(get("/linkCode/TEST1"))
                .andExpect(result -> {
                    int status = result.getResponse().getStatus();
                    if (status == 401 || status == 403) {
                        throw new AssertionError(
                                "GET /linkCode/TEST1 must be public but got HTTP " + status);
                    }
                });
    }

    /**
     * SEC-QR-R2 (updated for SEC-LC-01): anonymous POST /linkCode now returns 401.
     * Before SEC-LC-01 (bugfix/sec-linkcode-auth) this endpoint was public (400 on
     * missing body was acceptable). SEC-LC-01 added the authenticated() matcher in
     * SecurityConfig, so the security filter now rejects anonymous callers with 401
     * before the controller is ever reached. This regression guard documents the new
     * expected behaviour so a future refactor that accidentally reverts the matcher
     * will be caught immediately.
     * GET /linkCode/{code} remains public — see SEC-QR-R1 above.
     */
    @Test
    void SEC_QR_R2_anonymous_post_linkCode_returns_401() throws Exception {
        mockMvc.perform(post("/linkCode")
                        .contentType("application/json")
                        .content("{\"userId\":\"u1\",\"linkCode\":\"ABCDE\"}"))
                .andExpect(status().isUnauthorized());
    }

    /**
     * SEC-QR-R3: GET /v2/store/{id} must remain public via the existing permitAll rule.
     * MockMvc does not follow the servlet forward, but the security layer must permit the
     * /v2/store/** path. We expect anything other than 401/403 (typically 404 since the
     * Store controller is not loaded here).
     */
    @Test
    void SEC_QR_R3_anonymous_get_v2_store_is_not_401_or_403() throws Exception {
        mockMvc.perform(get("/v2/store/some-store-id"))
                .andExpect(result -> {
                    int status = result.getResponse().getStatus();
                    if (status == 401 || status == 403) {
                        throw new AssertionError(
                                "GET /v2/store/** must be public but got HTTP " + status);
                    }
                });
    }
}
