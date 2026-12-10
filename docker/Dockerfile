# syntax=docker/dockerfile:1
# Multi-stage build of the cricket-auction service. Build context: the repository root.
#   docker build -f docker/Dockerfile -t cricket-auction:dev .

FROM eclipse-temurin:25-jdk AS build
WORKDIR /src
COPY .mvn/ .mvn/
COPY mvnw pom.xml ./
COPY cricket-auction/pom.xml cricket-auction/
COPY integration-tests/pom.xml integration-tests/
COPY functional-tests/pom.xml functional-tests/
RUN --mount=type=cache,target=/root/.m2 ./mvnw -B -q -pl cricket-auction -am dependency:resolve dependency:resolve-plugins
COPY cricket-auction/src/ cricket-auction/src/
RUN --mount=type=cache,target=/root/.m2 ./mvnw -B -q -pl cricket-auction -am package -DskipTests \
 && java -Djarmode=tools -jar cricket-auction/target/cricket-auction.jar extract --layers --launcher --destination /extracted

FROM eclipse-temurin:25-jre
RUN groupadd --system app && useradd --system --gid app --no-create-home app
WORKDIR /app
# Layers from least to most frequently changed, for better image caching.
COPY --from=build /extracted/dependencies/ ./
COPY --from=build /extracted/spring-boot-loader/ ./
COPY --from=build /extracted/snapshot-dependencies/ ./
COPY --from=build /extracted/application/ ./
USER app
EXPOSE 8080
ENV JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=75 -XX:+ExitOnOutOfMemoryError"
ENTRYPOINT ["java", "org.springframework.boot.loader.launch.JarLauncher"]
