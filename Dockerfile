# syntax=docker/dockerfile:1

FROM eclipse-temurin:21-jdk AS build
WORKDIR /build

# The wrapper, so the image is built with the same Maven as CI.
COPY .mvn .mvn
COPY mvnw pom.xml ./
COPY src/main src/main
# The cache mount keeps downloaded dependencies between builds, outside the image. Tests run in CI: they need Docker.
RUN --mount=type=cache,target=/root/.m2 ./mvnw -B -ntp package -Dmaven.test.skip=true

# One directory per layer, most stable first, so a code change does not ship the dependencies again.
RUN mv target/meterpay-*.jar app.jar \
    && java -Djarmode=tools -jar app.jar extract --layers --destination layers

# Not the alpine variant: Kafka's native compression libraries need glibc.
FROM eclipse-temurin:21-jre
WORKDIR /app

# A number, so an orchestrator can tell that it is not root. The app owns no file here and needs to write none.
USER 10001:10001

COPY --from=build /build/layers/dependencies/ ./
COPY --from=build /build/layers/spring-boot-loader/ ./
COPY --from=build /build/layers/snapshot-dependencies/ ./
COPY --from=build /build/layers/application/ ./

EXPOSE 8080

# Asks from inside the container, so it works whether or not the management port is open to the network (DESIGN 17.20).
HEALTHCHECK --interval=10s --timeout=3s --start-period=180s --retries=3 \
    CMD curl -fsS "http://localhost:${MANAGEMENT_PORT:-8081}/actuator/health/readiness" || exit 1

# The JVM is process 1, so it gets the stop signal and shuts down cleanly. More options: JAVA_TOOL_OPTIONS.
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75", "-XX:+ExitOnOutOfMemoryError", "-jar", "app.jar"]
