# 빌드 컨텍스트: momo-backend/ — 프로젝트의 Java 21·Gradle Wrapper를 유지합니다.
FROM eclipse-temurin:21-jdk AS build
WORKDIR /app

COPY gradlew settings.gradle build.gradle ./
COPY gradle/ ./gradle/
# Windows 원본은 수정하지 않고 이미지 내부 복사본의 CRLF·실행권한만 보정합니다.
RUN sed -i 's/\r$//' gradlew && chmod +x gradlew
RUN ./gradlew --no-daemon dependencies

COPY src/ ./src/
# 컨텍스트의 기존 build/는 제외하고 bootJar 결과만 새로 생성합니다.
# 애플리케이션 기동이나 DB 연결은 수행하지 않습니다.
RUN ./gradlew --no-daemon bootJar

FROM eclipse-temurin:21-jre AS runtime
WORKDIR /app
COPY --from=build /app/build/libs/*.jar /app/app.jar

# Firebase JSON·.env는 복사하지 않습니다. 다음 단계에서 runtime 주입·마운트합니다.
# 기존 Hibernate·서버 설정은 변경하지 않습니다.
EXPOSE 8111
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
