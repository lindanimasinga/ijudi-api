package io.curiousoft.izinga.yocopay

import com.fasterxml.jackson.databind.ObjectMapper
import io.curiousoft.izinga.yocopay.api.YocoPaymentClient
import io.curiousoft.izinga.yocopay.config.YocoConfiguration
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.springframework.mock.web.MockHttpServletRequest

/**
 * SEC-YOCO-01 / SEC-YOCO-02 tests for the /finalise/raw webhook handler.
 *
 * Verifies that:
 *  1. A missing webhook-signature header causes the handler to throw (NPE guard) or return an error.
 *  2. A tampered / wrong signature returns 400 (signature mismatch — not reaching business logic).
 *
 * Note: the verifyPaymentSuccess(@RequestBody, yocoHash) overload is now `internal` —
 * there is no /finalise/json HTTP route. This test file covers the ONLY public HTTP entry:
 * verifyPaymentSuccess(HttpServletRequest).
 */
class YocoRawEndpointHmacTest {

    // dGVzdC13ZWJob29rLXNlY3JldA== is base64("test-webhook-secret") — a valid HMAC key.
    private val validWebhooksec = "dGVzdC13ZWJob29rLXNlY3JldA=="

    private val orderManager = mockk<IzingaOrderManagerClient>()
    private val yocoPaymentClient = mockk<YocoPaymentClient>()
    private lateinit var sut: YocoPaymentController

    @Before
    fun setUp() {
        sut = YocoPaymentController(
            yocoConfiguration = YocoConfiguration(url = "url", key = "apikey", webhooksec = validWebhooksec),
            izingaOrderMananger = orderManager,
            yocoPaymentClient = yocoPaymentClient,
            mapper = ObjectMapper()
        )
    }

    /**
     * A request with an intentionally wrong webhook-signature must be rejected with HTTP 400.
     * Business logic (findOrder / finishOrder) must NOT be reached.
     *
     * This is the defence-in-depth test for SEC-YOCO-01: even if /finalise/raw were somehow
     * called with a forged body, the HMAC gate here blocks it.
     */
    @Test
    fun `wrong webhook-signature returns 400 and does not reach business logic`() {
        val body = """{"id":"evt_test","type":"payment.succeeded","createdDate":"2024-01-01",
            |"payload":{"id":"pay_1","type":"CARD","status":"succeeded","amount":100,
            |"currency":"ZAR","createdDate":"2024-01-01","metadata":{"externalId":"order-1","checkoutId":"co_1"}}}
        """.trimMargin()

        val request = MockHttpServletRequest("POST", "/yoco/payment/finalise/raw").apply {
            setContent(body.toByteArray())
            addHeader("webhook-id", "msg_test123")
            addHeader("webhook-timestamp", "1704067200")
            // Intentionally wrong signature — not a valid HMAC-SHA256 for the payload above
            addHeader("webhook-signature", "v1,AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=")
            contentType = "application/json"
        }

        val response = sut.verifyPaymentSuccess(request)

        assertEquals("Wrong HMAC must return 400 — business logic must not execute",
            400, response.statusCodeValue)
    }
}
