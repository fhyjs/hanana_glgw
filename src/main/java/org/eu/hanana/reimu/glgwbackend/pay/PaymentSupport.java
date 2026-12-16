package org.eu.hanana.reimu.glgwbackend.pay;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.net.URI;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.NoSuchAlgorithmException;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.Signature;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.security.spec.InvalidKeySpecException;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 易支付 V2 的签名、验签、金额和参数解析工具。
 *
 * <p>这里刻意不依赖 webui 的 Util.getQueryParam：签名 base64 里的 '=' 可能没有
 * 被 URL 编码，Util.getQueryParam 会丢掉带额外 '=' 的参数。支付接口统一用本类
 * 的 parseQuery，按第一个 '=' 切分。</p>
 */
public final class PaymentSupport {
    private static final Pattern PEM_BLOCK = Pattern.compile(
            "-----BEGIN [^-]+-----([\\s\\S]*?)-----END [^-]+-----");

    private PaymentSupport() {
    }

    /**
     * 待签名串：去掉 sign/sign_type 与空值，按 key 字典序，k=v&k2=v2。
     */
    public static String canonical(Map<String, String> params) {
        if (params == null) return "";
        TreeMap<String, String> sorted = new TreeMap<>();
        for (Map.Entry<String, String> e : params.entrySet()) {
            String key = e.getKey();
            if (key == null || key.isEmpty()) continue;
            if ("sign".equals(key) || "sign_type".equals(key)) continue;
            String value = e.getValue();
            if (value == null || value.isEmpty()) continue;
            sorted.put(key, value);
        }
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, String> e : sorted.entrySet()) {
            if (sb.length() > 0) sb.append('&');
            sb.append(e.getKey()).append('=').append(e.getValue());
        }
        return sb.toString();
    }

    public static String signParams(Map<String, String> params, PrivateKey privateKey)
            throws GeneralSecurityException {
        Signature signer = Signature.getInstance("SHA256withRSA");
        signer.initSign(privateKey);
        signer.update(canonical(params).getBytes(StandardCharsets.UTF_8));
        return Base64.getEncoder().encodeToString(signer.sign());
    }

    public static boolean verifyParams(Map<String, String> params, PublicKey publicKey)
            throws GeneralSecurityException {
        if (params == null) return false;
        String sign = params.get("sign");
        if (isBlank(sign)) return false;
        // 兼容未把 base64 里的 '+' URL 编码、被 query parser 解成空格的平台。
        // base64 本身不含空白，先恢复 '+' 再清掉换行是安全的。
        String normalized = sign.trim().replace(' ', '+').replaceAll("\\s+", "");
        byte[] signature;
        try {
            signature = Base64.getDecoder().decode(normalized);
        } catch (IllegalArgumentException e) {
            return false;
        }
        Signature verifier = Signature.getInstance("SHA256withRSA");
        verifier.initVerify(publicKey);
        verifier.update(canonical(params).getBytes(StandardCharsets.UTF_8));
        return verifier.verify(signature);
    }

    public static Map<String, String> toParamMap(JsonObject object) {
        Map<String, String> result = new LinkedHashMap<>();
        if (object == null) return result;
        for (Map.Entry<String, JsonElement> e : object.entrySet()) {
            JsonElement value = e.getValue();
            if (value == null || value.isJsonNull()) continue;
            if (value.isJsonPrimitive()) {
                result.put(e.getKey(), value.getAsString());
            }
        }
        return result;
    }

    /**
     * 解析 URL query 或表单 body。重复 key 取最后一个，值按 UTF-8 URL 解码。
     */
    public static Map<String, String> parseQuery(String raw) {
        Map<String, String> result = new LinkedHashMap<>();
        if (raw == null || raw.isEmpty()) return result;
        String value = raw.startsWith("?") ? raw.substring(1) : raw;
        for (String pair : value.split("&")) {
            if (pair.isEmpty()) continue;
            int index = pair.indexOf('=');
            String key = index >= 0 ? pair.substring(0, index) : pair;
            String val = index >= 0 ? pair.substring(index + 1) : "";
            try {
                key = URLDecoder.decode(key, StandardCharsets.UTF_8);
                val = URLDecoder.decode(val, StandardCharsets.UTF_8);
            } catch (IllegalArgumentException e) {
                throw new IllegalArgumentException("支付参数编码错误", e);
            }
            if (!key.isEmpty()) result.put(key, val);
        }
        return result;
    }

    public static String formEncode(Map<String, String> params) {
        StringBuilder sb = new StringBuilder();
        if (params == null) return "";
        for (Map.Entry<String, String> e : params.entrySet()) {
            if (e.getKey() == null) continue;
            if (sb.length() > 0) sb.append('&');
            sb.append(URLEncoder.encode(e.getKey(), StandardCharsets.UTF_8));
            sb.append('=');
            sb.append(URLEncoder.encode(e.getValue() == null ? "" : e.getValue(), StandardCharsets.UTF_8));
        }
        return sb.toString();
    }

    public static String appendQuery(String base, String key, String value) {
        String target = base == null ? "" : base;
        String fragment = "";
        int hash = target.indexOf('#');
        if (hash >= 0) {
            fragment = target.substring(hash);
            target = target.substring(0, hash);
        }
        String sep;
        if (!target.contains("?")) sep = "?";
        else if (target.endsWith("?") || target.endsWith("&")) sep = "";
        else sep = "&";
        return target + sep
                + URLEncoder.encode(key, StandardCharsets.UTF_8) + "="
                + URLEncoder.encode(value == null ? "" : value, StandardCharsets.UTF_8)
                + fragment;
    }

    /**
     * 支付平台金额（元）转分。这里只接受最多两位小数，避免签名金额与本地金额对不上。
     */
    public static long parseMoneyToCents(String money) {
        if (isBlank(money)) throw new IllegalArgumentException("金额为空");
        BigDecimal value;
        try {
            value = new BigDecimal(money.trim());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("金额格式错误", e);
        }
        if (value.signum() < 0) throw new IllegalArgumentException("金额不能为负数");
        try {
            return value.setScale(2, RoundingMode.UNNECESSARY).movePointRight(2).longValueExact();
        } catch (ArithmeticException e) {
            throw new IllegalArgumentException("金额格式错误", e);
        }
    }

    public static String moneyString(long cents) {
        if (cents < 0) throw new IllegalArgumentException("金额不能为负数");
        return BigDecimal.valueOf(cents, 2).toPlainString();
    }

    public static boolean isHttpUrl(String value) {
        if (isBlank(value)) return false;
        try {
            URI uri = URI.create(value.trim());
            String scheme = uri.getScheme();
            return ("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme))
                    && !isBlank(uri.getHost());
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * 只允许 http(s) 收银台以及少数已知原生支付 scheme，阻止 javascript: 等危险跳转。
     */
    public static boolean isSafePayUrl(String value) {
        if (isBlank(value)) return false;
        String url = value.trim();
        if (url.length() > 4096) return false;
        for (int i = 0; i < url.length(); i++) {
            char c = url.charAt(i);
            if (c < 0x20 || c == 0x7f || Character.isWhitespace(c)) return false;
        }
        String lower = url.toLowerCase(java.util.Locale.ROOT);
        return lower.startsWith("http://") || lower.startsWith("https://")
                || lower.startsWith("weixin://") || lower.startsWith("wxpay://")
                || lower.startsWith("alipay://") || lower.startsWith("alipays://");
    }

    public static String statusText(int status) {
        switch (status) {
            case 0: return "未支付";
            case 1: return "已支付";
            case 2: return "已退款";
            case 3: return "已冻结";
            case 4: return "已预授权";
            default: return "未知状态";
        }
    }

    public static String truncateUtf8(String value, int maxBytes) {
        if (value == null) return "";
        if (maxBytes <= 0) return "";
        if (value.getBytes(StandardCharsets.UTF_8).length <= maxBytes) return value;
        StringBuilder sb = new StringBuilder();
        int used = 0;
        for (int i = 0; i < value.length(); ) {
            int cp = value.codePointAt(i);
            int bytes = cp <= 0x7f ? 1 : cp <= 0x7ff ? 2 : cp <= 0xffff ? 3 : 4;
            if (used + bytes > maxBytes) break;
            sb.appendCodePoint(cp);
            used += bytes;
            i += Character.charCount(cp);
        }
        return sb.toString();
    }

    public static boolean isBlank(String value) {
        return value == null || value.trim().isEmpty();
    }

    public static String trim(String value) {
        return value == null ? "" : value.trim();
    }

    // ===== RSA PEM 解析：同时接受 PKCS#8/X.509 和 RSA 专用 PKCS#1 =====

    public static PrivateKey readPrivateKey(String pem) {
        if (isBlank(pem)) throw new IllegalArgumentException("商户私钥为空");
        String text = pem.trim();
        if (text.contains("BEGIN ENCRYPTED PRIVATE KEY")) {
            throw new IllegalArgumentException("暂不支持带密码的商户私钥，请使用未加密私钥");
        }
        byte[] der;
        try {
            der = Base64.getDecoder().decode(pemBase64(text));
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("商户私钥格式错误", e);
        }
        KeyFactory factory;
        try {
            factory = KeyFactory.getInstance("RSA");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("当前运行环境不支持 RSA", e);
        }
        try {
            return factory.generatePrivate(new PKCS8EncodedKeySpec(der));
        } catch (InvalidKeySpecException ignored) {
            // 不是 PKCS#8，继续按 PKCS#1 试。
        }
        try {
            return factory.generatePrivate(new PKCS8EncodedKeySpec(wrapPkcs1PrivateKey(der)));
        } catch (InvalidKeySpecException e) {
            throw new IllegalArgumentException("商户私钥格式错误", e);
        }
    }

    public static PublicKey readPublicKey(String pem) {
        if (isBlank(pem)) throw new IllegalArgumentException("平台公钥为空");
        String text = pem.trim();
        if (text.contains("BEGIN CERTIFICATE")) {
            try {
                CertificateFactory factory = CertificateFactory.getInstance("X.509");
                X509Certificate cert = (X509Certificate) factory.generateCertificate(
                        new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8)));
                return cert.getPublicKey();
            } catch (Exception e) {
                throw new IllegalArgumentException("平台公钥证书格式错误", e);
            }
        }
        byte[] der;
        try {
            der = Base64.getDecoder().decode(pemBase64(text));
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("平台公钥格式错误", e);
        }
        KeyFactory factory;
        try {
            factory = KeyFactory.getInstance("RSA");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("当前运行环境不支持 RSA", e);
        }
        try {
            return factory.generatePublic(new X509EncodedKeySpec(der));
        } catch (InvalidKeySpecException ignored) {
            // 不是 X.509 SubjectPublicKeyInfo，继续按 PKCS#1 试。
        }
        try {
            return factory.generatePublic(new X509EncodedKeySpec(wrapPkcs1PublicKey(der)));
        } catch (InvalidKeySpecException e) {
            throw new IllegalArgumentException("平台公钥格式错误", e);
        }
    }

    private static String pemBase64(String pem) {
        String text = pem.replace("\\r\\n", "\n")
                .replace("\\n", "\n")
                .replace("\\r", "\n");
        Matcher matcher = PEM_BLOCK.matcher(text);
        String body = matcher.find() ? matcher.group(1) : text;
        return body.replaceAll("\\s+", "");
    }

    private static byte[] wrapPkcs1PrivateKey(byte[] pkcs1) {
        byte[] algorithm = new byte[]{
                0x30, 0x0d, 0x06, 0x09, 0x2a, (byte) 0x86, 0x48, (byte) 0x86,
                (byte) 0xf7, 0x0d, 0x01, 0x01, 0x01, 0x05, 0x00
        };
        return derSequence(
                new byte[]{0x02, 0x01, 0x00},
                algorithm,
                der(0x04, pkcs1)
        );
    }

    private static byte[] wrapPkcs1PublicKey(byte[] pkcs1) {
        byte[] algorithm = new byte[]{
                0x30, 0x0d, 0x06, 0x09, 0x2a, (byte) 0x86, 0x48, (byte) 0x86,
                (byte) 0xf7, 0x0d, 0x01, 0x01, 0x01, 0x05, 0x00
        };
        byte[] bitStringContent = new byte[pkcs1.length + 1];
        bitStringContent[0] = 0x00;
        System.arraycopy(pkcs1, 0, bitStringContent, 1, pkcs1.length);
        return derSequence(algorithm, der(0x03, bitStringContent));
    }

    private static byte[] derSequence(byte[]... parts) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (byte[] part : parts) out.writeBytes(part);
        return der(0x30, out.toByteArray());
    }

    private static byte[] der(int tag, byte[] content) {
        byte[] length = derLength(content.length);
        byte[] out = new byte[1 + length.length + content.length];
        out[0] = (byte) tag;
        System.arraycopy(length, 0, out, 1, length.length);
        System.arraycopy(content, 0, out, 1 + length.length, content.length);
        return out;
    }

    private static byte[] derLength(int length) {
        if (length < 0x80) return new byte[]{(byte) length};
        int count = 0;
        for (int value = length; value > 0; value >>>= 8) count++;
        byte[] out = new byte[count + 1];
        out[0] = (byte) (0x80 | count);
        for (int i = 0; i < count; i++) {
            out[count - i] = (byte) (length >>> (8 * i));
        }
        return out;
    }
}
