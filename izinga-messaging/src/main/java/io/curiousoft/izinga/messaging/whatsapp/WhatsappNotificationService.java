package io.curiousoft.izinga.messaging.whatsapp;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.curiousoft.izinga.commons.model.*;
import io.curiousoft.izinga.messaging.whatsapp.lines.Audience;
import io.curiousoft.izinga.messaging.whatsapp.lines.WhatsappSenderResolver;
import io.curiousoft.izinga.messaging.whatsapp.templates.WhatsappTemplateRequest;
import io.curiousoft.izinga.messaging.whatsapp.templates.WhatsappTemplateResponse;
import io.curiousoft.izinga.messaging.whatsapp.templates.WhatsappTextRequest;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

import io.curiousoft.izinga.commons.notification.DriverInviteNotificationPort;
import io.curiousoft.izinga.commons.notification.PayoutNotificationPort;
import io.curiousoft.izinga.messaging.AdminOnlyNotificationService;

import jakarta.validation.constraints.NotNull;
import java.io.IOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static java.util.Optional.ofNullable;
import static java.util.TimeZone.getTimeZone;

@Service
public class WhatsappNotificationService implements AdminOnlyNotificationService, DriverInviteNotificationPort, PayoutNotificationPort {

    private static final Logger LOGGER = LoggerFactory.getLogger(WhatsappNotificationService.class);
    private static final long COOLDOWN_MILLIS = TimeUnit.HOURS.toMillis(24);

    private final WhatsAppService whatsAppService;
    private final WhatsappConfig whatsappConfig;
    private final ObjectMapper mapper;
    private final String driverWelcomeVideoUrl;
    /** REQ-08/SA-7: outbound phone line resolver — replaces all direct whatsappConfig.phoneId() call sites. */
    private final WhatsappSenderResolver senderResolver;
    /**
     * ADR-028: throttle repository for missing-bank payout notifications. Nullable so that
     * existing test setups that do not wire a repository continue to work (no-throttle mode).
     */
    @Nullable
    private final PayoutNotificationCooldownRepository cooldownRepository;

    public WhatsappNotificationService(WhatsAppService whatsAppService,
                                       io.curiousoft.izinga.messaging.whatsapp.WhatsappConfig whatsappConfig, ObjectMapper mapper,
                                       @Value("${whatsapp.driver.welcome.videoUrl:https://izinga-aut.s3.af-south-1.amazonaws.com/output.mp4}") String driverWelcomeVideoUrl,
                                       WhatsappSenderResolver senderResolver,
                                       @Nullable PayoutNotificationCooldownRepository cooldownRepository) {
        this.whatsAppService = whatsAppService;
        this.whatsappConfig = whatsappConfig;
        this.mapper = mapper;
        this.driverWelcomeVideoUrl = driverWelcomeVideoUrl;
        this.senderResolver = senderResolver;
        this.cooldownRepository = cooldownRepository;
    }

    @Override
    public void sendMessage(String mobileNumber, String message) {
        sendMessage(mobileNumber, message, Audience.CUSTOMER, null);
    }

    /**
     * REQ-23: reply on the same line the inbound message arrived on, instead of always
     * resolving the CUSTOMER/default line. Used by the inbound handler, which already has
     * the LineContext (audience + storeId) that determined which AI agent handled the message —
     * without this, a STORE-audience reply (e.g. RxNova24's AI agent) would be correctly
     * *worded* by the store's agent but sent out from the default WhatsApp number instead of
     * that store's dedicated number.
     */
    public void sendMessage(String mobileNumber, String message, Audience audience, @Nullable String storeId) {
        // For simple text messages, we can use the "text" type instead of a template
        try {
            WhatsappTextRequest request = new WhatsappTextRequest();
            String to = mobileNumber != null && mobileNumber.startsWith("0") ? mobileNumber.replaceFirst("0", "+27") : mobileNumber;
            request.setTo(to);
            var waMessage = new WhatsappTextRequest.Text();
            waMessage.setBody(message);
            request.setText(waMessage);
            whatsAppService.sendTextMessage(senderResolver.resolve(audience, storeId), request).execute();
            LOGGER.info("Sent text message to {}: {}", to, message);
        } catch (IOException e) {
            LOGGER.error("Failed to send text message to {}: {}", mobileNumber, message, e);
        }
    }

    @Override
    public void sendWelcomeMessageDriver(String mobileNumber, String driverName) {
        try {
            WhatsappTemplateRequest request = new WhatsappTemplateRequest();
            String to = mobileNumber != null && mobileNumber.startsWith("0") ? mobileNumber.replaceFirst("0", "+27") : mobileNumber;
            request.setTo(to);

            // The registered template 'driver_welcome' expects a HEADER (VIDEO) parameter and one positional BODY TEXT parameter.
            String displayName = driverName != null && !driverName.isBlank() ? driverName : "Driver";

            // Build template JSON (matching approved template: HEADER VIDEO + BODY TEXT positional parameter)
            var requestStr = """
                    {
                      "name": "driver_welcome_2",
                      "language": { "code": "en_US" },
                      "components": [
                        {
                          "type": "HEADER",
                          "parameters": [
                            {
                              "type": "VIDEO",
                              "video": { "link": "#videoUrl" }
                            }
                          ]
                        },
                        {
                          "type": "BODY",
                          "parameters": [
                            { "type": "TEXT", "text": "#name" }
                          ]
                        }
                      ]
                    }
                    """;

            // Replace tokens safely (avoid regex pitfalls)
            requestStr = requestStr.replace("#videoUrl", this.driverWelcomeVideoUrl == null ? "" : this.driverWelcomeVideoUrl)
                                   .replace("#name", displayName);

            var template = mapper.readValue(requestStr, WhatsappTemplateRequest.Template.class);
            request.setTemplate(template);
            whatsAppService.sendMessage(senderResolver.resolve(Audience.DRIVER, null), request).execute();
            LOGGER.info("Sent driver welcome message to {}", to);
        } catch (IOException e) {
            LOGGER.error("Failed to send welcome message to driver {}", mobileNumber, e);
        }
    }

    @Override
    public void sendDriverApprovedMessage(String mobileNumber, String driverName) {
        try {
            WhatsappTemplateRequest request = new WhatsappTemplateRequest();
            String to = mobileNumber != null && mobileNumber.startsWith("0") ? mobileNumber.replaceFirst("0", "+27") : mobileNumber;
            request.setTo(to);

            String displayName = driverName != null && !driverName.isBlank() ? driverName : "Driver";

            var requestStr = """
                    {
                      "name": "driver_approved_template",
                      "language": { "code": "en_US" },
                      "components": [
                        {
                          "type": "BODY",
                          "parameters": [
                            { "type": "TEXT", "text": "#name" }
                          ]
                        }
                      ]
                    }
                    """;

            requestStr = requestStr.replace("#name", displayName);

            var template = mapper.readValue(requestStr, WhatsappTemplateRequest.Template.class);
            request.setTemplate(template);
            whatsAppService.sendMessage(senderResolver.resolve(Audience.DRIVER, null), request).execute();
            LOGGER.info("Sent driver approved message to {}", to);
        } catch (IOException e) {
            LOGGER.error("Failed to send driver approved message to {}", mobileNumber, e);
        }
    }

    @Override
    public void notifyShopOrderPlaced(@NotNull Order order, StoreProfile store) throws IOException {
        // Request
        WhatsappTemplateRequest request = new WhatsappTemplateRequest();
        request.setTo(store.getMobileNumber().startsWith("0")
                ? store.getMobileNumber().replaceFirst("0", "+27")
                : store.getMobileNumber());
        var requestStr = """
                {
                  "name": "order_management_1",
                  "language": { "code": "en_US" },
                  "components": [
                    {
                      "type": "BODY",
                      "parameters": [
                        { "type": "TEXT", "text": "#name" },
                        { "type": "TEXT", "text": "#orderId" }
                      ]
                    }
                  ]
                }
                """
                .replaceAll("#orderId", order.getId())
                .replaceAll("#name", store.getName());
        var template = mapper.readValue(requestStr, WhatsappTemplateRequest.Template.class);
        request.setTemplate(template);
        whatsAppService.sendMessage(senderResolver.resolve(Audience.CUSTOMER, null), request)
                .execute();
    }

    @Override
    public void notifyMessengerOrderPlaced(Order order, UserProfile userProfile, StoreProfile shop) throws IOException {
        // Request
        WhatsappTemplateRequest request = new WhatsappTemplateRequest();
        request.setTo(userProfile.getMobileNumber().startsWith("0")
                ? userProfile.getMobileNumber().replaceFirst("0", "+27")
                : userProfile.getMobileNumber());
        var requestStr = """
                {
                  "name": "order_management_messenger",
                  "language": { "code": "en_US" },
                  "components": [
                    {
                      "type": "HEADER",
                      "format": "TEXT",
                      "text": "Order confirmed"
                    },
                    {
                      "type": "BODY",
                      "text": "Hi {{1}},\n\nA delivery has been confirmed from {{2}}\n\nThe order number is {{3}}.\n\nPlease view and process the delivery",
                      "parameters": [
                        { "type": "TEXT", "text": "#messenger" },
                        { "type": "TEXT", "text": "#shop" },
                        { "type": "TEXT", "text": "#orderId" }
                      ]
                    },
                    {
                      "type": "FOOTER",
                      "text": "iZinga"
                    },
                    {
                      "type": "BUTTONS",
                      "buttons": [
                        {
                          "type": "URL",
                          "text": "View Delivery",
                          "url": "https://driver.izinga.co.za/indivisuals/quote-approval/#orderId"
                        }
                      ]
                    }
                  ]
                }
                """
                .replaceAll("#orderId", order.getId())
                .replaceAll("#messenger", userProfile.getName())
                .replaceAll("#shop", shop.getName());
        var template = mapper.readValue(requestStr, WhatsappTemplateRequest.Template.class);
        request.setTemplate(template);
        whatsAppService.sendMessage(senderResolver.resolve(Audience.DRIVER, null), request)
                .execute();
    }

    @Override
    public void sendTipReceivedMessage(String mobileNumber, BigDecimal tip, BigDecimal payoutTotal) throws IOException {
        // Request
        WhatsappTemplateRequest request = new WhatsappTemplateRequest();
        request.setTo(mobileNumber.startsWith("0")
                ? mobileNumber.replaceFirst("0", "+27")
                : mobileNumber);
        var requestStr = """
                {
                  "name": "tip_message",
                  "language": { "code": "en" },
                  "components": [
                    {
                      "type": "BODY",
                      "parameters": [
                        { "type": "TEXT", "text": "#tip" },
                        { "type": "TEXT", "text": "#balance" }
                      ]
                    }
                  ]
                }
                """
                .replaceAll("#tip", tip.setScale(2, RoundingMode.HALF_EVEN).toString())
                .replaceAll("#balance", payoutTotal.setScale(2, RoundingMode.HALF_EVEN).toString());
        var template = mapper.readValue(requestStr, WhatsappTemplateRequest.Template.class);
        request.setTemplate(template);
        whatsAppService.sendMessage(senderResolver.resolve(Audience.DRIVER, null), request)
                .execute();
    }

    @Override
    public void sendDriverOrderCompletedMessage(UserProfile messenger, String orderNumber, BigDecimal orderAmount, BigDecimal payoutTotal) throws IOException {
        // Request
        var mobileNumber = messenger.getMobileNumber();
        WhatsappTemplateRequest request = new WhatsappTemplateRequest();
        request.setTo(mobileNumber.startsWith("0")
                ? mobileNumber.replaceFirst("0", "+27")
                : mobileNumber);
        var requestStr = """
                {
                  "name": "messenger_order_completed",
                  "language": { "code": "en" },
                  "components": [
                    {
                      "type": "BODY",
                      "parameters": [
                        { "type": "TEXT", "text": "#name" },
                        { "type": "TEXT", "text": "#orderAmount" },
                        { "type": "TEXT", "text": "#orderNumber" },
                        { "type": "TEXT", "text": "#payoutTotal" }
                      ]
                    }
                  ]
                }
                """
                .replaceAll("#name", messenger.getName())
                .replaceAll("#orderAmount", orderAmount.setScale(2, RoundingMode.HALF_EVEN).toString())
                .replaceAll("#orderNumber", orderNumber)
                .replaceAll("#payoutTotal", payoutTotal.setScale(2, RoundingMode.HALF_EVEN).toString());
        var template = mapper.readValue(requestStr, WhatsappTemplateRequest.Template.class);
        request.setTemplate(template);
        whatsAppService.sendMessage(senderResolver.resolve(Audience.DRIVER, null), request)
                .execute();
    }

    @Override
    public void sendTipReceivedMessageWithReward(String mobileNumber, BigDecimal tip, BigDecimal reward, BigDecimal payoutTotal) throws IOException {
        // Request
        WhatsappTemplateRequest request = new WhatsappTemplateRequest();
        request.setTo(mobileNumber.startsWith("0")
                ? mobileNumber.replaceFirst("0", "+27")
                : mobileNumber);
        var requestStr = """
                {
                   "name": "tip_with_reward_message",
                   "language": { "code": "en" },
                   "components": [
                     {
                       "type": "BODY",
                       "parameters": [
                         { "type": "TEXT", "text": "#tip" },
                         { "type": "TEXT", "text": "#reward" },
                         { "type": "TEXT", "text": "#balance" }
                       ]
                     }
                   ]
                 }
                """
                .replaceAll("#tip", tip.setScale(2, RoundingMode.HALF_EVEN).toString())
                .replaceAll("#reward", payoutTotal.setScale(2, RoundingMode.HALF_EVEN).toString())
                .replaceAll("#balance", payoutTotal.setScale(2, RoundingMode.HALF_EVEN).toString());
        var template = mapper.readValue(requestStr, WhatsappTemplateRequest.Template.class);
        request.setTemplate(template);
        whatsAppService.sendMessage(senderResolver.resolve(Audience.DRIVER, null), request)
                .execute();
    }

    @Override
    public void notifyOrderPlaced(Order order, Profile userProfile) throws IOException {
        // Request
        WhatsappTemplateRequest request = new WhatsappTemplateRequest();
        request.setTo(userProfile.getMobileNumber().startsWith("0")
                        ? userProfile.getMobileNumber().replaceFirst("0", "+27")
                        : userProfile.getMobileNumber());
        var requestStr = """
                {
                  "name": "order_confirmed",
                  "language": { "code": "en_US" },
                  "components": [
                    {
                      "type": "BODY",
                      "parameters": [
                        { "type": "TEXT", "text": "#name" },
                        { "type": "TEXT", "text": "#orderId" }
                      ]
                    },
                    {
                      "type": "BUTTON",
                      "sub_type": "URL",
                      "index": "0",
                      "parameters": [
                        { "type": "TEXT", "text": "#orderId" }
                      ]
                    }
                  ]
                }
                """
                .replaceAll("#orderId", order.getId())
                .replaceAll("#name", userProfile.getName());
        var template = mapper.readValue(requestStr, WhatsappTemplateRequest.Template.class);
        request.setTemplate(template);
        whatsAppService.sendMessage(senderResolver.resolve(Audience.CUSTOMER, null), request)
                .execute();
    }

    public void notifyQuoteAcceptedToCustomer(Order order, Profile customer) throws IOException {
        WhatsappTemplateRequest request = new WhatsappTemplateRequest();
        request.setTo(customer.getMobileNumber().startsWith("0")
                ? customer.getMobileNumber().replaceFirst("0", "+27")
                : customer.getMobileNumber());

        // Use a customer-facing template with TEXT parameters to request payment completion
        var requestStr = """
                {
                  "name": "quote_accepted_customer",
                  "language": { "code": "en_US" },
                  "components": [
                    {
                      "type": "BODY",
                      "parameters": [
                        { "type": "TEXT", "text": "#customerName" },
                        { "type": "TEXT", "text": "#orderId" }
                      ]
                    },
                    {
                      "type": "BUTTON",
                      "sub_type": "URL",
                      "index": "0",
                      "parameters": [
                        { "type": "TEXT", "text": "#paymentLink" }
                      ]
                    }
                  ]
                }
                """
                .replaceAll("#customerName", customer.getName() != null ? customer.getName() : "Customer")
                .replaceAll("#orderId", order.getId())
                .replaceAll("#paymentLink", order.getId());

        var template = mapper.readValue(requestStr, WhatsappTemplateRequest.Template.class);
        request.setTemplate(template);
        whatsAppService.sendMessage(senderResolver.resolve(Audience.CUSTOMER, null), request).execute();
    }

    public void notifyShoppingListRun(UserProfile customer, StoreProfile shop, String shoppingListName, BigDecimal shoppingListTotalAmount, String shoppingListId) throws IOException {
        WhatsappTemplateRequest request = new WhatsappTemplateRequest();
        request.setTo(customer.getMobileNumber().startsWith("0")
                ? customer.getMobileNumber().replaceFirst("0", "+27")
                : customer.getMobileNumber());
        var requestStr = """
                {
                  "name": "scheduled_groceries_purchuse_due3",
                  "language": {
                    "code": "en_US"
                  },
                  "components": [
                    {
                            "type": "HEADER",
                            "parameters": [
                              {
                                "type": "IMAGE",
                                "image": {
                                  "link": "#headerImage"
                                }
                              }
                            ]
                          },
                    {
                      "type": "BODY",
                      "parameters": [
                        { "type": "TEXT", "text": "#customerName" },
                        { "type": "TEXT", "text": "#shoppingListName" },
                        { "type": "TEXT", "text": "#amount" }
                      ]
                    },
                    {
                      "type": "BUTTON",
                      "sub_type": "URL",
                      "index": "0",
                      "parameters": [
                        { "type": "TEXT", "text": "#shoppingListId" }
                      ]
                    }
                  ]
                }
                """;
        requestStr = requestStr
                .replaceAll("#customerName", customer.getName() != null ? customer.getName() : "Customer")
                .replaceAll("#shoppingListName", shoppingListName)
                .replaceAll("#amount", ""+shoppingListTotalAmount)
                .replaceAll("#shoppingListId", shoppingListId)
                .replaceAll("#headerImage", shop.getImageUrl());
        var template = mapper.readValue(requestStr, WhatsappTemplateRequest.Template.class);
        request.setTemplate(template);
        whatsAppService.sendMessage(senderResolver.resolve(Audience.CUSTOMER, null), request).execute();
    }

    // java
    public void notifyMessengerQuoteAvailable(Order order, StoreProfile store, UserProfile messenger) {
        WhatsappTemplateRequest request = new WhatsappTemplateRequest();
        // normalize phone safely
        String to = (messenger != null && messenger.getMobileNumber() != null && messenger.getMobileNumber().startsWith("0"))
                ? messenger.getMobileNumber().replaceFirst("0", "+27")
                : (messenger != null ? messenger.getMobileNumber() : null);
        request.setTo(to);

        // scheduled date (fix year token and use 24h hour)
        var dateFormatter = new SimpleDateFormat("yyyy-MM-dd 'at' HH:mm");
        dateFormatter.setTimeZone(getTimeZone("Africa/Johannesburg"));
        String scheduledDate = dateFormatter.format(ofNullable(order.getShippingData())
                        .map(ShippingData::getPickUpTime)
                        .orElse(order.getCreatedDate()));

        // Build Template programmatically to ensure types match (HEADER expects LOCATION)
        WhatsappTemplateRequest.Template template = new WhatsappTemplateRequest.Template();
        template.setName("quote_request_for_acceptance2");
        var lang = new WhatsappTemplateRequest.Language();
        lang.setCode("en"); // matches template language
        template.setLanguage(lang);

        // HEADER component with LOCATION parameter
        WhatsappTemplateRequest.Component header = new WhatsappTemplateRequest.Component();
        header.setType(WhatsappTemplateRequest.ComponentType.HEADER);
        var headerParam = new WhatsappTemplateRequest.Parameter();
        headerParam.setType(WhatsappTemplateRequest.ParameterType.LOCATION);
        var loc = new WhatsappTemplateRequest.Location();
        var shiipingGeoPoints = order.getShippingData().getShippingDataGeoData().getFromGeoPoint();
        loc.setLatitude(shiipingGeoPoints.getLatitude());
        loc.setLongitude(shiipingGeoPoints.getLongitude());
        loc.setName("Delivery Location");
        loc.setAddress(order.getShippingData().getToAddress());
        headerParam.setLocation(loc);
        header.setParameters(List.of(headerParam));

        // BODY component with positional TEXT parameters: messenger name, quoteId, scheduledDate
        WhatsappTemplateRequest.Component body = new WhatsappTemplateRequest.Component();
        body.setType(WhatsappTemplateRequest.ComponentType.BODY);
        var p1 = new WhatsappTemplateRequest.Parameter(); p1.setType(WhatsappTemplateRequest.ParameterType.TEXT);
        p1.setText(messenger != null && messenger.getName() != null ? messenger.getName() : "Messenger");
        var p2 = new WhatsappTemplateRequest.Parameter(); p2.setType(WhatsappTemplateRequest.ParameterType.TEXT);
        p2.setText(order.getId() != null ? order.getId() : "");
        var p3 = new WhatsappTemplateRequest.Parameter(); p3.setType(WhatsappTemplateRequest.ParameterType.TEXT);
        p3.setText(scheduledDate);
        body.setParameters(List.of(p1, p2, p3));

        // BUTTON component (URL) — give the parameter expected by the template's URL (example uses shop id)
        WhatsappTemplateRequest.Component button = new WhatsappTemplateRequest.Component();
        button.setType(WhatsappTemplateRequest.ComponentType.BUTTON);
        button.setSub_type(WhatsappTemplateRequest.ButtonSubType.URL);
        button.setIndex(0);
        var bp = new WhatsappTemplateRequest.Parameter();
        bp.setType(WhatsappTemplateRequest.ParameterType.TEXT);
        bp.setText(order.getId());
        button.setParameters(List.of(bp));

        template.setComponents(List.of(header, body, button));
        request.setTemplate(template);

        try {
            whatsAppService.sendMessage(senderResolver.resolve(Audience.DRIVER, null), request).execute();
        } catch (IOException e) {
            LOGGER.error("Failed to send messenger quote available notification for order {} to {}",
                    order.getId(), (messenger != null ? messenger.getMobileNumber() : null), e);
        }
     }

    private static final String DEFAULT_LANDING_TEMPLATE = "izinga_landing_options";

    @Override
    public void sendLandingOptions(String mobileNumber, String name, UserProfile userProfile) {
        sendLandingOptions(mobileNumber, name, userProfile, Audience.CUSTOMER, null, null);
    }

    /** REQ-23: same reasoning as {@link #sendMessage(String, String, Audience, String)}. */
    public void sendLandingOptions(String mobileNumber, String name, UserProfile userProfile,
                                   Audience audience, @Nullable String storeId) {
        sendLandingOptions(mobileNumber, name, userProfile, audience, storeId, null);
    }

    /**
     * REQ-24: per-store landing template. A STORE line with its own Meta-approved template
     * (WhatsappLine.landingTemplateName, e.g. "rxnova24_landing_options") sends that instead
     * of the generic {@value #DEFAULT_LANDING_TEMPLATE}. Falls back to the generic template
     * when templateName is null/blank.
     */
    public void sendLandingOptions(String mobileNumber, String name, UserProfile userProfile,
                                   Audience audience, @Nullable String storeId, @Nullable String templateName) {
        try {
            WhatsappTemplateRequest request = new WhatsappTemplateRequest();
            String to = mobileNumber != null && mobileNumber.startsWith("0") ? mobileNumber.replaceFirst("0", "+27") : mobileNumber;
            request.setTo(to);

            String displayName = name != null && !name.isBlank() ? name : "Customer";
            String resolvedTemplateName = templateName != null && !templateName.isBlank()
                    ? templateName : DEFAULT_LANDING_TEMPLATE;

            var requestStr = """
                    {
                      "name": "#templateName",
                      "language": { "code": "en" },
                      "components": [
                        {
                          "type": "BODY",
                          "parameters": [
                            { "type": "TEXT", "text": "#name" }
                          ]
                        }
                      ]
                    }
                    """;

            // Safe replacements
            requestStr = requestStr.replace("#templateName", resolvedTemplateName);
            requestStr = requestStr.replace("#name", displayName);

             var template = mapper.readValue(requestStr, WhatsappTemplateRequest.Template.class);
             request.setTemplate(template);
             whatsAppService.sendMessage(senderResolver.resolve(audience, storeId), request).execute();
             LOGGER.info("Sent landing options to {} using template={}", to, resolvedTemplateName);
         } catch (IOException e) {
             LOGGER.error("Failed to send landing options to {}", mobileNumber, e);
         }
     }

    /**
     * ADR-029: MCP public tool — sends the iZinga shop options template to a customer.
     *
     * <p>Uses the {@code izinga_shop_options} Meta-approved template with a single BODY
     * TEXT parameter (the recipient's display name). The message is routed via the main
     * customer WhatsApp line ({@code Audience.CUSTOMER}, no store scope). This method is
     * intentionally NOT on the {@link io.curiousoft.izinga.messaging.AdminOnlyNotificationService}
     * interface — it is MCP-specific and should only be called from the MCP controller layer.</p>
     *
     * <p>Exception handling: {@code IOException} covers {@code mapper.readValue()} (which throws
     * {@code JsonProcessingException extends IOException}) and
     * {@code whatsAppService.sendMessage().execute()}. {@link WhatsappSenderResolver#resolve}
     * queries MongoDB via Spring Data and CAN throw unchecked {@code DataAccessException} on
     * connectivity or timeout failure. The outer {@code catch (Exception e)} absorbs both checked
     * and unchecked failures so no exception ever escapes this method (AC-09 graceful degradation).</p>
     *
     * @param mobileNumber the recipient's phone number (normalized to +27 prefix if starts with 0)
     * @param name         the recipient's display name used as the BODY TEXT parameter
     * @return {@code true} if the Meta API call completed without exception; {@code false} if any
     *         exception was absorbed (including unchecked {@code DataAccessException} from the sender
     *         resolver or unapproved-template failures from the WhatsApp API)
     */
    public boolean sendShopOptions(String mobileNumber, String name) {
        if (mobileNumber == null || mobileNumber.isBlank()) {
            LOGGER.warn("Cannot send shop options: mobile number is null or blank");
            return false;
        }
        try {
            WhatsappTemplateRequest request = new WhatsappTemplateRequest();
            String to = mobileNumber.startsWith("0")
                    ? mobileNumber.replaceFirst("0", "+27") : mobileNumber;
            request.setTo(to);

            String displayName = name != null && !name.isBlank() ? name : "Customer";

            var requestStr = """
                    {
                      "name": "izinga_shop_options",
                      "language": { "code": "en" },
                      "components": [
                        {
                          "type": "BODY",
                          "parameters": [
                            { "type": "TEXT", "text": "#name" }
                          ]
                        }
                      ]
                    }
                    """;

            requestStr = requestStr.replace("#name", displayName);

            var template = mapper.readValue(requestStr, WhatsappTemplateRequest.Template.class);
            request.setTemplate(template);
            whatsAppService.sendMessage(senderResolver.resolve(Audience.CUSTOMER, null), request).execute();
            // SEC-05: log at DEBUG and mask all but the last 4 digits (POPIA — personal information)
            LOGGER.debug("Sent shop options to ...{}", to.length() > 4 ? to.substring(to.length() - 4) : "****");
            return true;
        } catch (Exception e) {
            // AC-09: absorb ALL failures (checked IOException + unchecked DataAccessException from
            // senderResolver.resolve(), unapproved-template errors, etc.) so no exception escapes.
            LOGGER.error("Failed to send shop options notification", e);
            return false;
        }
    }

    @Override
    public void sendCrimnalCheckConsent(@Nullable String mobileNumber, @Nullable String name) {
        try {
            if (mobileNumber == null || mobileNumber.isBlank()) {
                LOGGER.warn("Cannot send criminal check consent: mobile number is null or blank");
                return;
            }

            WhatsappTemplateRequest request = new WhatsappTemplateRequest();
            String to = mobileNumber.startsWith("0") ? mobileNumber.replaceFirst("0", "+27") : mobileNumber;
            request.setTo(to);

            String displayName = name != null && !name.isBlank() ? name : "Driver";

            // Template for criminal record check consent request
            // Body: Hi {{1}}, as part of our driver verification process, we need your consent to perform a criminal background check.
            // This is required to ensure the safety of our customers and partners.
            // Please click below to provide your consent.
            var requestStr = """
                    {
                      "name": "_driver_verification_consent_required",
                      "language": { "code": "en" },
                      "components": [
                        {
                          "type": "BODY",
                          "parameters": [
                            { "type": "TEXT", "text": "#name" }
                          ]
                        }
                      ]
                    }
                    """;

            requestStr = requestStr.replace("#name", displayName);

            var template = mapper.readValue(requestStr, WhatsappTemplateRequest.Template.class);
            request.setTemplate(template);
            whatsAppService.sendMessage(senderResolver.resolve(Audience.DRIVER, null), request).execute();
            LOGGER.info("Sent criminal check consent request to {}", to);
        } catch (IOException e) {
            LOGGER.error("Failed to send criminal check consent to {}", mobileNumber, e);
        }
    }

    /**
     * BUG-3: Notifies a driver/messenger that their bank details are missing and payout generation
     * was skipped for their account.
     *
     * Template: {@code driver_missing_bank_details}
     * IMPORTANT: This template has NOT yet been submitted to Meta for approval.
     * The application code is wired and ready; the template submission is a PO/product action.
     * Until the template is approved, the Meta API call will fail with "template not found" —
     * the catch block below absorbs that failure so payout generation is never blocked.
     *
     * Suggested template body (UTILITY category, en, single BODY TEXT parameter + URL button):
     *   "Hi {{1}}, your iZinga payout is ready but we could not send it because your bank details
     *    are missing. Please update your profile to receive your earnings."
     *   Button: "Update Profile" → https://driver.izinga.co.za
     */
    @Override
    public void notifyDriverMissingBankDetails(@org.jetbrains.annotations.NotNull String mobileNumber,
                                               @org.jetbrains.annotations.NotNull String driverName,
                                               @org.jetbrains.annotations.NotNull String recipientId) {
        // ADR-028: throttle — at most one notification per recipientId per 24 hours
        if (!acquireCooldown(recipientId + ":DRIVER_MISSING_BANK")) {
            return; // suppressed — cooldown active
        }
        try {
            if (mobileNumber.isBlank()) {
                LOGGER.warn("notifyDriverMissingBankDetails: mobileNumber is blank — skipping");
                return;
            }

            String to = mobileNumber.startsWith("0") ? mobileNumber.replaceFirst("0", "+27") : mobileNumber;
            String safeDriverName = (driverName != null && !driverName.isBlank()) ? driverName : "Driver";

            var nameParam = new WhatsappTemplateRequest.Parameter();
            nameParam.setType(WhatsappTemplateRequest.ParameterType.TEXT);
            nameParam.setText(safeDriverName);

            var bodyComponent = new WhatsappTemplateRequest.Component();
            bodyComponent.setType(WhatsappTemplateRequest.ComponentType.BODY);
            bodyComponent.setParameters(List.of(nameParam));

            var language = new WhatsappTemplateRequest.Language();
            language.setCode("en");

            var template = new WhatsappTemplateRequest.Template();
            // Template `driver_missing_bank_details` is LIVE (Meta returned HTTP 200 in UAT).
            template.setName("driver_missing_bank_details");
            template.setLanguage(language);
            template.setComponents(List.of(bodyComponent));

            WhatsappTemplateRequest request = new WhatsappTemplateRequest();
            request.setTo(to);
            request.setTemplate(template);
            whatsAppService.sendMessage(senderResolver.resolve(Audience.DRIVER, null), request).execute();
            LOGGER.info("Sent driver missing bank details notification to recipient {}", recipientId);
        } catch (Exception e) {
            LOGGER.error("Failed to send driver missing bank details notification for recipient {}: {}",
                    recipientId, e.getMessage(), e);
        }
    }

    /**
     * GAP-7: Notifies a store owner that their store has no bank details on file and payout
     * generation was skipped.
     *
     * Template: {@code store_missing_bank_details}
     * IMPORTANT: This template is pending Meta Business approval (the Meta API returned HTTP 400
     * in UAT). Until approved, the Meta API call will fail with "template not found" — the catch
     * block below absorbs that failure so payout generation is never blocked.
     *
     * Suggested template body (UTILITY, en, single BODY TEXT param + URL button):
     *   "Hi {{1}}, your iZinga store payout is ready but we could not send it because your bank
     *    details are missing. Please log in to izinga.co.za to add your bank details."
     *   Button: "Update Profile" -> https://izinga.co.za
     */
    @Override
    public void notifyStoreMissingBankDetails(@org.jetbrains.annotations.NotNull String mobileNumber,
                                              @org.jetbrains.annotations.NotNull String storeName,
                                              @org.jetbrains.annotations.NotNull String recipientId) {
        // ADR-028: throttle — at most one notification per recipientId per 24 hours
        if (!acquireCooldown(recipientId + ":STORE_MISSING_BANK")) {
            return; // suppressed — cooldown active
        }
        try {
            if (mobileNumber.isBlank()) {
                LOGGER.warn("notifyStoreMissingBankDetails: mobileNumber is blank — skipping");
                return;
            }

            String to = mobileNumber.startsWith("0") ? mobileNumber.replaceFirst("0", "+27") : mobileNumber;
            String safeStoreName = (storeName != null && !storeName.isBlank()) ? storeName : "Store";

            var nameParam = new WhatsappTemplateRequest.Parameter();
            nameParam.setType(WhatsappTemplateRequest.ParameterType.TEXT);
            nameParam.setText(safeStoreName);

            var bodyComponent = new WhatsappTemplateRequest.Component();
            bodyComponent.setType(WhatsappTemplateRequest.ComponentType.BODY);
            bodyComponent.setParameters(List.of(nameParam));

            var language = new WhatsappTemplateRequest.Language();
            language.setCode("en");

            var template = new WhatsappTemplateRequest.Template();
            template.setName("store_missing_bank_details");
            template.setLanguage(language);
            template.setComponents(List.of(bodyComponent));

            WhatsappTemplateRequest request = new WhatsappTemplateRequest();
            request.setTo(to);
            request.setTemplate(template);
            whatsAppService.sendMessage(senderResolver.resolve(Audience.CUSTOMER, null), request).execute();
            LOGGER.info("Sent store missing bank details notification for recipient {}", recipientId);
        } catch (Exception e) {
            LOGGER.error("Failed to send store missing bank details notification for recipient {} — template pending Meta approval: {}",
                    recipientId, e.getMessage(), e);
        }
    }

    /**
     * FEAT-001 / EWALLET-HELP-01 (ADR-038): Notifies a driver/messenger that their payout has
     * been completed. Template selection is based on [bankAccType]:
     *
     * <ul>
     *   <li>{@link BankAccType#EWALLET} → {@code driver_payout_completed_ewallet} (UTILITY, en,
     *       BODY component only, two TEXT params: {{1}} = driver name, {{2}} = amount).
     *       NO button component is sent — the URL button is static in the approved template;
     *       sending a button component causes a Meta 132000 rejection.</li>
     *   <li>All other types → {@code driver_payout_completed_v2} (unchanged behaviour).</li>
     * </ul>
     *
     * <p>Fallback rule (ADR-038):
     * <ul>
     *   <li>Non-2xx Meta response for the eWallet template → log status + error body and send v2.</li>
     *   <li>{@link IOException} (ambiguous — Meta may have accepted) → log and return, NO fallback.</li>
     * </ul>
     * </p>
     *
     * <p>Go-live gate (ADR-038): {@code driver_payout_completed_ewallet} MUST be Active in Meta
     * Business Manager before releasing to production. Until then the fallback safely sends v2.</p>
     *
     * Template: {@code driver_payout_completed_v2} — UTILITY category, en, two BODY TEXT parameters:
     *   {{1}} = driver name, {{2}} = amount paid (formatted as plain decimal, e.g. "103.00").
     *
     * Note: {@code driver_payout_completed} (v1) was deactivated due to a Meta Cloud API bug
     * (error #132001) that rejected sends even though the template appeared "Active" in Business
     * Manager.  {@code driver_payout_completed_v2} is the replacement with identical body content.
     *
     * Cooldown key is per-payout (uses payout ID as {@code recipientId}) so a driver with two
     * completed payouts within 24h receives both notifications (ADR-032 accepted tradeoff).
     * The cooldown is acquired once, before template selection.
     */
    @Override
    public void notifyDriverPayoutCompleted(@org.jetbrains.annotations.NotNull String mobileNumber,
                                            @org.jetbrains.annotations.NotNull String driverName,
                                            @org.jetbrains.annotations.NotNull java.math.BigDecimal amountPaid,
                                            @org.jetbrains.annotations.NotNull String recipientId,
                                            @org.jetbrains.annotations.NotNull BankAccType bankAccType) {
        // ADR-028: cooldown acquired once, before template selection (per-payout cooldown key)
        if (!acquireCooldown(recipientId + ":DRIVER_PAYOUT_COMPLETED")) {
            return; // suppressed — cooldown active (edge case: same payout processed twice)
        }
        try {
            if (mobileNumber.isBlank()) {
                LOGGER.warn("notifyDriverPayoutCompleted: mobileNumber is blank for payout {} — skipping", recipientId);
                return;
            }

            String to = mobileNumber.startsWith("0") ? mobileNumber.replaceFirst("0", "+27") : mobileNumber;
            String safeDriverName = (driverName != null && !driverName.isBlank()) ? driverName : "Driver";
            String formattedAmount = amountPaid.setScale(2, RoundingMode.HALF_UP).toPlainString();

            if (bankAccType == BankAccType.EWALLET) {
                sendEwalletPayoutNotification(to, safeDriverName, formattedAmount, recipientId);
            } else {
                sendV2PayoutNotification(to, safeDriverName, formattedAmount, recipientId);
            }
        } catch (Exception e) {
            LOGGER.error("Failed to send driver payout completed notification for payout {}: {}",
                    recipientId, e.getMessage(), e);
        }
    }

    /**
     * ADR-038: Sends the {@code driver_payout_completed_ewallet} template.
     * On non-2xx response, logs the error and falls back to v2.
     * On IOException (ambiguous), logs and returns without fallback.
     */
    private void sendEwalletPayoutNotification(String to, String safeDriverName, String formattedAmount, String recipientId) {
        var nameParam = new WhatsappTemplateRequest.Parameter();
        nameParam.setType(WhatsappTemplateRequest.ParameterType.TEXT);
        nameParam.setText(safeDriverName);

        var amountParam = new WhatsappTemplateRequest.Parameter();
        amountParam.setType(WhatsappTemplateRequest.ParameterType.TEXT);
        amountParam.setText(formattedAmount);

        var bodyComponent = new WhatsappTemplateRequest.Component();
        bodyComponent.setType(WhatsappTemplateRequest.ComponentType.BODY);
        bodyComponent.setParameters(List.of(nameParam, amountParam));
        // NOTE: NO button component — the URL button is static in the approved Meta template.
        // Sending a BUTTON component causes Meta error 132000. BODY only.

        var language = new WhatsappTemplateRequest.Language();
        language.setCode("en");

        var ewalletTemplate = new WhatsappTemplateRequest.Template();
        ewalletTemplate.setName("driver_payout_completed_ewallet");
        ewalletTemplate.setLanguage(language);
        ewalletTemplate.setComponents(List.of(bodyComponent));

        WhatsappTemplateRequest ewalletRequest = new WhatsappTemplateRequest();
        ewalletRequest.setTo(to);
        ewalletRequest.setTemplate(ewalletTemplate);

        retrofit2.Response<WhatsappTemplateResponse> response;
        try {
            response = whatsAppService.sendMessage(senderResolver.resolve(Audience.DRIVER, null), ewalletRequest).execute();
        } catch (IOException e) {
            // IOException is ambiguous — Meta may have accepted the request before the connection dropped.
            // ADR-038: do NOT fall back; log and return.
            LOGGER.error("[EWALLET-HELP-01] IOException sending driver_payout_completed_ewallet for payout {} — " +
                    "not falling back to v2 (Meta may have accepted): {}", recipientId, e.getMessage(), e);
            return;
        }

        if (response.isSuccessful()) {
            LOGGER.info("[EWALLET-HELP-01] Sent driver_payout_completed_ewallet for payout {}", recipientId);
        } else {
            // Confirmed non-2xx rejection — ADR-038: log and fall back to v2.
            String errorBody = "(unreadable)";
            try {
                errorBody = response.errorBody() != null ? response.errorBody().string() : "(no body)";
            } catch (IOException ignored) {
                // errorBody already set
            }
            LOGGER.error("[EWALLET-HELP-01] driver_payout_completed_ewallet rejected by Meta for payout {} — " +
                    "HTTP {}: {} — falling back to driver_payout_completed_v2",
                    recipientId, response.code(), errorBody);
            sendV2PayoutNotification(to, safeDriverName, formattedAmount, recipientId);
        }
    }

    /**
     * Sends the {@code driver_payout_completed_v2} template (unchanged from FEAT-001).
     */
    private void sendV2PayoutNotification(String to, String safeDriverName, String formattedAmount, String recipientId) {
        try {
            var nameParam = new WhatsappTemplateRequest.Parameter();
            nameParam.setType(WhatsappTemplateRequest.ParameterType.TEXT);
            nameParam.setText(safeDriverName);

            var amountParam = new WhatsappTemplateRequest.Parameter();
            amountParam.setType(WhatsappTemplateRequest.ParameterType.TEXT);
            amountParam.setText(formattedAmount);

            var bodyComponent = new WhatsappTemplateRequest.Component();
            bodyComponent.setType(WhatsappTemplateRequest.ComponentType.BODY);
            bodyComponent.setParameters(List.of(nameParam, amountParam));

            var language = new WhatsappTemplateRequest.Language();
            language.setCode("en");

            var template = new WhatsappTemplateRequest.Template();
            template.setName("driver_payout_completed_v2");
            template.setLanguage(language);
            template.setComponents(List.of(bodyComponent));

            WhatsappTemplateRequest request = new WhatsappTemplateRequest();
            request.setTo(to);
            request.setTemplate(template);
            var response = whatsAppService.sendMessage(senderResolver.resolve(Audience.DRIVER, null), request).execute();
            if (response.isSuccessful()) {
                LOGGER.info("Sent driver payout completed (v2) notification for payout {}", recipientId);
            } else {
                String errorBody = "(unreadable)";
                try {
                    errorBody = response.errorBody() != null ? response.errorBody().string() : "(no body)";
                } catch (IOException ignored) {
                    // errorBody already set to "(unreadable)"
                }
                LOGGER.error("Driver payout completed (v2) notification rejected by Meta API for payout {} — HTTP {}: {}",
                        recipientId, response.code(), errorBody);
            }
        } catch (IOException e) {
            LOGGER.error("IOException sending driver_payout_completed_v2 for payout {}: {}", recipientId, e.getMessage(), e);
        }
    }

    /**
     * ADR-028: Acquires a notification cooldown slot for the given key using the default 24-hour window.
     * Delegates to {@link #acquireCooldown(String, long)}.
     */
    private boolean acquireCooldown(String cooldownKey) {
        return acquireCooldown(cooldownKey, COOLDOWN_MILLIS);
    }

    /**
     * ADR-028: Acquires a notification cooldown slot for the given key with a configurable window.
     *
     * <p>Returns {@code true} if the notification should be sent (cooldown acquired or stale).
     * Returns {@code false} if the cooldown is active and the notification should be suppressed.</p>
     *
     * <p>Algorithm:
     * <ol>
     *   <li>If {@code cooldownRepository} is null (test mode), always return {@code true}.</li>
     *   <li>Insert a new cooldown document. If the insert succeeds, return {@code true}.</li>
     *   <li>On {@link DuplicateKeyException}: read the existing record. If its {@code createdAt}
     *       is older than {@code windowMillis}, overwrite and return {@code true}.
     *       Otherwise return {@code false} (suppress).</li>
     * </ol>
     * </p>
     *
     * @param cooldownKey  the unique key identifying this cooldown slot
     * @param windowMillis the cooldown window in milliseconds; callers with shorter windows (e.g. 10 min)
     *                     pass a value smaller than the TTL-index expiry (86400 s), so the staleness
     *                     check in the DuplicateKeyException handler fires sooner
     */
    private boolean acquireCooldown(String cooldownKey, long windowMillis) {
        if (cooldownRepository == null) {
            // No repository wired (e.g. test environments) — always send
            return true;
        }
        var cooldown = new PayoutNotificationCooldown(cooldownKey, new Date());
        try {
            cooldownRepository.insert(cooldown);
            return true; // cooldown slot acquired — proceed to send
        } catch (DuplicateKeyException e) {
            // A cooldown record already exists. Check if it is stale against the caller's window.
            return cooldownRepository.findById(cooldownKey)
                .map(existing -> {
                    long ageMillis = System.currentTimeMillis() - existing.getCreatedAt().getTime();
                    if (ageMillis >= windowMillis) {
                        // Stale record (window expired or TTL lagging) — overwrite and send
                        LOGGER.info("[ADR-028] Stale cooldown for key {} (age {}ms, window {}ms) — overwriting and sending", cooldownKey, ageMillis, windowMillis);
                        cooldown.setCreatedAt(new Date());
                        cooldownRepository.save(cooldown);
                        return true;
                    } else {
                        // Active cooldown — suppress notification
                        LOGGER.info("[ADR-028] Notification suppressed for key {} — cooldown active (age {}ms, window {}ms)", cooldownKey, ageMillis, windowMillis);
                        return false;
                    }
                })
                .orElseGet(() -> {
                    // Record disappeared between the DuplicateKeyException and the read (TTL deleted it)
                    // Try a fresh insert; if that fails too we fall back to sending
                    try {
                        cooldownRepository.insert(new PayoutNotificationCooldown(cooldownKey, new Date()));
                    } catch (DuplicateKeyException ignored) {
                        // Another thread beat us — cooldown is fresh, suppress
                        return false;
                    }
                    return true;
                });
        }
    }

    // ---- Outcome enum for sendProfileLink ------------------------------------------------

    /**
     * C-05 / ADR-029 amendment: tri-state result returned by {@link #sendProfileLink}.
     */
    public enum ProfileLinkOutcome {
        /** Template message dispatched successfully. */
        SENT,
        /** Cooldown window active — message was suppressed to avoid flooding. */
        COOLDOWN,
        /** WhatsApp API call failed (absorbed; logged at ERROR). */
        FAILED
    }

    // ---- sendProfileLink -----------------------------------------------------------------

    /**
     * ADR-029 amendment: MCP tool backing method — sends the caller a WhatsApp template message
     * with a static URL button linking to their iZinga profile portal.
     *
     * <p>Template names (approved-pending in Meta, language "en", category UTILITY):
     * <ul>
     *   <li>{@code izinga_driver_profile_link} — for MESSENGER / MESSENGER_ADMIN roles</li>
     *   <li>{@code izinga_ambassador_profile_link} — for AMBASSADOR role</li>
     *   <li>{@code izinga_earn_profile_link} — for all other roles (CUSTOMER, STORE, STORE_ADMIN,
     *       REFERRAL_PARTNER, ADMIN, Trolley Assistants)</li>
     * </ul>
     * Templates have NO variables — the send payload carries only {@code name} and {@code language}
     * (no {@code components}) because the button URL is static.</p>
     *
     * <p>C-05: cooldown — at most one notification per {@code PROFILE_LINK:<normalised-phone>} key
     * within {@code cooldownWindowMillis}. The window is a config property
     * ({@code mcp.profile.link.cooldown.millis}); default 10 minutes.</p>
     *
     * <p>Exception handling: all failures are absorbed; the method never throws. Cooldown repository
     * null means test mode — no cooldown check is applied (always sends).</p>
     *
     * <p>NOTE-01 — cooldown release on failure: the cooldown entry is acquired <em>before</em> the
     * WhatsApp call (prevents a double-send race when two concurrent requests arrive simultaneously).
     * If the send fails, the cooldown entry is deleted so the caller can retry immediately without
     * waiting out the full window. A successful send keeps the entry and returns
     * {@link ProfileLinkOutcome#SENT}; a subsequent call within the window returns
     * {@link ProfileLinkOutcome#COOLDOWN}.</p>
     *
     * @param phone               caller's phone number (any prefix format; normalised internally)
     * @param templateName        Meta-approved template name, determined by the caller's role
     * @param audience            caller's JWT audience, used by {@link WhatsappSenderResolver}
     *                            to pick the correct branded WhatsApp sender line
     * @param storeId             caller's permitted store scope (nullable), passed to the resolver
     * @param cooldownWindowMillis cooldown window in milliseconds (e.g. 600_000 for 10 min)
     * @return {@link ProfileLinkOutcome#COOLDOWN} if suppressed, {@link ProfileLinkOutcome#SENT} on
     *         success, {@link ProfileLinkOutcome#FAILED} if the API call failed (cooldown released)
     */
    public ProfileLinkOutcome sendProfileLink(String phone, String templateName,
                                              Audience audience, @Nullable String storeId,
                                              long cooldownWindowMillis) {
        if (phone == null || phone.isBlank()) {
            LOGGER.warn("[ProfileLink] phone is null or blank — cannot send");
            return ProfileLinkOutcome.FAILED;
        }

        // C-05: cooldown key — normalise phone to last-9 digits to handle all prefix variants
        String normalizedForKey = normalizePhoneForCooldownKey(phone);
        String cooldownKey = "PROFILE_LINK:" + normalizedForKey;
        // C-04: derive last-4 for log output — never log the full number or the cooldown key
        String last4 = normalizedForKey.length() >= 4
                ? normalizedForKey.substring(normalizedForKey.length() - 4)
                : normalizedForKey;

        if (!acquireCooldown(cooldownKey, cooldownWindowMillis)) {
            LOGGER.info("[ProfileLink] COOLDOWN — template={} to ...{}", templateName, last4);
            return ProfileLinkOutcome.COOLDOWN;
        }

        try {
            String to = phone.startsWith("0") ? phone.replaceFirst("0", "+27") : phone;

            // Template has NO variables — send with only name + language, no components array.
            var language = new WhatsappTemplateRequest.Language();
            language.setCode("en");

            var template = new WhatsappTemplateRequest.Template();
            template.setName(templateName);
            template.setLanguage(language);
            // No components: static URL button, no body/header variables.

            WhatsappTemplateRequest request = new WhatsappTemplateRequest();
            request.setTo(to);
            request.setTemplate(template);

            var response = whatsAppService.sendMessage(senderResolver.resolve(audience, storeId), request).execute();
            if (response.isSuccessful()) {
                // Extract wamid null-safely: messages list may be absent on some Meta test responses.
                // Never log contacts — it contains the input phone (C-04).
                String wamid = null;
                WhatsappTemplateResponse body = response.body();
                if (body != null && body.getMessages() != null && !body.getMessages().isEmpty()) {
                    wamid = body.getMessages().get(0).getId();
                }
                LOGGER.info("[ProfileLink] Sent template={} to ...{} wamid={}", templateName, last4, wamid);
                return ProfileLinkOutcome.SENT;
            } else {
                // HTTP 4xx/5xx — Meta rejected the send (wrong template name/language, number not on
                // WhatsApp, token problem, rate limit, etc.). Release cooldown so caller can retry.
                String errorBody = "(unreadable)";
                try {
                    errorBody = response.errorBody() != null ? response.errorBody().string() : "(no body)";
                } catch (IOException ignored) {
                    // errorBody already set to "(unreadable)"
                }
                LOGGER.error("[ProfileLink] Meta rejected template={} HTTP {}: {}",
                        templateName, response.code(), errorBody);
                releaseCooldown(cooldownKey, last4);
                return ProfileLinkOutcome.FAILED;
            }
        } catch (Exception e) {
            LOGGER.error("[ProfileLink] Failed to send template={}: {}", templateName, e.getMessage(), e);
            // NOTE-01: release the cooldown entry on failure so the caller can retry immediately.
            releaseCooldown(cooldownKey, last4);
            return ProfileLinkOutcome.FAILED;
        }
    }

    /**
     * NOTE-01 / C-04: releases the cooldown entry so the caller can retry immediately after
     * a failed send. Logs at DEBUG on success and WARN on delete failure — using last-4 only,
     * never the full cooldown key (which encodes the phone number).
     */
    private void releaseCooldown(String cooldownKey, String last4) {
        if (cooldownRepository == null) {
            return;
        }
        try {
            cooldownRepository.deleteById(cooldownKey);
            LOGGER.debug("[ProfileLink] Released cooldown for ...{} after send failure", last4);
        } catch (Exception deleteEx) {
            LOGGER.warn("[ProfileLink] Could not release cooldown for ...{}: {}", last4, deleteEx.getMessage());
        }
    }

    /**
     * Normalises a phone number to its last 9 digits (digits only) for use as a cooldown key.
     * This ensures "+27821234567", "0821234567", and "27821234567" all produce the same key.
     * Returns an empty string for null or numbers shorter than 1 digit.
     */
    static String normalizePhoneForCooldownKey(@Nullable String phone) {
        if (phone == null) return "";
        String digitsOnly = phone.replaceAll("[^0-9]", "");
        return digitsOnly.length() >= 9 ? digitsOnly.substring(digitsOnly.length() - 9) : digitsOnly;
    }

    @Override
    public void sendMissingDocumentReminder(@Nullable String mobileNumber, @Nullable String name) {
        try {
            if (mobileNumber == null || mobileNumber.isBlank()) {
                LOGGER.warn("Cannot send missing document reminder: mobile number is null or blank");
                return;
            }

            WhatsappTemplateRequest request = new WhatsappTemplateRequest();
            String to = mobileNumber.startsWith("0") ? mobileNumber.replaceFirst("0", "+27") : mobileNumber;
            request.setTo(to);

            String displayName = name != null && !name.isBlank() ? name : "Driver";

            var requestStr = """
                    {
                      "name": "missing_required_information",
                      "language": { "code": "en" },
                      "components": [
                        {
                          "type": "BODY",
                          "parameters": [
                            { "type": "TEXT", "text": "#name" }
                          ]
                        }
                      ]
                    }
                    """;

            requestStr = requestStr.replace("#name", displayName);

            var template = mapper.readValue(requestStr, WhatsappTemplateRequest.Template.class);
            request.setTemplate(template);
            whatsAppService.sendMessage(senderResolver.resolve(Audience.DRIVER, null), request).execute();
            LOGGER.info("Sent missing document reminder to {}", to);
        } catch (IOException e) {
            LOGGER.error("Failed to send missing document reminder to {}", mobileNumber, e);
        }
    }

    @Override
    public void notifyDriverArrivedForPickup(Order order, Profile customer) throws IOException {
        WhatsappTemplateRequest request = new WhatsappTemplateRequest();
        String mobileNumber = customer.getMobileNumber();
        request.setTo(mobileNumber != null && mobileNumber.startsWith("0")
                ? mobileNumber.replaceFirst("0", "+27")
                : mobileNumber);
        String displayName = customer.getName() != null ? customer.getName() : "Customer";
      request.setTemplate(buildNameOrderIdTemplate("driver_arrived_pickup", displayName, order.getId(), true, "en_US"));
        whatsAppService.sendMessage(senderResolver.resolve(Audience.CUSTOMER, null), request).execute();
        LOGGER.info("Sent driver arrived for pickup notification to {}", mobileNumber);
    }

    @Override
    public void notifyDriverArrivedForDropOff(Order order, Profile customer) throws IOException {
        WhatsappTemplateRequest request = new WhatsappTemplateRequest();
        String mobileNumber = customer.getMobileNumber();
        request.setTo(mobileNumber != null && mobileNumber.startsWith("0")
                ? mobileNumber.replaceFirst("0", "+27")
                : mobileNumber);
        String displayName = customer.getName() != null ? customer.getName() : "Customer";
      request.setTemplate(buildNameOrderIdTemplate("driver_arrived_dropoff", displayName, order.getId(), false, "en"));
        whatsAppService.sendMessage(senderResolver.resolve(Audience.CUSTOMER, null), request).execute();
        LOGGER.info("Sent driver arrived for drop-off notification to {}", mobileNumber);
    }

    /**
     * B-07: Sends a WhatsApp invitation to a driver to join a store's team.
     *
     * Template: {@code driver_store_invite}  (UTILITY, requires Meta Business approval before going live).
     * Template structure:
     *   BODY — two TEXT parameters: {{1}} = driverName, {{2}} = storeName
     *   BUTTON (URL) — one TEXT parameter: the bare {@code invitationCode} appended to the
     *       button's configured static URL prefix in the Meta template (e.g.
     *       {@code https://driver.izinga.co.za/indivisuals/store-invite?code=}).
     *
     * This method silently absorbs all exceptions — a template-not-yet-approved or network
     * failure must never propagate to the invite endpoint.  Callers rely on this contract.
     */
    @Override
    public void sendDriverStoreInvitation(String driverMobileNumber, String driverName, String storeName, String invitationCode) {
        try {
            if (driverMobileNumber == null || driverMobileNumber.isBlank()) {
                LOGGER.warn("sendDriverStoreInvitation: driverMobileNumber is null or blank — skipping");
                return;
            }

            String to = driverMobileNumber.startsWith("0")
                    ? driverMobileNumber.replaceFirst("0", "+27")
                    : driverMobileNumber;

            String safeDriverName  = (driverName  != null && !driverName.isBlank())  ? driverName  : "Driver";
            String safeStoreName   = (storeName   != null && !storeName.isBlank())   ? storeName   : "the store";
            String safeCode        = (invitationCode != null)                         ? invitationCode : "";

            WhatsappTemplateRequest.Template template = new WhatsappTemplateRequest.Template();
            template.setName("driver_store_invite");
            var lang = new WhatsappTemplateRequest.Language();
            lang.setCode("en");
            template.setLanguage(lang);

            // BODY — {{1}} driverName, {{2}} storeName
            var nameParam = new WhatsappTemplateRequest.Parameter();
            nameParam.setType(WhatsappTemplateRequest.ParameterType.TEXT);
            nameParam.setText(safeDriverName);

            var storeParam = new WhatsappTemplateRequest.Parameter();
            storeParam.setType(WhatsappTemplateRequest.ParameterType.TEXT);
            storeParam.setText(safeStoreName);

            var bodyComponent = new WhatsappTemplateRequest.Component();
            bodyComponent.setType(WhatsappTemplateRequest.ComponentType.BODY);
            bodyComponent.setParameters(List.of(nameParam, storeParam));

            // BUTTON (URL) — single TEXT parameter: the bare invitation code
            var codeParam = new WhatsappTemplateRequest.Parameter();
            codeParam.setType(WhatsappTemplateRequest.ParameterType.TEXT);
            codeParam.setText(safeCode);

            var buttonComponent = new WhatsappTemplateRequest.Component();
            buttonComponent.setType(WhatsappTemplateRequest.ComponentType.BUTTON);
            buttonComponent.setSub_type(WhatsappTemplateRequest.ButtonSubType.URL);
            buttonComponent.setIndex(0);
            buttonComponent.setParameters(List.of(codeParam));

            template.setComponents(List.of(bodyComponent, buttonComponent));

            WhatsappTemplateRequest request = new WhatsappTemplateRequest();
            request.setTo(to);
            request.setTemplate(template);

            whatsAppService.sendMessage(senderResolver.resolve(Audience.DRIVER, null), request).execute();
            LOGGER.info("Sent driver store invitation to {} for invitationCode={}", to, safeCode);
        } catch (Exception e) {
            LOGGER.error("Failed to send driver store invitation to {} — template may not yet be approved: {}",
                    driverMobileNumber, e.getMessage(), e);
        }
    }

    /**
     * Builds a WhatsApp template with a BODY component containing two TEXT parameters: name and orderId.
     * Using programmatic construction avoids JSON injection when customer name contains special characters.
     */
    private WhatsappTemplateRequest.Template buildNameOrderIdTemplate(String templateName, String name, String orderId, boolean includeUrlButtonParam, String lang) {
      var safeOrderId = orderId != null ? orderId : "";

        var nameParam = new WhatsappTemplateRequest.Parameter();
        nameParam.setType(WhatsappTemplateRequest.ParameterType.TEXT);
        nameParam.setText(name);

        var orderIdParam = new WhatsappTemplateRequest.Parameter();
        orderIdParam.setType(WhatsappTemplateRequest.ParameterType.TEXT);
      orderIdParam.setText(safeOrderId);

        var bodyComponent = new WhatsappTemplateRequest.Component();
        bodyComponent.setType(WhatsappTemplateRequest.ComponentType.BODY);
        bodyComponent.setParameters(List.of(nameParam, orderIdParam));

        var language = new WhatsappTemplateRequest.Language();
        language.setCode(lang);

        var template = new WhatsappTemplateRequest.Template();
        template.setName(templateName);
        template.setLanguage(language);
        if (includeUrlButtonParam) {
          var buttonParam = new WhatsappTemplateRequest.Parameter();
          buttonParam.setType(WhatsappTemplateRequest.ParameterType.TEXT);
          buttonParam.setText(safeOrderId);

          var buttonComponent = new WhatsappTemplateRequest.Component();
          buttonComponent.setType(WhatsappTemplateRequest.ComponentType.BUTTON);
          buttonComponent.setSub_type(WhatsappTemplateRequest.ButtonSubType.URL);
          buttonComponent.setIndex(0);
          buttonComponent.setParameters(List.of(buttonParam));

          template.setComponents(List.of(bodyComponent, buttonComponent));
        } else {
          template.setComponents(List.of(bodyComponent));
        }
        return template;
    }


}
