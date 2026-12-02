# Build with Gradle in Docker (requires Internet access to Maven Central).
FROM gradle:8.7-jdk17 AS build
WORKDIR /app
COPY build.gradle settings.gradle gradle.properties ./
RUN gradle dependencies --no-daemon || true
COPY src ./src
RUN gradle clean bootJar -x test --no-daemon

FROM eclipse-temurin:17-jre
WORKDIR /app
COPY --from=build /app/build/libs/*.jar app.jar
# SERVER_PORT also set by the Docker/Compose environment.
ENV SERVER_PORT=8085
EXPOSE 8085
ENTRYPOINT ["java", "-jar", "app.jar"]
