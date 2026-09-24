FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /workspace
COPY backend-server ./backend-server
COPY load-balancer ./load-balancer
RUN mvn -B -DskipTests -f backend-server/pom.xml package \
    && mvn -B -DskipTests -f load-balancer/pom.xml package

FROM eclipse-temurin:21-jre
WORKDIR /app/load-balancer
COPY --from=build /workspace/backend-server/target/backend-server-0.0.1-SNAPSHOT.jar /app/backend-server/target/backend-server-0.0.1-SNAPSHOT.jar
COPY --from=build /workspace/load-balancer/target/load-balancer-0.0.1-SNAPSHOT.jar /app/load-balancer/target/load-balancer-0.0.1-SNAPSHOT.jar
COPY deploy/container-entrypoint.sh /app/container-entrypoint.sh
RUN chmod +x /app/container-entrypoint.sh
EXPOSE 8080
ENTRYPOINT ["/app/container-entrypoint.sh"]
