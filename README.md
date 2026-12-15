# 金融 Agent 治理 Starter 与契约回访质检示例

本仓库包含两部分：

| 目录 | 说明 |
|---|---|
| `agent-governance-spring-boot-starter` | 可复用的 Spring Boot 3.x 治理 Starter：租户隔离、ACL/RBAC、HITL、审计、评测、SkillHub、三层记忆、token 预算、AG-UI 等 |
| `contract-callback-qc` | 基于 AgentScope HarnessAgent 的契约回访质检工程，作为治理能力的真实业务验证载体 |

## 本地运行

```bash
# 1. 运行 Starter 单测
cd agent-governance-spring-boot-starter
mvn test

# 2. 运行质检工程单测
cd ../contract-callback-qc
mvn test

# 3. demo 模式启动（H2 + 内存 Redis，零外部依赖）
mvn spring-boot:run -Dspring-boot.run.profiles=demo
# 业务端口 18080，运营端口 18090（可在 application.yml 中调整）
```

接入真实模型时使用 `deepseek` profile，并通过环境变量提供 API Key：

```bash
DEEPSEEK_API_KEY='<your-key>' SPRING_PROFILES_ACTIVE=demo,deepseek \
  mvn spring-boot:run
```

## 生产模式

`prod` profile 使用 PostgreSQL + Redis，必须通过环境变量提供凭据：

```bash
PG_URL=jdbc:postgresql://localhost:5432/contract_qc \
PG_USER=qc_app \
PG_PASSWORD='<your-pg-password>' \
REDIS_PASSWORD='<your-redis-password>' \
SPRING_PROFILES_ACTIVE=prod \
java -jar target/contract-callback-qc-1.0.0-SNAPSHOT.jar
```

仓库不包含任何数据库、Redis 或模型 API 的默认口令。
