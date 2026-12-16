package org.eu.hanana.reimu.glgwbackend.handler;

import com.google.gson.JsonObject;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.eu.hanana.reimu.webui.core.Util;
import org.eu.hanana.reimu.webui.handler.AbstractEasyPathHandler;
import org.eu.hanana.reimu.webui.session.User;
import org.reactivestreams.Publisher;
import reactor.core.publisher.Mono;
import reactor.netty.http.server.HttpServerRequest;
import reactor.netty.http.server.HttpServerResponse;

import java.nio.charset.StandardCharsets;
import java.util.Base64;

/**
 * 生成注册用的数字图形验证码。
 *
 * <p>验证码只通过图片带给客户端，明文值写进当前会话的 user.data，
 * 请求 user_data.json 时由 webui 核心裁掉内部字段。</p>
 */
public class CaptchaHandler extends AbstractEasyPathHandler {
    private static final Logger log = LogManager.getLogger(CaptchaHandler.class);

    @Override
    protected String getPath() {
        return "/data/eshop/captcha.json";
    }

    @Override
    public Publisher<Void> process(HttpServerRequest request, HttpServerResponse response) {
        if (!"GET".equalsIgnoreCase(request.method().name())) {
            return sendJson(response, 200, error("请使用 GET 获取验证码"));
        }

        User user = webUi.getSessionManage().getUser(request);
        if (user == null || user.data == null) {
            // 会话令牌过期时让前端自动换一次令牌
            return sendJson(response, 401, error("会话不存在，请刷新页面后重试"));
        }

        String code = CaptchaSupport.newCode();
        String image;
        try {
            byte[] png = CaptchaImage.renderPng(code);
            image = "data:image/png;base64," + Base64.getEncoder().encodeToString(png);
        } catch (Throwable t) {
            log.warn("生成注册验证码图片失败", t);
            return sendJson(response, 200, error("验证码生成失败，请稍后重试"));
        }

        CaptchaSupport.issue(user, code);

        JsonObject result = new JsonObject();
        result.addProperty("status", "success");
        result.addProperty("image", image);
        result.addProperty("expires_in", CaptchaSupport.TTL_SECONDS);

        response.header("Cache-Control", "no-store, no-cache, must-revalidate");
        response.header("Pragma", "no-cache");
        response.header("Expires", "0");
        return sendJson(response, 200, result.toString());
    }

    private Mono<Void> sendJson(HttpServerResponse response, int status, String json) {
        return Util.autoContentType(response).status(status)
                .sendString(Mono.just(json), StandardCharsets.UTF_8)
                .then();
    }

    private String error(String message) {
        JsonObject result = new JsonObject();
        result.addProperty("status", "error");
        result.addProperty("msg", message);
        return result.toString();
    }
}
