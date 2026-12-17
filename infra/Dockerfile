FROM eclipse-temurin:21-jre-jammy
WORKDIR /app
COPY *.jar app.jar
USER 10001:10001
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=65", "-jar", "/app/app.jar"]
