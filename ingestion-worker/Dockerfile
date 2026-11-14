# syntax=docker/dockerfile:1
# Multi-stage build: compile with the JDK, run on a slim JRE as a non-root user.
# Multi-arch (linux/amd64 + linux/arm64, see /docker-bake.hcl): the build stage always runs on the
# builder's own platform ($BUILDPLATFORM) because the jar is platform-independent, so only the small
# runtime stage is emulated (QEMU) when building the other architecture.
FROM --platform=$BUILDPLATFORM eclipse-temurin:21.0.13_9-jdk-noble AS build
WORKDIR /workspace
COPY .mvn/ .mvn/
COPY mvnw pom.xml ./
RUN chmod +x mvnw && ./mvnw -B -q dependency:go-offline
COPY src/ src/
RUN ./mvnw -B -q package -DskipTests && \
    java -Djarmode=tools -jar target/*.jar extract --layers --launcher --destination target/extracted

FROM eclipse-temurin:21.0.13_9-jre-noble
RUN apt-get update && apt-get install -y --no-install-recommends wget && rm -rf /var/lib/apt/lists/* && \
    useradd --system --uid 10001 --home /app app
WORKDIR /app
COPY --from=build /workspace/target/extracted/dependencies/ ./
COPY --from=build /workspace/target/extracted/spring-boot-loader/ ./
COPY --from=build /workspace/target/extracted/snapshot-dependencies/ ./
COPY --from=build /workspace/target/extracted/application/ ./
# Numeric, so Kubernetes can verify runAsNonRoot.
USER 10001:10001
EXPOSE 8081
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75", "org.springframework.boot.loader.launch.JarLauncher"]
