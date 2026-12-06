# Build context: repository root.  docker build -f apps/limiter-service/Dockerfile .
FROM eclipse-temurin:21-jdk AS build
WORKDIR /src
COPY mvnw pom.xml ./
COPY .mvn .mvn
COPY apps/limiter-service/pom.xml apps/limiter-service/pom.xml
COPY packages/spring-boot-starter/pom.xml packages/spring-boot-starter/pom.xml
COPY examples/spring-demo/pom.xml examples/spring-demo/pom.xml
RUN chmod +x mvnw && ./mvnw -pl apps/limiter-service -am dependency:go-offline -q || true
COPY apps/limiter-service/src apps/limiter-service/src
RUN ./mvnw -pl apps/limiter-service -am -DskipTests package

FROM eclipse-temurin:21-jre
WORKDIR /app
RUN useradd --system --uid 10001 throttlekit
COPY --from=build /src/apps/limiter-service/target/limiter-service.jar app.jar
USER throttlekit
EXPOSE 8080 8081
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75", "-jar", "/app/app.jar"]
