# Imagem de uma réplica. A mesma imagem serve para as 6 réplicas: o que as distingue
# são as variáveis de ambiente definidas no docker-compose.yml.
#
# Build em duas fases: a primeira compila com Maven (não é preciso Java nem Maven
# instalados na máquina), a segunda só leva o JRE e o .jar.

# ---- Fase 1: compilar ----
FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /build
# Copiar o pom primeiro: as dependências ficam em cache enquanto o pom não mudar.
# A cache do ~/.m2 é partilhada entre builds, por isso acrescentar uma dependência ao
# pom só descarrega essa dependência e não todas outra vez.
COPY pom.xml .
RUN --mount=type=cache,target=/root/.m2 mvn -q -B dependency:go-offline
COPY src ./src
RUN --mount=type=cache,target=/root/.m2 mvn -q -B package -DskipTests

# ---- Fase 2: executar ----
FROM eclipse-temurin:21-jre
RUN apt-get update \
    && apt-get install -y --no-install-recommends curl \
    && rm -rf /var/lib/apt/lists/*
WORKDIR /app
COPY --from=build /build/target/*.jar app.jar
# Armazenamento local da réplica (montado como volume próprio no Compose).
RUN mkdir -p /data
VOLUME /data
# 8080: API REST. 9000: canais TCP entre réplicas do mesmo shard.
EXPOSE 8080 9000
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
