package fcmnotify.web;

import fcmnotify.Settings;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Set;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;
import org.springframework.web.util.UrlPathHelper;

/**
 * 入口の種類（APP_MODE）に合わない API を、存在しないもの（404）として扱う。
 * 利用者用の入口は受信ページの API だけ、管理者用の入口はログインと管理の API だけを受け付ける。
 * 静的ファイルの振り分けは {@link AppController#staticFile} で行う。
 */
@Configuration
public class ModeGuard implements WebMvcConfigurer, HandlerInterceptor {
    private static final Set<String> PUBLIC_ROUTES = Set.of("/config.js", "/firebase-messaging-sw.js", "/api/subscribe");

    private final Settings s;

    public ModeGuard(Settings s) {
        this.s = s;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(this);
    }

    @Override
    public boolean preHandle(HttpServletRequest req, HttpServletResponse res, Object handler) throws IOException {
        String path = new UrlPathHelper().getPathWithinApplication(req);
        boolean publicRoute = PUBLIC_ROUTES.contains(path);
        boolean api = publicRoute || path.startsWith("/api/") || path.startsWith("/auth/");
        if (api && publicRoute != s.isPublic()) {
            res.setStatus(404);
            res.setContentType("application/json; charset=utf-8");
            res.getOutputStream().write("{\"error\":\"not found\"}".getBytes(StandardCharsets.UTF_8));
            return false;
        }
        return true;
    }
}
