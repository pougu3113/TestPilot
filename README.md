# TestPilot

TestPilot 根据 OpenAPI 契约和自然语言需求生成接口测试计划。先预览计划，再提交执行。Planner 使用当前配置的 Spring AI 模型，执行和断言由 Java 完成。

查看 [项目实现说明](docs/implementation.md)，了解规划、RAG、执行器、SSE 和检查点如何协作。

## 运行

需要 JDK 21、Maven 和 Node.js 22.12 或更新版本。先启动被测服务，然后打开两个 PowerShell 窗口。

在项目根目录启动后端：

```powershell
$env:AI_DASHSCOPE_API_KEY = Read-Host 'DashScope API Key'
mvn spring-boot:run
```

在另一个终端启动前端：

```powershell
cd frontend
npm.cmd ci
npm.cmd run dev
```

打开 `http://127.0.0.1:5173`。Vite 将 REST 和 SSE 请求代理到 `http://127.0.0.1:8088`。后端端口变更时，在启动前端的终端设置 `TESTPILOT_BACKEND`。

默认测试目标为 `http://localhost:8080`。在「项目管理 → 编辑接口范围」保存项目的接口范围，在 Agent 工作台可继续缩小本次任务的范围。可选接口由 OpenAPI 与 `testpilot.target.allowed-routes` 共同决定。额外目标可经 `TESTPILOT_ADDITIONAL_TARGETS` 配置，以逗号分隔。

## 启用 RAG 知识库

当前机器已安装 WSL 用户级 PostgreSQL + pgvector。设置 `AI_DASHSCOPE_API_KEY` 后，在项目根目录运行 `./scripts/start-backend-with-rag.ps1`。脚本会启动 WSL 内的本地数据库并把运行时连接参数传给 Spring Boot，数据库地址为 `127.0.0.1:15432`。

当前机器的项目根目录还包含 Git 忽略的 `testpilot.local.properties`。使用 IntelliJ 启动时，工作目录设为项目根目录，Spring Boot 会读取该文件。WSL 重启后，在项目根目录运行 `wsl.exe -d Ubuntu -- bash scripts/start-local-vector-db.sh` 启动数据库，再启动 IntelliJ 中的后端。

知识库默认关闭。已有 PostgreSQL 时，请在 TestPilot 的数据库中安装 pgvector 扩展，并为数据库用户授予创建项目表的权限。也可用 Docker 启动本地 pgvector 数据库：

```powershell
$env:POSTGRES_PASSWORD = Read-Host '本地知识库数据库密码'
docker run --name testpilot-db -d -p 127.0.0.1:5432:5432 -e POSTGRES_PASSWORD -e POSTGRES_USER=testpilot -e POSTGRES_DB=testpilot -v testpilot-pg:/var/lib/postgresql/data pgvector/pgvector:pg17
```

在启动后端的同一 PowerShell 窗口中设置：

```powershell
$env:TESTPILOT_RAG_ENABLED = 'true'
$env:TESTPILOT_RAG_JDBC_URL = 'jdbc:postgresql://localhost:5432/testpilot'
$env:TESTPILOT_RAG_DB_USER = 'testpilot'
$env:TESTPILOT_RAG_DB_PASSWORD = Read-Host '与 PostgreSQL 一致的数据库密码'
# 保留已设置的 AI_DASHSCOPE_API_KEY，再启动后端
mvn spring-boot:run
```

在 **项目管理 → 项目知识库** 选择「业务资料」或「响应文档」，上传 PDF、Markdown、TXT 或 JSON，单文件最多 8 MB。Apache Tika 提取文本并分片，DashScope `text-embedding-v4` 生成 1024 维向量，Spring AI Modular RAG 从当前项目检索片段，Planner 可通过 Tool Calling 查阅片段并引用来源。扫描版 PDF 需要先 OCR。上传资料的文本会发送给 DashScope 做检索与规划，请使用脱敏测试资料。

在 **Agent 工作台** 输入需求并生成计划。审阅后执行，可在工作台通过 SSE 看到运行进度，在测试报告查看脱敏的请求、响应和断言证据。历史记录由后端保存，重新执行需要浏览器仍持有原项目文档和计划。

## 生成并执行计划

PowerShell 示例使用项目内置 InstantGo 契约及健康检查接口。自定义文档可以用 `Get-Content -Raw` 读入，并在两个请求中传入同一份 `openApi` 文本，支持 OpenAPI 3.0 和 3.1 的 YAML 或 JSON。请求中的接口定义和需求会发送给 Planner 所用的模型服务，请使用脱敏文档和测试数据。

```powershell
$origin = 'http://127.0.0.1:8088'
$inputBody = @{
    operationIds = @('getGatewayHealth')
    requirement = '验证网关健康检查接口正常时返回文档声明的 200，响应字段符合契约'
} | ConvertTo-Json
$plan = Invoke-RestMethod -Method Post -Uri "$origin/api/test-plans" -ContentType 'application/json; charset=utf-8' -Body $inputBody
$plan | ConvertTo-Json -Depth 20

# 审阅计划后执行
$executionBody = @{ plan = $plan } | ConvertTo-Json -Depth 20
Invoke-RestMethod -Method Post -Uri "$origin/api/test-plans/execute" -ContentType 'application/json; charset=utf-8' -Body $executionBody |
    ConvertTo-Json -Depth 20
```

省略 `operationIds` 时，Planner 从配置允许的接口中选择。计划的 `expectedResponse` 可指定契约中显式声明的状态码或范围。留空时，执行器按实际状态检查能否匹配契约中的状态码、范围或 `default`，再按匹配的媒体类型校验 JSON Schema。缺少完成用例所需的数据时，Planner 可以返回 `warnings` 和空用例列表。

执行支持标量路径参数、查询参数、声明的普通请求头和 JSON 请求体。目标由应用配置决定。需要 Bearer 认证的测试可配置 `TESTPILOT_TARGET_BEARER_TOKEN`，也可以从前置用例成功响应中提取测试 Token，再按契约注入认证头。

## 多接口流程、检查点和修订计划

通过 `dependsOn` 声明直接前置用例。前置用例通过断言后按 `exports` 的 JSON Pointer 提取标量。后续用例用 `bindings` 将变量写入请求。

| 字段 | 用法 |
| --- | --- |
| `exports` | `{"id":{"pointer":"/data/id","secret":false},"token":{"pointer":"/accessToken","secret":true}}` |
| `bindings` | `[{"fromCase":"A","variable":"id","destination":"PATH","name":"id"},{"fromCase":"A","variable":"token","destination":"BEARER"}]` |

绑定支持 `PATH`、`QUERY`、`BODY` 和 `BEARER`。BODY 的 `name` 是指向请求体字段的 JSON Pointer。声明为敏感的变量只可作为契约允许的 Bearer 头使用。变量绑定之后才会检查依赖请求适用的业务规则条件。

1. 将计划提交到 `POST /api/test-plans/runs`。正文包含 `plan`，可带 `openApi` 和 `maxSteps`。设置 `maxSteps: 1` 会在第一个用例处理完成后暂停（仅有一个用例时直接结束）。
2. 通过 `GET /api/test-plans/runs/{id}` 查看状态、逐用例结果、失败分类和评估。评估包括执行、通过、失败、错误、跳过、响应覆盖和断言统计。
3. 暂停后向相同的 POST 端点提交同一份 `openApi` 与 `plan`，再加 `resumeId`。检查点默认存放在 `target/testpilot-checkpoints`，可通过 `testpilot.workflow.checkpoint-dir` 配置。响应提取的变量在单进程内存中保留 30 分钟。如果恢复时需要已过期的变量，或上次进程中断时仍有在途请求，服务会返回冲突。
4. 运行结果为 `REVIEW_REQUIRED` 时，向 `POST /api/test-plans/runs/{id}/replan` 提交同一份 `openApi` 和 `plan`，另外提供 `requirement` 及可选 `skill`。Replanner 只接收失败分类和原计划涉及的接口契约，返回可审阅的修订计划。将修订计划作为新运行提交后才会发送请求。

规划时可传 `skill` 选择 `CONTRACT`、`BOUNDARY` 或 `WORKFLOW`。用 `GET /api/test-plans/skills` 查询能力目录。

TestPilot 通过 `http://127.0.0.1:8088/mcp` 提供无状态 Streamable HTTP MCP 服务。可调用 `list_testing_skills` 查看规划技能，或用 `get_run_evaluation` 和参数 `runId` 查询运行指标。

### 业务规则

在 OpenAPI operation 下添加 `x-test-rules`。当用例引用该规则时，执行前会校验 `condition` 与请求 JSON 中的顶层字段是否匹配，再由断言引擎执行规则。

```yaml
x-test-rules:
  - ruleId: EMPTY_NAME
    condition:
      name: ""
    assertions:
      - type: STATUS_EQUALS
        expectedValue: "400"
      - type: JSON_EQUALS
        jsonPath: $.code
        expectedValue: "12"
```

只有文档明确规定的业务规则会成为业务断言。OpenAPI 的 `example` 可为 Planner 提供测试数据。契约检查通过表示已执行的响应符合所选断言。

## 回归测试

```powershell
mvn test
```

测试使用模拟模型、模拟向量库和本机 HTTP 服务，无需百炼 API Key 或 PostgreSQL。
