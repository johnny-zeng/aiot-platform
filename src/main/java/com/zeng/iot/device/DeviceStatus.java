package com.zeng.iot.device;

/**
 * 设备生命周期。没有 PENDING —— 待认领的设备还没进 devices 表，
 * 而是躺在 device_pairings 里，所以这里只有"已激活"和"已停用"。
 */
public enum DeviceStatus {
    /** 已认领，可以连接 */
    ACTIVE,
    /** 已停用：不再接受 MQTT 连接，用于设备丢失 / 解绑 */
    DISABLED
}
