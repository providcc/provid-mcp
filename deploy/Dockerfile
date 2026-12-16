# syntax=docker/dockerfile:1

FROM node:24-bookworm-slim AS web
WORKDIR /build/web
COPY web/package.json web/pnpm-lock.yaml web/pnpm-workspace.yaml ./
RUN corepack enable && corepack prepare pnpm@11.7.0 --activate && pnpm install --frozen-lockfile
COPY web/ ./
RUN pnpm build

FROM maven:3.9-eclipse-temurin-21 AS server
WORKDIR /build
COPY server/pom.xml server/pom.xml
RUN --mount=type=cache,target=/root/.m2 mvn -f server/pom.xml -q -DskipTests dependency:go-offline
COPY server/src server/src
COPY --from=web /build/web/dist web/dist
RUN --mount=type=cache,target=/root/.m2 mvn -f server/pom.xml -q verify

FROM eclipse-temurin:21-jre
LABEL org.opencontainers.image.title="Provid MCP" \
      org.opencontainers.image.source="https://github.com/providcc/provid-mcp" \
      org.opencontainers.image.licenses="Apache-2.0"
WORKDIR /app
RUN useradd --system --home /app providmcp && mkdir -p /app/data && chown -R providmcp /app
COPY --from=server /build/server/target/provid-mcp-0.1.0.jar /app/provid-mcp.jar
COPY LICENSE NOTICE /app/
USER providmcp
ENV PROVID_MCP_PORT=8080 \
    PROVID_MCP_DB_PATH=/app/data/provid-mcp.db
EXPOSE 8080
VOLUME ["/app/data"]
ENTRYPOINT ["java", "-jar", "/app/provid-mcp.jar"]
