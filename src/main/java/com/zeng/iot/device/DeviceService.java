package com.zeng.iot.device;

import com.zeng.iot.mqtt.MqttClientManager;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;

/**
 * 设备业务层。所有对外方法都带 ownerId 参数，
 * 查询条件里永远写 ownerId，这样就不存在"忘了判越权"的可能。
 *
 * 添加设备不再是"填个编号"，而是两步：
 *   设备上电自注册 -> 平台出配对码 -> 用户拿配对码认领（{@link #claim}）。
 * 编号由设备芯片 ID 生成，用户改不了，也就不存在抢占。
 */
@Service
public class DeviceService {

    private static final Logger log = LoggerFactory.getLogger(DeviceService.class);
    private static final Duration ONLINE_TIMEOUT = Duration.ofSeconds(90);
    private static final int MAX_DEVICES_PER_USER = 20;

    private final DeviceRepository devices;
    private final DevicePairingRepository pairings;
    private final MqttClientManager mqtt;

    public DeviceService(DeviceRepository devices, DevicePairingRepository pairings, MqttClientManager mqtt) {
        this.devices = devices;
        this.pairings = pairings;
        this.mqtt = mqtt;
    }

    public record DeviceView(Long id, String deviceId, String name, String location, String status,
                             String model, String firmware, boolean online, boolean relayOn,
                             Instant lastSeen, Instant activatedAt, Instant createdAt) {
        static DeviceView of(Device d) {
            return new DeviceView(d.getId(), d.getDeviceId(), d.getName(), d.getLocation(),
                    // 老数据没有 status，按停用展示：它没有密钥，连不上来
                    d.getStatus() == null ? DeviceStatus.DISABLED.name() : d.getStatus().name(),
                    d.getModel(), d.getFirmware(), d.isOnline(), d.isRelayOn(),
                    d.getLastSeen(), d.getActivatedAt(), d.getCreatedAt());
        }
    }

    public record CommandResult(boolean published, String message, DeviceView device) {
    }

    public List<DeviceView> list(Long ownerId) {
        return devices.findByOwnerIdOrderByIdAsc(ownerId).stream().map(DeviceView::of).toList();
    }

    /**
     * 认领设备：唯一能创建设备的入口。
     * 配对码由设备串口打印，只有真正拿到设备的人才有 —— 这就是"归属证明"。
     */
    @Transactional
    public DeviceView claim(Long ownerId, String code, String name, String location) {
        String c = code == null ? "" : code.trim();
        if (!c.matches("\\d{6}")) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "配对码是 6 位数字，在设备热点页面上（http://192.168.4.1）能看到");
        }
        DevicePairing p = pairings.findByPairingCode(c)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST, "配对码无效，核对后重试"));
        if (p.getExpiresAt().isBefore(Instant.now())) {
            pairings.delete(p);
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "配对码已过期，回到设备热点页面刷新一下就会出新的");
        }
        if (devices.existsByDeviceId(p.getSn())) {
            pairings.delete(p);
            throw new ResponseStatusException(HttpStatus.CONFLICT, "这台设备已经被认领了");
        }
        if (devices.countByOwnerId(ownerId) >= MAX_DEVICES_PER_USER) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "单个账号最多 " + MAX_DEVICES_PER_USER + " 台设备");
        }

        String display = name == null || name.isBlank()
                ? "设备 " + p.getSn().substring(Math.max(0, p.getSn().length() - 4))
                : name.trim();
        Device d = new Device(p.getSn(), display, location == null ? null : location.trim(),
                ownerId, p.getSecretHash());
        d.setModel(p.getModel());
        d.setFirmware(p.getFirmware());
        Device saved = devices.save(d);
        pairings.delete(p);
        log.info("用户 {} 认领设备 {}（{}），设备侧凭密钥接入", ownerId, p.getSn(), p.getModel());
        return DeviceView.of(saved);
    }

    @Transactional
    public DeviceView update(Long ownerId, Long id, String name, String location) {
        Device d = owned(ownerId, id);
        if (name != null && !name.isBlank()) {
            d.setName(name.trim());
        }
        if (location != null) {
            d.setLocation(location.trim());
        }
        return DeviceView.of(d);
    }

    @Transactional
    public void delete(Long ownerId, Long id) {
        Device d = owned(ownerId, id);
        devices.delete(d);
        // 设备侧还留着密钥，重新上电会再次进入待认领，可以再认领一次
        log.info("用户 {} 删除设备 {}", ownerId, d.getDeviceId());
    }

    /** 停用 / 启用：停用后 EMQX 鉴权直接拒绝，设备再也连不上 */
    @Transactional
    public DeviceView setEnabled(Long ownerId, Long id, boolean enabled) {
        Device d = owned(ownerId, id);
        d.setStatus(enabled ? DeviceStatus.ACTIVE : DeviceStatus.DISABLED);
        if (!enabled) {
            d.setOnline(false);
        }
        return DeviceView.of(d);
    }

    public DeviceView get(Long ownerId, String deviceId) {
        return DeviceView.of(devices.findByOwnerIdAndDeviceId(ownerId, deviceId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "设备不存在")));
    }

    /**
     * 下发开关指令。返回的是"是否成功投递到 broker"，不是"设备已执行"。
     * 是否执行要看设备回传的 state。
     */
    public CommandResult setRelay(Long ownerId, String deviceId, boolean on) {
        Device d = devices.findByOwnerIdAndDeviceId(ownerId, deviceId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "设备不存在"));
        if (d.getStatus() != DeviceStatus.ACTIVE) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "设备已停用，先启用再控制");
        }
        boolean wasOnline = d.isOnline();
        boolean ok = mqtt.publish("dev/" + deviceId + "/cmd",
                "{\"relay\":1,\"on\":" + on + "}");
        if (!ok) {
            return new CommandResult(false, "MQTT 未连接，指令下发失败", DeviceView.of(d));
        }

        // 等设备回传 state 再回话，避免"以为发了就等于执行了"
        boolean confirmed = awaitRelay(ownerId, deviceId, on, 800);
        Device fresh = devices.findByOwnerIdAndDeviceId(ownerId, deviceId).orElse(d);
        String msg;
        if (confirmed) {
            msg = "已确认继电器" + (on ? "打开" : "关闭");
        } else if (wasOnline) {
            msg = "指令已下发，但 800ms 内没收到设备的状态回报";
        } else {
            msg = "指令已投递，设备当前离线，上线后才会执行";
        }
        return new CommandResult(true, msg, DeviceView.of(fresh));
    }

    /** 等待设备回报目标状态，最多 timeoutMs，返回是否确认 */
    public boolean awaitRelay(Long ownerId, String deviceId, boolean expected, long timeoutMs) {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            try {
                Thread.sleep(100);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
            Device d = devices.findByOwnerIdAndDeviceId(ownerId, deviceId).orElse(null);
            if (d != null && d.isRelayOn() == expected) {
                return true;
            }
        }
        return false;
    }

    /** MQTT 上报 state：dev/{deviceId}/state  {"relay":1,"on":true} */
    @Transactional
    public void applyState(String deviceId, boolean on) {
        devices.findByDeviceId(deviceId).ifPresentOrElse(d -> {
            d.setRelayOn(on);
            d.setLastSeen(Instant.now());
            d.setOnline(true);
        }, () -> log.debug("收到未注册设备的状态: {}", deviceId));
    }

    /** MQTT 上报 status：dev/{deviceId}/status  online / offline */
    @Transactional
    public void applyStatus(String deviceId, boolean online) {
        devices.findByDeviceId(deviceId).ifPresent(d -> {
            d.setOnline(online);
            d.setLastSeen(Instant.now());
            log.info("设备 {} 在线状态 -> {}", deviceId, online);
        });
    }

    /** 兜底：90 秒没有任何上报就判离线，防止设备拔电后页面一直显示在线 */
    @Scheduled(fixedDelay = 30_000)
    @Transactional
    public void markStaleOffline() {
        Instant threshold = Instant.now().minus(ONLINE_TIMEOUT);
        List<Device> stale = devices.findAll().stream()
                .filter(d -> d.isOnline() && (d.getLastSeen() == null || d.getLastSeen().isBefore(threshold)))
                .toList();
        stale.forEach(d -> {
            d.setOnline(false);
            log.info("设备 {} 超过 {} 秒无上报，标记离线", d.getDeviceId(), ONLINE_TIMEOUT.toSeconds());
        });
    }

    /** 过期的配对码没有保留价值，清掉免得表越堆越大 */
    @Scheduled(fixedDelay = 600_000)
    @Transactional
    public void cleanExpiredPairings() {
        long removed = pairings.deleteByExpiresAtBefore(Instant.now().minus(1, ChronoUnit.HOURS));
        if (removed > 0) {
            log.info("清理过期配对记录 {} 条", removed);
        }
    }

    /**
     * 没有密钥的历史设备连不上 broker。启动时只做提示，不自动删用户数据。
     */
    @EventListener(ApplicationReadyEvent.class)
    public void warnLegacyDevices() {
        List<Device> legacy = devices.findByStatusIsNull();
        if (!legacy.isEmpty()) {
            log.warn("发现 {} 台旧设备没有密钥（{}），已按停用处理；请在页面上删除后，用固件配对码重新认领",
                    legacy.size(), legacy.stream().map(Device::getDeviceId).toList());
        }
    }

    private Device owned(Long ownerId, Long id) {
        return devices.findByIdAndOwnerId(id, ownerId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "设备不存在"));
    }
}
