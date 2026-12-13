package fcmnotify;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.web.servlet.support.SpringBootServletInitializer;

/**
 * fcm-notify Java バックエンド。仕様: docs/fcm-notify/01-api.md
 *
 * <ul>
 *   <li>単独起動: {@code java -jar fcm-notify.war}（組み込み Tomcat）</li>
 *   <li>WAR 配置: Tomcat などの webapps/ に置く（{@link SpringBootServletInitializer} 経由で起動）</li>
 * </ul>
 */
@SpringBootApplication
public class Application extends SpringBootServletInitializer {

    public static void main(String[] args) {
        SpringApplication.run(Application.class, args);
    }

    @Override
    protected SpringApplicationBuilder configure(SpringApplicationBuilder builder) {
        return builder.sources(Application.class);
    }
}
