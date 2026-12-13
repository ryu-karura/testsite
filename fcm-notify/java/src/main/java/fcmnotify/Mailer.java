package fcmnotify;

import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeMessage;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import org.springframework.mail.javamail.JavaMailSenderImpl;
import org.springframework.mail.javamail.MimeMessageHelper;

/** OTP メール送信（SMTP）。SMTP_URL の値はログに出さない。 */
public final class Mailer {
    private static final String HINT = "形式: smtps://ユーザー%40gmail.com:アプリパスワード@smtp.gmail.com:465（ユーザー名の @ は %40）";

    private final JavaMailSenderImpl sender;

    private Mailer(JavaMailSenderImpl sender) {
        this.sender = sender;
    }

    /** SMTP_URL を検査して Mailer を作る。空・不正なら null（不正のときは理由だけをログに出す）。 */
    public static Mailer fromUrl(String raw, boolean quiet) {
        if (raw == null || raw.isEmpty()) {
            return null;
        }
        URI u;
        try {
            u = new URI(raw);
        } catch (URISyntaxException e) {
            if (!quiet) {
                Support.log("[auth] SMTP_URL の形式が不正です（値は表示しません）。" + HINT);
            }
            return null;
        }
        List<String> problems = new ArrayList<>();
        String scheme = u.getScheme();
        if (!"smtp".equals(scheme) && !"smtps".equals(scheme)) {
            problems.add("スキームが smtp:// / smtps:// ではない");
        }
        if (u.getHost() == null || u.getHost().isEmpty()) {
            problems.add("ホスト名が空（ユーザー名の @ を %40 にしていない、またはポートが数字でない）");
        }
        String user = "";
        String pass = "";
        String info = u.getRawUserInfo();
        if (info != null) {
            int colon = info.indexOf(':');
            user = decode(colon < 0 ? info : info.substring(0, colon));
            pass = colon < 0 ? "" : decode(info.substring(colon + 1));
        }
        if (user.isEmpty() != pass.isEmpty()) {
            problems.add("ユーザー名とパスワードは両方指定するか、両方省略する");
        }
        if (!problems.isEmpty()) {
            if (!quiet) {
                Support.log("[auth] SMTP_URL の形式が不正です: " + String.join(" / ", problems) + "。" + HINT);
            }
            return null;
        }
        boolean secure = "smtps".equals(scheme);
        int port = u.getPort() > 0 ? u.getPort() : (secure ? 465 : 587);
        JavaMailSenderImpl s = new JavaMailSenderImpl();
        s.setHost(u.getHost());
        s.setPort(port);
        s.setProtocol(scheme);
        s.setDefaultEncoding("UTF-8");
        Properties p = s.getJavaMailProperties();
        p.put("mail." + scheme + ".timeout", "15000");
        p.put("mail." + scheme + ".connectiontimeout", "15000");
        p.put("mail." + scheme + ".writetimeout", "15000");
        if (!secure) {
            p.put("mail.smtp.starttls.enable", "true");
        }
        if (!user.isEmpty()) {
            s.setUsername(user);
            s.setPassword(pass);
            p.put("mail." + scheme + ".auth", "true");
        }
        if (!quiet) {
            String who = user.isEmpty() ? "" : Support.maskEmail(user) + "@";
            Support.log("[auth] SMTP: " + scheme + "://" + who + u.getHost() + ":" + port);
        }
        return new Mailer(s);
    }

    private static String decode(String s) {
        return URLDecoder.decode(s.replace("+", "%2B"), StandardCharsets.UTF_8);
    }

    public void send(String from, String to, String subject, String text) throws Exception {
        MimeMessage msg = sender.createMimeMessage();
        MimeMessageHelper h = new MimeMessageHelper(msg, false, "UTF-8");
        InternetAddress[] parsed = InternetAddress.parse(from);
        h.setFrom(parsed.length > 0 ? parsed[0] : new InternetAddress("no-reply@localhost"));
        h.setTo(to);
        h.setSubject(subject);
        h.setText(text, false);
        sender.send(msg);
    }
}
