FROM maven:3.9.11-eclipse-temurin-25 AS build

WORKDIR /app
COPY pom.xml .
COPY src/ src/
RUN --mount=type=cache,target=/root/.m2 mvn -B --no-transfer-progress package

FROM eclipse-temurin:25-jre-alpine

WORKDIR /app
COPY --from=build /app/target/dissemination-lab-java-*.jar app.jar

ENTRYPOINT ["java", "-jar", "/app/app.jar"]
CMD ["--source-crash", "3", "--out", "/results"]
