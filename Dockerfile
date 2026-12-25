FROM eclipse-temurin:21-jdk AS build
WORKDIR /src
COPY gradlew build.gradle.kts settings.gradle.kts ./
COPY gradle/wrapper ./gradle/wrapper
COPY src ./src
RUN sh gradlew --no-daemon installDist

FROM eclipse-temurin:21-jre
COPY --from=build /src/build/install/vesper-gateway /opt/vesper
USER 10001
EXPOSE 8080
ENTRYPOINT ["/opt/vesper/bin/vesper-gateway"]
