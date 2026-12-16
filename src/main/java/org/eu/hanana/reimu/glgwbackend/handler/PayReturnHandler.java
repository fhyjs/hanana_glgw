package org.eu.hanana.reimu.glgwbackend.handler;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import org.eu.hanana.reimu.glgwbackend.ConfigCore;
import org.eu.hanana.reimu.glgwbackend.pay.PaymentSupport;
import org.reactivestreams.Publisher;
import reactor.netty.http.server.HttpServerRequest;
import reactor.netty.http.server.HttpServerResponse;

import java.util.Map;

/**
 * 支付平台的同步回跳地址。
 *
 * <p>这里不授予任何支付状态，只负责把浏览器带到静态结果页；最终是否成功
 * 由结果页带登录态查询 pay_status，或由平台异步通知写入。</p>
 */
public class PayReturnHandler extends PaymentHandlerSupport {
    private static final String DEFAULT_RESULT_URL = "https://hanana2.link/glgw/pay_return.html";

    @Override
    protected String getPath() {
        return "/data/eshop/pay_return";
    }

    @Override
    public Publisher<Void> process(HttpServerRequest request, HttpServerResponse response) {
        if (!"GET".equalsIgnoreCase(request.method().name())) {
            return sendText(response, "Method Not Allowed");
        }
        String outTradeNo = "";
        try {
            Map<String, String> query = PaymentSupport.parseQuery(rawQuery(request));
            outTradeNo = PaymentSupport.trim(query.get("out_trade_no"));
            if (outTradeNo.length() > 64) outTradeNo = "";
        } catch (Exception e) {
            log.warn("同步回跳参数解析失败");
        }
        String target = buildTarget(outTradeNo);
        response.header("Cache-Control", "no-store");
        return response.addHeader("Location", target).status(302).send();
    }

    private String buildTarget(String outTradeNo) {
        String base = PaymentSupport.trim(ConfigCore.Config.pay_result_url);
        if (!PaymentSupport.isHttpUrl(base)) base = DEFAULT_RESULT_URL;
        if (outTradeNo.isEmpty()) return base;

        String sid = "";
        try {
            JsonArray rows = database().query(
                    "SELECT `shop_entry` FROM `glgw_pay_order` WHERE `out_trade_no` = ?;", outTradeNo);
            if (!rows.isEmpty()) {
                JsonObject order = rows.get(0).getAsJsonObject();
                sid = PaymentSupport.trim(getString(order, "shop_entry"));
            }
        } catch (Exception e) {
            log.warn("同步回跳查询订单店铺失败: {}", outTradeNo, e);
        }
        String target = PaymentSupport.appendQuery(base, "out_trade_no", outTradeNo);
        if (!sid.isEmpty()) target = PaymentSupport.appendQuery(target, "sid", sid);
        return target;
    }
}
