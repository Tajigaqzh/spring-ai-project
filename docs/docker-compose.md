# 本地启动 Redis Stack

项目根目录的 [compose.yaml](../compose.yaml) 提供一个 Redis Stack 服务，可供 Spring AI 的 RAG 向量库和会话记忆接入。新服务只监听本机 `127.0.0.1:6380`，无需密码。现有的 Redis 继续使用 `6379`。

## 启动和检查

启动 Docker Desktop，在项目根目录的 PowerShell 中运行：

```powershell
docker compose up -d --wait
docker compose ps
docker compose exec redis-stack redis-cli PING
docker compose exec redis-stack redis-cli COMMAND INFO JSON.SET FT.CREATE
```

`PING` 应返回 `PONG`，最后一条命令应分别列出 `JSON.SET` 和 `FT.CREATE`。首次启动会拉取镜像。示例使用 `latest` 方便本地试用，需要可重复部署时可以固定镜像版本。

配置 Spring AI 时，从宿主机运行的 Java 应用使用 `127.0.0.1:6380`。应用中的 [向量库和会话记忆配置](spring-ai.md) 仍需按用途接入，启动 Compose 只会准备 Redis 服务。

## 停止和数据保留

```powershell
docker compose down
```

服务启用了 AOF，数据保存在命名卷里。普通的 `down` 会保留这个卷，下次启动可继续使用。加上 `-v` 会删除卷里的会话历史和向量索引。
