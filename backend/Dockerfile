FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /app
COPY pom.xml .
COPY src ./src
RUN mvn -B -Dstyle.color=never package
FROM eclipse-temurin:21-jre
WORKDIR /app
COPY --from=build /app/target/payshield-1.0.0.jar app.jar
EXPOSE 8080
ENTRYPOINT ["java","-jar","/app/app.jar"]
