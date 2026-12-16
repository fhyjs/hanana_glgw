package org.eu.hanana.reimu.glgwbackend.handler;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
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
import java.util.concurrent.ConcurrentHashMap;

/**
 * 查询当前登录账户自己的订单状态。
 *
 * <p>本地数据库是权威状态：平台异步通知负责实时入账；本接口只在登录用户
 * 主动刷新结果页时向平台做一次兜底查询（每个订单号 3 秒最多一次）。
 * 所有状态迁移都带 WHERE 条件，不会把已退款/已冻结订单随便改回已支付。</p>
 */
public class PayStatusHandler extends PaymentHandlerSupport {
    private static final String TABLE = "glgw_pay_order";
    private static final long QUERY_INTERVAL_MS = 3000L;
    private static final ConcurrentHashMap<String, Long> LAST_QUERY = new ConcurrentHashMap<>();

    @Override
    protected String getPath() {
        return "/data/eshop/pay_status.json";
    }

    @Override
    public Publisher<Void> process(HttpServerRequest request, HttpServerResponse response) {
        if (!"GET".equalsIgnoreCase(request.method().name())) {
            return sendJson(response, errorJson("请求方式错误"));
        }
        String account = terminalAccount(request);
        if (account == null) {
            return sendJson(response, errorJson("未登录", false, true));
        }
        return Mono.fromCallable(() -> readStatus(request, account))
                .flatMap(json -> sendJson(response, json));
    }

    private String readStatus(HttpServerRequest request, String account) {
        String outTradeNo;
        try {
            Map<String, String> query = PaymentSupport.parseQuery(rawQuery(request));
            outTradeNo = PaymentSupport.trim(query.get("out_trade_no"));
        } catch (Exception e) {
            return errorJson("请求参数错误", false);
        }
        if (outTradeNo.isEmpty() || outTradeNo.length() > 64) {
            return errorJson("订单号为空", false);
        }

        try {
            IDatabase db = database();
            JsonArray rows = findOrder(db, outTradeNo, account);
            if (rows.isEmpty()) {
                return errorJson("未找到订单", false);
            }
            JsonObject order = rows.get(0).getAsJsonObject();
            int localStatus = getInt(order, "status", 0);

            // 状态 2（已退款）是终态，不再向平台查询；其余状态在页面刷新时兜底查一次。
            if (localStatus != 2
                    && EzfpClient.queryConfigProblem() == null
                    && shouldQueryGateway(outTradeNo)) {
                queryAndApply(db, order, outTradeNo);
            }

            rows = findOrder(db, outTradeNo, account);
            if (rows.isEmpty()) {
                return errorJson("未找到订单", false);
            }
            order = rows.get(0).getAsJsonObject();
            int status = getInt(order, "status", 0);
            long amount = getLong(order, "amount_cents", 0);

            JsonObject result = successObject();
            result.addProperty("out_trade_no", outTradeNo);
            result.addProperty("status", status);
            result.addProperty("status_text", PaymentSupport.statusText(status));
            result.addProperty("money", PaymentSupport.moneyString(amount));
            result.addProperty("trade_no", getString(order, "trade_no"));
            result.addProperty("pay_type", getString(order, "pay_type"));
            long paidAt = getLong(order, "paid_at", 0);
            if (paidAt > 0) result.addProperty("paid_at", paidAt);
            return result.toString();
        } catch (SQLException e) {
            log.warn("查询支付订单数据库失败: {}", outTradeNo, e);
            return errorJson("读取订单失败，请稍后重试", true);
        } catch (Exception e) {
            log.warn("查询支付订单失败: {}", outTradeNo, e);
            return errorJson("读取订单失败，请稍后重试", true);
        }
    }

    private JsonArray findOrder(IDatabase db, String outTradeNo, String account) throws SQLException {
        return db.query("SELECT `status`, `amount_cents`, `trade_no`, `pay_type`, `paid_at` "
                        + "FROM `" + TABLE + "` WHERE `out_trade_no` = ? AND `terminal_account` = ?;",
                outTradeNo, account);
    }

    private void queryAndApply(IDatabase db, JsonObject order, String outTradeNo) {
        String localTradeNo = getString(order, "trade_no");
        long localAmount = getLong(order, "amount_cents", 0);
        try {
            EzfpClient.QueryResult result = EzfpClient.queryPayment(outTradeNo, localTradeNo);
            if (result.status < 0 || result.status > 4) {
                log.warn("支付平台查询返回无效状态: {} {}", outTradeNo, result.status);
                return;
            }
            if (PaymentSupport.isBlank(result.money)) {
                log.warn("支付平台查询结果缺少金额，跳过状态更新: {}", outTradeNo);
                return;
            }
            long remoteAmount;
            try {
                remoteAmount = PaymentSupport.parseMoneyToCents(result.money);
            } catch (Exception e) {
                log.warn("支付平台查询金额格式错误: {} {}", outTradeNo, result.money);
                return;
            }
            if (remoteAmount != localAmount) {
                log.warn("支付平台查询金额与本地订单不一致: {} local={} remote={}",
                        outTradeNo, PaymentSupport.moneyString(localAmount), result.money);
                return;
            }
            applyRemoteStatus(db, outTradeNo, result.status, result.tradeNo, result.type);
        } catch (PaymentException e) {
            log.warn("查询支付平台状态失败: {} {}", outTradeNo, PaymentSupport.truncateUtf8(e.getMessage(), 200));
        } catch (Exception e) {
            log.warn("查询支付平台状态异常: {}", outTradeNo, e);
        }
    }

    private void applyRemoteStatus(IDatabase db, String outTradeNo, int remoteStatus,
                                   String tradeNo, String payType) throws SQLException {
        if (remoteStatus == 0) return;
        long now = System.currentTimeMillis();
        switch (remoteStatus) {
            case 1:
                db.query("UPDATE `" + TABLE + "` SET `status` = 1, "
                                + "`paid_at` = COALESCE(`paid_at`, ?), "
                                + "`trade_no` = COALESCE(NULLIF(`trade_no`, ''), NULLIF(?, '')), "
                                + "`pay_type` = COALESCE(NULLIF(`pay_type`, ''), NULLIF(?, '')), "
                                + "`last_error` = NULL "
                                + "WHERE `out_trade_no` = ? AND `status` IN (0, 3, 4);",
                        now, tradeNo, payType, outTradeNo);
                break;
            case 2:
                db.query("UPDATE `" + TABLE + "` SET `status` = 2, "
                                + "`trade_no` = COALESCE(NULLIF(`trade_no`, ''), NULLIF(?, '')), "
                                + "`pay_type` = COALESCE(NULLIF(`pay_type`, ''), NULLIF(?, '')), "
                                + "`last_error` = NULL "
                                + "WHERE `out_trade_no` = ? AND `status` IN (0, 1, 3, 4);",
                        tradeNo, payType, outTradeNo);
                break;
            case 3:
                db.query("UPDATE `" + TABLE + "` SET `status` = 3, "
                                + "`trade_no` = COALESCE(NULLIF(`trade_no`, ''), NULLIF(?, '')), "
                                + "`pay_type` = COALESCE(NULLIF(`pay_type`, ''), NULLIF(?, '')), "
                                + "`last_error` = NULL "
                                + "WHERE `out_trade_no` = ? AND `status` IN (0, 1, 4);",
                        tradeNo, payType, outTradeNo);
                break;
            case 4:
                db.query("UPDATE `" + TABLE + "` SET `status` = 4, "
                                + "`trade_no` = COALESCE(NULLIF(`trade_no`, ''), NULLIF(?, '')), "
                                + "`pay_type` = COALESCE(NULLIF(`pay_type`, ''), NULLIF(?, '')), "
                                + "`last_error` = NULL "
                                + "WHERE `out_trade_no` = ? AND `status` IN (0, 3);",
                        tradeNo, payType, outTradeNo);
                break;
            default:
                break;
        }
    }

    private static boolean shouldQueryGateway(String outTradeNo) {
        long now = System.currentTimeMillis();
        Long last = LAST_QUERY.get(outTradeNo);
        if (last != null && now - last < QUERY_INTERVAL_MS) {
            return false;
        }
        LAST_QUERY.put(outTradeNo, now);
        if (LAST_QUERY.size() > 20000) {
            LAST_QUERY.entrySet().removeIf(entry -> now - entry.getValue() > 600_000L);
        }
        return true;
    }
}
