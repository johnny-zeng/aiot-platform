package com.zeng.iot.security;

/**
 * 认证通过后放进 SecurityContext 的主体。只带 id 和用户名，不查库。
 */
public record AuthUser(Long id, String username) {
}
