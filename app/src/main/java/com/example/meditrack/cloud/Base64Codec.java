package com.example.meditrack.cloud;

import java.util.Arrays;

/**
 * Pure-Java RFC 4648 Base64 codec compatible with Android API 21+ and JVM unit tests
 * (avoids java.util.Base64 API 26 requirement and android.util.Base64 JVM test dependency).
 */
public final class Base64Codec {

    private static final char[] ENCODE_TABLE =
            "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/".toCharArray();
    private static final int[] DECODE_TABLE = new int[128];

    static {
        Arrays.fill(DECODE_TABLE, -1);
        for (int i = 0; i < ENCODE_TABLE.length; i++) {
            DECODE_TABLE[ENCODE_TABLE[i]] = i;
        }
    }

    private Base64Codec() {
    }

    public static String encode(byte[] data) {
        if (data == null || data.length == 0) {
            return "";
        }
        StringBuilder sb = new StringBuilder(((data.length + 2) / 3) * 4);
        int i = 0;
        while (i < data.length) {
            int b0 = data[i++] & 0xFF;
            boolean hasB1 = i < data.length;
            int b1 = hasB1 ? (data[i++] & 0xFF) : 0;
            boolean hasB2 = i < data.length;
            int b2 = hasB2 ? (data[i++] & 0xFF) : 0;

            int triple = (b0 << 16) | (b1 << 8) | b2;
            sb.append(ENCODE_TABLE[(triple >> 18) & 0x3F]);
            sb.append(ENCODE_TABLE[(triple >> 12) & 0x3F]);
            sb.append(hasB1 ? ENCODE_TABLE[(triple >> 6) & 0x3F] : '=');
            sb.append(hasB2 ? ENCODE_TABLE[triple & 0x3F] : '=');
        }
        return sb.toString();
    }

    public static byte[] decode(String input) {
        if (input == null || input.isEmpty()) {
            return new byte[0];
        }
        // Strip whitespace
        StringBuilder clean = new StringBuilder(input.length());
        for (int i = 0; i < input.length(); i++) {
            char c = input.charAt(i);
            if (!Character.isWhitespace(c)) {
                clean.append(c);
            }
        }
        int len = clean.length();
        if (len == 0) {
            return new byte[0];
        }
        if (len % 4 != 0) {
            throw new IllegalArgumentException("Invalid Base64 length: " + len);
        }

        int padding = 0;
        if (clean.charAt(len - 1) == '=') padding++;
        if (len >= 2 && clean.charAt(len - 2) == '=') padding++;

        int outLen = (len / 4) * 3 - padding;
        byte[] out = new byte[outLen];
        int outIdx = 0;

        for (int i = 0; i < len; i += 4) {
            int c0 = decodeChar(clean.charAt(i));
            int c1 = decodeChar(clean.charAt(i + 1));
            char ch2 = clean.charAt(i + 2);
            char ch3 = clean.charAt(i + 3);
            int c2 = ch2 == '=' ? 0 : decodeChar(ch2);
            int c3 = ch3 == '=' ? 0 : decodeChar(ch3);

            int triple = (c0 << 18) | (c1 << 12) | (c2 << 6) | c3;
            if (outIdx < outLen) out[outIdx++] = (byte) ((triple >> 16) & 0xFF);
            if (outIdx < outLen) out[outIdx++] = (byte) ((triple >> 8) & 0xFF);
            if (outIdx < outLen) out[outIdx++] = (byte) (triple & 0xFF);
        }
        return out;
    }

    private static int decodeChar(char c) {
        if (c >= 128 || DECODE_TABLE[c] == -1) {
            throw new IllegalArgumentException("Invalid Base64 char: " + c);
        }
        return DECODE_TABLE[c];
    }
}
