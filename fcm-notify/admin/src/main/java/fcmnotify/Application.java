package fcmnotify;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.autoconfigure.jdbc.DataSourceAutoConfiguration;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.web.servlet.support.SpringBootServletInitializer;

/**
 * 管理サーバー。仕様: docs/fcm-notify/requirements.md、設計: docs/fcm-notify/design.md
 *
 * <ul>
 *   <li>単独起動: {@code java -jar fcm-notify-admin.war}（組み込み Tomcat）</li>
 *   <li>WAR 配置: Tomcat 9 の webapps/ に置く</li>
 * </ul>
 */
@SpringBootApplication(exclude = DataSourceAutoConfiguration.class)
public class Application extends SpringBootServletInitializer {

    public static void main(String[] args) {
        SpringApplication.run(Application.class, args);
    }

    @Override
    protected SpringApplicationBuilder configure(SpringApplicationBuilder builder) {
        return builder.sources(Application.class);
    }
}
