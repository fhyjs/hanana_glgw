package org.eu.hanana.reimu.glgwbackend.handler;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import org.eu.hanana.reimu.webui.session.User;

import java.security.SecureRandom;
import java.util.Locale;

/**
 * 注册图形验证码。
 *
 * <p>验证码放在 webui 会话的 {@code User.data} 里，跟着当前 session 走，不需要额外的全局 map。
 * 字段使用 {@code _glgw_} 前缀，由 webui 核心在给客户端序列化 user_data 时统一裁掉内部字段。</p>
 */
final class CaptchaSupport {
    static final String DATA_KEY = "_glgw_captcha";
    static final int CODE_LENGTH = 4;
    static final int TTL_SECONDS = 5 * 60;

    private static final SecureRandom RANDOM = new SecureRandom();

    private CaptchaSupport() {
    }

    static String newCode() {
        int max = 1;
        for (int i = 0; i < CODE_LENGTH; i++) max *= 10;
        return String.format(Locale.ROOT, "%0" + CODE_LENGTH + "d", RANDOM.nextInt(max));
    }

    static void issue(User user, String code) {
        JsonObject captcha = new JsonObject();
        captcha.addProperty("code", code);
        captcha.addProperty("expire_at", System.currentTimeMillis() + TTL_SECONDS * 1000L);
        synchronized (user.data) {
            user.data.add(DATA_KEY, captcha);
            user.markDirty();
        }
    }

    /**
     * 校验并立即作废（无论对错）。
     *
     * @return {@code null} 表示通过，否则返回给用户看的错误提示
     */
    static String verifyAndConsume(User user, String submitted) {
        if (user == null || user.data == null) return "会话不存在，请刷新页面后重试";

        JsonElement stored;
        synchronized (user.data) {
            stored = user.data.remove(DATA_KEY);
            if (stored == null) return "请先获取验证码";
            user.markDirty();
        }
        if (stored == null || !stored.isJsonObject()) return "验证码已失效，请点击图片刷新";

        JsonObject captcha = stored.getAsJsonObject();
        String code;
        long expireAt;
        JsonElement codeEl = captcha.get("code");
        JsonElement expireEl = captcha.get("expire_at");
        if (codeEl == null || expireEl == null || !codeEl.isJsonPrimitive() || !expireEl.isJsonPrimitive()) {
            return "验证码已失效，请点击图片刷新";
        }
        try {
            code = codeEl.getAsString();
            expireAt = expireEl.getAsLong();
        } catch (Exception e) {
            return "验证码已失效，请点击图片刷新";
        }

        if (System.currentTimeMillis() > expireAt) return "验证码已过期，请点击图片刷新";
        if (submitted == null || !code.equals(submitted.trim())) return "验证码错误";
        return null;
    }
}
