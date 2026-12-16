# Where the runtime image takes its jar from:
#   build    (default) compile it here, for local `docker build .` / compose
#   prebuilt copy an already-built jar from build/libs/ in the context; the
#            Publish Release workflow uses this so the jar is built only once
ARG JAR_SOURCE=build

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

# Prebuilt stage - only built when JAR_SOURCE=prebuilt
FROM scratch AS prebuilt
COPY build/libs/*.jar /app/build/libs/

FROM ${JAR_SOURCE} AS jar

# Runtime stage
FROM eclipse-temurin:21-jre-alpine
WORKDIR /app
COPY --from=jar /app/build/libs/*.jar app.jar
# 8080 HTTP, 9090 gRPC
EXPOSE 8080 9090
ENTRYPOINT ["java", "-jar", "app.jar"]
