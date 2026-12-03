FROM eclipse-temurin:25-jre-alpine@sha256:69c2a26e9894016e274c880fa542956d005b3755f84db765145185e87405bd89 AS runtime
WORKDIR /app
USER 10001:10001
EXPOSE 8090
ENTRYPOINT ["java","-XX:MaxRAMPercentage=65","-jar","/app/app.jar"]

FROM runtime AS prebuilt
COPY --chmod=0444 target/ledger-splice-0.1.0.jar app.jar

FROM maven:3.9-eclipse-temurin-25-alpine@sha256:781f1da87cd3d142e66e47cc149c4582a652fb7f574648206d1e956170c0dc90 AS build
WORKDIR /src
COPY pom.xml .
COPY src src
RUN mvn -B -ntp -DskipTests package

FROM runtime AS release
COPY --from=build --chmod=0444 /src/target/ledger-splice-0.1.0.jar app.jar
