package org.eu.hanana.reimu.glgwbackend.pay;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.eu.hanana.reimu.glgwbackend.ConfigCore;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 易支付 V2（https://www.ezfp.cn/api/pay/*）的最小客户端。
 *
 * <p>所有参数都从 ConfigCore.Config 读取；商户私钥/平台公钥只留在服务端，
 * 任何情况下都不回传给前端。</p>
 */
public final class EzfpClient {
    private static final Logger log = LogManager.getLogger(EzfpClient.class);
    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(15);
    private static final HttpClient HTTP = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .followRedirects(HttpClient.Redirect.NEVER)
            .version(HttpClient.Version.HTTP_1_1)
            .build();

    private EzfpClient() {
    }

    public static final class CreateResult {
        public final String outTradeNo;
        public final String payUrl;
        public final String tradeNo;
        public final String payType;

        public CreateResult(String outTradeNo, String payUrl, String tradeNo, String payType) {
            this.outTradeNo = outTradeNo;
            this.payUrl = payUrl;
            this.tradeNo = tradeNo;
            this.payType = payType;
        }
    }

    public static final class QueryResult {
        public final int status;
        public final String tradeNo;
        public final String outTradeNo;
        public final String type;
        public final String money;

        public QueryResult(int status, String tradeNo, String outTradeNo, String type, String money) {
            this.status = status;
            this.tradeNo = tradeNo;
            this.outTradeNo = outTradeNo;
            this.type = type;
            this.money = money;
        }
    }

    /**
     * 下单需要：网关、商户号、商户私钥、平台公钥、通知/同步地址。
     * 返回 null 表示配置齐全；否则返回缺失的配置项名。
     */
    public static String configProblem() {
        String common = commonProblem();
        if (common != null) return common;
        if (!PaymentSupport.isHttpUrl(ConfigCore.Config.pay_notify_url)) return "pay_notify_url";
        if (!PaymentSupport.isHttpUrl(ConfigCore.Config.pay_return_url)) return "pay_return_url";
        return null;
    }

    /**
     * 查询只需要网关、商户号、商户私钥、平台公钥。
     */
    public static String queryConfigProblem() {
        return commonProblem();
    }

    /**
     * 异步通知验签只需要商户号与平台公钥。
     */
    public static String notifyConfigProblem() {
        if (PaymentSupport.isBlank(ConfigCore.Config.pay_pid)) return "pay_pid";
        if (PaymentSupport.isBlank(ConfigCore.Config.pay_public_key)) return "pay_public_key";
        return null;
    }

    private static String commonProblem() {
        if (PaymentSupport.isBlank(ConfigCore.Config.pay_gateway)) return "pay_gateway";
        if (!PaymentSupport.isHttpUrl(ConfigCore.Config.pay_gateway)) return "pay_gateway（应为 http/https 地址）";
        if (PaymentSupport.isBlank(ConfigCore.Config.pay_pid)) return "pay_pid";
        if (PaymentSupport.isBlank(ConfigCore.Config.pay_private_key)) return "pay_private_key";
        if (PaymentSupport.isBlank(ConfigCore.Config.pay_public_key)) return "pay_public_key";
        return null;
    }

    public static CreateResult createPayment(String outTradeNo, long cents, String name, String clientIp)
            throws PaymentException {
        String problem = configProblem();
        if (problem != null) {
            throw new PaymentException("支付功能尚未配置：" + problem);
        }
        String gateway = gatewayBase();
        String pid = PaymentSupport.trim(ConfigCore.Config.pay_pid);
        String notifyUrl = PaymentSupport.trim(ConfigCore.Config.pay_notify_url);
        String returnUrl = PaymentSupport.trim(ConfigCore.Config.pay_return_url);
        String type = PaymentSupport.trim(ConfigCore.Config.pay_type);
        if (type.isEmpty()) {
            return createCashierPayment(gateway, pid, notifyUrl, returnUrl, outTradeNo, cents, name);
        }

        PrivateKey privateKey = merchantPrivateKey();
        PublicKey publicKey = platformPublicKey();

        Map<String, String> params = new LinkedHashMap<>();
        params.put("pid", pid);
        // 固定 method=jump：平台返回可直接跳转的 pay_info，前端不需要自己渲染支付控件。
        params.put("method", "jump");
        params.put("out_trade_no", outTradeNo);
        params.put("notify_url", notifyUrl);
        params.put("return_url", returnUrl);
        params.put("name", PaymentSupport.truncateUtf8(
                PaymentSupport.isBlank(name) ? "商品预定" : name.trim(), 127));
        params.put("money", PaymentSupport.moneyString(cents));
        params.put("clientip", PaymentSupport.isBlank(clientIp) ? "0.0.0.0" : clientIp.trim());
        if (!type.isEmpty()) params.put("type", type);
        params.put("timestamp", String.valueOf(Instant.now().getEpochSecond()));
        try {
            params.put("sign", PaymentSupport.signParams(params, privateKey));
        } catch (GeneralSecurityException e) {
            throw new PaymentException("商户私钥签名失败，请检查后台配置", e);
        }
        params.put("sign_type", "RSA");

        JsonObject response = postForm(gateway + "/api/pay/create", params);
        Map<String, String> data = PaymentSupport.toParamMap(response);
        Integer code = parseInt(data.get("code"));
        if (code == null) {
            throw new PaymentException("支付平台返回格式错误");
        }

        if (code != 0) {
            // 平台错误响应有签名时才展示 msg，避免把未验签的文本直接展示给用户。
            String message = "";
            if (!PaymentSupport.isBlank(data.get("sign"))) {
                verifyResponse(data, publicKey);
                message = firstNonBlank(data.get("msg"), data.get("message"));
            }
            throw new PaymentException("支付平台下单失败"
                    + (PaymentSupport.isBlank(message) ? "" : "：" + PaymentSupport.truncateUtf8(message, 120)));
        }

        verifyResponse(data, publicKey);
        String returnedPid = data.get("pid");
        if (!PaymentSupport.isBlank(returnedPid) && !pid.equals(returnedPid.trim())) {
            throw new PaymentException("支付平台返回的商户号不一致");
        }
        String returnedOutTradeNo = data.get("out_trade_no");
        if (!PaymentSupport.isBlank(returnedOutTradeNo) && !outTradeNo.equals(returnedOutTradeNo.trim())) {
            throw new PaymentException("支付平台返回的订单号不一致");
        }

        String payType = PaymentSupport.trim(data.get("pay_type"));
        String payUrl = PaymentSupport.trim(data.get("pay_info"));
        if (!"jump".equalsIgnoreCase(payType)) {
            throw new PaymentException("支付平台未返回收银台跳转地址");
        }
        if (!PaymentSupport.isSafePayUrl(payUrl)) {
            throw new PaymentException("支付平台返回的支付地址格式不正确");
        }
        return new CreateResult(outTradeNo, payUrl, PaymentSupport.trim(data.get("trade_no")), payType);
    }

    /**
     * 商户未指定支付方式时，返回平台收银台的跳转地址。
     *
     * <p>/api/pay/submit 的 type 可留空，平台会展示当前商户可用的支付方式；
     * 这里只生成带签名的地址，不预先向平台下单，订单在用户打开收银台时才创建。</p>
     */
    private static CreateResult createCashierPayment(String gateway, String pid, String notifyUrl,
            String returnUrl, String outTradeNo, long cents, String name) throws PaymentException {
        Map<String, String> params = new LinkedHashMap<>();
        params.put("pid", pid);
        params.put("out_trade_no", outTradeNo);
        params.put("notify_url", notifyUrl);
        params.put("return_url", returnUrl);
        params.put("name", PaymentSupport.truncateUtf8(
                PaymentSupport.isBlank(name) ? "商品预定" : name.trim(), 127));
        params.put("money", PaymentSupport.moneyString(cents));
        params.put("timestamp", String.valueOf(Instant.now().getEpochSecond()));

        PrivateKey privateKey = merchantPrivateKey();
        try {
            params.put("sign", PaymentSupport.signParams(params, privateKey));
        } catch (GeneralSecurityException e) {
            throw new PaymentException("商户私钥签名失败，请检查后台配置", e);
        }
        params.put("sign_type", "RSA");

        String payUrl = gateway + "/api/pay/submit?" + PaymentSupport.formEncode(params);
        if (!PaymentSupport.isSafePayUrl(payUrl)) {
            throw new PaymentException("支付平台收银台地址格式不正确");
        }
        return new CreateResult(outTradeNo, payUrl, "", "");
    }

    public static QueryResult queryPayment(String outTradeNo, String tradeNo) throws PaymentException {
        String problem = queryConfigProblem();
        if (problem != null) {
            throw new PaymentException("支付查询尚未配置：" + problem);
        }
        String gateway = gatewayBase();
        String pid = PaymentSupport.trim(ConfigCore.Config.pay_pid);
        PrivateKey privateKey = merchantPrivateKey();
        PublicKey publicKey = platformPublicKey();

        Map<String, String> params = new LinkedHashMap<>();
        params.put("pid", pid);
        if (!PaymentSupport.isBlank(outTradeNo)) {
            params.put("out_trade_no", outTradeNo.trim());
        } else if (!PaymentSupport.isBlank(tradeNo)) {
            params.put("trade_no", tradeNo.trim());
        } else {
            throw new PaymentException("订单号为空");
        }
        params.put("timestamp", String.valueOf(Instant.now().getEpochSecond()));
        try {
            params.put("sign", PaymentSupport.signParams(params, privateKey));
        } catch (GeneralSecurityException e) {
            throw new PaymentException("商户私钥签名失败，请检查后台配置", e);
        }
        params.put("sign_type", "RSA");

        JsonObject response = postForm(gateway + "/api/pay/query", params);
        Map<String, String> data = PaymentSupport.toParamMap(response);
        Integer code = parseInt(data.get("code"));
        if (code == null) {
            throw new PaymentException("支付平台返回格式错误");
        }
        if (code != 0) {
            String message = "";
            if (!PaymentSupport.isBlank(data.get("sign"))) {
                verifyResponse(data, publicKey);
                message = firstNonBlank(data.get("msg"), data.get("message"));
            }
            throw new PaymentException("查询支付状态失败"
                    + (PaymentSupport.isBlank(message) ? "" : "：" + PaymentSupport.truncateUtf8(message, 120)));
        }

        verifyResponse(data, publicKey);
        String returnedPid = data.get("pid");
        if (!PaymentSupport.isBlank(returnedPid) && !pid.equals(returnedPid.trim())) {
            throw new PaymentException("支付平台返回的商户号不一致");
        }
        String returnedOutTradeNo = data.get("out_trade_no");
        if (!PaymentSupport.isBlank(returnedOutTradeNo) && !PaymentSupport.isBlank(outTradeNo)
                && !outTradeNo.trim().equals(returnedOutTradeNo.trim())) {
            throw new PaymentException("支付平台返回的订单号不一致");
        }
        Integer status = parseInt(data.get("status"));
        if (status == null || status < 0 || status > 4) {
            throw new PaymentException("支付平台返回的支付状态无效");
        }
        return new QueryResult(status, PaymentSupport.trim(data.get("trade_no")),
                PaymentSupport.trim(data.get("out_trade_no")), PaymentSupport.trim(data.get("type")),
                PaymentSupport.trim(data.get("money")));
    }

    /**
     * 异步通知/同步回跳参数验签。参数里可能包含平台新增字段，全部参与验签。
     */
    public static boolean verifyPlatformSignature(Map<String, String> params) throws PaymentException {
        PublicKey publicKey = platformPublicKey();
        try {
            return PaymentSupport.verifyParams(params, publicKey);
        } catch (GeneralSecurityException e) {
            throw new PaymentException("支付平台签名校验失败", e);
        }
    }

    private static String gatewayBase() throws PaymentException {
        String gateway = PaymentSupport.trim(ConfigCore.Config.pay_gateway);
        if (gateway.isEmpty()) throw new PaymentException("支付网关地址未配置");
        if (!PaymentSupport.isHttpUrl(gateway)) throw new PaymentException("支付网关地址格式错误");
        while (gateway.endsWith("/")) gateway = gateway.substring(0, gateway.length() - 1);
        return gateway;
    }

    private static PrivateKey merchantPrivateKey() throws PaymentException {
        try {
            return PaymentSupport.readPrivateKey(ConfigCore.Config.pay_private_key);
        } catch (Exception e) {
            log.warn("解析商户私钥失败: {}", PaymentSupport.truncateUtf8(e.getMessage(), 200));
            throw new PaymentException("商户私钥配置错误，请检查后台「高级预定系统设置」");
        }
    }

    private static PublicKey platformPublicKey() throws PaymentException {
        try {
            return PaymentSupport.readPublicKey(ConfigCore.Config.pay_public_key);
        } catch (Exception e) {
            log.warn("解析平台公钥失败: {}", PaymentSupport.truncateUtf8(e.getMessage(), 200));
            throw new PaymentException("平台公钥配置错误，请检查后台「高级预定系统设置」");
        }
    }

    private static void verifyResponse(Map<String, String> data, PublicKey publicKey) throws PaymentException {
        try {
            if (!PaymentSupport.verifyParams(data, publicKey)) {
                throw new PaymentException("支付平台返回签名校验失败");
            }
        } catch (GeneralSecurityException e) {
            throw new PaymentException("支付平台返回签名校验失败", e);
        }
    }

    private static JsonObject postForm(String url, Map<String, String> params) throws PaymentException {
        HttpRequest request;
        try {
            request = HttpRequest.newBuilder(URI.create(url))
                    .timeout(REQUEST_TIMEOUT)
                    .header("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8")
                    .header("Accept", "application/json")
                    .header("User-Agent", "glgw-book/1.0")
                    .POST(HttpRequest.BodyPublishers.ofString(PaymentSupport.formEncode(params),
                            StandardCharsets.UTF_8))
                    .build();
        } catch (IllegalArgumentException e) {
            throw new PaymentException("支付网关地址配置错误", e);
        }

        try {
            HttpResponse<String> response = HTTP.send(request,
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                throw new PaymentException("支付平台返回 HTTP " + response.statusCode());
            }
            String text = response.body();
            if (text == null || text.trim().isEmpty()) {
                throw new PaymentException("支付平台返回内容为空");
            }
            if (text.length() > 1_000_000) {
                throw new PaymentException("支付平台返回内容过大");
            }
            JsonElement element;
            try {
                element = JsonParser.parseString(text);
            } catch (JsonParseException e) {
                throw new PaymentException("支付平台返回格式错误", e);
            }
            if (element == null || !element.isJsonObject()) {
                throw new PaymentException("支付平台返回格式错误");
            }
            return element.getAsJsonObject();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new PaymentException("支付平台请求被中断", e);
        } catch (IOException e) {
            throw new PaymentException("支付平台连接失败，请稍后重试", e);
        }
    }

    private static Integer parseInt(String value) {
        if (PaymentSupport.isBlank(value)) return null;
        try {
            return Integer.parseInt(value.trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static String firstNonBlank(String... values) {
        if (values == null) return "";
        for (String value : values) {
            if (!PaymentSupport.isBlank(value)) return value.trim();
        }
        return "";
    }
}
