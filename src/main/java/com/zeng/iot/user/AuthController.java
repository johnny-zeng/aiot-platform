package com.zeng.iot.user;

import com.zeng.iot.security.CurrentUser;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/auth")
public class AuthController {

    private final AuthService authService;

    public AuthController(AuthService authService) {
        this.authService = authService;
    }

    public record RegisterRequest(
            @NotBlank(message = "用户名不能为空") @Size(min = 3, max = 64) String username,
            @NotBlank(message = "密码不能为空") @Size(min = 6, max = 64) String password,
            String displayName) {
    }

    public record LoginRequest(
            @NotBlank(message = "用户名不能为空") String username,
            @NotBlank(message = "密码不能为空") String password) {
    }

    @PostMapping("/register")
    public AuthService.LoginResult register(@RequestBody RegisterRequest req) {
        return authService.register(req.username(), req.password(), req.displayName());
    }

    @PostMapping("/login")
    public AuthService.LoginResult login(@RequestBody LoginRequest req) {
        return authService.login(req.username(), req.password());
    }

    @GetMapping("/me")
    public AuthService.UserView me() {
        return authService.view(CurrentUser.id());
    }
}
