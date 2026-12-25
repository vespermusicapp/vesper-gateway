FROM eclipse-temurin:21-jdk AS build
WORKDIR /src
COPY . .
RUN chmod +x gradlew && ./gradlew --no-daemon installDist
FROM eclipse-temurin:21-jre
WORKDIR /app
COPY --from=build /src/build/install/vesper-gateway/ /app/
EXPOSE 8080
ENTRYPOINT ["/app/bin/vesper-gateway"]
