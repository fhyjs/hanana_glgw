package org.eu.hanana.reimu.glgwbackend.handler;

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
 * 注册 hanana 终端账号。
 *
 * <p>/data/eshop/ 在 sessionFreeRules 里；这个接口按需求允许未登录注册，
 * 但权限固定为 1，客户端提交的 permission 字段一律忽略。</p>
 */
public class RegisterHandler extends AbstractEasyPathHandler {
    private static final Logger log = LogManager.getLogger(RegisterHandler.class);
    private static final int REGISTER_PERMISSION = 1;
    private static final int MAX_USERNAME_LENGTH = 255;
    private static final int MAX_PASSWORD_LENGTH = 255;

    @Override
    protected String getPath() {
        return "/data/eshop/register.json";
    }

    @Override
    public Publisher<Void> process(HttpServerRequest request, HttpServerResponse response) {
        if (!"POST".equalsIgnoreCase(request.method().name())) {
            return sendJson(response, error("请使用 POST 注册"));
        }
        return request.receive()
                .aggregate()
                .asString(StandardCharsets.UTF_8)
                .defaultIfEmpty("")
                .flatMap(body -> Mono.fromCallable(() -> register(body, request))
                        .subscribeOn(Schedulers.boundedElastic()))
                .flatMap(json -> sendJson(response, json));
    }

    private String register(String body, HttpServerRequest request) {
        if (body == null || body.trim().isEmpty()) return error("请求内容为空");

        JsonObject json;
        try {
            JsonElement parsed = JsonParser.parseString(body);
            if (!parsed.isJsonObject()) return error("请求格式错误");
            json = parsed.getAsJsonObject();
        } catch (Exception e) {
            return error("请求格式错误");
        }

        String username = stringField(json, "username");
        String password = stringField(json, "password");
        if (username == null) return error("用户名格式错误");
        username = username.trim();
        if (username.isEmpty()) return error("请输入用户名");
        if (username.length() > MAX_USERNAME_LENGTH) return error("用户名过长");
        if (password == null) return error("密码格式错误");
        if (password.isEmpty()) return error("请输入密码");
        if (password.length() > MAX_PASSWORD_LENGTH) return error("密码过长");

        String captcha = stringField(json, "captcha");
        if (captcha == null) return error("请输入验证码");
        captcha = captcha.trim();
        if (!captcha.matches("\\d{" + CaptchaSupport.CODE_LENGTH + "}")) return error("请输入 4 位数字验证码");
        User user = webUi.getSessionManage().getUser(request);
        String captchaError = CaptchaSupport.verifyAndConsume(user, captcha);
        if (captchaError != null) return error(captchaError);

        try {
            if (webUi.getDatabaseConfig() == null) return error("数据库未配置");
            IDatabase database = webUi.getDatabaseConfig().getDatabase();
            if (database == null) return error("数据库未配置");

            if (!database.query("SELECT `id` FROM `users` WHERE `name` = ? LIMIT 1;", username).isEmpty()) {
                return error("用户名已存在");
            }
            try {
                database.query("INSERT INTO `users` (`id`, `name`, `password`, `nickname`, `permission`) VALUES (?, ?, ?, ?, ?);",
                        null, username, password, username, REGISTER_PERMISSION);
            } catch (Exception insertError) {
                if (!database.query("SELECT `id` FROM `users` WHERE `name` = ? LIMIT 1;", username).isEmpty()) {
                    return error("用户名已存在");
                }
                throw insertError;
            }

            log.info("已注册 hanana 终端账户: {}（权限 {}）", username, REGISTER_PERMISSION);
            return success(username);
        } catch (Exception e) {
            log.warn("注册 hanana 终端账户失败: {}", username, e);
            return error("注册失败");
        }
    }

    private String stringField(JsonObject json, String name) {
        JsonElement value = json.get(name);
        if (value == null || value.isJsonNull() || !value.isJsonPrimitive()
                || !value.getAsJsonPrimitive().isString()) {
            return null;
        }
        return value.getAsString();
    }

    private Mono<Void> sendJson(HttpServerResponse response, String json) {
        return Util.autoContentType(response).status(200)
                .sendString(Mono.just(json), StandardCharsets.UTF_8)
                .then();
    }

    private String success(String username) {
        JsonObject data = new JsonObject();
        data.addProperty("username", username);
        data.addProperty("permission", REGISTER_PERMISSION);

        JsonObject result = new JsonObject();
        result.addProperty("status", "success");
        result.addProperty("msg", "注册成功");
        result.add("data", data);
        return result.toString();
    }

    private String error(String message) {
        JsonObject result = new JsonObject();
        result.addProperty("status", "error");
        result.addProperty("msg", message);
        return result.toString();
    }
}
