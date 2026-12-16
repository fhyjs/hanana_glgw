package org.eu.hanana.reimu.glgwbackend.handler;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import org.eu.hanana.reimu.glgwbackend.ConfigCore;
import org.eu.hanana.reimu.glgwbackend.pay.EzfpClient;
import org.eu.hanana.reimu.glgwbackend.pay.PaymentException;
import org.eu.hanana.reimu.glgwbackend.pay.PaymentSupport;
import org.eu.hanana.reimu.webui.core.database.IDatabase;
import org.reactivestreams.Publisher;
import reactor.core.publisher.Mono;
import reactor.netty.http.server.HttpServerRequest;
import reactor.netty.http.server.HttpServerResponse;

import java.sql.SQLException;
import java.util.Map;

/**
 * 易支付异步通知。
 *
 * <p>只认平台公钥验签通过的 TRADE_SUCCESS，金额必须与本地订单一致；重复通知幂等。
 * 成功时返回纯文本 success（不要加引号/JSON），否则平台会重试。</p>
 */
public class PayNotifyHandler extends PaymentHandlerSupport {
    private static final String TABLE = "glgw_pay_order";

    @Override
    protected String getPath() {
        return "/data/eshop/pay_notify";
    }

    @Override
    public Publisher<Void> process(HttpServerRequest request, HttpServerResponse response) {
        if (!"GET".equalsIgnoreCase(request.method().name())) {
            return sendText(response, "fail");
        }
        String result;
        try {
            result = handle(request);
        } catch (Exception e) {
            log.warn("处理支付异步通知异常", e);
            result = "fail";
        }
        return sendText(response, result);
    }

    private String handle(HttpServerRequest request) {
        Map<String, String> params;
        try {
            params = PaymentSupport.parseQuery(rawQuery(request));
        } catch (Exception e) {
            log.warn("支付通知参数编码错误");
            return "fail";
        }
        String signType = PaymentSupport.trim(params.get("sign_type"));
        if (!signType.isEmpty() && !"RSA".equalsIgnoreCase(signType)) {
            log.warn("支付通知 sign_type 不受支持: {}", PaymentSupport.truncateUtf8(signType, 32));
            return "fail";
        }
        if (EzfpClient.notifyConfigProblem() != null) {
            log.warn("支付通知验签配置不完整: {}", EzfpClient.notifyConfigProblem());
            return "fail";
        }
        boolean verified;
        try {
            verified = EzfpClient.verifyPlatformSignature(params);
        } catch (PaymentException e) {
            log.warn("支付通知验签失败: {}", PaymentSupport.truncateUtf8(e.getMessage(), 200));
            return "fail";
        }
        if (!verified) {
            log.warn("支付通知签名不正确");
            return "fail";
        }

        String pid = PaymentSupport.trim(params.get("pid"));
        String configuredPid = PaymentSupport.trim(ConfigCore.Config.pay_pid);
        if (!configuredPid.equals(pid)) {
            log.warn("支付通知商户号不一致");
            return "fail";
        }
        if (!"TRADE_SUCCESS".equals(PaymentSupport.trim(params.get("trade_status")))) {
            log.info("收到非 TRADE_SUCCESS 支付通知，忽略: {}", PaymentSupport.trim(params.get("trade_status")));
            return "fail";
        }

        String outTradeNo = PaymentSupport.trim(params.get("out_trade_no"));
        if (outTradeNo.isEmpty() || outTradeNo.length() > 64) {
            log.warn("支付通知订单号无效");
            return "fail";
        }
        long remoteAmount;
        try {
            remoteAmount = PaymentSupport.parseMoneyToCents(params.get("money"));
        } catch (Exception e) {
            log.warn("支付通知金额格式错误: {}", outTradeNo);
            return "fail";
        }

        String tradeNo = PaymentSupport.trim(params.get("trade_no"));
        String payType = PaymentSupport.trim(params.get("type"));
        try {
            IDatabase db = database();
            JsonArray rows = db.query("SELECT `amount_cents`, `status` FROM `" + TABLE
                    + "` WHERE `out_trade_no` = ?;", outTradeNo);
            if (rows.isEmpty()) {
                log.warn("支付通知对应订单不存在: {}", outTradeNo);
                return "fail";
            }
            JsonObject order = rows.get(0).getAsJsonObject();
            long localAmount = getLong(order, "amount_cents", -1);
            if (localAmount != remoteAmount) {
                log.warn("支付通知金额不一致: {} local={} remote={}",
                        outTradeNo, PaymentSupport.moneyString(localAmount), PaymentSupport.moneyString(remoteAmount));
                return "fail";
            }
            int status = getInt(order, "status", 0);
            if (status == 0 || status == 4) {
                db.query("UPDATE `" + TABLE + "` SET `status` = 1, "
                                + "`paid_at` = COALESCE(`paid_at`, ?), "
                                + "`trade_no` = COALESCE(NULLIF(`trade_no`, ''), NULLIF(?, '')), "
                                + "`pay_type` = COALESCE(NULLIF(`pay_type`, ''), NULLIF(?, '')), "
                                + "`last_error` = NULL "
                                + "WHERE `out_trade_no` = ? AND `status` IN (0, 4);",
                        System.currentTimeMillis(), tradeNo, payType, outTradeNo);
                log.info("支付成功: {} amount={}", outTradeNo, PaymentSupport.moneyString(remoteAmount));
            } else if (status == 1) {
                log.info("重复的支付成功通知，已忽略: {}", outTradeNo);
            } else {
                log.info("订单已是状态 {}，不再按成功通知改回已支付: {}", status, outTradeNo);
            }
            return "success";
        } catch (SQLException e) {
            log.warn("支付通知写入数据库失败: {}", outTradeNo, e);
            return "fail";
        } catch (Exception e) {
            log.warn("支付通知处理失败: {}", outTradeNo, e);
            return "fail";
        }
    }
}
