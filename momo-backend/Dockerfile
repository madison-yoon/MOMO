# Java 21 / Spring Boot 실행 이미지
FROM eclipse-temurin:21-jdk AS build
WORKDIR /workspace

COPY gradlew settings.gradle build.gradle ./
COPY gradle ./gradle
RUN sed -i 's/\r$//' gradlew && chmod +x gradlew
RUN ./gradlew --no-daemon dependencies

COPY src ./src
RUN ./gradlew --no-daemon bootJar -x test \
    && mkdir -p /workspace/image \
    && JAR_FILE=$(find build/libs -maxdepth 1 -type f -name '*.jar' ! -name '*-plain.jar' | head -n 1) \
    && test -n "$JAR_FILE" \
    && cp "$JAR_FILE" /workspace/image/app.jar

FROM eclipse-temurin:21-jre
WORKDIR /app
RUN apt-get update \
    && apt-get install -y --no-install-recommends curl \
    && rm -rf /var/lib/apt/lists/* \
    && useradd --system --uid 10001 --create-home momo \
    && mkdir -p /app/momo-data/posters /app/momo-data/chat-images \
    && chown -R momo:momo /app
COPY --from=build --chown=momo:momo /workspace/image/app.jar /app/app.jar
COPY --chown=momo:momo --chmod=0444 docker/dns.security.properties /app/dns.security.properties
USER 10001:10001
EXPOSE 8111
ENV JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=75.0 -Dfile.encoding=UTF-8"
ENTRYPOINT ["java", "-Djava.security.properties=file:/app/dns.security.properties", "-jar", "/app/app.jar"]
