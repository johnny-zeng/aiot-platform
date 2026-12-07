package com.zeng.iot.user;

import com.zeng.iot.security.JwtService;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
public class AuthService {

    private final UserRepository users;
    private final PasswordEncoder encoder;
    private final JwtService jwt;

    public AuthService(UserRepository users, PasswordEncoder encoder, JwtService jwt) {
        this.users = users;
        this.encoder = encoder;
        this.jwt = jwt;
    }

    public record LoginResult(String token, long expiresIn, UserView user) {
    }

    public record UserView(Long id, String username, String displayName) {
    }

    @Transactional
    public LoginResult register(String username, String rawPassword, String displayName) {
        String name = username == null ? "" : username.trim().toLowerCase();
        if (name.length() < 3) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "用户名至少 3 个字符");
        }
        if (rawPassword == null || rawPassword.length() < 6) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "密码至少 6 位");
        }
        if (users.existsByUsername(name)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "用户名已被占用");
        }
        String nick = (displayName == null || displayName.isBlank()) ? name : displayName.trim();
        User saved = users.save(new User(name, encoder.encode(rawPassword), nick));
        return toResult(saved);
    }

    public LoginResult login(String username, String rawPassword) {
        User user = users.findByUsername(username == null ? "" : username.trim().toLowerCase())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.UNAUTHORIZED, "用户名或密码错误"));
        if (!encoder.matches(rawPassword == null ? "" : rawPassword, user.getPasswordHash())) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "用户名或密码错误");
        }
        return toResult(user);
    }

    public UserView view(Long id) {
        return users.findById(id)
                .map(u -> new UserView(u.getId(), u.getUsername(), u.getDisplayName()))
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.UNAUTHORIZED, "用户不存在"));
    }

    private LoginResult toResult(User user) {
        String token = jwt.issue(user.getId(), user.getUsername());
        return new LoginResult(token, jwt.ttlSeconds(),
                new UserView(user.getId(), user.getUsername(), user.getDisplayName()));
    }
}
