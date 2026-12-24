# Multi-stage build tuned for Render Free Tier (512 MB RAM, Docker, dynamic $PORT)
# Uses Ubuntu/glibc JRE (not Alpine/musl) because Firebase Admin / Firestore gRPC uses native BoringSSL (glibc).
FROM maven:3.9.9-eclipse-temurin-21 AS build
WORKDIR /app
COPY pom.xml .
RUN mvn -q -B dependency:go-offline
COPY src ./src
RUN mvn -q -B package -DskipTests

FROM eclipse-temurin:21-jre-jammy
WORKDIR /app
COPY --from=build /app/target/twiggy-genie-1.0.0.jar app.jar
ENV PORT=10000
EXPOSE 10000
ENTRYPOINT ["java", "-XX:+UseSerialGC", "-Xss512k", "-XX:MaxMetaspaceSize=128m", "-Xmx256m", "-jar", "app.jar"]
