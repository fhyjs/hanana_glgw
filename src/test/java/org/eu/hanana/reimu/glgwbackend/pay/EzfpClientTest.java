package org.eu.hanana.reimu.glgwbackend.pay;

import com.google.gson.JsonObject;
import com.sun.net.httpserver.HttpServer;
import org.eu.hanana.reimu.glgwbackend.ConfigCore;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class EzfpClientTest {
    private String oldGateway;
    private String oldPid;
    private String oldPrivateKey;
    private String oldPublicKey;
    private String oldType;
    private String oldNotify;
    private String oldReturn;

    @BeforeEach
    void saveConfig() {
        oldGateway = ConfigCore.Config.pay_gateway;
        oldPid = ConfigCore.Config.pay_pid;
        oldPrivateKey = ConfigCore.Config.pay_private_key;
        oldPublicKey = ConfigCore.Config.pay_public_key;
        oldType = ConfigCore.Config.pay_type;
        oldNotify = ConfigCore.Config.pay_notify_url;
        oldReturn = ConfigCore.Config.pay_return_url;
    }

    @AfterEach
    void restoreConfig() {
        ConfigCore.Config.pay_gateway = oldGateway;
        ConfigCore.Config.pay_pid = oldPid;
        ConfigCore.Config.pay_private_key = oldPrivateKey;
        ConfigCore.Config.pay_public_key = oldPublicKey;
        ConfigCore.Config.pay_type = oldType;
        ConfigCore.Config.pay_notify_url = oldNotify;
        ConfigCore.Config.pay_return_url = oldReturn;
    }

    @Test
    void createPaymentSignsRequestAndVerifiesSignedResponse() throws Exception {
        KeyPair merchant = newKeyPair();
        KeyPair platform = newKeyPair();
        AtomicReference<Map<String, String>> captured = new AtomicReference<>();
        AtomicBoolean requestSignatureValid = new AtomicBoolean(false);
        AtomicReference<String> serverError = new AtomicReference<>();

        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/pay/create", exchange -> {
            try {
                Map<String, String> request = PaymentSupport.parseQuery(
                        new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
                captured.set(request);
                requestSignatureValid.set(PaymentSupport.verifyParams(request, merchant.getPublic()));

                Map<String, String> response = new LinkedHashMap<>();
                response.put("code", "0");
                response.put("msg", "success");
                response.put("trade_no", "T123");
                response.put("out_trade_no", "ORDER1");
                response.put("pay_type", "jump");
                response.put("pay_info", "https://pay.example/cashier?x=1");
                response.put("timestamp", String.valueOf(System.currentTimeMillis() / 1000));
                response.put("sign", PaymentSupport.signParams(response, platform.getPrivate()));
                response.put("sign_type", "RSA");
                JsonObject json = new JsonObject();
                response.forEach(json::addProperty);
                byte[] body = json.toString().getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().add("Content-Type", "application/json; charset=utf-8");
                exchange.sendResponseHeaders(200, body.length);
                try (OutputStream output = exchange.getResponseBody()) {
                    output.write(body);
                }
            } catch (Throwable t) {
                serverError.set(t.toString());
                exchange.sendResponseHeaders(500, -1);
                exchange.close();
            }
        });
        server.start();
        try {
            configure(server, merchant, platform);
            EzfpClient.CreateResult result =
                    EzfpClient.createPayment("ORDER1", 1234, "测试商品", "127.0.0.1");
            assertEquals("https://pay.example/cashier?x=1", result.payUrl);
            assertEquals("T123", result.tradeNo);
            assertEquals("jump", result.payType);
            assertEquals(null, serverError.get());
            assertTrue(requestSignatureValid.get(), "request signature should verify with merchant public key");
            Map<String, String> request = captured.get();
            assertNotNull(request);
            assertEquals("1001", request.get("pid"));
            assertEquals("jump", request.get("method"));
            assertEquals("ORDER1", request.get("out_trade_no"));
            assertEquals("12.34", request.get("money"));
            assertEquals("测试商品", request.get("name"));
            assertEquals("https://notify.test/notify", request.get("notify_url"));
            assertEquals("https://return.test/return", request.get("return_url"));
            assertEquals("RSA", request.get("sign_type"));
            assertEquals("alipay", request.get("type"));
            assertNotNull(request.get("sign"));
        } finally {
            server.stop(0);
        }
    }

    @Test
    void createPaymentWithEmptyTypeReturnsSignedCashierUrl() throws Exception {
        KeyPair merchant = newKeyPair();
        KeyPair platform = newKeyPair();
        ConfigCore.Config.pay_gateway = "https://pay.example";
        ConfigCore.Config.pay_pid = "1001";
        ConfigCore.Config.pay_private_key = pem("PRIVATE KEY", merchant.getPrivate().getEncoded());
        ConfigCore.Config.pay_public_key = pem("PUBLIC KEY", platform.getPublic().getEncoded());
        ConfigCore.Config.pay_type = "";
        ConfigCore.Config.pay_notify_url = "https://notify.test/notify";
        ConfigCore.Config.pay_return_url = "https://return.test/return";

        EzfpClient.CreateResult result =
                EzfpClient.createPayment("ORDER_CASHIER", 1234, "测试商品", "127.0.0.1");
        URI uri = URI.create(result.payUrl);
        assertEquals("https", uri.getScheme());
        assertEquals("pay.example", uri.getHost());
        assertEquals("/api/pay/submit", uri.getPath());
        assertEquals("", result.payType);
        assertEquals("", result.tradeNo);

        Map<String, String> request = PaymentSupport.parseQuery(uri.getRawQuery());
        assertNotNull(request);
        assertEquals("1001", request.get("pid"));
        assertEquals("ORDER_CASHIER", request.get("out_trade_no"));
        assertEquals("https://notify.test/notify", request.get("notify_url"));
        assertEquals("https://return.test/return", request.get("return_url"));
        assertEquals("测试商品", request.get("name"));
        assertEquals("12.34", request.get("money"));
        assertEquals("RSA", request.get("sign_type"));
        assertNotNull(request.get("timestamp"));
        assertTrue(request.get("timestamp").matches("\\d{10}"));
        assertNotNull(request.get("sign"));
        assertTrue(PaymentSupport.verifyParams(request, merchant.getPublic()));
        assertTrue(!request.containsKey("type"));
        assertTrue(!request.containsKey("method"));
        assertTrue(!request.containsKey("clientip"));
    }

    @Test
    void createPaymentRejectsBadPlatformSignature() throws Exception {
        KeyPair merchant = newKeyPair();
        KeyPair platform = newKeyPair();
        HttpServer server = mockCreateServer(platform, "WRONG_SIGN");
        server.start();
        try {
            configure(server, merchant, platform);
            PaymentException error = assertThrows(PaymentException.class,
                    () -> EzfpClient.createPayment("ORDER1", 100, "测试", "127.0.0.1"));
            assertTrue(error.getMessage().contains("签名"));
        } finally {
            server.stop(0);
        }
    }

    private void configure(HttpServer server, KeyPair merchant, KeyPair platform) {
        ConfigCore.Config.pay_gateway = "http://127.0.0.1:" + server.getAddress().getPort();
        ConfigCore.Config.pay_pid = "1001";
        ConfigCore.Config.pay_private_key = pem("PRIVATE KEY", merchant.getPrivate().getEncoded());
        ConfigCore.Config.pay_public_key = pem("PUBLIC KEY", platform.getPublic().getEncoded());
        ConfigCore.Config.pay_type = "alipay";
        ConfigCore.Config.pay_notify_url = "https://notify.test/notify";
        ConfigCore.Config.pay_return_url = "https://return.test/return";
    }

    private HttpServer mockCreateServer(KeyPair platform, String signValue) throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/pay/create", exchange -> {
            Map<String, String> response = new LinkedHashMap<>();
            response.put("code", "0");
            response.put("msg", "success");
            response.put("trade_no", "T123");
            response.put("out_trade_no", "ORDER1");
            response.put("pay_type", "jump");
            response.put("pay_info", "https://pay.example/cashier");
            response.put("timestamp", String.valueOf(System.currentTimeMillis() / 1000));
            String sign = "Zm9v";
            if (!"WRONG_SIGN".equals(signValue)) {
                try {
                    sign = PaymentSupport.signParams(response, platform.getPrivate());
                } catch (Exception e) {
                    throw new RuntimeException(e);
                }
            }
            response.put("sign", sign);
            response.put("sign_type", "RSA");
            JsonObject json = new JsonObject();
            response.forEach(json::addProperty);
            byte[] body = json.toString().getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream output = exchange.getResponseBody()) {
                output.write(body);
            }
        });
        return server;
    }

    private static KeyPair newKeyPair() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        return generator.generateKeyPair();
    }

    private static String pem(String type, byte[] der) {
        return "-----BEGIN " + type + "-----\n"
                + Base64.getMimeEncoder(64, new byte[]{'\n'}).encodeToString(der)
                + "\n-----END " + type + "-----";
    }
}
