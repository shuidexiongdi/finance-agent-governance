#!/usr/bin/env bash
# 阶段三：真实 PG/Redis 初始化 + 以 prod profile 启动质检服务
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
COMPOSE="$ROOT/contract-callback-qc/deploy/docker-compose.yml"
SCHEMA="$ROOT/agent-governance-spring-boot-starter/src/main/resources/db/pg-schema-per-tenant.sql"

echo "[1/4] 启动 PostgreSQL + Redis ..."
docker compose -f "$COMPOSE" up -d
echo "等待健康 ..."
until docker exec qc-postgres pg_isready -U qc_app -d contract_qc >/dev/null 2>&1; do sleep 1; done
echo "PG 就绪。"

echo "[2/4] 初始化 schema-per-tenant（幂等，可重复执行）..."
docker exec -i qc-postgres psql -U qc_app -d contract_qc < "$SCHEMA" >/dev/null
echo "schema t_bank_a / t_bank_b 已就绪。"

echo "[3/4] 打包 prod jar ..."
cd "$ROOT/contract-callback-qc"
mvn -q clean package -DskipTests

echo "[4/4] 以 prod profile 启动（18082）..."
PG_URL="jdbc:postgresql://localhost:5432/contract_qc" \
PG_USER="qc_app" PG_PASSWORD="${PG_PASSWORD:?请设置环境变量 PG_PASSWORD}" \
REDIS_HOST="localhost" REDIS_PORT="6379" REDIS_PASSWORD="${REDIS_PASSWORD:?请设置环境变量 REDIS_PASSWORD}" \
TENANTS="bank-a,bank-b" \
SPRING_PROFILES_ACTIVE="prod" SERVER_PORT="18082" \
nohup java -jar target/contract-callback-qc-1.0.0-SNAPSHOT.jar > /tmp/qc-prod.log 2>&1 &
echo "PID=$!  日志=/tmp/qc-prod.log"

echo "验证："
echo "  curl -H 'X-Tenant-Id: bank-a' -H 'X-Roles: QC' http://localhost:18082/api/qc/health"
echo "  curl -H 'X-Tenant-Id: bank-b' -H 'X-Roles: QC' http://localhost:18082/api/qc/health"
