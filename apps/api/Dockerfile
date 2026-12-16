FROM maven:3.9-eclipse-temurin-17 AS build
WORKDIR /src
COPY pom.xml .
# Downloads do Maven falham de vez em quando por rede (POM pai não resolvido). Tenta de novo, com espera, antes de falhar o build.
ENV MVN_REDE="-B -q -Dmaven.wagon.http.retryHandler.count=5 -Dmaven.wagon.httpconnectionManager.ttlSeconds=30 -Dmaven.wagon.http.pool=false"
RUN for t in 1 2 3 4; do mvn $MVN_REDE dependency:go-offline && exit 0; echo "go-offline falhou (tentativa $t de 4)"; sleep $((t * 10)); done; exit 1
COPY src ./src
RUN for t in 1 2 3; do mvn $MVN_REDE -DskipTests package && exit 0; echo "package falhou (tentativa $t de 3)"; sleep $((t * 10)); done; exit 1

FROM eclipse-temurin:17-jre
RUN useradd --system --uid 10001 app
WORKDIR /app
COPY --from=build /src/target/mercadinho-api-*.jar app.jar
USER app
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
