package org.eu.hanana.reimu.glgwbackend.handler;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.eu.hanana.reimu.app.mod.webui.Util;
import org.eu.hanana.reimu.webui.core.database.IDatabase;
import org.eu.hanana.reimu.webui.handler.AbstractEasyPathHandler;
import org.eu.hanana.reimu.webui.session.User;
import reactor.core.publisher.Mono;
import reactor.netty.http.server.HttpServerRequest;
import reactor.netty.http.server.HttpServerResponse;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;

/**
 * 支付 handler 的公共小工具。
 *
 * <p>/data/eshop/* 是 session-free 的，支付接口必须自己从会话里取已登录账户，
 * 绝不接受前端传 username / account。</p>
 */
abstract class PaymentHandlerSupport extends AbstractEasyPathHandler {
    protected static final Logger log = LogManager.getLogger(PaymentHandlerSupport.class);

    protected String terminalAccount(HttpServerRequest request) {
        try {
            User user = webUi.getSessionManage().getUser(request);
            if (user == null || user.data == null) return null;
            JsonElement name = user.data.get("username");
            if (name == null || name.isJsonNull()) return null;
            String account = name.getAsString();
            if (account == null || account.isEmpty()) return null;
            return account;
        } catch (Exception e) {
            log.warn("读取支付会话用户失败", e);
            return null;
        }
    }

    protected IDatabase database() {
        return webUi.getDatabaseConfig().getDatabase();
    }

    protected String rawQuery(HttpServerRequest request) {
        String uri = request.uri();
        if (uri == null) return "";
        int queryIndex = uri.indexOf('?');
        if (queryIndex < 0) return "";
        String query = uri.substring(queryIndex + 1);
        int hashIndex = query.indexOf('#');
        if (hashIndex >= 0) query = query.substring(0, hashIndex);
        return query;
    }

    protected String resolveClientIp(HttpServerRequest request) {
        try {
            String forwarded = request.requestHeaders().get("X-Forwarded-For");
            String ip = firstHeaderIp(forwarded);
            if (ip != null) return ip;
            ip = firstHeaderIp(request.requestHeaders().get("X-Real-IP"));
            if (ip != null) return ip;
            InetSocketAddress address = request.remoteAddress();
            if (address != null && address.getAddress() != null) {
                return address.getAddress().getHostAddress();
            }
        } catch (Exception e) {
            log.debug("解析客户端 IP 失败", e);
        }
        return "0.0.0.0";
    }

    private static String firstHeaderIp(String header) {
        if (header == null) return null;
        String value = header;
        int comma = value.indexOf(',');
        if (comma >= 0) value = value.substring(0, comma);
        value = value.trim();
        if (value.startsWith("[")) {
            int end = value.indexOf(']');
            if (end > 0) value = value.substring(1, end);
        } else if (value.indexOf(':') > 0 && value.indexOf(':') == value.lastIndexOf(':')
                && value.indexOf('.') >= 0) {
            // IPv4:port
            value = value.substring(0, value.indexOf(':'));
        }
        if (value.length() < 3 || value.length() > 45) return null;
        boolean separator = false;
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (!(Character.digit(c, 16) >= 0 || c == ':' || c == '.')) return null;
            if (c == ':' || c == '.') separator = true;
        }
        return separator ? value : null;
    }

    protected Mono<Void> sendJson(HttpServerResponse response, JsonObject json) {
        return sendJson(response, json == null ? "{}" : json.toString());
    }

    protected Mono<Void> sendJson(HttpServerResponse response, String json) {
        response.header("Cache-Control", "no-store");
        return Util.autoContentType(response).status(200)
                .sendString(Mono.just(json == null ? "{}" : json), StandardCharsets.UTF_8)
                .then();
    }

    protected Mono<Void> sendText(HttpServerResponse response, String text) {
        response.header("Content-Type", "text/plain; charset=utf-8");
        response.header("Cache-Control", "no-store");
        return response.status(200)
                .sendString(Mono.just(text == null ? "" : text), StandardCharsets.UTF_8)
                .then();
    }

    protected String errorJson(String message) {
        return errorObject(message, false, false).toString();
    }

    protected String errorJson(String message, boolean retryable) {
        return errorObject(message, retryable, false).toString();
    }

    protected String errorJson(String message, boolean retryable, boolean needLogin) {
        return errorObject(message, retryable, needLogin).toString();
    }

    protected JsonObject errorObject(String message, boolean retryable, boolean needLogin) {
        JsonObject result = new JsonObject();
        result.addProperty("code", 1);
        result.addProperty("message", message == null ? "请求失败" : message);
        result.addProperty("retryable", retryable);
        if (needLogin) result.addProperty("need_login", true);
        return result;
    }

    protected JsonObject successObject() {
        JsonObject result = new JsonObject();
        result.addProperty("code", 0);
        return result;
    }

    protected static String getString(JsonObject row, String key) {
        if (row == null) return "";
        JsonElement value = row.get(key);
        if (value == null || value.isJsonNull()) return "";
        try {
            return value.getAsString();
        } catch (Exception e) {
            return value.toString();
        }
    }

    protected static int getInt(JsonObject row, String key, int defaultValue) {
        try {
            String value = getString(row, key);
            return value.isEmpty() ? defaultValue : Integer.parseInt(value.trim());
        } catch (Exception e) {
            return defaultValue;
        }
    }

    protected static long getLong(JsonObject row, String key, long defaultValue) {
        try {
            String value = getString(row, key);
            return value.isEmpty() ? defaultValue : Long.parseLong(value.trim());
        } catch (Exception e) {
            return defaultValue;
        }
    }
}
