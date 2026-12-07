package com.zeng.iot.internal;

import com.zeng.iot.config.AppProperties;
import com.zeng.iot.config.MqttProperties;
import com.zeng.iot.device.Device;
import com.zeng.iot.device.DeviceRepository;
import com.zeng.iot.device.DeviceStatus;
import com.zeng.iot.security.SecretHasher;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * EMQX 的认证 / 授权回调。EMQX 每来一个客户端就 POST 一次这里，
 * 所以这两个接口必须快：只查一次库 + 一次 SHA-256，没有慢哈希。
 *
 * 安全前提：/internal/** 走共享口令（X-Internal-Token），并且只监听内网。
 * 光靠 IP 白名单不够，容器网络里谁都能访问 8080。
 */
@RestController
@RequestMapping("/internal/mqtt")
public class InternalMqttController {

    private static final Logger log = LoggerFactory.getLogger(InternalMqttController.class);

    private static final Map<String, Object> ALLOW = Map.of("result", "allow", "is_superuser", false);
    private static final Map<String, Object> DENY = Map.of("result", "deny");

    private final AppProperties props;
    private final MqttProperties mqtt;
    private final DeviceRepository devices;

    public InternalMqttController(AppProperties props, MqttProperties mqtt, DeviceRepository devices) {
        this.props = props;
        this.mqtt = mqtt;
        this.devices = devices;
    }

    public record AuthRequest(String clientid, String username, String password) {
    }

    public record AclRequest(String username, String clientid, String topic, String action) {
    }

    /**
     * 账号密码认证。两类主体：
     *  - 平台自己（mqtt.username / mqtt.password），要订阅 dev/+/state；
     *  - 设备（username = SN，password = 设备密钥），必须 ACTIVE 且摘要匹配。
     */
    @PostMapping("/auth")
    public Map<String, Object> auth(@RequestHeader(value = "X-Internal-Token", required = false) String token,
                                    @RequestBody AuthRequest req) {
        if (!tokenAccepted(token)) {
            return DENY;
        }
        String username = nz(req.username());
        String password = nz(req.password());

        if (!username.isEmpty() && username.equals(mqtt.getUsername())
                && SecretHasher.sameSecret(password, mqtt.getPassword())) {
            return ALLOW;
        }

        boolean ok = devices.findByDeviceId(username)
                .filter(d -> d.getStatus() == DeviceStatus.ACTIVE)
                .filter(d -> SecretHasher.matches(password, d.getSecretHash()))
                .isPresent();
        if (ok) {
            log.debug("设备 {} 认证通过", username);
            return ALLOW;
        }
        log.warn("MQTT 认证拒绝: username={} clientid={}", username, req.clientid());
        return DENY;
    }

    /**
     * 主题授权。设备只能碰 dev/{自己的 SN}/ 下面的主题，
     * 所以 A 用户买通一台设备也订阅不到 B 用户的 state。
     */
    @PostMapping("/acl")
    public Map<String, Object> acl(@RequestHeader(value = "X-Internal-Token", required = false) String token,
                                   @RequestBody AclRequest req) {
        if (!tokenAccepted(token)) {
            return DENY;
        }
        String username = nz(req.username());
        String topic = nz(req.topic());
        if (topic.isEmpty()) {
            return DENY;
        }

        if (!username.isEmpty() && username.equals(mqtt.getUsername())) {
            // 平台要订阅 dev/+/state 这种通配主题，按前缀放行
            return topic.startsWith("dev/") ? ALLOW : DENY;
        }

        boolean active = devices.findByDeviceId(username)
                .map(d -> d.getStatus() == DeviceStatus.ACTIVE)
                .orElse(false);
        if (!active) {
            return DENY;
        }
        boolean own = topic.startsWith("dev/" + username + "/");
        if (!own) {
            log.warn("拒绝越权主题: username={} topic={} action={}", username, topic, req.action());
        }
        return own ? ALLOW : DENY;
    }

    private boolean tokenAccepted(String token) {
        String expected = props.getInternal().getToken();
        if (expected == null || expected.isBlank()) {
            log.warn("未配置 app.internal.token，内部接口全部拒绝");
            return false;
        }
        return SecretHasher.sameSecret(token, expected);
    }

    private String nz(String v) {
        return v == null ? "" : v;
    }
}
