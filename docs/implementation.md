# TestPilot 实现说明

TestPilot 把自然语言测试需求转化为结构化接口测试计划。模型根据 OpenAPI 和业务文档提出用例，用户审阅后提交执行。Java 后端负责解析真实请求、运行用例、判断断言和保存结果。

技术栈为 Java 21、Spring Boot、Spring AI、阿里云 DashScope、PostgreSQL 与 pgvector、Apache Tika、Vue 3、Element Plus、SSE 和 MCP。

## 一次测试如何完成

```mermaid
flowchart LR
    A["导入 OpenAPI 和设置接口范围"] --> B["Planner 生成 TestPlan"]
    K["项目知识库"] -->|相关业务片段| B
    B --> C["用户审阅并确认执行"]
    C --> D["Executor 逐条请求目标服务"]
    D --> E["契约断言和业务断言"]
    E --> F["报告、运行指标和检查点"]
    F -->|有失败且用户请求修订| G["Replanner 生成新草稿"]
    G --> C
```

## 1. 解析接口并确定范围

[OpenApiParser](../src/main/java/com/testpilot/openapi/OpenApiParser.java) 读取 OpenAPI 3.0 或 3.1 的 YAML、JSON 文本，检查文档内的 JSON Pointer 引用，再由 Swagger Parser 提取接口。每次任务建立自己的 [ApiRegistry](../src/main/java/com/testpilot/openapi/ApiRegistry.java)，用 `operationId` 索引 HTTP 方法、路径和契约。文档缺少 `operationId` 时，后端根据方法和路径生成标识。

前端调用 `POST /api/test-plans/inspect` 展示接口清单。项目管理页保存项目范围，工作台允许进一步缩小本次范围。运行时，后端将用例限制在提交的范围和服务端授权的路由内。目标地址来自应用配置，导入文档中的 `servers` 仅作为文档信息。

## 2. 生成结构化测试计划

[TestPlanner](../src/main/java/com/testpilot/planner/TestPlanner.java) 收集所选接口的参数、请求体、响应定义、业务规则和被引用的契约片段。它把这些数据与用户需求、所选测试技能交给 Spring AI `ChatClient`，再将模型输出转换为 [TestPlan](../src/main/java/com/testpilot/dto/TestPlan.java)。技能覆盖契约测试、边界测试和业务流程。

每条 [TestCase](../src/main/java/com/testpilot/dto/TestCase.java) 可声明请求参数、预期状态、业务规则 ID、前置用例、变量导出和绑定，以及业务文档引用。Planner 返回草稿供用户审阅。请求解析和断言编译在执行单条用例时进行，单条用例出错会进入该用例的报告，其他独立用例继续执行。

## 3. 使用项目知识库补充业务场景

[KnowledgeController](../src/main/java/com/testpilot/web/KnowledgeController.java) 接收项目级业务资料或响应文档。Apache Tika 支持 PDF、Markdown、TXT 和 JSON 的文本提取。上传限制为单文件 8 MB，扫描版 PDF 需要先进行 OCR。文本按最多 850 个 Unicode 码点切分，相邻片段有 120 个码点重叠，切分时优先选择换行位置。

[KnowledgeIndex](../src/main/java/com/testpilot/knowledge/KnowledgeIndex.java) 通过 DashScope `text-embedding-v4` 生成 1024 维向量，用 PostgreSQL 保存文件清单和片段向量。索引和清单在同一事务内更新。检索通过 Spring AI Modular RAG 按项目 ID 过滤，返回相似度达到 0.48 的至多 6 个片段。

Planner 将检索结果作为上下文，并暴露只读的 `read_knowledge_reference` 工具供模型查阅当次结果。用例可以引用 `K1` 等编号，后端核对编号并附上实际片段、文件和位置。业务资料用于补充测试场景，正式断言取自 OpenAPI 响应契约和 `x-test-rules`。

## 4. 执行接口请求和断言

[RequestResolver](../src/main/java/com/testpilot/engine/RequestResolver.java) 从已授权的目标和路由、当前用例参数构造 HTTP 请求。它编码查询参数，根据 OpenAPI 请求体决定 `Content-Type`，并管理 `Accept` 和认证头。[HttpExecutor](../src/main/java/com/testpilot/engine/HttpExecutor.java) 使用 Java HTTP Client 发送请求，记录状态码、媒体类型、响应体和耗时。

- **契约断言**由 [ContractAssertionCompiler](../src/main/java/com/testpilot/assertion/ContractAssertionCompiler.java) 负责。它按实际 HTTP 状态选取精确状态码、范围或 `default`，检查媒体类型和 JSON Schema，并在用例指定预期状态时额外比较状态。
- **业务断言**由 [BusinessRuleRegistry](../src/main/java/com/testpilot/assertion/BusinessRuleRegistry.java) 读取 operation 下的 `x-test-rules`。请求参数绑定完成后，Java 检查规则适用条件，再执行 JSON 字段、状态码或耗时断言。
- **跨接口传值**通过 [TaskContext](../src/main/java/com/testpilot/engine/TaskContext.java) 和 [RequestBindings](../src/main/java/com/testpilot/engine/RequestBindings.java) 完成。前置用例通过后按 JSON Pointer 提取变量，后续用例可将变量写入路径、查询参数、JSON 请求体或契约允许的 Bearer 认证头。敏感变量只允许绑定到 Bearer 认证头。

依赖用例未通过时，后续用例会标为跳过。报告保存脱敏的 HTTP 请求、响应预览、各项断言证据和用例结果。

## 5. 编排、恢复和重规划

[TestWorkflow](../src/main/java/com/testpilot/workflow/TestWorkflow.java) 用 Java 状态机组织路由、执行、写检查点和复盘。每次发出请求前记录在途用例，处理完成后保存结果。设置 `maxSteps` 可以在指定用例数后暂停，并用相同文档、目标和计划恢复。对结果未知的在途请求，恢复入口会返回冲突，避免再次提交可能已经生效的请求。

[CheckpointStore](../src/main/java/com/testpilot/workflow/CheckpointStore.java) 默认将运行结果和进度保存到 `target/testpilot-checkpoints`。依赖变量只存放在当前进程的内存中，暂停时保留 30 分钟。恢复需要前置变量且变量已经丢失时，服务会返回冲突。

运行结束后，Reflection 将失败归类为契约、业务、请求解析、无响应或依赖等问题，Evaluation 汇总处理量、响应覆盖和断言结果。用户可在待复查状态下请求 [Replanner](../src/main/java/com/testpilot/planner/Replanner.java) 用失败分类和原有接口契约生成修订草稿。用户提交修订计划后，系统才会发起新的请求。

## 6. 前端、接口和数据存放

[Vue 工作空间](../frontend/src/workspace.js) 管理项目、计划、报告和历史运行。项目文档、范围和用于重放的计划保存在浏览器本地。运行结果从后端检查点读取，知识库清单和向量由 PostgreSQL 持久化。重放依赖当前浏览器还能访问原项目文档与计划。

规划与运行接口采用 POST 提交正文，然后通过 SSE 返回事件。[WorkflowStream](../src/main/java/com/testpilot/web/WorkflowStream.java) 在后端发送阶段、计划、检查点、完成或错误事件。[前端 SSE 客户端](../frontend/src/api.js) 使用 Fetch 读取事件并更新实时日志，页面也提供普通 REST 查询来读取已有运行结果。

| 接口 | 用途 |
| --- | --- |
| `POST /api/test-plans/inspect` | 解析项目接口与目标配置 |
| `POST /api/test-plans/stream` | 生成计划并流式返回进度 |
| `POST /api/test-plans/runs/stream` | 运行或恢复计划并流式返回结果 |
| `GET /api/test-plans/runs`、`GET /api/test-plans/runs/{id}` | 查询历史与运行详情 |
| `POST /api/test-plans/runs/{id}/replan` | 生成修订计划 |
| `GET / POST /api/knowledge/{project}` | 查询、上传项目资料 |
| `POST /mcp` | 提供技能目录和运行评估的只读工具 |

## 7. 本地运行和验证

按 [README](../README.md#运行) 启动后端与前端。RAG 通过配置选择启用。未启用时，OpenAPI 规划与执行仍可使用。数据库密码和 DashScope API Key 从环境或 Git 忽略的本机配置文件读取。

项目的自动化测试覆盖 OpenAPI 解析、SSE、真实本机 HTTP、契约断言、依赖变量、恢复、MCP、Tika 解析和 RAG 引用。模型与向量检索回归使用替身。实际调用 DashScope 与 PostgreSQL 的链路需要本机数据库和有效的 API Key。
