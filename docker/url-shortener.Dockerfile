FROM eclipse-temurin:25-jdk AS build
WORKDIR /src
COPY url-shortener/ .
RUN ./gradlew --no-daemon bootJar

FROM eclipse-temurin:25-jre
RUN useradd --uid 10001 app
USER app
COPY --from=build /src/build/libs/url-shortener.jar /app.jar
EXPOSE 8080
HEALTHCHECK --interval=5s --timeout=3s --start-period=60s --retries=5 CMD ["bash", "-c", \
    "exec 3<>/dev/tcp/127.0.0.1/8080 && printf 'GET /actuator/health HTTP/1.0\\r\\n\\r\\n' >&3 && grep -q UP <&3"]
ENTRYPOINT ["java", "-jar", "/app.jar"]
