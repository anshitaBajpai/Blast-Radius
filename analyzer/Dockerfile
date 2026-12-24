# The analyzer as a container, so the project runs with no Java or Maven installed.
# docker-compose.yml builds and starts it; see the README.

# ---- Build: compile the jar with Maven ----
FROM maven:3.9-eclipse-temurin-25 AS build
WORKDIR /build
COPY pom.xml .
COPY src ./src
# The cache keeps downloaded dependencies between builds.
RUN --mount=type=cache,target=/root/.m2 mvn -B -q package -DskipTests

# ---- Run: only a Java runtime, git and the jar ----
FROM eclipse-temurin:25-jre

# The analyzer runs git to read history, compare commits and clone repositories.
RUN apt-get update \
 && apt-get install -y --no-install-recommends git \
 && rm -rf /var/lib/apt/lists/*

# The source code is mounted from the host, so git must trust a folder owned by another user.
# autocrlf=input: files checked out on Windows end in CRLF; without this, git would see every file as changed.
RUN git config --system --add safe.directory '*' \
 && git config --system core.autocrlf input \
 && git config --system core.safecrlf false

RUN useradd --system --create-home app \
 && mkdir -p /data/workspace \
 && chown -R app /data
USER app

COPY --from=build /build/target/analyzer-*.jar /app/analyzer.jar

# The project folder is mounted here: demo-services/, knowledge-base/, .git and an optional config/application.yml.
WORKDIR /repo
ENV ANALYZER_WORKSPACE_FOLDER=/data/workspace
EXPOSE 8080
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75", "-jar", "/app/analyzer.jar"]
