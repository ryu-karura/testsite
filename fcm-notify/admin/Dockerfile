# syntax=docker/dockerfile:1
# 管理サーバー（ビルドコンテキストは fcm-notify/admin/）
#   target standalone: java -jar で単独起動
#   target tomcat:     Tomcat 9 に ROOT.war として配置
FROM maven:3.9-eclipse-temurin-17 AS build
WORKDIR /build
COPY pom.xml ./
COPY src ./src
RUN --mount=type=cache,target=/root/.m2 mvn -q -B -ntp package -DskipTests

FROM eclipse-temurin:17-jre AS standalone
RUN useradd --system --home /srv/fcm-notify app && mkdir -p /data && chown app /data
COPY --from=build /build/target/fcm-notify-admin.war /srv/fcm-notify/
ENV DATA_DIR=/data
USER app
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "/srv/fcm-notify/fcm-notify-admin.war"]

FROM tomcat:9.0-jre17 AS tomcat
RUN rm -rf /usr/local/tomcat/webapps/* \
 && useradd --system app && mkdir -p /data && chown -R app /data /usr/local/tomcat
COPY --from=build --chown=app /build/target/fcm-notify-admin.war /usr/local/tomcat/webapps/ROOT.war
ENV DATA_DIR=/data
USER app
EXPOSE 8080
