# syntax=docker/dockerfile:1
FROM maven:3.9-eclipse-temurin-21 AS build
# 社内プロキシ等の追加 CA が必要な場合のみ: --secret id=extra_ca,src=<ca.pem>
ARG MAVEN_OPTS=""
ENV MAVEN_OPTS=${MAVEN_OPTS}
RUN --mount=type=secret,id=extra_ca,required=false \
    if [ -f /run/secrets/extra_ca ]; then \
      mkdir -p /tmp/ca && cd /tmp/ca && \
      awk '/BEGIN CERTIFICATE/{n++} {print > ("ca-" n ".pem")}' /run/secrets/extra_ca && \
      for f in ca-*.pem; do \
        keytool -importcert -noprompt -cacerts -storepass changeit -alias "extra-$f" -file "$f" >/dev/null; \
      done; \
    fi
WORKDIR /src
COPY pom.xml .
RUN --mount=type=cache,target=/root/.m2 mvn -B -q dependency:go-offline
COPY src ./src
RUN --mount=type=cache,target=/root/.m2 mvn -B -q package -DskipTests

FROM eclipse-temurin:21-jre
WORKDIR /app
COPY --from=build /src/target/fcm-test-app.jar app.jar
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
