# The full JDK stays in the image, because the orchestrator compiles and tests the code that agents write.
FROM eclipse-temurin:25-jdk
RUN useradd --create-home --uid 10001 app && mkdir -p /app/var && chown -R app /app
USER app
WORKDIR /app

COPY --chown=app gradlew build.gradle settings.gradle sdlc ./
COPY --chown=app gradle gradle
COPY --chown=app src src
RUN ./gradlew --no-daemon bootJar

COPY --chown=app scenarios scenarios
# Download the service's libraries now, so replay runs need no network at all.
RUN cp -R scenarios/ambiguous/baseline /tmp/warm && cd /tmp/warm && ./gradlew --no-daemon test bootJar && rm -rf /tmp/warm

VOLUME /app/var
ENTRYPOINT ["./sdlc"]
