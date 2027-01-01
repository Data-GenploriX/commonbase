# Production backend image for commonbase.
#
# Build from the repository root after producing the tested application jar:
#   mvn -B -ntp -DskipTests package
#   docker build -t commonbase-backend:local .
#
# The jar (including META-INF/build-info.properties and git.properties) is
# built before this image and copied as-is; the image does not compile code.
# The base image digest and this repository's commit are the production
# traceability anchors. Keep the tag and digest together when updating.
FROM eclipse-temurin:25-jre-jammy@sha256:61902da0fe68cdaaf5f17c467b2caefad3fe5c82c8de7bc5a994b6d3cb32c9d0

ARG VERSION=0.1.0-SNAPSHOT
ARG REVISION=unknown

LABEL org.opencontainers.image.title="commonbase-backend" \
      org.opencontainers.image.description="commonbase backend (Spring Boot)" \
      org.opencontainers.image.version="${VERSION}" \
      org.opencontainers.image.revision="${REVISION}" \
      org.opencontainers.image.source="https://github.com/Data-GenploriX/commonbase" \
      org.opencontainers.image.licenses="Apache-2.0"

RUN groupadd --gid 10001 --system commonbase \
    && useradd --uid 10001 --system --gid commonbase --home-dir /app \
       --shell /usr/sbin/nologin commonbase \
    && mkdir -p /app \
    && chown commonbase:commonbase /app

WORKDIR /app

# The build context must contain exactly the tested application jar (produced
# by Maven locally or downloaded from the CI backend-jar artifact).
COPY --chown=10001:10001 commonbase-app/target/commonbase-app-*.jar /app/commonbase-app.jar
# Distribution license and third-party notices (also packaged in the jar at
# META-INF/). Kept readable by the runtime user only.
COPY --chown=10001:10001 LICENSE THIRD-PARTY-NOTICES.md /app/licenses/

USER 10001:10001

# Safe default: the production profile enforces explicit JWT/bootstrap secrets
# (SecurityDefaultsGuard) and an explicit governance crypto key. Never bake
# credentials or create a .env inside this image.
ENV SPRING_PROFILES_ACTIVE=prod

EXPOSE 18080

HEALTHCHECK --interval=15s --timeout=5s --start-period=60s --retries=6 \
    CMD curl -fsS http://127.0.0.1:18080/actuator/health || exit 1

ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75.0", "-jar", "/app/commonbase-app.jar"]
