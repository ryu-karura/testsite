package com.example.fcmtest.config;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.provisioning.InMemoryUserDetailsManager;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.www.DigestAuthenticationEntryPoint;
import org.springframework.security.web.authentication.www.DigestAuthenticationFilter;

/**
 * 管理サイト専用アプリ。/admin/** は HTTP Digest 認証、それ以外はすべて拒否する。
 * 利用者向けページは静的コンテンツ（fcm-test/public-site）で、このアプリは関与しない。
 * 管理者は ADMIN_USERS_FILE（1 行 1 ユーザ: user:realm:HA1、HA1 = MD5(user:realm:password)）から読む。
 */
@Configuration
public class SecurityConfig {

    @Value("${admin.digest.realm:fcm-admin}")
    private String realm;

    @Value("${admin.digest.key}")
    private String nonceKey;

    @Value("${admin.digest.nonce-validity-seconds:300}")
    private int nonceValiditySeconds;

    @Value("${admin.users-file}")
    private String usersFile;

    @Bean
    UserDetailsService adminUsers() throws IOException {
        List<UserDetails> users = new ArrayList<>();
        for (String line : Files.readAllLines(Path.of(usersFile))) {
            line = line.strip();
            if (line.isEmpty() || line.startsWith("#")) {
                continue;
            }
            String[] f = line.split(":");
            if (f.length != 3 || !f[1].equals(realm)) {
                throw new IllegalStateException("admin users file: invalid line or realm mismatch: " + f[0]);
            }
            // Digest 用に HA1 をそのまま保持（DigestAuthenticationFilter#setPasswordAlreadyEncoded(true)）
            users.add(User.withUsername(f[0]).password(f[2]).roles("ADMIN").build());
        }
        return new InMemoryUserDetailsManager(users);
    }

    @Bean
    DigestAuthenticationEntryPoint digestEntryPoint() {
        DigestAuthenticationEntryPoint ep = new DigestAuthenticationEntryPoint();
        ep.setRealmName(realm);
        ep.setKey(nonceKey);
        ep.setNonceValiditySeconds(nonceValiditySeconds);
        return ep;
    }

    @Bean
    @Order(1)
    SecurityFilterChain adminChain(HttpSecurity http, UserDetailsService adminUsers,
            DigestAuthenticationEntryPoint entryPoint) throws Exception {
        DigestAuthenticationFilter filter = new DigestAuthenticationFilter();
        filter.setUserDetailsService(adminUsers);
        filter.setAuthenticationEntryPoint(entryPoint);
        filter.setPasswordAlreadyEncoded(true);
        filter.setCreateAuthenticatedToken(true);

        return http
                .securityMatcher("/admin/**", "/admin")
                .authorizeHttpRequests(a -> a.anyRequest().hasRole("ADMIN"))
                .exceptionHandling(e -> e.authenticationEntryPoint(entryPoint))
                .addFilter(filter)
                .csrf(Customizer.withDefaults())
                .build();
    }

    @Bean
    @Order(2)
    SecurityFilterChain denyOthers(HttpSecurity http) throws Exception {
        return http
                // /error は Spring Boot のエラーディスパッチ先。拒否すると /admin の 401 応答が 403 に化ける
                .authorizeHttpRequests(a -> a.requestMatchers("/error").permitAll().anyRequest().denyAll())
                .build();
    }
}
