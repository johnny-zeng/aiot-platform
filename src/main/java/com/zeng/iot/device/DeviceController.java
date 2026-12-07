package com.zeng.iot.device;

import com.zeng.iot.security.CurrentUser;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/api/devices")
public class DeviceController {

    private final DeviceService deviceService;

    public DeviceController(DeviceService deviceService) {
        this.deviceService = deviceService;
    }

    /**
     * 认领设备。没有"直接填编号新增"的接口了 ——
     * deviceId 是设备芯片 ID，人编不出来，也不该让人编。
     */
    public record ClaimRequest(
            @NotBlank(message = "配对码不能为空") String code,
            @Size(max = 64) String name,
            @Size(max = 128) String location) {
    }

    public record UpdateRequest(@Size(max = 64) String name, @Size(max = 128) String location) {
    }

    public record RelayRequest(boolean on) {
    }

    public record EnableRequest(boolean enabled) {
    }

    @GetMapping
    public List<DeviceService.DeviceView> list() {
        return deviceService.list(CurrentUser.id());
    }

    @PostMapping("/claim")
    public DeviceService.DeviceView claim(@RequestBody ClaimRequest req) {
        return deviceService.claim(CurrentUser.id(), req.code(), req.name(), req.location());
    }

    @PatchMapping("/{id}")
    public DeviceService.DeviceView update(@PathVariable Long id, @RequestBody UpdateRequest req) {
        return deviceService.update(CurrentUser.id(), id, req.name(), req.location());
    }

    @DeleteMapping("/{id}")
    public void delete(@PathVariable Long id) {
        deviceService.delete(CurrentUser.id(), id);
    }

    /** 停用 / 启用：停用后 EMQX 鉴权直接拒绝，设备连不上来 */
    @PostMapping("/{id}/enabled")
    public DeviceService.DeviceView setEnabled(@PathVariable Long id, @RequestBody EnableRequest req) {
        return deviceService.setEnabled(CurrentUser.id(), id, req.enabled());
    }

    @GetMapping("/{deviceId}")
    public DeviceService.DeviceView get(@PathVariable String deviceId) {
        return deviceService.get(CurrentUser.id(), deviceId);
    }

    @PostMapping("/{deviceId}/relay")
    public DeviceService.CommandResult relay(@PathVariable String deviceId, @RequestBody RelayRequest req) {
        return deviceService.setRelay(CurrentUser.id(), deviceId, req.on());
    }
}
