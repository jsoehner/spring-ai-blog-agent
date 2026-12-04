FROM eclipse-temurin:25-jdk-alpine AS builder
WORKDIR /app
ARG TRUSTED_OSS_CACHE_URL=""
ARG TRUSTED_OSS_MODE="virtual"
ENV TRUSTED_OSS_CACHE_URL=${TRUSTED_OSS_CACHE_URL}
ENV TRUSTED_OSS_MODE=${TRUSTED_OSS_MODE}
COPY gradlew .
COPY gradle gradle
COPY build.gradle settings.gradle ./

# Cache dependencies
RUN ./gradlew dependencies --no-daemon || true

COPY src src
RUN ./gradlew build -x test --no-daemon

FROM eclipse-temurin:25-jre-alpine
WORKDIR /app
ARG TRUSTED_OSS_CACHE_URL=""
ARG TRUSTED_OSS_MODE="virtual"

# Create a non-root user to run the app
RUN addgroup -S spring && adduser -S spring -G spring

RUN apk update && apk upgrade --no-cache && \
    apk add --no-cache git github-cli python3 py3-pip py3-requests && \
    if [ -n "$TRUSTED_OSS_CACHE_URL" ]; then \
        CACHE_URL="${TRUSTED_OSS_CACHE_URL%/}"; \
        CACHE_HOST="$(echo "$CACHE_URL" | sed -E 's|https?://([^/:]+).*|\1|')"; \
        pip install --no-cache-dir --break-system-packages \
            --index-url "${CACHE_URL}/pypi/${TRUSTED_OSS_MODE}/simple" \
            --trusted-host "$CACHE_HOST" \
            texthumanize; \
    else \
        pip install --no-cache-dir --break-system-packages texthumanize; \
    fi

COPY --from=builder --chown=spring:spring /app/build/libs/*.jar app.jar

# We will run the Spring Boot app on port 8080
EXPOSE 8080

USER spring:spring

ENTRYPOINT ["java", "--enable-native-access=ALL-UNNAMED", "-jar", "app.jar"]
