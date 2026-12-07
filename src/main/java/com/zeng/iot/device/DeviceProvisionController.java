package com.zeng.iot.device;

import com.zeng.iot.config.AppProperties;
import com.zeng.iot.security.SecretHasher;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/**
 * 设备侧接口（不登录，靠产品密钥鉴权）。
 *
 * 这两个接口是唯一允许匿名调用的业务接口，所以：
 *  - 必须带 X-Product-Key（烧在固件里的产品级密钥）；
 *  - 只做"注册"和"查状态"，拿不到任何用户数据；
 *  - 不返回 secret（设备自己生成、自己存，平台只有摘要）。
 */
@RestController
@RequestMapping("/api/device")
public class DeviceProvisionController {

    private final DeviceProvisionService service;
    private final AppProperties props;

    public DeviceProvisionController(DeviceProvisionService service, AppProperties props) {
        this.service = service;
        this.props = props;
    }

    public record RegisterRequest(String sn, String secret, String model, String firmware) {
    }

    @PostMapping("/register")
    public DeviceProvisionService.RegisterResult register(
            @RequestHeader(value = "X-Product-Key", required = false) String productKey,
            @RequestBody RegisterRequest req) {
        requireProductKey(productKey);
        return service.register(req.sn(), req.secret(), req.model(), req.firmware());
    }

    @GetMapping("/status")
    public DeviceProvisionService.StatusResult status(
            @RequestHeader(value = "X-Product-Key", required = false) String productKey,
            @RequestParam String sn) {
        requireProductKey(productKey);
        return service.status(sn);
    }

    private void requireProductKey(String provided) {
        String expected = props.getDevice().getProductKey();
        if (expected == null || expected.isBlank() || !SecretHasher.sameSecret(provided, expected)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "产品密钥不正确");
        }
    }
}
