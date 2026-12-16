package org.eu.hanana.reimu.glgwbackend.handler;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.eu.hanana.reimu.glgwbackend.pay.EzfpClient;
import org.eu.hanana.reimu.glgwbackend.pay.PaymentException;
import org.eu.hanana.reimu.glgwbackend.pay.PaymentSupport;
import org.eu.hanana.reimu.webui.core.database.IDatabase;
import org.reactivestreams.Publisher;
import reactor.core.publisher.Mono;
import reactor.netty.http.server.HttpServerRequest;
import reactor.netty.http.server.HttpServerResponse;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.security.SecureRandom;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 创建易支付订单。金额/商品合法性全部由服务端根据数据库重新计算，
 * 不信任前端传来的价格；订单绑定当前登录的终端账户。
 */
public class PayCreateHandler extends PaymentHandlerSupport {
    private static final String TABLE = "glgw_pay_order";
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final char[] ALPHANUM =
            "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789".toCharArray();

    @Override
    protected String getPath() {
        return "/data/eshop/pay_create.json";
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
        return Mono.fromCallable(() -> createOrder(request, account))
                .flatMap(json -> sendJson(response, json));
    }

    private String createOrder(HttpServerRequest request, String account) {
        Map<String, String> query;
        try {
            query = PaymentSupport.parseQuery(rawQuery(request));
        } catch (Exception e) {
            return errorJson("请求参数错误", false);
        }
        String sid = PaymentSupport.trim(query.get("sid"));
        String listRaw = query.get("list");
        if (sid.isEmpty() || sid.length() > 255) {
            return errorJson("店铺参数错误", false);
        }
        if (listRaw == null || listRaw.trim().isEmpty()) {
            return errorJson("请先选择商品", false);
        }
        if (listRaw.length() > 10000) {
            return errorJson("商品数量过多", false);
        }

        String problem = EzfpClient.configProblem();
        if (problem != null) {
            return errorJson("支付功能尚未配置：" + problem + "，请在后台「高级预定系统设置」中填写", false);
        }

        List<Integer> ids;
        try {
            ids = parseItemIds(listRaw);
        } catch (IllegalArgumentException e) {
            return errorJson(e.getMessage(), false);
        }

        try {
            IDatabase db = database();
            JsonArray shopRows = db.query(
                    "SELECT `name`, `list_entry` FROM `glgw_shop_list` WHERE `entry` = ?;", sid);
            if (shopRows.isEmpty()) {
                return errorJson("店铺不存在，请刷新页面后重试", false);
            }
            JsonObject shop = shopRows.get(0).getAsJsonObject();
            String shopName = PaymentSupport.trim(getString(shop, "name"));
            String listEntry = PaymentSupport.trim(getString(shop, "list_entry"));
            if (listEntry.isEmpty()) {
                return errorJson("店铺未配置商品列表", false);
            }

            JsonArray itemRows = db.query(
                    "SELECT `id`, `name`, `price` FROM `glgw_item_list` WHERE `entry` = ?;", listEntry);
            Map<Integer, JsonObject> itemById = new HashMap<>();
            for (JsonElement element : itemRows) {
                JsonObject item = element.getAsJsonObject();
                int id = getInt(item, "id", -1);
                if (id > 0) itemById.put(id, item);
            }

            long totalCents = 0;
            int count = 0;
            for (Integer id : ids) {
                JsonObject item = itemById.get(id);
                if (item == null) {
                    return errorJson("商品不存在或已下架，请刷新页面后重试", false);
                }
                long cents;
                try {
                    cents = priceToCents(item.get("price"));
                } catch (IllegalArgumentException e) {
                    return errorJson(e.getMessage(), false);
                }
                try {
                    totalCents = Math.addExact(totalCents, cents);
                } catch (ArithmeticException e) {
                    return errorJson("订单金额过大", false);
                }
                count++;
            }
            if (totalCents <= 0) {
                return errorJson("订单金额为 0，无法发起支付", false);
            }

            String outTradeNo = newOutTradeNo();
            String itemList = ids.toString();
            db.query("INSERT INTO `" + TABLE + "` "
                            + "(`id`, `out_trade_no`, `terminal_account`, `shop_entry`, `item_list`, "
                            + "`amount_cents`, `status`, `created_at`) "
                            + "VALUES (NULL, ?, ?, ?, ?, ?, 0, ?);",
                    outTradeNo, account, sid, itemList, totalCents, System.currentTimeMillis());

            String orderName = (shopName.isEmpty() ? "商品预定" : shopName + " 预定")
                    + (count > 1 ? "（" + count + "项）" : "");
            EzfpClient.CreateResult pay;
            try {
                pay = EzfpClient.createPayment(outTradeNo, totalCents, orderName, resolveClientIp(request));
            } catch (PaymentException e) {
                String message = PaymentSupport.truncateUtf8(e.getMessage(), 300);
                updateLastError(db, outTradeNo, message);
                log.warn("创建支付订单失败: {} {}", outTradeNo, message);
                return errorJson(message, true);
            } catch (Exception e) {
                updateLastError(db, outTradeNo, "创建支付订单异常");
                log.warn("创建支付订单异常: {}", outTradeNo, e);
                return errorJson("创建支付订单失败，请稍后重试", true);
            }

            try {
                db.query("UPDATE `" + TABLE + "` SET `trade_no` = ?, `pay_type` = ?, `last_error` = NULL "
                                + "WHERE `out_trade_no` = ? AND `status` = 0;",
                        pay.tradeNo, pay.payType, outTradeNo);
            } catch (Exception e) {
                // 支付平台已经下单成功，不能因为本地辅助字段回写失败就把用户挡住。
                log.warn("回写支付平台订单信息失败: {}", outTradeNo, e);
            }

            JsonObject result = successObject();
            result.addProperty("out_trade_no", outTradeNo);
            result.addProperty("pay_url", pay.payUrl);
            result.addProperty("pay_type", pay.payType);
            result.addProperty("trade_no", pay.tradeNo);
            result.addProperty("amount_cents", totalCents);
            result.addProperty("money", PaymentSupport.moneyString(totalCents));
            return result.toString();
        } catch (SQLException e) {
            log.warn("创建支付订单时数据库失败", e);
            return errorJson("读取商品或保存订单失败，请稍后重试", true);
        } catch (Exception e) {
            log.warn("创建支付订单失败", e);
            return errorJson("创建支付订单失败，请稍后重试", true);
        }
    }

    private List<Integer> parseItemIds(String raw) {
        JsonElement parsed;
        try {
            parsed = JsonParser.parseString(raw);
        } catch (Exception e) {
            throw new IllegalArgumentException("商品列表格式错误");
        }
        if (parsed == null || !parsed.isJsonArray()) {
            throw new IllegalArgumentException("商品列表格式错误");
        }
        JsonArray array = parsed.getAsJsonArray();
        if (array.size() == 0) {
            throw new IllegalArgumentException("请先选择商品");
        }
        if (array.size() > 200) {
            throw new IllegalArgumentException("商品数量过多");
        }
        Set<Integer> ids = new LinkedHashSet<>();
        for (JsonElement element : array) {
            if (element == null || !element.isJsonPrimitive()) {
                throw new IllegalArgumentException("商品列表格式错误");
            }
            int id;
            try {
                id = Integer.parseInt(element.getAsString().trim());
            } catch (Exception e) {
                throw new IllegalArgumentException("商品列表格式错误");
            }
            if (id <= 0) {
                throw new IllegalArgumentException("商品列表格式错误");
            }
            ids.add(id);
        }
        if (ids.isEmpty()) {
            throw new IllegalArgumentException("请先选择商品");
        }
        return new ArrayList<>(ids);
    }

    private long priceToCents(JsonElement priceElement) {
        if (priceElement == null || priceElement.isJsonNull()) {
            throw new IllegalArgumentException("商品价格异常");
        }
        BigDecimal price;
        try {
            price = new BigDecimal(priceElement.getAsString().trim());
        } catch (Exception e) {
            throw new IllegalArgumentException("商品价格异常");
        }
        if (price.signum() < 0) {
            throw new IllegalArgumentException("商品价格异常");
        }
        try {
            return price.setScale(2, RoundingMode.HALF_UP).movePointRight(2).longValueExact();
        } catch (ArithmeticException e) {
            throw new IllegalArgumentException("商品价格异常");
        }
    }

    private String newOutTradeNo() {
        StringBuilder sb = new StringBuilder("GLGW");
        sb.append(LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMddHHmmss")));
        for (int i = 0; i < 12; i++) {
            sb.append(ALPHANUM[RANDOM.nextInt(ALPHANUM.length)]);
        }
        return sb.toString();
    }

    private void updateLastError(IDatabase db, String outTradeNo, String message) {
        try {
            db.query("UPDATE `" + TABLE + "` SET `last_error` = ? WHERE `out_trade_no` = ?;",
                    PaymentSupport.truncateUtf8(message, 500), outTradeNo);
        } catch (Exception e) {
            log.warn("保存支付失败原因失败: {}", outTradeNo, e);
        }
    }
}
