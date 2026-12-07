package com.zeng.iot.device;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;

import java.time.Instant;

/**
 * 一台设备 = 一个 MQTT 客户端 = 一个 SN。
 * SN 由设备自己生成（ESP8266 用芯片 ID），用户不能自定义 —— 这样就不存在
 * "先把别人的编号填了"这种抢占，也不需要靠字符串猜设备。
 *
 * 身份校验走 secretHash，不看 deviceId 本身。
 */
@Entity
@Table(name = "devices", indexes = {
        @Index(name = "idx_device_owner", columnList = "ownerId"),
        @Index(name = "idx_device_device_id", columnList = "deviceId", unique = true)
})
public class Device {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /** 设备序列号，Topic 里那一段，全局唯一 */
    @Column(nullable = false, unique = true, length = 32)
    private String deviceId;

    @Column(nullable = false, length = 64)
    private String name;

    @Column(length = 128)
    private String location;

    @Column(nullable = false)
    private Long ownerId;

    /** 设备密钥摘要（SHA-256）。老数据可能为 null，那种设备一律拒绝接入 */
    @Column(length = 64)
    private String secretHash;

    @Enumerated(EnumType.STRING)
    @Column(length = 16)
    private DeviceStatus status;

    @Column(length = 32)
    private String model;

    @Column(length = 32)
    private String firmware;

    @Column(nullable = false)
    private boolean online;

    @Column(nullable = false)
    private boolean relayOn;

    private Instant lastSeen;

    private Instant activatedAt;

    @Column(nullable = false)
    private Instant createdAt = Instant.now();

    protected Device() {
    }

    public Device(String deviceId, String name, String location, Long ownerId, String secretHash) {
        this.deviceId = deviceId;
        this.name = name;
        this.location = location;
        this.ownerId = ownerId;
        this.secretHash = secretHash;
        this.status = DeviceStatus.ACTIVE;
        this.online = false;
        this.relayOn = false;
        this.createdAt = Instant.now();
        this.activatedAt = Instant.now();
    }

    public Long getId() {
        return id;
    }

    public String getDeviceId() {
        return deviceId;
    }

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public String getLocation() {
        return location;
    }

    public void setLocation(String location) {
        this.location = location;
    }

    public Long getOwnerId() {
        return ownerId;
    }

    public String getSecretHash() {
        return secretHash;
    }

    public void setSecretHash(String secretHash) {
        this.secretHash = secretHash;
    }

    public DeviceStatus getStatus() {
        return status;
    }

    public void setStatus(DeviceStatus status) {
        this.status = status;
    }

    public String getModel() {
        return model;
    }

    public void setModel(String model) {
        this.model = model;
    }

    public String getFirmware() {
        return firmware;
    }

    public void setFirmware(String firmware) {
        this.firmware = firmware;
    }

    public boolean isOnline() {
        return online;
    }

    public void setOnline(boolean online) {
        this.online = online;
    }

    public boolean isRelayOn() {
        return relayOn;
    }

    public void setRelayOn(boolean relayOn) {
        this.relayOn = relayOn;
    }

    public Instant getLastSeen() {
        return lastSeen;
    }

    public void setLastSeen(Instant lastSeen) {
        this.lastSeen = lastSeen;
    }

    public Instant getActivatedAt() {
        return activatedAt;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }
}
