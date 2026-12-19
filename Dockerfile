FROM eclipse-temurin:21-jdk AS build
WORKDIR /src
COPY gradlew .
COPY gradle/wrapper gradle/wrapper
COPY app/src/main/java/in/nishantapps/vesper/integration/mcp/protocol/ app/src/main/java/in/nishantapps/vesper/integration/mcp/protocol/
COPY mcp-gateway mcp-gateway
RUN sh gradlew --no-daemon -p mcp-gateway installDist

FROM eclipse-temurin:21-jre
COPY --from=build /src/mcp-gateway/build/install/vesper-gateway /opt/vesper
USER 10001
EXPOSE 8080
ENTRYPOINT ["/opt/vesper/bin/vesper-gateway"]
