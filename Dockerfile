FROM eclipse-temurin:21-jre-noble@sha256:d8c4be3c3bfbb003cf84ce7ad32dd73533cee8f21bd8a0a1f9a38eaddcdfd443

WORKDIR /app
COPY --chown=10001:10001 apps/server/build/libs/server-0.0.1-SNAPSHOT.jar /app/app.jar
COPY --chown=10001:10001 apps/server/build/maintenance/maintenance.jar /app/maintenance.jar
COPY --chown=10001:10001 apps/server/build/maintenance/mysql-driver.jar /app/mysql-driver.jar
COPY --chmod=0555 deploy/healthcheck.sh /app/healthcheck.sh
USER 10001:10001
EXPOSE 8080
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=60", "-XX:+ExitOnOutOfMemoryError", "-Duser.timezone=UTC", "-jar", "/app/app.jar"]
