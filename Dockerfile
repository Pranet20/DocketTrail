FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /src
COPY services/filing-core/pom.xml .
COPY services/filing-core/src/main src/main
RUN mvn -B -DskipTests package

FROM eclipse-temurin:21-jre-jammy AS core
RUN apt-get update && apt-get install -y --no-install-recommends clamav curl && rm -rf /var/lib/apt/lists/*
WORKDIR /app
COPY --from=build /src/target/filing-core-*.jar app.jar
USER 10001
ENV SERVER_ADDRESS=0.0.0.0 DOCKET_AI_ENABLED=false
ENTRYPOINT ["java","-jar","app.jar"]

FROM node:24-alpine AS frontend
WORKDIR /web
COPY apps/web/ .
RUN npm ci && npm run build

FROM nginxinc/nginx-unprivileged:1.28-alpine AS gateway
COPY --from=frontend /web/dist/ /usr/share/nginx/html/
COPY infra/gateway.conf /etc/nginx/conf.d/default.conf

FROM python:3.12-slim AS relay
WORKDIR /stream
COPY infra/stream/requirements.txt .
RUN pip install --no-cache-dir -r requirements.txt
COPY infra/stream/relay.py infra/stream/isolation.py infra/stream/observe.py ./
USER 10001
CMD ["python","-u","relay.py"]
