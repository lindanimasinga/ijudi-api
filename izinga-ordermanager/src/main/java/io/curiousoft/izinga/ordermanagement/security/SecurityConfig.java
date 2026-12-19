package io.curiousoft.izinga.ordermanagement.security;

import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.firewall.HttpFirewall;
import org.springframework.security.web.firewall.StrictHttpFirewall;
import org.springframework.web.servlet.config.annotation.CorsRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import static org.springframework.http.HttpMethod.DELETE;
import static org.springframework.http.HttpMethod.GET;
import static org.springframework.http.HttpMethod.PATCH;
import static org.springframework.http.HttpMethod.POST;

@Configuration
@EnableMethodSecurity
public class SecurityConfig {

    private final ApiVersionRewriteFilter apiVersionRewriteFilter;
    private final FirebaseJwtAuthenticationConverter jwtAuthenticationConverter;

    public SecurityConfig(ApiVersionRewriteFilter apiVersionRewriteFilter,
                          FirebaseJwtAuthenticationConverter jwtAuthenticationConverter) {
        this.apiVersionRewriteFilter = apiVersionRewriteFilter;
        this.jwtAuthenticationConverter = jwtAuthenticationConverter;
    }

    @Bean
    public SecurityFilterChain filterChain(HttpSecurity http) throws Exception {
        http.cors(Customizer.withDefaults())
                .csrf(AbstractHttpConfigurer::disable)
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers("/sse", "/mcp/message", "/mcp/**").permitAll()
                        // WhatsApp OTP login endpoints — explicit POST-only, intentionally unauthenticated
                        // Rate-limited inside WhatsAppOtpService (per-phone + per-IP). SEC-01.
                        .requestMatchers(POST, "/auth/whatsapp/otp/send").permitAll()
                        .requestMatchers(POST, "/auth/whatsapp/otp/verify").permitAll()
                        // SEC-TB01-01-E: PayFast ITN webhook — explicitly public (no JWT, PayFast server-to-server).
                        // Security enforced by PayFast signature validation + server-to-server validate in PayFastItnHandler.
                        // Never remove or move to authenticated() — PayFast cannot supply a Bearer token.
                        .requestMatchers(POST, "/merchant/subscription/itn").permitAll()
                        // ADMIN-only QR card generation endpoint.
                        // Both paths are listed: ApiVersionRewriteFilter rewrites /v2/x → /x via a
                        // servlet forward AFTER the security filter has already evaluated /v2/generateQRCodes,
                        // so a single /generateQRCodes matcher would not cover the /v2 path. No HTTP method
                        // is specified because HEAD is also routed to GET handlers — omitting it ensures HEAD
                        // as a non-admin is correctly blocked as well.
                        .requestMatchers("/generateQRCodes", "/v2/generateQRCodes").hasRole("ADMIN")
                        .requestMatchers(GET, "/v2/promotion/**", "/v2/store/**").permitAll()
                        .requestMatchers(POST, "/v2/leads").permitAll()
                        .requestMatchers("/v2/**").authenticated()
                        .requestMatchers(GET, "/user/*/ambassador-qr", "/user/*/ambassador-drivers", "/user/*/ambassador-payouts").authenticated()
                        .requestMatchers(POST, "/ambassador").hasRole("ADMIN")
                        // SEC-05: /forward/** requires ADMIN or STORE_ADMIN (human correction forwarding)
                        .requestMatchers(GET, "/forward/**").hasAnyRole("ADMIN", "STORE_ADMIN")
                        // ADR-018 B-04: Store driver invite endpoint — STORE_ADMIN or ADMIN only
                        .requestMatchers(POST, "/store/*/invite").hasAnyRole("ADMIN", "STORE_ADMIN")
                        // ADR-018 B-06: Accept/reject require authentication (phone match enforced in service)
                        .requestMatchers(POST, "/store/*/invite/*/accept", "/store/*/invite/*/reject").authenticated()
                        // ADR-018 B-05: Public deep-link landing — no auth
                        .requestMatchers(GET, "/invite/*").permitAll()
                        // ADR-018 B-08: Messenger-admin invite — MESSENGER_ADMIN role only
                        .requestMatchers(POST, "/messenger-admin/*/invite").hasRole("MESSENGER_ADMIN")
                        .requestMatchers(POST, "/messenger-admin/*/invite/*/accept", "/messenger-admin/*/invite/*/reject").authenticated()
                        // SEC-01: store write endpoints require authentication; DELETE restricted to ADMIN
                        .requestMatchers(POST, "/store").authenticated()
                        .requestMatchers(PATCH, "/store/*", "/store/*/stock").authenticated()
                        // SEC-ONB02-03-C: sub-resource PATCH paths have THREE path segments
                        // (/store/{id}/ica-acceptance, /store/{id}/subscription-tier) and are NOT
                        // covered by the single-segment wildcard above — explicit matchers required.
                        .requestMatchers(PATCH, "/store/*/ica-acceptance").authenticated()
                        .requestMatchers(PATCH, "/store/*/subscription-tier").authenticated()
                        // TIER-BILLING-01: subscription initiate requires STORE_ADMIN (enforced via @PreAuthorize)
                        .requestMatchers(POST, "/merchant/subscription/initiate").authenticated()
                        .requestMatchers(DELETE, "/store/*").hasRole("ADMIN")
                        // SEC-B01: PATCH /user/* requires a valid authenticated session. Mandatory for AC-01.
                        // @PreAuthorize alone cannot produce 401 for anonymous callers while anyRequest().permitAll()
                        // is in effect — the filter chain must demand the token first. Never remove.
                        .requestMatchers(PATCH, "/user/*").authenticated()
                        // SEC-TIP-01 / SEC-PII-01: narrow public projection for the anonymous tip flow.
                        // pay.izinga.co.za/tip is served to anonymous QR-code scanners who cannot supply
                        // a Bearer token. The /public/tip-recipient endpoint returns ONLY id, name, imageUrl
                        // (TipRecipientResponse) — all bank/PII fields are absent by design.
                        // This matcher MUST remain ABOVE the GET /user/** authenticated() matcher below,
                        // and ABOVE anyRequest(). Never remove without a corresponding SEC-PII-01 audit.
                        .requestMatchers(GET, "/public/tip-recipient/**").permitAll()
                        // SEC-PII-01: gate /user collection and individual profile REST endpoints.
                        // GET /user (collection) — returns all profiles incl. bank/PII — admin roles only.
                        // GET /user/** (single profile + sub-paths) — requires auth; fine-grained
                        //   ownership/ADMIN enforcement is done by @PreAuthorize in-controller.
                        // POST /user stays public — self-registration flow; role-stripping applied
                        //   in UserController.create() (Fix F4-1) is the compensating control.
                        .requestMatchers(GET, "/user").hasAnyRole("ADMIN", "MESSENGER_ADMIN", "STORE_ADMIN")
                        .requestMatchers(GET, "/user/**").authenticated()
                        // WhatsApp webhook: Meta sends these without a Bearer token — must remain public.
                        // Authenticity enforced by HMAC signature (WhatsAppWebhookController.verifyHmacSignature).
                        .requestMatchers(GET, "/whatsapp/webhook").permitAll()
                        .requestMatchers(POST, "/whatsapp/webhook").permitAll()
                        // SEC-YOCO-01 defence-in-depth: /finalise/raw is the ONLY Yoco webhook entry point.
                        // Yoco cannot supply a Bearer token (server-to-server callback); HMAC validation
                        // inside the handler is the security control. The public /finalise/json overload
                        // has been removed (fix applied in YocoPaymentController.kt).
                        .requestMatchers(POST, "/yoco/payment/finalise/raw").permitAll()
                        // anyRequest() is kept as permitAll for now. Flipping to authenticated() would
                        // break several currently-public routes that have not yet been enumerated and
                        // explicitly permit-listed here: GET /store/**, GET /promotion/**, POST /user,
                        // GET /user-config/**, GET /bank/config/**, and others. That full audit is tracked
                        // as a follow-up task. The targeted matchers above close the critical PII/payment
                        // holes without introducing regressions. (Correctness over completeness — pentest fix.)
                        .anyRequest().permitAll()
                )
                .oauth2ResourceServer(oauth2 -> oauth2
                        .jwt(jwt -> jwt.jwtAuthenticationConverter(jwtAuthenticationConverter)));
        return http.build();
    }

    @Bean
    public WebMvcConfigurer corsConfigurer() {
        return new WebMvcConfigurer() {
            @Override
            public void addCorsMappings(CorsRegistry registry) {
                registry.addMapping("/**")
                        .allowedOrigins("*")
                        .allowedHeaders("*")
                        .allowedMethods("*");
            }
        };
    }

    @Bean
    public HttpFirewall allowUrlEncodedSlashHttpFirewall() {
        StrictHttpFirewall firewall = new StrictHttpFirewall();
        firewall.setAllowUrlEncodedDoubleSlash(true);
        return firewall;
    }

    @Configuration
    public class OpenApiConfig {
        @Bean
        public OpenAPI customOpenAPI() {
            final String securitySchemeName = "bearerAuth";
            return new OpenAPI()
                    .addSecurityItem(new SecurityRequirement().addList(securitySchemeName))
                    .components(new Components().addSecuritySchemes(securitySchemeName,
                            new SecurityScheme()
                                    .name(securitySchemeName)
                                    .type(SecurityScheme.Type.HTTP)
                                    .scheme("bearer")
                                    .bearerFormat("JWT")))
                    .info(new Info().title("My API").version("1.0"));
        }
    }
}