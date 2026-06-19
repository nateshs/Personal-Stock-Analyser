# ── Stage 1: Build ─────────────────────────────────────────────────────
FROM eclipse-temurin:17-jdk-alpine AS build

WORKDIR /workspace

COPY pom.xml .
COPY src src

# Install Maven
RUN apk add --no-cache maven && \
    mvn package -DskipTests -q

# ── Stage 2: Runtime ────────────────────────────────────────────────────
FROM eclipse-temurin:17-jre-alpine

WORKDIR /app

# Create non-root user
RUN addgroup -S appgroup && adduser -S appuser -G appgroup
USER appuser

# Copy built jar
COPY --from=build /workspace/target/*.jar app.jar

# Data directory for H2 file (if not using PostgreSQL)
VOLUME /app/data

EXPOSE 8080

ENV SPRING_PROFILES_ACTIVE=prod
ENV JAVA_OPTS="-Xmx512m -Xms256m"

ENTRYPOINT ["sh", "-c", "java $JAVA_OPTS -jar app.jar"]
