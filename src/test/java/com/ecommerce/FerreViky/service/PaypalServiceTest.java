package com.ecommerce.FerreViky.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withServerError;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import com.ecommerce.FerreViky.dto.dtos.checkout.CheckoutDTO.PayerData;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.mock.http.client.MockClientHttpRequest;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.test.web.client.ResponseActions;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.HttpServerErrorException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;

@DisplayName("PaypalService - Unit tests")
class PaypalServiceTest {

    private static final String BASE_URL = "https://api.paypal.test";
    private static final String CLIENT_ID = "client-id";
    private static final String CLIENT_SECRET = "client-secret";
    private static final String WEBHOOK_ID = "WEBHOOK-ID-1";
    private static final String TOKEN = "TOKEN-1";

    private static final JsonMapper MAPPER = JsonMapper.builder().build();

    private MockRestServiceServer server;
    private PaypalService paypalService;

    /** Body JSON de la última petición que el service mandó a PayPal. */
    private final AtomicReference<String> sentBody = new AtomicReference<>();

    @BeforeEach
    void setUp() {
        RestClient.Builder builder = RestClient.builder().baseUrl(BASE_URL);
        server = MockRestServiceServer.bindTo(builder).build();   // servidor falso de PayPal
        paypalService = new PaypalService(builder.build(), CLIENT_ID, CLIENT_SECRET, WEBHOOK_ID);
    }

    /** Todas las peticiones esperadas deben haberse hecho */
    @AfterEach
    void verifyAllRequestsWereMade() {
        server.verify();
    }

    //  token OAuth2 (se prueba a través de getOrder)

    @Test
    @DisplayName("When calling PayPal, it requests an access token with Basic auth and uses it as Bearer")
    void token_isRequestedWithBasicAuthAndUsedAsBearer() {
        // Arrange
        expectToken(TOKEN, 3600);
        expectApi(HttpMethod.GET, "/v2/checkout/orders/PP-1", TOKEN)
                .andRespond(withSuccess("{\"status\":\"CREATED\"}", MediaType.APPLICATION_JSON));

        // Act
        JsonNode result = paypalService.getOrder("PP-1");

        // Assert
        assertEquals("CREATED", result.path("status").asText());
    }

    @Test
    @DisplayName("When the access token is still valid, a second call reuses it instead of requesting another")
    void token_isCachedBetweenCalls() {
        // Arrange (el token se pide UNA sola vez)
        expectToken(TOKEN, 3600);
        expectApi(HttpMethod.GET, "/v2/checkout/orders/PP-1", TOKEN)
                .andRespond(withSuccess("{\"status\":\"CREATED\"}", MediaType.APPLICATION_JSON));
        expectApi(HttpMethod.GET, "/v2/checkout/orders/PP-1", TOKEN)
                .andRespond(withSuccess("{\"status\":\"APPROVED\"}", MediaType.APPLICATION_JSON));

        // Act
        paypalService.getOrder("PP-1");
        JsonNode second = paypalService.getOrder("PP-1");

        // Assert
        assertEquals("APPROVED", second.path("status").asText());
    }

    @Test
    @DisplayName("When the access token is about to expire, the next call requests a new one")
    void token_aboutToExpire_isRenewed() {
        // Arrange (expires_in 30 s - 60 s de margen => ya nace vencido)
        expectToken("TOKEN-A", 30);
        expectApi(HttpMethod.GET, "/v2/checkout/orders/PP-1", "TOKEN-A")
                .andRespond(withSuccess("{\"status\":\"CREATED\"}", MediaType.APPLICATION_JSON));
        expectToken("TOKEN-B", 30);
        expectApi(HttpMethod.GET, "/v2/checkout/orders/PP-1", "TOKEN-B")
                .andRespond(withSuccess("{\"status\":\"APPROVED\"}", MediaType.APPLICATION_JSON));

        // Act
        paypalService.getOrder("PP-1");
        JsonNode second = paypalService.getOrder("PP-1");

        // Assert
        assertEquals("APPROVED", second.path("status").asText());
    }

    @Test
    @DisplayName("When PayPal rejects the token request, the exception is thrown and the API is never called")
    void token_requestFails_throwsAndDoesNotCallApi() {
        // Arrange (solo se espera la petición del token: cualquier otra haría fallar el test)
        server.expect(requestTo(BASE_URL + "/v1/oauth2/token"))
                .andRespond(withStatus(HttpStatus.UNAUTHORIZED));

        // Act + Assert
        assertThrows(HttpClientErrorException.class, () -> paypalService.getOrder("PP-1"));
    }

    //  createOrder

    @Test
    @DisplayName("When creating an order, it returns the PayPal order id and sends intent, description and currency")
    void createOrder_valid_returnsIdAndSendsBasicData() {
        // Arrange
        expectToken(TOKEN, 3600);
        expectApi(HttpMethod.POST, "/v2/checkout/orders", TOKEN)
                .andRespond(withSuccess("{\"id\":\"PAYPAL-1\",\"status\":\"PAYER_ACTION_REQUIRED\"}",
                        MediaType.APPLICATION_JSON));

        // Act
        String id = paypalService.createOrder(new BigDecimal("210.00"), "MXN", "Pedido #10", fullPayer());

        // Assert
        assertEquals("PAYPAL-1", id);
        JsonNode body = sentJson();
        assertEquals("CAPTURE", text(body, "/intent"));
        assertEquals("Pedido #10", text(body, "/purchase_units/0/description"));
        assertEquals("MXN", text(body, "/purchase_units/0/amount/currency_code"));
    }

    @ParameterizedTest
    @CsvSource({
            "100,    100.00",
            "351.5,  351.50",
            "10.005, 10.01",
            "10.004, 10.00"
    })
    @DisplayName("When creating an order, the amount is sent with exactly 2 decimals, rounded HALF_UP")
    void createOrder_amountIsRoundedToTwoDecimals(String total, String expected) {
        // Arrange
        expectToken(TOKEN, 3600);
        expectApi(HttpMethod.POST, "/v2/checkout/orders", TOKEN)
                .andRespond(withSuccess("{\"id\":\"PAYPAL-1\"}", MediaType.APPLICATION_JSON));

        // Act
        paypalService.createOrder(new BigDecimal(total), "MXN", "Pedido #10", fullPayer());

        // Assert
        assertEquals(expected, text(sentJson(), "/purchase_units/0/amount/value"));
    }

    @Test
    @DisplayName("When creating an order, it asks PayPal for no shipping, immediate payment and Mexican Spanish")
    void createOrder_sendsExperienceContext() {
        // Arrange
        expectToken(TOKEN, 3600);
        expectApi(HttpMethod.POST, "/v2/checkout/orders", TOKEN)
                .andRespond(withSuccess("{\"id\":\"PAYPAL-1\"}", MediaType.APPLICATION_JSON));

        // Act
        paypalService.createOrder(new BigDecimal("210.00"), "MXN", "Pedido #10", fullPayer());

        // Assert
        JsonNode context = sentJson().at("/payment_source/paypal/experience_context");
        assertEquals("NO_SHIPPING", text(context, "/shipping_preference"));
        assertEquals("LOGIN", text(context, "/landing_page"));
        assertEquals("PAY_NOW", text(context, "/user_action"));
        assertEquals("es-MX", text(context, "/locale"));
    }

    @Test
    @DisplayName("When the payer has all its data, email, name, phone and postal code are sent to prefill the checkout")
    void createOrder_fullPayer_sendsAllPayerData() {
        // Arrange
        expectToken(TOKEN, 3600);
        expectApi(HttpMethod.POST, "/v2/checkout/orders", TOKEN)
                .andRespond(withSuccess("{\"id\":\"PAYPAL-1\"}", MediaType.APPLICATION_JSON));

        // Act
        paypalService.createOrder(new BigDecimal("210.00"), "MXN", "Pedido #10", fullPayer());

        // Assert
        JsonNode paypal = sentJson().at("/payment_source/paypal");
        assertEquals("juan@gmail.com", text(paypal, "/email_address"));
        assertEquals("Juan", text(paypal, "/name/given_name"));
        assertEquals("Pérez", text(paypal, "/name/surname"));
        assertEquals("MX", text(paypal, "/address/country_code"));
        assertEquals("72000", text(paypal, "/address/postal_code"));
        assertEquals("MOBILE", text(paypal, "/phone/phone_type"));
        assertEquals("2461234567", text(paypal, "/phone/phone_number/national_number"));
    }

    @ParameterizedTest
    @MethodSource("emptyPayers")
    @DisplayName("When the payer data is null or blank, only the country is sent")
    void createOrder_emptyPayer_sendsOnlyCountry(PayerData payer) {
        // Arrange
        expectToken(TOKEN, 3600);
        expectApi(HttpMethod.POST, "/v2/checkout/orders", TOKEN)
                .andRespond(withSuccess("{\"id\":\"PAYPAL-1\"}", MediaType.APPLICATION_JSON));

        // Act
        paypalService.createOrder(new BigDecimal("210.00"), "MXN", "Pedido #10", payer);

        // Assert
        JsonNode paypal = sentJson().at("/payment_source/paypal");
        assertTrue(paypal.at("/email_address").isMissingNode());
        assertTrue(paypal.at("/name").isMissingNode());
        assertTrue(paypal.at("/phone").isMissingNode());
        assertTrue(paypal.at("/address/postal_code").isMissingNode());
        assertEquals("MX", text(paypal, "/address/country_code"));
    }

    @Test
    @DisplayName("When only the first name or only the surname is available, no name is sent")
    void createOrder_partialName_isNotSent() {
        // Arrange
        expectToken(TOKEN, 3600);
        expectApi(HttpMethod.POST, "/v2/checkout/orders", TOKEN)
                .andRespond(withSuccess("{\"id\":\"PAYPAL-1\"}", MediaType.APPLICATION_JSON));
        PayerData onlyFirstName = new PayerData("juan@gmail.com", "Juan", null, null, null);

        // Act
        paypalService.createOrder(new BigDecimal("210.00"), "MXN", "Pedido #10", onlyFirstName);

        // Assert
        assertTrue(sentJson().at("/payment_source/paypal/name").isMissingNode());
    }

    @Test
    @DisplayName("When PayPal rejects the order creation, the exception is thrown")
    void createOrder_paypalRejects_throws() {
        // Arrange
        expectToken(TOKEN, 3600);
        expectApi(HttpMethod.POST, "/v2/checkout/orders", TOKEN)
                .andRespond(withStatus(HttpStatus.BAD_REQUEST));

        // Act + Assert
        assertThrows(HttpClientErrorException.class,
                () -> paypalService.createOrder(new BigDecimal("210.00"), "MXN", "Pedido #10", fullPayer()));
    }

    //  captureOrder

    @Test
    @DisplayName("When capturing, it posts to the capture endpoint with the PayPal-Request-Id header and returns PayPal's JSON")
    void captureOrder_valid_sendsRequestIdAndReturnsJson() {
        // Arrange
        expectToken(TOKEN, 3600);
        expectApi(HttpMethod.POST, "/v2/checkout/orders/PP-1/capture", TOKEN)
                .andExpect(header("PayPal-Request-Id", "capture-order-10"))
                .andRespond(withSuccess("{\"status\":\"COMPLETED\"}", MediaType.APPLICATION_JSON));

        // Act
        JsonNode result = paypalService.captureOrder("PP-1", "capture-order-10");

        // Assert
        assertEquals("COMPLETED", result.path("status").asText());
        assertEquals("{}", sentBody.get());
    }

    @Test
    @DisplayName("When PayPal answers 422 on the capture, it throws UnprocessableEntity with a readable body")
    void captureOrder_unprocessable_throwsWithBody() {
        // Arrange
        expectToken(TOKEN, 3600);
        expectApi(HttpMethod.POST, "/v2/checkout/orders/PP-1/capture", TOKEN)
                .andRespond(withStatus(HttpStatus.UNPROCESSABLE_ENTITY)
                        .contentType(MediaType.APPLICATION_JSON)
                        .body("{\"details\":[{\"issue\":\"ORDER_ALREADY_CAPTURED\"}]}"));

        // Act
        HttpClientErrorException.UnprocessableEntity error = assertThrows(
                HttpClientErrorException.UnprocessableEntity.class,
                () -> paypalService.captureOrder("PP-1", "capture-order-10"));

        // Assert (CheckoutService busca este texto para detectar capturas duplicadas)
        assertTrue(error.getResponseBodyAsString().contains("ORDER_ALREADY_CAPTURED"));
    }

    @Test
    @DisplayName("When PayPal answers 5xx on the capture, it throws a RestClientException (ambiguous failure)")
    void captureOrder_serverError_throwsRestClientException() {
        // Arrange
        expectToken(TOKEN, 3600);
        expectApi(HttpMethod.POST, "/v2/checkout/orders/PP-1/capture", TOKEN)
                .andRespond(withServerError());

        // Act + Assert
        assertThrows(HttpServerErrorException.class, () -> paypalService.captureOrder("PP-1", "capture-order-10"));
        // HttpServerErrorException es RestClientException: es lo que CheckoutService trata como "no sabemos si cobró"
        assertTrue(RestClientException.class.isAssignableFrom(HttpServerErrorException.class));
    }

    //  getOrder

    @Test
    @DisplayName("When getting an order, it sends a GET to the order endpoint and returns PayPal's JSON")
    void getOrder_valid_returnsJson() {
        // Arrange
        expectToken(TOKEN, 3600);
        expectApi(HttpMethod.GET, "/v2/checkout/orders/PP-1", TOKEN)
                .andRespond(withSuccess("{\"id\":\"PP-1\",\"status\":\"APPROVED\"}", MediaType.APPLICATION_JSON));

        // Act
        JsonNode result = paypalService.getOrder("PP-1");

        // Assert
        assertEquals("PP-1", result.path("id").asText());
        assertEquals("APPROVED", result.path("status").asText());
    }

    //  refundCapture

    @Test
    @DisplayName("When refunding, it posts to the refund endpoint with the PayPal-Request-Id header and returns the status")
    void refundCapture_valid_sendsRequestIdAndReturnsStatus() {
        // Arrange
        expectToken(TOKEN, 3600);
        expectApi(HttpMethod.POST, "/v2/payments/captures/CAP-1/refund", TOKEN)
                .andExpect(header("PayPal-Request-Id", "refund-order-10"))
                .andRespond(withSuccess("{\"id\":\"REF-1\",\"status\":\"COMPLETED\"}", MediaType.APPLICATION_JSON));

        // Act
        String status = paypalService.refundCapture("CAP-1", "refund-order-10");

        // Assert
        assertEquals("COMPLETED", status);
        assertEquals("{}", sentBody.get());
    }

    @Test
    @DisplayName("When PayPal answers 422 on the refund, it throws UnprocessableEntity with a readable body")
    void refundCapture_unprocessable_throwsWithBody() {
        // Arrange
        expectToken(TOKEN, 3600);
        expectApi(HttpMethod.POST, "/v2/payments/captures/CAP-1/refund", TOKEN)
                .andRespond(withStatus(HttpStatus.UNPROCESSABLE_ENTITY)
                        .contentType(MediaType.APPLICATION_JSON)
                        .body("{\"details\":[{\"issue\":\"CAPTURE_FULLY_REFUNDED\"}]}"));

        // Act
        HttpClientErrorException.UnprocessableEntity error = assertThrows(
                HttpClientErrorException.UnprocessableEntity.class,
                () -> paypalService.refundCapture("CAP-1", "refund-order-10"));

        // Assert
        assertTrue(error.getResponseBodyAsString().contains("CAPTURE_FULLY_REFUNDED"));
    }

    //  verifyWebhookSignature

    @Test
    @DisplayName("When PayPal answers SUCCESS, the webhook is valid")
    void verifyWebhookSignature_success_returnsTrue() {
        // Arrange
        expectToken(TOKEN, 3600);
        expectVerification("{\"verification_status\":\"SUCCESS\"}");

        // Act
        boolean valid = verifyWebhook("{\"id\":\"WH-1\"}");

        // Assert
        assertTrue(valid);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "{\"verification_status\":\"FAILURE\"}",
            "{\"verification_status\":\"PENDING\"}",
            "{}"
    })
    @DisplayName("When PayPal does not answer SUCCESS (or answers nothing useful), the webhook is not valid")
    void verifyWebhookSignature_notSuccess_returnsFalse(String paypalResponse) {
        // Arrange
        expectToken(TOKEN, 3600);
        expectVerification(paypalResponse);

        // Act
        boolean valid = verifyWebhook("{\"id\":\"WH-1\"}");

        // Assert
        assertFalse(valid);
    }

    @Test
    @DisplayName("When verifying, it sends the transmission headers and the configured webhook id")
    void verifyWebhookSignature_sendsHeadersAndWebhookId() {
        // Arrange
        expectToken(TOKEN, 3600);
        expectVerification("{\"verification_status\":\"SUCCESS\"}");

        // Act
        verifyWebhook("{\"id\":\"WH-1\"}");

        // Assert
        JsonNode body = sentJson();
        assertEquals("SHA256withRSA", text(body, "/auth_algo"));
        assertEquals("https://api.paypal.com/cert.pem", text(body, "/cert_url"));
        assertEquals("TRANSMISSION-1", text(body, "/transmission_id"));
        assertEquals("SIGNATURE", text(body, "/transmission_sig"));
        assertEquals("2026-12-14T10:00:00Z", text(body, "/transmission_time"));
        assertEquals(WEBHOOK_ID, text(body, "/webhook_id"));
        assertEquals("WH-1", text(body, "/webhook_event/id"));
    }

    @Test
    @DisplayName("When verifying, the raw body is embedded exactly as received (PayPal checks a CRC32 of the exact text)")
    void verifyWebhookSignature_embedsRawBodyUntouched() {
        // Arrange (espacios raros a propósito: si se parseara y re-serializara, cambiarían)
        String raw = "{\"id\":  \"WH-1\",   \"event_type\":\"CHECKOUT.ORDER.APPROVED\"}";
        expectToken(TOKEN, 3600);
        expectVerification("{\"verification_status\":\"SUCCESS\"}");

        // Act
        verifyWebhook(raw);

        // Assert
        assertTrue(sentBody.get().contains("\"webhook_event\":" + raw));
    }

    @Test
    @DisplayName("When header values have quotes, backslashes or control characters, they are escaped and the body stays valid JSON")
    void verifyWebhookSignature_escapesSpecialCharacters() {
        // Arrange
        String tricky = "a\"b\\c\nd\re\tf\u0001g";
        expectToken(TOKEN, 3600);
        expectVerification("{\"verification_status\":\"SUCCESS\"}");

        // Act
        paypalService.verifyWebhookSignature("SHA256withRSA", "https://x", tricky, "SIG", "TIME", "{\"id\":\"WH-1\"}");

        // Assert (si el escape falla, el body no se puede parsear o el valor no regresa igual)
        assertEquals(tricky, text(sentJson(), "/transmission_id"));
    }

    @Test
    @DisplayName("When a header value is null, it is sent as an empty string")
    void verifyWebhookSignature_nullHeader_isSentAsEmptyString() {
        // Arrange
        expectToken(TOKEN, 3600);
        expectVerification("{\"verification_status\":\"FAILURE\"}");

        // Act
        paypalService.verifyWebhookSignature(null, null, null, null, null, "{\"id\":\"WH-1\"}");

        // Assert
        JsonNode body = sentJson();
        assertEquals("", text(body, "/auth_algo"));
        assertEquals("", text(body, "/transmission_sig"));
    }

    @Test
    @DisplayName("When PayPal cannot verify (server error), it throws so the caller lets PayPal retry")
    void verifyWebhookSignature_paypalDown_throws() {
        // Arrange
        expectToken(TOKEN, 3600);
        server.expect(requestTo(BASE_URL + "/v1/notifications/verify-webhook-signature"))
                .andRespond(withServerError());

        // Act + Assert
        assertThrows(RestClientException.class, () -> verifyWebhook("{\"id\":\"WH-1\"}"));
    }

    //  helpers

    /** Espera la petición del token OAuth2 (Basic auth + grant_type) y responde con ese token. */
    private void expectToken(String token, long expiresIn) {
        String basic = Base64.getEncoder()
                .encodeToString((CLIENT_ID + ":" + CLIENT_SECRET).getBytes(StandardCharsets.UTF_8));
        server.expect(requestTo(BASE_URL + "/v1/oauth2/token"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(header(HttpHeaders.AUTHORIZATION, "Basic " + basic))
                .andExpect(content().string("grant_type=client_credentials"))
                .andRespond(withSuccess(
                        "{\"access_token\":\"" + token + "\",\"expires_in\":" + expiresIn + "}",
                        MediaType.APPLICATION_JSON));
    }

    /** Espera una llamada a la API de PayPal con ese Bearer, y guarda el body que mandó el service. */
    private ResponseActions expectApi(HttpMethod httpMethod, String path, String token) {
        return server.expect(requestTo(BASE_URL + path))
                .andExpect(method(httpMethod))
                .andExpect(header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(request -> sentBody.set(((MockClientHttpRequest) request).getBodyAsString()));
    }

    private void expectVerification(String paypalResponse) {
        expectApi(HttpMethod.POST, "/v1/notifications/verify-webhook-signature", TOKEN)
                .andRespond(withSuccess(paypalResponse, MediaType.APPLICATION_JSON));
    }

    private boolean verifyWebhook(String rawBody) {
        return paypalService.verifyWebhookSignature(
                "SHA256withRSA", "https://api.paypal.com/cert.pem", "TRANSMISSION-1",
                "SIGNATURE", "2026-12-14T10:00:00Z", rawBody);
    }

    private PayerData fullPayer() {
        return new PayerData("juan@gmail.com", "Juan", "Pérez", "72000", "2461234567");
    }

    private static Stream<PayerData> emptyPayers() {
        return Stream.of(
                new PayerData(null, null, null, null, null),
                new PayerData("", "  ", "  ", "", " "));
    }

    private JsonNode sentJson() {
        return MAPPER.readTree(sentBody.get());
    }

    private String text(JsonNode node, String pointer) {
        return node.at(pointer).asText();
    }
}