# Runtime-only Dockerfile for Azure VPS (/home/azureuser/app/Dockerfile)
# GitHub Actions builds the Spring Boot fat JAR and uploads it to ~/app/target/*.jar
FROM eclipse-temurin:21-jre-alpine
WORKDIR /app
COPY target/*.jar app.jar
EXPOSE 8080
ENTRYPOINT ["java", "-XX:+UseContainerSupport", "-jar", "app.jar"]
