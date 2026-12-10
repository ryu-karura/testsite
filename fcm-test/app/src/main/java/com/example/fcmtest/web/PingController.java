package com.example.fcmtest.web;

import java.security.Principal;
import java.util.Map;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/** 認証境界の疎通確認用（管理機能の実装時に置き換える）。 */
@RestController
public class PingController {

    @GetMapping("/admin/api/ping")
    public Map<String, String> adminPing(Principal principal) {
        return Map.of("area", "admin", "user", principal.getName());
    }
}
