FROM eclipse-temurin:25-jre
WORKDIR /app
COPY worknexus-api/target/worknexus-api-0.1.0-SNAPSHOT.jar /app/app.jar
EXPOSE 8080
ENTRYPOINT ["java","-jar","/app/app.jar"]
