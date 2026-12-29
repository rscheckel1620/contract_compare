FROM eclipse-temurin:21-jdk-alpine AS dependencies
WORKDIR /workspace
COPY backend/mvnw backend/pom.xml ./
COPY backend/.mvn .mvn
RUN chmod +x mvnw
RUN --mount=type=cache,target=/root/.m2 ./mvnw -B -q dependency:go-offline
FROM dependencies AS build
COPY backend/src src
RUN --mount=type=cache,target=/root/.m2 ./mvnw -B -q verify

FROM eclipse-temurin:21-jre-noble
WORKDIR /app
RUN groupadd --gid 10001 app && useradd --uid 10001 --gid app --no-create-home app
COPY --from=build /workspace/target/contract-compare-0.1.0.jar /app/application.jar
COPY --from=build /workspace/target/classes/org/contractcompare/HealthProbe.class /app/org/contractcompare/HealthProbe.class
USER 10001:10001
EXPOSE 8080
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=65", "-jar", "/app/application.jar"]

