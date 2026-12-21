# CareerPilot

CareerPilot 是面向求职者的岗位实战训练应用。学员在 Android 端完成诊断、按七天计划训练并查看反馈，管理员通过 React 工作台维护资料、题库和实战复核。后端使用 FastAPI 和 PostgreSQL，支持混合检索、流式助教、错题间隔复训与招聘 JD 匹配。

官方岗位包括 AI 产品经理、大模型评测工程师、AI 应用开发工程师。仓库包含 12 篇知识材料、24 道诊断题，以及 48 道训练题（36 道单选、12 道实战案例）。

## 启动后端与初始化数据

在仓库根目录运行。默认仅在本机开放 API（8012）与 PostgreSQL（5432），端口、外部 LLM/Embedding 密钥与管理员引导设置见 [.env.example](.env.example)（复制为 `.env` 后按需填写 `LLM_API_KEY`、`EMBEDDING_API_KEY` 等）。后端容器使用 Python 3.13。

```sh
docker compose up -d --build --wait
docker compose exec api python -m app.question_seed
docker compose exec api python -m app.import_knowledge ai-product-manager
docker compose exec api python -m app.import_knowledge llm-evaluation-engineer
docker compose exec api python -m app.import_knowledge ai-application-engineer
curl --fail http://127.0.0.1:8012/api/v1/health/ready
curl --fail http://127.0.0.1:8012/api/v1/roles/ai-product-manager/skills
```

容器启动时执行 Alembic 迁移（当前 `0011`）。`python -m app.question_seed` 会幂等导入三官方岗位（`roles.json`）、48 道训练与实战案例题库（`question_bank.json`）以及默认管理员账号。若已在 `.env` 配置 `LLM_API_KEY` 与 `EMBEDDING_API_KEY`，可继续执行向量化（写入 `Chunk.embedding`）与真实对照评测（输出至 `evaluation/results/latest.json`）：

```sh
docker compose exec api python -m app.embed_knowledge
docker compose exec api python -m app.eval_runner
```

**后端测试默认拒绝连接非测试库（CP-46 / CP-53 已修复）。** 请通过 `TEST_POSTGRES_DB=careerpilot_test`（或库名包含独立 `test` 名称段如 `careerpilot_test_*` 的 `TEST_DATABASE_URL`，拒绝 `latest`/`contest` 等误匹配）运行集成测试；测试夹具会自动建库/迁移、仅补齐缺失种子且绝不覆盖已有题目的审核状态或题干。直接对着日常 `careerpilot` 库执行会被连接前拦截，仅无 Postgres 的 `tests/test_eval_coverage.py` 可直接运行。

```sh
docker compose exec -T -e TEST_POSTGRES_DB=careerpilot_test api pytest -v -o cache_dir=/tmp/pytest_cache
```

API 文档在 `http://127.0.0.1:8012/docs`。如果 Cloud 中的 Docker 构建需要信任代理 CA，可用 Compose 覆盖给 API 构建传入 `pip_ca` secret，其文件指向受信任的 CA bundle。Dockerfile 仅在安装依赖时读取它。

## 学员账号与画像

先启动后端并导入岗位。在 Android 端使用邮箱注册（支持选填昵称，不能使用 `.local` 等保留域名），密码长度为 12 至 128 字符。注册后即可选择岗位、填写基础水平、学习目标、每日可投入分钟数及学习偏好。进入「我的」顶部账号卡可直接查看昵称与邮箱、**修改昵称**、**修改密码**（校验原密码并吊销全部旧活跃会话、原地轮换新令牌）或**切换账号**（登录页提供最近账号快捷填邮芯片）。再次登录可读取已保存的画像。

调试接口可在 `http://127.0.0.1:8012/docs` 调用。注册与登录返回 7 天有效的会话令牌，其余学员接口通过 `Authorization: Bearer <token>` 访问。退出会撤销当前会话。开发环境使用单进程限流。

选择「AI 产品经理」并保存画像后，可进入「能力诊断和训练计划」。试用诊断共 8 道单选题，交卷后展示分项得分和错题解析。计划优先安排诊断薄弱项，每天时长来自学习画像。重新打开页面可查询已生成的计划。

## 实战作答与人工复核

官方岗位的实战作答会进入管理端「实战作答复核」队列。配置 `LLM_API_KEY` 后优先使用 AI 分项初评，无法评分时回退到规则初评。管理员提交正式成绩后，学员可在「训练 → 岗位实战任务 → 我的实战记录」查看反馈。

私有岗位的作答不会进入公共管理员队列：自 CP-44 起，AI 初评或无密钥时的规则降级分别直接以终态 `custom_llm` / `custom_rule` 立即计入当前私有岗位能力画像并生成更新后的 7 天计划，客户端明确展示「私有岗位 · AI 自评」或「私有岗位 · 规则自评」来源。

对于已按初评计入掌握度的记录，人工复核后正式成绩会覆盖展示，且系统按 `mastery_pending` 状态避免重复计算掌握度。

## 自定义岗位与招聘 JD 匹配（DeepSeek）

在 Android「我的」入口中支持两类个性化入口（需配置 `LLM_API_KEY`，无密钥时诚实返回 `503`）：
- **新建自定义岗位**：输入目标岗位名称或粘贴招聘 JD，先预览 4 项能力维度与权重（修改原始岗位名/JD 或重解析失败会使旧预览立即失效，需重新解析后再创建），确认后携带 `Idempotency-Key` 创建并自动生成 8 道诊断单选、2 道 20 分制实战案例及带「非官方核对教材」标注的学习大纲切片（若配置了 `EMBEDDING_API_KEY` 会同步生成向量；创建成功后立即应用回执，若列表刷新失败仅重试同步、超时重试复用幂等键不重复建岗），按登录账号严格隔离（每位学员上限 5 个，仅本人可见、可删；删除前会弹出二次确认并列明清除范围）。
- **招聘 JD 导入匹配**：针对任意已授权岗位粘贴目标 JD，输出匹配度评分、重点攻克方向与各能力差距，并可一键按 JD 优先级加权生成新版 7 天训练计划（重排复用 `analysis_id` 已确认分析快照不重复计费；编辑 JD 会立即清除旧分析结果，跨账号或变更文本触发重排返回 `409`）。

## 导入并检索主岗位资料

启动后端并导入岗位后，在仓库根目录的 PowerShell 运行：

```powershell
docker compose exec -T api python -m app.import_knowledge ai-product-manager
curl.exe -fsS -G --data-urlencode "q=上线指标" --data-urlencode "limit=3" http://127.0.0.1:8012/api/v1/roles/ai-product-manager/knowledge/search
```

资料从 `knowledge/ai-product-manager/` 只读挂载。导入保留历史版本，重复导入相同文件不会新增记录。查询先按岗位筛选有效版本，再用中英分词和 BM25 排序。章节标题和正文的完整短语命中优先，结果包含相对路径、章节、行号和文件哈希。

## 本机验证 SSE 续播

在仓库根目录用 PowerShell 运行。先按上节导入岗位。

```powershell
$env:CAREERPILOT_ENABLE_DEV_STREAM = '1'
docker compose up -d --build --wait
$runId = docker compose exec -T api python -m app.check_catalog ai-product-manager
$checkUrl = "http://127.0.0.1:8012/api/v1/dev/catalog-checks/$($runId.Trim())"
curl.exe -fN "$checkUrl/events"
curl.exe -fN -H "Last-Event-ID: 1" "$checkUrl/events"
curl.exe -fsS "$checkUrl"
```

第一次请求返回实际校验的事件。从序号 1 恢复时只会收到后续事件，状态接口可以查询最终结果。开发接口默认关闭，仅在本机联调时启用。运行校验的命令若被强制终止，已写入的事件仍可读取，原型会保留最后一次记录的状态。

## 启动管理端

使用 Node.js 22 或 24。在 `admin/` 中运行：

```sh
npm ci
npm run dev
```

Vite 默认将 `/api` 代理到 `http://127.0.0.1:8012`。API 端口有变化时，通过 `admin/.env.local` 中的 `VITE_API_PROXY_TARGET` 指定实际地址。运行 `npm run build` 可生成静态文件。

在管理台的「岗位资料检索」选择岗位并输入关键词，可查看命中章节、原文件路径及行号。首次使用请先导入上节的岗位资料。

## 构建 Android 调试包

使用完整 JDK 25，并在 Android Studio 中将 Gradle JDK 设为该 JDK。构建版本为 Gradle Wrapper 9.8.1、AGP 9.4.1、Kotlin/Compose 插件 2.5.0。安装 Android SDK Platform 35、Build Tools 36.0.0、Platform-Tools 和 Command-line Tools。在 `android/` 中运行 `./gradlew assembleDebug`，Windows 使用 `gradlew.bat assembleDebug`。APK 路径是 `android/app/build/outputs/apk/debug/app-debug.apk`。

调试包默认通过 `http://10.0.2.2:8012/api/v1` 从 Android 模拟器访问本机后端。真机用 USB 调试时，运行 `adb reverse tcp:8012 tcp:8012`，构建时附加 `-PcareerpilotDebugApiBaseUrl=http://127.0.0.1:8012/api/v1`。构建 Release 包须显式指定 HTTPS 地址：`-PcareerpilotReleaseApiBaseUrl=https://your-domain/api/v1`。启动并导入岗位后，打开应用即可进入登录/画像及「今日 / 训练 / 助教 / 能力 / 我的」5 入口训练闭环；单元测试与 Lint 可通过 `gradlew.bat testDebugUnitTest lintDebug assembleDebug` 执行。

## 文档导航

| 要做的事 | 从这里开始 |
|---|---|
| 接手任务、查看最新问题 | [协作看板](AGENTS.md) · [开发交接](交接记录.md) |
| 了解产品和岗位 | [开发实施方案](docs/开发实施方案.md) · [岗位知识材料](knowledge/README.md) |
| 查接口和数据结构 | [架构规划](docs/架构规划.md) · [接口契约补充](docs/架构规划.md#接口契约补充) |
| 做验收 | [里程碑与验收](docs/验收指南.md) · [Android 交互验收](docs/验收指南.md#android-交互验收) |
| 查原始要求与历史依据 | [原始开发提示词](docs/开发提示词（最终方向版）.md) · [参考项目与立项审查](docs/参考借鉴项目.md) · [历史记录](docs/历史记录.md) |
