package com.zeng.iot.security;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/**
 * 设备密钥只以 SHA-256 摘要入库，比对用 {@link MessageDigest#isEqual}（常数时间），
 * 避免按字节短路比较带来的时序侧信道。
 *
 * 设备密钥是 32 字节随机数，不是用户密码，所以不需要 BCrypt 那种慢哈希；
 * 但反过来也不能用 BCrypt——EMQX 每次连接都会回调鉴权，慢哈希会把连接拖死。
 */
public final class SecretHasher {

    private SecretHasher() {
    }

    public static String hash(String raw) {
        if (raw == null) {
            return null;
        }
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest(raw.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(digest.length * 2);
            for (byte b : digest) {
                sb.append(Character.forDigit((b >> 4) & 0xF, 16));
                sb.append(Character.forDigit(b & 0xF, 16));
            }
            return sb.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("JVM 缺少 SHA-256", e);
        }
    }

    /** 常数时间比对：raw 先哈希，再和库里存的摘要比 */
    public static boolean matches(String raw, String expectedHash) {
        if (raw == null || expectedHash == null) {
            return false;
        }
        String actual = hash(raw);
        return MessageDigest.isEqual(actual.getBytes(StandardCharsets.UTF_8),
                expectedHash.getBytes(StandardCharsets.UTF_8));
    }

    /** 明文对明文（平台账号密码用），同样走常数时间 */
    public static boolean sameSecret(String a, String b) {
        if (a == null || b == null) {
            return false;
        }
        return MessageDigest.isEqual(a.getBytes(StandardCharsets.UTF_8), b.getBytes(StandardCharsets.UTF_8));
    }
}
