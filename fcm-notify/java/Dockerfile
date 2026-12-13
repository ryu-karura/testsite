# fcm-notify Java バックエンド（Spring Boot の実行可能 WAR。ビルドコンテキストは fcm-notify/）
#   target standalone: java -jar fcm-notify.war（組み込み Tomcat）
#   target tomcat:     Tomcat の webapps/ROOT.war として配置
FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /build/java
COPY java/pom.xml ./
RUN mvn -q -B dependency:go-offline
COPY frontend /build/frontend
COPY java/src ./src
RUN mvn -q -B package -DskipTests

FROM eclipse-temurin:21-jre AS standalone
RUN useradd --system --home /srv/fcm-notify app && mkdir -p /data && chown app /data
COPY --from=build /build/java/target/fcm-notify.war /srv/fcm-notify/fcm-notify.war
ENV DATA_DIR=/data
USER app
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "/srv/fcm-notify/fcm-notify.war"]

FROM tomcat:11.0-jre21 AS tomcat
RUN rm -rf /usr/local/tomcat/webapps/* \
 && useradd --system app && mkdir -p /data && chown -R app /data /usr/local/tomcat
COPY --from=build --chown=app /build/java/target/fcm-notify.war /usr/local/tomcat/webapps/ROOT.war
ENV DATA_DIR=/data
USER app
EXPOSE 8080
