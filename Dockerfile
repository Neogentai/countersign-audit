# syntax=docker/dockerfile:1

# ---- build: the reviewer needs only Docker (no JDK or Maven on the host) ------------------------
FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /src
# pom.xml first so the dependency layer is cached until the pom changes.
COPY pom.xml .
RUN --mount=type=cache,target=/root/.m2 mvn -B -q dependency:go-offline || true
COPY src/main/ src/main/
RUN --mount=type=cache,target=/root/.m2 mvn -B package -Dmaven.test.skip=true

# ---- runtime: Red Hat UBI 10 OpenJDK 21 JRE, non-root (uid 185), same layout as Quarkus' Dockerfile.jvm
FROM registry.access.redhat.com/ubi10/openjdk-21-runtime:1.24
ENV LANGUAGE='en_US:en'
# Quarkus fast-jar: lib/ changes rarely, app/ every build, so rebuilds reuse the big layer.
COPY --from=build --chown=185 /src/target/quarkus-app/lib/ /deployments/lib/
COPY --from=build --chown=185 /src/target/quarkus-app/*.jar /deployments/
COPY --from=build --chown=185 /src/target/quarkus-app/app/ /deployments/app/
COPY --from=build --chown=185 /src/target/quarkus-app/quarkus/ /deployments/quarkus/
EXPOSE 8080
USER 185
ENV JAVA_OPTS_APPEND="-Dquarkus.http.host=0.0.0.0 -Djava.util.logging.manager=org.jboss.logmanager.LogManager -XX:+ExitOnOutOfMemoryError"
ENV JAVA_MAX_MEM_RATIO=75
ENV JAVA_APP_JAR="/deployments/quarkus-run.jar"
ENTRYPOINT [ "/opt/jboss/container/java/run/run-java.sh" ]
