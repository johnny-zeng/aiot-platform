package com.zeng.iot.mqtt;

/**
 * 收到设备消息时发出的应用事件。
 * 用事件解耦：MQTT 客户端不需要认识业务层，业务层订阅事件即可。
 */
public record DeviceMessageEvent(String topic, String payload) {
}
