# syntax=docker/dockerfile:1
# fcm-notify Java バックエンド（Spring Boot の実行可能 WAR。ビルドコンテキストは fcm-notify/）
#   target standalone: java -jar fcm-notify.war（組み込み Tomcat）
#   target tomcat:     Tomcat の webapps/ROOT.war として配置
FROM maven:3.9-eclipse-temurin-17 AS build
WORKDIR /build/java
# 依存は BuildKit のキャッシュに置く（dependency:go-offline は Jackson の SNAPSHOT 版を解決しようとして失敗するため使わない）
COPY java/pom.xml ./
COPY frontend /build/frontend
COPY java/src ./src
RUN --mount=type=cache,target=/root/.m2 mvn -q -B -ntp package -DskipTests

FROM eclipse-temurin:17-jre AS standalone
RUN useradd --system --home /srv/fcm-notify app && mkdir -p /data && chown app /data
COPY --from=build /build/java/target/fcm-notify.war /srv/fcm-notify/fcm-notify.war
ENV DATA_DIR=/data
USER app
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "/srv/fcm-notify/fcm-notify.war"]

# 同じ WAR を 2 つのコンテキストに配置する: /（利用者用、APP_MODE=public）と /admin/（管理者用、APP_MODE=admin）
FROM tomcat:9.0-jre17 AS tomcat
RUN rm -rf /usr/local/tomcat/webapps/* \
 && useradd --system app && mkdir -p /data /usr/local/tomcat/conf/Catalina/localhost \
 && for c in ROOT:public admin:admin; do \
      printf '<Context docBase="/srv/fcm-notify/fcm-notify.war">\n  <Parameter name="APP_MODE" value="%s" override="false"/>\n</Context>\n' "${c#*:}" \
        > "/usr/local/tomcat/conf/Catalina/localhost/${c%%:*}.xml"; \
    done \
 && chown -R app /data /usr/local/tomcat
COPY --from=build --chown=app /build/java/target/fcm-notify.war /srv/fcm-notify/fcm-notify.war
ENV DATA_DIR=/data
USER app
EXPOSE 8080
