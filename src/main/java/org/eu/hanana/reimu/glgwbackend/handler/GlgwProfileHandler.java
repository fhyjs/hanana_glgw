package org.eu.hanana.reimu.glgwbackend.handler;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.eu.hanana.reimu.app.mod.webui.Util;
import org.eu.hanana.reimu.webui.core.database.IDatabase;
import org.eu.hanana.reimu.webui.handler.AbstractEasyPathHandler;
import org.eu.hanana.reimu.webui.session.User;
import org.reactivestreams.Publisher;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;
import reactor.netty.http.server.HttpServerRequest;
import reactor.netty.http.server.HttpServerResponse;

import java.nio.charset.StandardCharsets;

/**
 * 当前已登录终端账户自己的 glgw 昵称。
 *
 * <p>/data/eshop/ 在 sessionFreeRules 里，所以这里必须自己校验会话用户，
 * 并且只使用服务端会话里的 username 作为账户标识，绝不接受客户端传来的账户字段。</p>
 */
public class GlgwProfileHandler extends AbstractEasyPathHandler {
    private static final Logger log = LogManager.getLogger(GlgwProfileHandler.class);
    private static final String TABLE = "glgw_user_profile";
    private static final int MAX_NICKNAME_LENGTH = 500;

    @Override
    protected String getPath() {
        return "/data/eshop/profile.json";
    }

    @Override
    public Publisher<Void> process(HttpServerRequest request, HttpServerResponse response) {
        String account = getTerminalAccount(request);
        if (account == null) {
            return sendJson(response, error("未登录"));
        }

        if ("POST".equalsIgnoreCase(request.method().name())) {
            return request.receive()
                    .aggregate()
                    .asString(StandardCharsets.UTF_8)
                    .defaultIfEmpty("")
                    .flatMap(body -> Mono.fromCallable(() -> saveProfile(account, body))
                            .subscribeOn(Schedulers.boundedElastic()))
                    .flatMap(json -> sendJson(response, json));
        }

        return Mono.fromCallable(() -> loadProfile(account))
                .subscribeOn(Schedulers.boundedElastic())
                .flatMap(json -> sendJson(response, json));
    }

    /**
     * 只认当前会话里的终端账户。未登录、会话用户没有 username 时返回 null。
     */
    private String getTerminalAccount(HttpServerRequest request) {
        try {
            User user = webUi.getSessionManage().getUser(request);
            if (user == null || user.data == null) return null;
            JsonElement name = user.data.get("username");
            if (name == null || name.isJsonNull()) return null;
            String account = name.getAsString();
            if (account == null || account.isEmpty()) return null;
            return account;
        } catch (Exception e) {
            log.warn("读取 glgw 会话用户失败", e);
            return null;
        }
    }

    private String loadProfile(String account) {
        try {
            IDatabase db = webUi.getDatabaseConfig().getDatabase();
            JsonArray rows = db.query(
                    "SELECT `glgw_username` FROM `" + TABLE + "` WHERE `terminal_account` = ?;", account);
            String nickname = "";
            if (!rows.isEmpty()) {
                JsonElement value = rows.get(0).getAsJsonObject().get("glgw_username");
                if (value != null && !value.isJsonNull()) {
                    nickname = value.getAsString();
                }
            }
            return success(nickname);
        } catch (Exception e) {
            log.warn("读取 glgw 昵称失败: {}", account, e);
            return error("读取昵称失败");
        }
    }

    private String saveProfile(String account, String body) {
        try {
            if (body == null || body.trim().isEmpty()) {
                return error("请求内容为空");
            }

            JsonElement parsed;
            try {
                parsed = JsonParser.parseString(body);
            } catch (Exception e) {
                return error("请求格式错误");
            }
            if (!parsed.isJsonObject()) {
                return error("请求格式错误");
            }

            JsonElement value = parsed.getAsJsonObject().get("glgw_username");
            if (value == null || value.isJsonNull() || !value.isJsonPrimitive()
                    || !value.getAsJsonPrimitive().isString()) {
                return error("昵称为空");
            }
            String nickname = value.getAsString().trim();
            if (nickname.isEmpty()) {
                return error("昵称为空");
            }
            if (nickname.codePointCount(0, nickname.length()) > MAX_NICKNAME_LENGTH) {
                return error("昵称过长");
            }

            IDatabase db = webUi.getDatabaseConfig().getDatabase();
            JsonArray rows = db.query(
                    "SELECT `id` FROM `" + TABLE + "` WHERE `terminal_account` = ?;", account);
            if (!rows.isEmpty()) {
                db.query("UPDATE `" + TABLE + "` SET `glgw_username` = ? WHERE `terminal_account` = ?;",
                        nickname, account);
            } else {
                try {
                    db.query("INSERT INTO `" + TABLE + "` (`id`, `terminal_account`, `glgw_username`) VALUES (NULL, ?, ?);",
                            account, nickname);
                } catch (Exception insertError) {
                    // 并发请求可能同时插入同一个账户；唯一键冲突后回到更新即可。
                    // 数据库层可能把唯一键异常包成 RuntimeException，这里统一兜底。
                    db.query("UPDATE `" + TABLE + "` SET `glgw_username` = ? WHERE `terminal_account` = ?;",
                            nickname, account);
                }
            }
            return success(nickname);
        } catch (Exception e) {
            log.warn("保存 glgw 昵称失败: {}", account, e);
            return error("保存昵称失败");
        }
    }

    private Mono<Void> sendJson(HttpServerResponse response, String json) {
        return Util.autoContentType(response).status(200)
                .sendString(Mono.just(json), StandardCharsets.UTF_8)
                .then();
    }

    private String success(String nickname) {
        JsonObject result = new JsonObject();
        result.addProperty("status", "success");
        result.addProperty("glgw_username", nickname == null ? "" : nickname);
        return result.toString();
    }

    private String error(String message) {
        JsonObject result = new JsonObject();
        result.addProperty("status", "error");
        result.addProperty("msg", message);
        return result.toString();
    }
}
