package com.zeng.iot.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 应用级安全配置。生产环境请用环境变量覆盖 JWT_SECRET / APP_CRYPTO_KEY / INTERNAL_TOKEN / DEVICE_PRODUCT_KEY。
 */
@ConfigurationProperties(prefix = "app")
public class AppProperties {

    private final Jwt jwt = new Jwt();
    private final Crypto crypto = new Crypto();
    private final Internal internal = new Internal();
    private final Device device = new Device();

    public Jwt getJwt() {
        return jwt;
    }

    public Crypto getCrypto() {
        return crypto;
    }

    public Internal getInternal() {
        return internal;
    }

    public Device getDevice() {
        return device;
    }

    public static class Jwt {
        /** HS256 要求至少 256 bit，默认值只用于本地开发 */
        private String secret = "change-me-aiot-platform-jwt-secret-key-please-override-in-env";
        private int ttlHours = 168;

        public String getSecret() {
            return secret;
        }

        public void setSecret(String secret) {
            this.secret = secret;
        }

        public int getTtlHours() {
            return ttlHours;
        }

        public void setTtlHours(int ttlHours) {
            this.ttlHours = ttlHours;
        }
    }

    public static class Crypto {
        /** 用来加密用户填写的模型 API Key，长度任意，内部会 SHA-256 派生 256 bit 密钥 */
        private String key = "change-me-aiot-platform-crypto-key";

        public String getKey() {
            return key;
        }

        public void setKey(String key) {
            this.key = key;
        }
    }

    /**
     * 内部接口（EMQX 回调）的共享口令。EMQX 与本服务在内网，
     * 但 /internal/** 仍然要带口令 —— 否则任何能访问 8080 的人都能伪造"鉴权通过"。
     */
    public static class Internal {
        private String token = "dev-internal-token-change-me";

        public String getToken() {
            return token;
        }

        public void setToken(String token) {
            this.token = token;
        }
    }

    public static class Device {
        /**
         * 产品级密钥，烧在固件里。设备注册时必须带上，
         * 作用类似阿里云 IoT 的 ProductKey：挡住无脑扫端口的脚本。
         * 一机一密的部分是每台设备自己的 deviceSecret，不是这个。
         */
        private String productKey = "esp8266-demo-product-key";

        /** 配对码有效期（分钟） */
        private int pairingTtlMinutes = 10;

        public String getProductKey() {
            return productKey;
        }

        public void setProductKey(String productKey) {
            this.productKey = productKey;
        }

        public int getPairingTtlMinutes() {
            return pairingTtlMinutes;
        }

        public void setPairingTtlMinutes(int pairingTtlMinutes) {
            this.pairingTtlMinutes = pairingTtlMinutes;
        }
    }
}
