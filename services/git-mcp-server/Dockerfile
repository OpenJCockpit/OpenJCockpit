# Read-only seed for the local Maven repository. CI passes the Maven cache of its verify job as build context
# `maven-repository` (--build-context), so the image build downloads nothing from Maven Central (HTTP 429 when
# parallel builds each fetch the full dependency set). Without it this empty stage is used.
FROM scratch AS maven-repository

FROM --platform=$BUILDPLATFORM maven:3.10-eclipse-temurin-25@sha256:b4410cb65ff3657c711920266bb61a6aa66604e844a60de1524410bf90c30a3e AS build
WORKDIR /workspace
COPY . .
RUN --mount=type=bind,from=maven-repository,target=/maven-repository \
    --mount=type=cache,target=/root/.m2/repository \
    mvn -pl services/git-mcp-server -am package -DskipTests --no-transfer-progress -Dmaven.repo.local.tail=/maven-repository

FROM eclipse-temurin:25-jre@sha256:9d77fb5aea608a432ba5d27f56955e785b8f7f2f646672f702d1c662d4de556c
WORKDIR /app
# Unprivileged user (same UID as embabel-agent-runtime). The only writable places are /tmp and the
# data directories below, which are created here so fresh volumes inherit the ownership.
RUN apt-get update \
    && apt-get install -y --no-install-recommends git \
    && rm -rf /var/lib/apt/lists/* \
    && useradd --system --uid 10001 --home-dir /app --shell /usr/sbin/nologin app \
    && mkdir -p /git-mcp-workspaces \
    && chown 10001:10001 /git-mcp-workspaces
COPY --from=build /workspace/services/git-mcp-server/target/*.jar app.jar
# HTTPS when a PEM certificate and key are mounted at /etc/openjcockpit/tls/tls.crt and tls.key, plain
# HTTP otherwise; or pass the PEM as TLS_CERT and TLS_KEY (services/docker/entrypoint.sh).
COPY --chmod=0755 services/docker/entrypoint.sh services/docker/healthcheck.sh /usr/local/bin/
# JGit writes filesystem-timestamp config to $XDG_CONFIG_HOME/jgit; /app is not writable
# for UID 10001 (and the prod rootfs is read-only), so point it at writable /tmp.
ENV XDG_CONFIG_HOME=/tmp/.config
USER 10001
EXPOSE 8093
HEALTHCHECK --interval=15s --timeout=5s --start-period=60s --retries=10 \
  CMD ["/usr/local/bin/healthcheck.sh", "8093"]
ENTRYPOINT ["/usr/local/bin/entrypoint.sh"]
