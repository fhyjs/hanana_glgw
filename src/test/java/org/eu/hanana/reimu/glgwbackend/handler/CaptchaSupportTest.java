package org.eu.hanana.reimu.glgwbackend.handler;

import org.eu.hanana.reimu.webui.session.User;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CaptchaSupportTest {
    @Test
    void codeIsFourDigits() {
        assertTrue(CaptchaSupport.newCode().matches("\\d{4}"));
    }

    @Test
    void wrongCodeIsRejectedAndConsumed() {
        User user = new User();
        CaptchaSupport.issue(user, "1234");

        assertEquals("验证码错误", CaptchaSupport.verifyAndConsume(user, "0000"));
        assertEquals("请先获取验证码", CaptchaSupport.verifyAndConsume(user, "1234"));
    }

    @Test
    void correctCodeIsAcceptedOnce() {
        User user = new User();
        CaptchaSupport.issue(user, "1234");

        assertNull(CaptchaSupport.verifyAndConsume(user, "1234"));
        assertEquals("请先获取验证码", CaptchaSupport.verifyAndConsume(user, "1234"));
    }

    @Test
    void expiredCodeIsRejected() {
        User user = new User();
        CaptchaSupport.issue(user, "1234");
        user.data.getAsJsonObject(CaptchaSupport.DATA_KEY).addProperty("expire_at", 0L);

        assertEquals("验证码已过期，请点击图片刷新", CaptchaSupport.verifyAndConsume(user, "1234"));
    }

    @Test
    void captchaPngHasValidStructure() {
        byte[] png = CaptchaImage.renderPng("1234");

        assertTrue(png.length > 200);
        assertEquals((byte) 0x89, png[0]);
        assertEquals((byte) 'P', png[1]);
        assertEquals((byte) 'N', png[2]);
        assertEquals((byte) 'G', png[3]);
        String text = new String(png, StandardCharsets.ISO_8859_1);
        assertTrue(text.contains("IHDR"));
        assertTrue(text.contains("IDAT"));
        assertTrue(text.contains("IEND"));
    }
}
