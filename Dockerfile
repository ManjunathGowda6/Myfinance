# Multi-stage Dockerfile for Render Free Tier (512MB RAM limit)
FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /app

COPY pom.xml .
RUN mvn dependency:go-offline -B

COPY src ./src
RUN mvn clean package -DskipTests -B

FROM eclipse-temurin:21-jre-alpine
WORKDIR /app

COPY --from=build /app/target/finance-rule-manager-1.0.0.jar app.jar

EXPOSE 8080

ENTRYPOINT ["java", "-Xmx384m", "-Xss256k", "-XX:+UseG1GC", "-XX:+UseStringDeduplication", "-jar", "app.jar"]
