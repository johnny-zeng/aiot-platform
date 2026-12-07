package com.zeng.iot.mqtt;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zeng.iot.device.DeviceService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * 把 MQTT 消息翻译成业务动作。
 * Topic 约定：
 *   dev/{deviceId}/state   {"relay":1,"on":true}
 *   dev/{deviceId}/status  online | offline
 */
@Component
public class DeviceMessageListener {

    private static final Logger log = LoggerFactory.getLogger(DeviceMessageListener.class);

    private final DeviceService deviceService;
    private final ObjectMapper mapper;

    public DeviceMessageListener(DeviceService deviceService, ObjectMapper mapper) {
        this.deviceService = deviceService;
        this.mapper = mapper;
    }

    @EventListener
    public void onMessage(DeviceMessageEvent event) {
        String topic = event.topic();
        String[] parts = topic.split("/");
        if (parts.length < 3 || !"dev".equals(parts[0])) {
            return;
        }
        String deviceId = parts[1];
        String kind = parts[2];

        if ("state".equals(kind)) {
            Boolean on = parseOn(event.payload());
            if (on != null) {
                deviceService.applyState(deviceId, on);
            }
        } else if ("status".equals(kind)) {
            boolean online = "online".equalsIgnoreCase(event.payload().trim());
            deviceService.applyStatus(deviceId, online);
        }
    }

    private Boolean parseOn(String payload) {
        String p = payload == null ? "" : payload.trim();
        if (p.isEmpty()) {
            return null;
        }
        if (!p.startsWith("{")) {
            return "on".equalsIgnoreCase(p) || "1".equals(p) || "true".equalsIgnoreCase(p);
        }
        try {
            JsonNode node = mapper.readTree(p);
            if (node.has("on")) {
                return node.get("on").asBoolean();
            }
            if (node.has("relay")) {
                return node.get("relay").asInt() == 1;
            }
        } catch (Exception e) {
            log.warn("state 报文解析失败: {}", p);
        }
        return null;
    }
}
