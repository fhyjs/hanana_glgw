package org.eu.hanana.reimu.glgwbackend.handler;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ThreadLocalRandom;
import java.util.zip.CRC32;
import java.util.zip.Deflater;

/**
 * 纯 Java 的数字验证码图片生成器。
 *
 * <p>不依赖 java.desktop / AWT / 系统字体库，避免生产 JRE 缺少 libharfbuzz 等本机库时
 * 验证码接口直接报 UnsatisfiedLinkError。数字用 5x7 点阵放大后画成 PNG。</p>
 */
final class CaptchaImage {
    private static final int WIDTH = 140;
    private static final int HEIGHT = 44;
    private static final int SCALE = 4;

    private static final String[][] DIGITS = {
            {"01110", "10001", "10011", "10101", "11001", "10001", "01110"},
            {"00100", "01100", "00100", "00100", "00100", "00100", "01110"},
            {"01110", "10001", "00001", "00010", "00100", "01000", "11111"},
            {"11110", "00001", "00001", "01110", "00001", "00001", "11110"},
            {"00010", "00110", "01010", "10010", "11111", "00010", "00010"},
            {"11111", "10000", "10000", "11110", "00001", "00001", "11110"},
            {"01110", "10000", "10000", "11110", "10001", "10001", "01110"},
            {"11111", "00001", "00010", "00100", "01000", "01000", "01000"},
            {"01110", "10001", "10001", "01110", "10001", "10001", "01110"},
            {"01110", "10001", "10001", "01111", "00001", "00001", "01110"}
    };

    private static final byte[] PNG_SIGNATURE = {
            (byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A
    };

    private CaptchaImage() {
    }

    static byte[] renderPng(String code) {
        ThreadLocalRandom random = ThreadLocalRandom.current();
        int[] pixels = new int[WIDTH * HEIGHT];
        int background = 0xF6F8FB;
        for (int i = 0; i < pixels.length; i++) pixels[i] = background;

        // 先画浅色干扰线，再把数字画在上面，保证数字仍然可读
        for (int i = 0; i < 3; i++) {
            int color = randomColor(random, 150, 220);
            drawLine(pixels,
                    random.nextInt(WIDTH / 3), random.nextInt(HEIGHT),
                    WIDTH - 1 - random.nextInt(WIDTH / 3), random.nextInt(HEIGHT), color);
        }

        for (int i = 0; i < code.length() && i < 4; i++) {
            char ch = code.charAt(i);
            if (ch < '0' || ch > '9') continue;
            String[] glyph = DIGITS[ch - '0'];
            int color = randomColor(random, 20, 90);
            int x0 = 8 + i * 32 + random.nextInt(5) - 2;
            int y0 = 8 + random.nextInt(5) - 2;
            for (int row = 0; row < glyph.length; row++) {
                for (int col = 0; col < glyph[row].length(); col++) {
                    if (glyph[row].charAt(col) != '1') continue;
                    fillBlock(pixels, x0 + col * SCALE, y0 + row * SCALE, SCALE, color);
                }
            }
        }

        // 撒少量噪点
        for (int i = 0; i < 24; i++) {
            int x = random.nextInt(WIDTH);
            int y = random.nextInt(HEIGHT);
            pixels[y * WIDTH + x] = randomColor(random, 120, 190);
        }

        return encodePng(pixels);
    }

    private static int randomColor(ThreadLocalRandom random, int min, int max) {
        int bound = max - min + 1;
        int r = min + random.nextInt(bound);
        int g = min + random.nextInt(bound);
        int b = min + random.nextInt(bound);
        return (r << 16) | (g << 8) | b;
    }

    private static void fillBlock(int[] pixels, int x0, int y0, int size, int color) {
        for (int y = y0; y < y0 + size; y++) {
            for (int x = x0; x < x0 + size; x++) {
                setPixel(pixels, x, y, color);
            }
        }
    }

    private static void setPixel(int[] pixels, int x, int y, int color) {
        if (x < 0 || x >= WIDTH || y < 0 || y >= HEIGHT) return;
        pixels[y * WIDTH + x] = color;
    }

    private static void drawLine(int[] pixels, int x0, int y0, int x1, int y1, int color) {
        int dx = Math.abs(x1 - x0);
        int dy = Math.abs(y1 - y0);
        int sx = x0 < x1 ? 1 : -1;
        int sy = y0 < y1 ? 1 : -1;
        int err = dx - dy;
        while (true) {
            setPixel(pixels, x0, y0, color);
            if (x0 == x1 && y0 == y1) break;
            int e2 = 2 * err;
            if (e2 > -dy) {
                err -= dy;
                x0 += sx;
            }
            if (e2 < dx) {
                err += dx;
                y0 += sy;
            }
        }
    }

    private static byte[] encodePng(int[] pixels) {
        ByteArrayOutputStream raw = new ByteArrayOutputStream((WIDTH * 3 + 1) * HEIGHT);
        for (int y = 0; y < HEIGHT; y++) {
            raw.write(0); // filter type: none
            for (int x = 0; x < WIDTH; x++) {
                int color = pixels[y * WIDTH + x];
                raw.write((color >> 16) & 0xFF);
                raw.write((color >> 8) & 0xFF);
                raw.write(color & 0xFF);
            }
        }

        ByteArrayOutputStream png = new ByteArrayOutputStream();
        png.write(PNG_SIGNATURE, 0, PNG_SIGNATURE.length);
        writeChunk(png, "IHDR", ihdr());
        writeChunk(png, "IDAT", deflate(raw.toByteArray()));
        writeChunk(png, "IEND", new byte[0]);
        return png.toByteArray();
    }

    private static byte[] ihdr() {
        ByteArrayOutputStream out = new ByteArrayOutputStream(13);
        writeInt(out, WIDTH);
        writeInt(out, HEIGHT);
        out.write(8); // bit depth
        out.write(2); // color type: RGB
        out.write(0); // compression
        out.write(0); // filter
        out.write(0); // interlace
        return out.toByteArray();
    }

    private static byte[] deflate(byte[] data) {
        Deflater deflater = new Deflater(Deflater.DEFAULT_COMPRESSION);
        try {
            deflater.setInput(data);
            deflater.finish();
            ByteArrayOutputStream out = new ByteArrayOutputStream(data.length / 4);
            byte[] buffer = new byte[1024];
            while (!deflater.finished()) {
                int n = deflater.deflate(buffer);
                if (n > 0) out.write(buffer, 0, n);
            }
            return out.toByteArray();
        } finally {
            deflater.end();
        }
    }

    private static void writeChunk(ByteArrayOutputStream out, String type, byte[] data) {
        byte[] typeBytes = type.getBytes(StandardCharsets.ISO_8859_1);
        writeInt(out, data.length);
        out.write(typeBytes, 0, typeBytes.length);
        out.write(data, 0, data.length);

        CRC32 crc = new CRC32();
        crc.update(typeBytes);
        crc.update(data);
        writeInt(out, (int) crc.getValue());
    }

    private static void writeInt(ByteArrayOutputStream out, int value) {
        out.write((value >>> 24) & 0xFF);
        out.write((value >>> 16) & 0xFF);
        out.write((value >>> 8) & 0xFF);
        out.write(value & 0xFF);
    }
}
