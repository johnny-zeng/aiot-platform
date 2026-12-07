package com.zeng.iot.device;

import com.zeng.iot.config.AppProperties;
import com.zeng.iot.security.SecretHasher;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * 设备自注册。流程和真实平台一致：
 *
 * <pre>
 *   设备上电（无密钥） -> POST /api/device/register {sn, secret}  -> 平台建待认领记录 + 返回 6 位配对码
 *   用户在页面输入配对码 -> 认领成功，devices 表出现这台设备
 *   设备带着 sn + secret 连 MQTT -> EMQX 回调 /internal/mqtt/auth 校验摘要
 * </pre>
 *
 * 密钥由设备自己生成、平台只存摘要，所以平台泄露也反推不出设备密钥。
 */
@Service
public class DeviceProvisionService {

    private static final Logger log = LoggerFactory.getLogger(DeviceProvisionService.class);
    private static final Pattern SN = Pattern.compile("[A-Za-z0-9_-]{4,32}");
    private static final Pattern SECRET = Pattern.compile("[A-Za-z0-9]{16,64}");
    private static final int MAX_PENDING = 200;

    private final DeviceRepository devices;
    private final DevicePairingRepository pairings;
    private final AppProperties props;
    private final SecureRandom random = new SecureRandom();

    public DeviceProvisionService(DeviceRepository devices, DevicePairingRepository pairings, AppProperties props) {
        this.devices = devices;
        this.pairings = pairings;
        this.props = props;
    }

    public record RegisterResult(String status, String pairingCode, long expiresInSeconds, String sn) {
    }

    /**
     * 设备查自己有没有被认领。
     * 注意：这里绝对不能回配对码 —— 产品密钥是从固件里能扒出来的，
     * 谁都能带着产品密钥查任意 SN，一旦回码，"只有拿到设备的人才能认领"就废了。
     */
    public record StatusResult(String sn, String status, boolean claimed) {
    }

    @Transactional
    public RegisterResult register(String sn, String secret, String model, String firmware) {
        String s = sn == null ? "" : sn.trim();
        if (!SN.matcher(s).matches()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "sn 只能是 4–32 位字母数字下划线短横线");
        }
        if (secret == null || !SECRET.matcher(secret).matches()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "secret 必须是 16–64 位字母数字");
        }

        Optional<Device> existing = devices.findByDeviceId(s);
        if (existing.isPresent()) {
            Device d = existing.get();
            if (!SecretHasher.matches(secret, d.getSecretHash())) {
                // 密钥对不上：可能是设备被复位过，也可能是别人拿同一个 sn 来顶替
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "设备密钥与平台记录不一致；请在平台删除这台设备后重新认领");
            }
            d.setModel(trim(model, 32));
            d.setFirmware(trim(firmware, 32));
            return new RegisterResult(d.getStatus().name(), null, 0, s);
        }

        if (pairings.count() >= MAX_PENDING) {
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "待认领设备过多，稍后再试");
        }

        int ttl = Math.max(1, props.getDevice().getPairingTtlMinutes());
        DevicePairing p = pairings.findBySn(s).orElseGet(() -> new DevicePairing(s));
        p.setSecretHash(SecretHasher.hash(secret));
        p.setModel(trim(model, 32));
        p.setFirmware(trim(firmware, 32));
        p.setPairingCode(uniqueCode());
        p.setExpiresAt(Instant.now().plus(Duration.ofMinutes(ttl)));
        pairings.save(p);
        log.info("设备 {}（{}）注册，等待认领，配对码 {}", s, model, p.getPairingCode());
        return new RegisterResult("PENDING", p.getPairingCode(), ttl * 60L, s);
    }

    public StatusResult status(String sn) {
        String s = sn == null ? "" : sn.trim();
        if (!SN.matcher(s).matches()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "sn 不合法");
        }
        Optional<Device> d = devices.findByDeviceId(s);
        if (d.isPresent()) {
            return new StatusResult(s, d.get().getStatus().name(), true);
        }
        boolean pending = pairings.findBySn(s).isPresent();
        return new StatusResult(s, pending ? "PENDING" : "UNKNOWN", false);
    }

    /** 6 位数字，撞了就重摇；表里唯一索引兜底 */
    private String uniqueCode() {
        for (int i = 0; i < 12; i++) {
            String code = String.format("%06d", random.nextInt(1_000_000));
            if (!pairings.existsByPairingCode(code)) {
                return code;
            }
        }
        throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "配对码生成失败，稍后重试");
    }

    private String trim(String v, int max) {
        if (v == null) {
            return null;
        }
        String t = v.trim();
        return t.length() > max ? t.substring(0, max) : t;
    }
}
