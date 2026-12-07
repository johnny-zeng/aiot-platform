package com.zeng.iot.device;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;

import java.time.Instant;

/**
 * 待认领设备。设备上电后自己来注册，平台生成 6 位配对码；
 * 用户把配对码填进网页，才真正创建 {@link Device} 并绑定 ownerId。
 *
 * 为什么要单独一张表而不是给 Device 加 PENDING 状态？
 * 因为 devices.ownerId 是非空的——没主人的设备不该出现在设备列表里，
 * 也不该被任何查询扫到。分开存，越权查询连"未认领记录"都碰不到。
 */
@Entity
@Table(name = "device_pairings", indexes = {
        @Index(name = "idx_pairing_sn", columnList = "sn", unique = true),
        @Index(name = "idx_pairing_code", columnList = "pairingCode", unique = true)
})
public class DevicePairing {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /** 设备自报的序列号，同时也是 MQTT username 和 topic 里的那段，全局唯一 */
    @Column(nullable = false, unique = true, length = 32)
    private String sn;

    /** 6 位数字，串口打印给用户看，10 分钟有效 */
    @Column(nullable = false, unique = true, length = 8)
    private String pairingCode;

    /** 设备自己生成的密钥的 SHA-256，平台不存明文 */
    @Column(nullable = false, length = 64)
    private String secretHash;

    @Column(length = 32)
    private String model;

    @Column(length = 32)
    private String firmware;

    @Column(nullable = false)
    private Instant createdAt = Instant.now();

    @Column(nullable = false)
    private Instant expiresAt;

    protected DevicePairing() {
    }

    public DevicePairing(String sn) {
        this.sn = sn;
        this.createdAt = Instant.now();
    }

    public Long getId() {
        return id;
    }

    public String getSn() {
        return sn;
    }

    public String getPairingCode() {
        return pairingCode;
    }

    public void setPairingCode(String pairingCode) {
        this.pairingCode = pairingCode;
    }

    public String getSecretHash() {
        return secretHash;
    }

    public void setSecretHash(String secretHash) {
        this.secretHash = secretHash;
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

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getExpiresAt() {
        return expiresAt;
    }

    public void setExpiresAt(Instant expiresAt) {
        this.expiresAt = expiresAt;
    }
}
