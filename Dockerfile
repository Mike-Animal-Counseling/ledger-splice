FROM eclipse-temurin:25-jre-alpine AS runtime
WORKDIR /app
USER 10001:10001
EXPOSE 8090
ENTRYPOINT ["java","-XX:MaxRAMPercentage=65","-jar","/app/app.jar"]

FROM runtime AS prebuilt
COPY --chmod=0444 target/ledger-splice-0.1.0.jar app.jar

FROM maven:3.9-eclipse-temurin-25-alpine AS build
WORKDIR /src
COPY pom.xml .
COPY src src
RUN mvn -B -ntp -DskipTests package

FROM runtime AS release
COPY --from=build --chmod=0444 /src/target/ledger-splice-0.1.0.jar app.jar
