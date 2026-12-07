package com.zeng.iot.ai;

import com.zeng.iot.device.DeviceService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

/**
 * 设备能力的工具化封装。每个请求 new 一个实例，把 ownerId 绑进去，
 * 这样模型能操作的永远只是"当前登录用户自己的设备"。
 * 执行权始终在这里，不在模型手里。
 */
public class DeviceToolKit {

    private static final Logger log = LoggerFactory.getLogger(DeviceToolKit.class);

    private final Long ownerId;
    private final DeviceService devices;
    private final List<Trace> traces = new ArrayList<>();

    public DeviceToolKit(Long ownerId, DeviceService devices) {
        this.ownerId = ownerId;
        this.devices = devices;
    }

    public record Trace(String name, String arguments, String result) {
    }

    public List<Trace> traces() {
        return List.copyOf(traces);
    }

    @Tool(description = "列出当前用户的全部设备，返回设备编号、名称、位置、在线状态和继电器开关状态。用户问『我有哪些设备』『现在什么情况』时使用")
    public String listDevices() {
        String result = devices.list(ownerId).stream()
                .map(d -> String.format("%s（%s，%s）：%s，继电器%s",
                        d.deviceId(), d.name(),
                        d.location() == null || d.location().isBlank() ? "未填位置" : d.location(),
                        d.online() ? "在线" : "离线",
                        d.relayOn() ? "开" : "关"))
                .collect(Collectors.joining("；"));
        if (result.isBlank()) {
            result = "当前账号下还没有添加任何设备";
        }
        traces.add(new Trace("list_devices", "{}", result));
        return result;
    }

    @Tool(description = "打开指定设备的继电器（通电）。deviceId 传设备编号，用户只说『开灯』没指定设备时传空字符串，表示操作默认的那台设备")
    public String turnOn(@ToolParam(description = "设备编号，例如 relay-01；没指定就传空字符串") String deviceId) {
        return relay(deviceId, true, "turn_on", deviceId);
    }

    @Tool(description = "关闭指定设备的继电器（断电）。deviceId 传设备编号，用户没说就传空字符串")
    public String turnOff(@ToolParam(description = "设备编号，例如 relay-01；没指定就传空字符串") String deviceId) {
        return relay(deviceId, false, "turn_off", deviceId);
    }

    @Tool(description = "查询指定设备的在线状态和继电器状态。deviceId 没说就传空字符串")
    public String queryState(@ToolParam(description = "设备编号；没指定就传空字符串") String deviceId) {
        String id;
        try {
            id = resolve(deviceId);
        } catch (IllegalStateException e) {
            String msg = "当前账号下还没有添加任何设备，请先在页面上添加设备";
            traces.add(new Trace("query_state", "{}", msg));
            return msg;
        }
        try {
            var d = devices.get(ownerId, id);
            String result = String.format("%s（%s）%s，继电器当前为「%s」",
                    d.deviceId(), d.name(), d.online() ? "在线" : "离线", d.relayOn() ? "开" : "关");
            traces.add(new Trace("query_state", "{\"deviceId\":\"" + id + "\"}", result));
            return result;
        } catch (Exception e) {
            return notFound(id, "query_state", "{}");
        }
    }

    private String relay(String deviceId, boolean on, String tool, String rawArg) {
        String id;
        try {
            id = resolve(deviceId);
        } catch (IllegalStateException e) {
            String msg = "当前账号下还没有添加任何设备，请先在页面上添加设备";
            traces.add(new Trace(tool, "{}", msg));
            return msg;
        }
        try {
            // setRelay 内部已经等过设备回执，消息本身就是"确认"或"没确认"的真实结果
            DeviceService.CommandResult r = devices.setRelay(ownerId, id, on);
            traces.add(new Trace(tool, "{\"deviceId\":\"" + id + "\"}", r.message()));
            return r.message();
        } catch (Exception e) {
            return notFound(id, tool, "{\"deviceId\":\"" + id + "\"}");
        }
    }

    private String notFound(String deviceId, String tool, String args) {
        String msg = "当前账号下找不到设备 " + deviceId;
        traces.add(new Trace(tool, args, msg));
        log.warn("工具 {} 调用失败：{}", tool, msg);
        return msg;
    }

    /** 没指定设备就取第一台；一台都没有时给一个能讲清楚的错误 */
    private String resolve(String deviceId) {
        if (deviceId != null && !deviceId.isBlank()) {
            return deviceId.trim();
        }
        var list = devices.list(ownerId);
        if (list.isEmpty()) {
            throw new IllegalStateException("当前账号下还没有添加设备");
        }
        return list.get(0).deviceId();
    }
}
