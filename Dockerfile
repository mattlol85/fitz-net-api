# Build stage - glibc (not alpine) because the protoc binary that compiles src/main/proto needs it
FROM eclipse-temurin:21-jdk AS build
WORKDIR /app
COPY gradlew .
COPY gradle gradle
COPY build.gradle.kts .
COPY settings.gradle.kts .
COPY gradle.properties .
COPY src src
RUN chmod +x ./gradlew
RUN ./gradlew bootJar --no-daemon

# Runtime stage
FROM eclipse-temurin:21-jre-alpine
WORKDIR /app
COPY --from=build /app/build/libs/*.jar app.jar
# OpenTelemetry Java agent: spans for HTTP, gRPC and MongoDB without code changes. Off unless the
# deployment sets OTEL_JAVAAGENT_ENABLED=true and an OTLP endpoint (Fitz-Net docs/tracing.md).
# To upgrade, change the version and the checksum together.
ADD --checksum=sha256:da44154cea128257779c8a782b9651fd7c0c6aa177cd3810f9a867ac8509555d \
    https://github.com/open-telemetry/opentelemetry-java-instrumentation/releases/download/v2.34.0/opentelemetry-javaagent.jar \
    opentelemetry-javaagent.jar
ENV OTEL_JAVAAGENT_ENABLED=false
# 8080 HTTP, 9090 gRPC
EXPOSE 8080 9090
ENTRYPOINT ["java", "-javaagent:/app/opentelemetry-javaagent.jar", "-jar", "app.jar"]

