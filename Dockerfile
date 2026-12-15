FROM maven:3.9-eclipse-temurin-21 AS build

WORKDIR /workspace

COPY pom.xml ./
COPY fraud-domain/pom.xml fraud-domain/pom.xml
COPY fraud-service/pom.xml fraud-service/pom.xml
COPY fraud-domain/src fraud-domain/src
COPY fraud-service/src fraud-service/src

RUN mvn -B -ntp -pl fraud-service -am package -Dmaven.test.skip=true

FROM eclipse-temurin:21-jre

RUN groupadd --system --gid 10001 app \
    && useradd --system --uid 10001 --gid app --home-dir /app --shell /usr/sbin/nologin app \
    && mkdir -p /app

WORKDIR /app

COPY --from=build --chown=10001:10001 /workspace/fraud-service/target/fraud-service-1.0.0.jar /app/app.jar

USER 10001

ENV JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=75.0"

EXPOSE 8080

ENTRYPOINT ["java", "-jar", "/app/app.jar"]
