package org.eu.hanana.reimu.glgwbackend.pay;

import org.junit.jupiter.api.Test;

import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.util.Arrays;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PaymentSupportTest {

    @Test
    void canonicalSortsAndExcludesSignFields() {
        Map<String, String> params = new LinkedHashMap<>();
        params.put("b", "2");
        params.put("empty", "");
        params.put("sign", "ignored");
        params.put("a", "1");
        params.put("sign_type", "RSA");
        params.put("name", "测试");
        assertEquals("a=1&b=2&name=测试", PaymentSupport.canonical(params));
    }

    @Test
    void signAndVerifyRoundTrip() throws Exception {
        KeyPair keyPair = newKeyPair();
        Map<String, String> params = new LinkedHashMap<>();
        params.put("pid", "1001");
        params.put("out_trade_no", "ORDER1");
        params.put("money", "12.34");
        params.put("name", "测试商品");
        String sign = PaymentSupport.signParams(params, keyPair.getPrivate());
        params.put("sign", sign);
        params.put("sign_type", "RSA");
        assertTrue(PaymentSupport.verifyParams(params, keyPair.getPublic()));

        Map<String, String> tampered = new LinkedHashMap<>(params);
        tampered.put("money", "12.35");
        assertFalse(PaymentSupport.verifyParams(tampered, keyPair.getPublic()));
    }

    @Test
    void parseQueryKeepsEqualsInsideValues() {
        Map<String, String> params = PaymentSupport.parseQuery(
                "pid=1001&sign=AbC%3D%3D&raw=xyz==&plus=a%2Bb&space=a+b");
        assertEquals("1001", params.get("pid"));
        assertEquals("AbC==", params.get("sign"));
        assertEquals("xyz==", params.get("raw"));
        assertEquals("a+b", params.get("plus"));
        assertEquals("a b", params.get("space"));
    }

    @Test
    void moneyUsesCentsStrictlyForPlatformAmounts() {
        assertEquals(100, PaymentSupport.parseMoneyToCents("1.00"));
        assertEquals(0, PaymentSupport.parseMoneyToCents("0"));
        assertEquals("1.01", PaymentSupport.moneyString(101));
        assertThrows(IllegalArgumentException.class, () -> PaymentSupport.parseMoneyToCents("1.005"));
        assertThrows(IllegalArgumentException.class, () -> PaymentSupport.parseMoneyToCents("-1"));
    }

    @Test
    void payUrlWhitelistRejectsDangerousSchemes() {
        assertTrue(PaymentSupport.isSafePayUrl("https://pay.example/cashier?x=1"));
        assertTrue(PaymentSupport.isSafePayUrl("weixin://wxpay/bizpayurl?pr=abc"));
        assertTrue(PaymentSupport.isSafePayUrl("alipays://platformapi/startapp?appId=1"));
        assertFalse(PaymentSupport.isSafePayUrl("javascript:alert(1)"));
        assertFalse(PaymentSupport.isSafePayUrl("data:text/html,abc"));
        assertFalse(PaymentSupport.isSafePayUrl("https://pay.example/a b"));
    }

    @Test
    void readsPkcs8PrivateAndX509PublicPem() throws Exception {
        KeyPair keyPair = newKeyPair();
        PrivateKey privateKey = PaymentSupport.readPrivateKey(
                pem("PRIVATE KEY", keyPair.getPrivate().getEncoded()));
        PublicKey publicKey = PaymentSupport.readPublicKey(
                pem("PUBLIC KEY", keyPair.getPublic().getEncoded()));
        Map<String, String> params = new LinkedHashMap<>();
        params.put("pid", "1001");
        params.put("money", "1.00");
        params.put("sign", PaymentSupport.signParams(params, privateKey));
        assertTrue(PaymentSupport.verifyParams(params, publicKey));
    }

    @Test
    void readsPkcs1PrivateAndPublicPem() throws Exception {
        KeyPair keyPair = newKeyPair();
        byte[] pkcs8 = keyPair.getPrivate().getEncoded();
        Der outer = readDer(pkcs8, 0);
        Reader reader = new Reader(outer.value);
        reader.next(); // version
        reader.next(); // algorithm
        Der octet = reader.next();
        assertEquals(0x04, octet.tag);
        byte[] pkcs1Private = octet.value;

        byte[] x509 = keyPair.getPublic().getEncoded();
        Der publicOuter = readDer(x509, 0);
        Reader publicReader = new Reader(publicOuter.value);
        publicReader.next(); // algorithm
        Der bitString = publicReader.next();
        assertEquals(0x03, bitString.tag);
        byte[] pkcs1Public = Arrays.copyOfRange(bitString.value, 1, bitString.value.length);

        PrivateKey privateKey = PaymentSupport.readPrivateKey(
                pem("RSA PRIVATE KEY", pkcs1Private));
        PublicKey publicKey = PaymentSupport.readPublicKey(
                pem("RSA PUBLIC KEY", pkcs1Public));
        Map<String, String> params = new LinkedHashMap<>();
        params.put("pid", "1001");
        params.put("money", "1.00");
        params.put("sign", PaymentSupport.signParams(params, privateKey));
        assertTrue(PaymentSupport.verifyParams(params, publicKey));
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

    private static Der readDer(byte[] data, int offset) {
        int pos = offset;
        int tag = data[pos++] & 0xff;
        int first = data[pos++] & 0xff;
        int length;
        if ((first & 0x80) == 0) {
            length = first;
        } else {
            int count = first & 0x7f;
            length = 0;
            for (int i = 0; i < count; i++) {
                length = (length << 8) | (data[pos++] & 0xff);
            }
        }
        byte[] value = Arrays.copyOfRange(data, pos, pos + length);
        return new Der(tag, value, pos + length);
    }

    private static final class Der {
        final int tag;
        final byte[] value;
        final int next;

        Der(int tag, byte[] value, int next) {
            this.tag = tag;
            this.value = value;
            this.next = next;
        }
    }

    private static final class Reader {
        final byte[] data;
        int pos = 0;

        Reader(byte[] data) {
            this.data = data;
        }

        Der next() {
            Der der = readDer(data, pos);
            pos = der.next;
            return der;
        }
    }
}
