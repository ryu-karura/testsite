package com.example.fcmtest.web;

import java.security.Principal;
import java.util.Map;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/** 認証境界の疎通確認用（本実装で置き換える）。 */
@RestController
public class PingController {

    @GetMapping("/api/ping")
    public Map<String, String> publicPing() {
        return Map.of("area", "public");
    }

    @GetMapping("/admin/api/ping")
    public Map<String, String> adminPing(Principal principal) {
        return Map.of("area", "admin", "user", principal.getName());
    }
}
