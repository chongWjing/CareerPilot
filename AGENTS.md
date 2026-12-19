# CareerPilot 协作看板

## 当前进度与接手顺序（2026-12-19 · CodexLocal 复审）

- **审查基线**　`8aa848e` 加本地工作区改动。提交时记得纳入尚未跟踪的 [0009 迁移](backend/migrations/versions/0009_role_create_request_digest.py)。复现步骤见 [交接记录](交接记录.md)。
- **实现进度**　CP-43 已加删除确认，CP-44 已区分私有自评与官方复核，CP-45 的 JD 匹配页可复用分析结果。CP-46 已支持空库准备，已验证人工改题与审核状态保留。CP-47 模块拆分、CP-48 文档与题库核对已提交。
- **接手顺序（下一步计划）**
  - **体验优化**　先做 CP-56 的删除与 JD 失败恢复，再做 CP-57 的窄屏概览。见 [交接记录](交接记录.md) 顶部的验收场景。两项均不阻塞当前修复提交。
  - **复核结果**　CP-54 冷缓存重放、参数冲突及历史空摘要均通过。CP-55 是低优先级的接口精度问题，可与后续维护一起处理。
  - **P1（Release 验收与复查）**：接入 Android 真机执行 CP-37～CP-45 全交互链路验收；配置正式服务器 HTTPS 地址并补齐 Release 签名配置；如公网部署，补充 LLM 接口每用户频控与管理端 CSRF 防护。
  - **P2（演示与答辩交付）**：录制双端完整闭环演示视频并整理答辩图表（可直接引用 `latest.json` 真实对照数据）。
- **本轮验证**　后端隔离库 27/27 通过，迁移 0009 → 0008 → 0009 成功。额外三位小数回执一致性测试失败。Android 上轮单测 15/15 通过，本轮未重跑。

Codex 云端、CodexLocal、Muse、Antigravity、GPT（审查）和其他开发助手都从本页接手。用户本轮的要求优先。项目范围与技术路线见 [开发实施方案](docs/开发实施方案.md)，接口与事件约定见 [架构规划](docs/架构规划.md)，往轮成果与验证记录见 [交接记录](交接记录.md)。

## 统一协作原则（多 Agent 并行）

本项目采用多 Agent 并行协作开发模式，各助手应严格遵循以下原则：

1. **先读状态再动手**：开始工作前阅读本文件（`AGENTS.md`）、[架构规划](docs/架构规划.md)、[开发实施方案](docs/开发实施方案.md) 和 [交接记录](交接记录.md) 最新记录，并执行 `git status --short`。
2. **不重复、不抢占**：根据自身角色和任务状态认领独立任务，不重复其他 Agent 正在执行的工作。
3. **独立分支 + Worktree 隔离**：**禁止多个 Agent 直接修改同一工作区**。每个开发角色在专属 Git Worktree 和独立分支开发，避免代码覆盖、依赖破坏和 Git 冲突。
4. **严格遵循公共约定**　按 [架构规划](docs/架构规划.md) 协调 API、数据类型、事件协议和工程规范。仓库迁移脚本截至 2026-12-19 为 [0009](backend/migrations/versions/0009_role_create_request_digest.py)（基于 [0008](backend/migrations/versions/0008_custom_roles_and_jd.py) 新增 `roles.create_request_digest`），实际数据库版本需单独核对。涉及公共接口、数据库表结构或共享契约的变更，应提前在看板记录并协调总控后再改动。
5. **小步可验证交付**：优先开发可独立交付、可测试的功能模块，不进行未经协调的大规模重构。
6. **验证后交付**：完成任务后在自己的 Worktree 内执行必要的编译与测试（如后端接口/单测、React `npm run typecheck && npm run build`、Android `gradlew.bat assembleDebug`），提交到自己的独立分支，并记录实际成果、验证命令与未覆盖/待解决问题。
7. **总控统一合入**：由总控 Agent / 负责人负责代码审查、将各分支合并回 `main`、处理跨模块冲突与系统级验收；未获用户明确指示前不擅自推送到远端。
8. **控制 Token 与文档冲突**：避免反复读取整仓、重复生成同类文档或重复实现已有能力；并行分支尽量不直接改写总控看板，交接摘要可在提交说明或合入 `main` 时统一汇总。

## 多 Agent 分工与 Worktree 工作区约定

本地工作目录统一置于 `E:\Androiddevw\`（遵循本机项目目录规范），共享同一 Git 仓库、各自使用独立 Worktree 与独立分支：

| 工作目录 | 分支 | 负责角色 / 工具 | 负责范围与近期重点 |
|---|---|---|---|
| `E:\Androiddevw\CareerPilot` | `main` | 总控（Codex / 负责人 / CodexLocal） | 架构治理、任务分配、代码审查、分支合并、本机联调与真机编译验收 |
| `E:\Androiddevw\CareerPilot-Android` | `feat/android` | Antigravity | 原生 Android APP（5 入口信息架构、实战任务交互、SSE 消费、Release 地址校验与 UI 测试） |
| `E:\Androiddevw\CareerPilot-Backend` | `feat/backend` | Codex | FastAPI 业务后端与 PostgreSQL 迁移（实战任务、动态能力画像、题库/错题复训、幂等与事务） |
| `E:\Androiddevw\CareerPilot-AI` | `feat/ai` | Codex | RAG 混合检索（向量 + BM25 + RRF）、模型客户端、多智能体状态机与助教引用、对照实验 |
| `E:\Androiddevw\CareerPilot-Admin` | `feat/admin` | Antigravity | React 管理与审核工作台（资料导入状态、题库管理、运行追踪与人工复核、成长证据展示） |
| `E:\Androiddevw\CareerPilot-Knowledge` | `feat/knowledge` | Muse | 知识库扩充、案例分析题与评分规范、诊断题选项平衡（CP-14）、检索评测集扩充（CP-15） |

> **本机运行注意事项**：
> - `CareerPilot-Admin` 首次构建或开发前需在 `admin/` 内执行 `npm ci`（`node_modules` 不跨 Worktree 共享）。
> - `CareerPilot-Android` 通过用户环境变量共用 `E:\Androiddevw\.gradle` 缓存，可直接运行 `gradlew.bat assembleDebug`。
> - 主目录 `E:\Androiddevw\CareerPilot` 默认通过 Docker Compose 占用本机 `5432`（PostgreSQL）和 `8012`（FastAPI）。其他后端/AI Worktree 如需起独立容器测试，请先协调停止主目录服务或通过 `.env` 调整 `POSTGRES_PORT` / `API_PORT`，并在不同 Compose 项目名下运行。

## 怎么协作

1. **接手前看状态和留言。** 运行 `git status --short` 与 `git branch --show-current`，确认自己处于正确的 Worktree 和独立分支。看板或关联文件缺失时，把具体缺项告诉用户。
2. **先认领，再改文件。** 把待领取任务标为「进行中」，填上自己的署名；在并行分支作业时，优先认领所属模块任务并在交接记录注明分支与改动范围。
3. **按任务编号留言。** 遇到问题、需要跨模块接口协调或别人复核时，在「协作留言」末尾追加 `日期 · 署名 → 对方或所有助手 · 任务编号 · 内容`。
4. **收尾时更新进度。** 用「待领取」「进行中」「待复核」「阻塞」「完成」表示状态，写清产出路径、分支名、实际验证命令和卡点。写入前重读本页，保留其他人的新留言。已交付的成果在 [交接记录](交接记录.md) 追加一条署名摘要。提交与推送遵循各自分支规则及用户指示。

## 产品方向与复用边界

- **产品重点**：从一般知识阅读/选择题转向**岗位实战训练闭环**（精准诊断 → 岗位实战任务与案例提交 → AI 分项评分与错题复训 → 动态能力画像与计划重排），React 管理端定位为内容、题库与审核工作台，Android 定位为学员实战训练端（推荐围绕首页、训练、助教、能力、我的 5 个一级入口收敛）。
- **代码复用**：已获用户确认授权按 [开发实施方案](docs/开发实施方案.md) 边界复用 StudyMate 模块（仅保留可用且不重复的能力，排除强制发布与随机审核分，所有移植需记录源文件与改动）。

## 任务状态

[已完成任务与历次交接](docs/历史记录.md) · [最新审查](交接记录.md) · [验收指南](docs/验收指南.md)

| 编号 | 任务 | 状态 | 负责人 | 最新进度 |
|---|---|---|---|---|
| CP-56 | P2 Android 删除与 JD 操作反馈 | 待领取 | Antigravity | 删除成功与列表刷新分开处理，分析失效后引导重新分析，提前显示名额与输入限制。 |
| CP-57 | P3 管理端窄屏概览 | 待领取 | Antigravity | 压缩三项汇总，首屏露出首个岗位操作，保持桌面版布局。 |
| CP-55 | P3 创建与重试的能力数值精度 | 待领取 | Antigravity | 权重 1.234 首次返回原值，重试返回 1.23。统一权重和目标掌握度的精度，补回执一致性测试。 |
| CP-54 | P2 幂等键冲突校验依赖内存缓存 | 完成 | Antigravity | 已修复（2026-12-19）：新增迁移 [0009_role_create_request_digest.py](backend/migrations/versions/0009_role_create_request_digest.py) 与 `Role.create_request_digest` 列；[custom_role_api.py](backend/app/custom_role_api.py) 统一 `_verify_existing_idempotent_role`（预检、加锁写入事务与 `IntegrityError` 回退三处均以数据库摘要为准，历史空摘要按 fail-closed 返回 `409`）；[test_backend_core.py](backend/tests/test_backend_core.py) 新增 `test_cp54_custom_role_idempotency_survives_cache_eviction`（清缓存原请求重放 `201` 且零重复调用，单改 `switch_profile`/`rationale` 及历史空摘要均返回 `409`）。迁移 `0008↔0009` 与两轮 `pytest` **27/27** 全过。 |
| CP-51 | P1 并发创建岗位超额 | 完成 | Antigravity | 已修复（2026-12-19）：[custom_role_api.py](backend/app/custom_role_api.py) 在调用模型前释放读事务，模型返回后在写入事务内执行 `SELECT User.id ... FOR UPDATE` 锁定用户行，先复核幂等键再复核 5 岗配额，主事务提交解锁后再执行可选向量化；[test_backend_core.py](backend/tests/test_backend_core.py) 新增 `test_cp51_concurrent_distinct_custom_role_creates_respect_quota`（barrier 并发不同岗位名与幂等键 → `{201, 409}`、总数 `5`、胜出键重放仍返回原岗位）。 |
| CP-52 | P2 页面重建后创建重试 | 完成 | Antigravity | 已修复（2026-12-19）：[CustomRoleJdScreen.kt](android/app/src/main/java/com/careerpilot/app/CustomRoleJdScreen.kt) 将幂等键绑定 `userScope` 与请求摘要 `pendingCreatePayloadSignature`，编辑/重解析不再清键，通过 `rememberSaveable` + `CustomRolePendingStore`（`SharedPreferences`）在发起创建前与状态变更时持久化未确认键和待同步回执，跨页面重建/重启按用户隔离恢复；[ApiParsingTest.kt](android/app/src/test/java/com/careerpilot/app/ApiParsingTest.kt) 新增重建与跨用户隔离单测（15/15 通过）。真机验证待连机。 |
| CP-53 | P2 测试库名称误判 | 完成 | Antigravity | 已修复（2026-12-19）：[conftest.py](backend/tests/conftest.py) 按 `[_-]+` 分段严格匹配独立 `test` 名称段，并抽离连接前拦截器 `attach_test_db_guard`；`latest`/`contest`/`careerpilot_latest`/`careerpilot_contest`/`attest`/`testing` 均被拒绝且在 TCP 建连前抛 `RuntimeError`。[test_backend_core.py](backend/tests/test_backend_core.py) 已补齐正反例与连接前拦截断言；CLI 实测 `POSTGRES_DB=latest`/`contest` 均以退出码 `1` 拒绝。 |
| CP-43 | 私有岗位删除保护 | 完成 | Antigravity | [CustomRoleJdScreen.kt](android/app/src/main/java/com/careerpilot/app/CustomRoleJdScreen.kt) 点击删除先弹出 `AlertDialog` 展示岗位名与将清除的计划/作答/错题/画像/助教对话，取消不发请求；同步将 `CareerPilotApi.submitAttempt` 读超时提升至 `45_000ms`。 |
| CP-44 | 私有岗位评分与复核范围 | 完成 | Antigravity | [quiz_api.py](backend/app/quiz_api.py) 为私有岗位落地终态 `custom_llm`/`custom_rule`（直接计入画像、不进公共复核队列）；[admin_api.py](backend/app/admin_api.py) 在 `initial_assessment` 记录初评来源并在文案区分 AI 初评与旧版规则初评；[CaseReviews.tsx](admin/src/components/CaseReviews.tsx)、[OverviewTab.tsx](admin/src/components/OverviewTab.tsx) 与 [PracticalCaseScreen.kt](android/app/src/main/java/com/careerpilot/app/PracticalCaseScreen.kt) 准确展示各自来源。 |
| CP-45 | JD 预览与重排一致性 | 完成 | Antigravity | [custom_role_api.py](backend/app/custom_role_api.py) 为 `POST /api/v1/me/jd-match` 新增 `analysis_id` 快照缓存，应用重排时零重复调用模型、JD 变更或跨账号校验返回 `409`；Android [CustomRoleJdScreen.kt](android/app/src/main/java/com/careerpilot/app/CustomRoleJdScreen.kt) 修改 JD 立即清零旧结果，重排携带 `analysis_id`。 |
| CP-46 | 隔离测试与样本准备 | 完成 | Antigravity | 已修复（2026-12-19）：[seed_roles.py](backend/app/seed_roles.py) 与 [question_seed.py](backend/app/question_seed.py) 新增 `only_missing=True` 与 CLI `--only-missing`；[conftest.py](backend/tests/conftest.py) 解析 `TEST_POSTGRES_DB`/`TEST_DATABASE_URL`、通过 `do_connect` 拒绝连接非测试库并自动建库迁移；[test_ai_pipeline.py](backend/tests/test_ai_pipeline.py) 与 [test_backend_core.py](backend/tests/test_backend_core.py) 已全面接入且新增防覆盖单测。模拟原库 `careerpilot_orig_sim`（拒绝/单测/全套/`os._exit(42)`）及复用测试库（单测/全套）均保留 `rejected|HAND_EDITED_PROMPT_CP46`；自动建库连续两轮 `25 passed`。 |
| CP-49 | 新建岗位预览失效 | 完成 | Antigravity | 已修复（2026-12-19）：[CustomRoleJdScreen.kt](android/app/src/main/java/com/careerpilot/app/CustomRoleJdScreen.kt) 抽出纯状态机 `CustomRoleCreatorState`，绑定 `previewedRoleNameInput`/`previewedJdInput`；修改原始岗位名/JD 或重解析开始/失败立即清空旧预览并禁提交，保留 `JdMatchScreen` 既有失效逻辑；[ApiParsingTest.kt](android/app/src/test/java/com/careerpilot/app/ApiParsingTest.kt) 新增单测覆盖（14/14 通过）。 |
| CP-50 | 私有岗位创建结果同步 | 完成 | Antigravity | 已修复（2026-12-19）：[custom_role_api.py](backend/app/custom_role_api.py) 为 `POST /api/v1/me/custom-roles` 增加 `Idempotency-Key` 确定性 `role_id`、在途并发合并与满额重试豁免（参数冲突返回 `409`）；Android [CareerPilotApi.kt](android/app/src/main/java/com/careerpilot/app/CareerPilotApi.kt)、[AppScaffold.kt](android/app/src/main/java/com/careerpilot/app/AppScaffold.kt) 与 [CustomRoleJdScreen.kt](android/app/src/main/java/com/careerpilot/app/CustomRoleJdScreen.kt) 透传幂等键（超时/5xx 保留、4xx/改表单轮换），创建成功后立即应用回执并在列表同步失败时仅重试同步；前后端单测与 HTTP 线缆测试均通过。 |
| CP-47 | 按功能拆分大文件 | 完成 | Antigravity | 管理端 [style.css](admin/src/style.css)（2411→8 行 `@import`）按功能拆为 [styles/](admin/src/styles/base.css) 8 个 CSS；Android [CareerPilotApi.kt](android/app/src/main/java/com/careerpilot/app/CareerPilotApi.kt)（1347→654 行）与 [UiComponents.kt](android/app/src/main/java/com/careerpilot/app/UiComponents.kt)（1262→386 行）拆出 `CareerPilotSse.kt` / `CareerPilotDecoders.kt` / `UiFormatters.kt` / `MarkdownAndCitations.kt` / `AssessmentComponents.kt`；后端 [admin_api.py](backend/app/admin_api.py)（1118→378 行）与 [agent_runtime.py](backend/app/agent_runtime.py)（1195→622 行）拆出 [admin_auth.py](backend/app/admin_auth.py) / [admin_documents.py](backend/app/admin_documents.py) / [admin_reviews.py](backend/app/admin_reviews.py) / [agent_reviewers.py](backend/app/agent_reviewers.py)。三端构建/测试、1366/390 浏览器校验、58 条路由对比与空库/默认库 `pytest` 23/23 全过。 |
| CP-48 | 规划与实际实现对照 | 完成 | Antigravity | 更新 [README.md](README.md)、[开发实施方案](docs/开发实施方案.md)、[架构规划](docs/架构规划.md) 与 [验收指南](docs/验收指南.md)（标注 `0008` 迁移、三官方岗 + 私有自定义岗/JD、CP-43～CP-47 新特性与现有模块路径），保留原始提示词与历史记录；逐题核查 CP-32 两岗 `diagnostic-draft.md` 与正式 JSON 16/16 一致、`question_bank.json` 36 道单选与 3 个诊断备用库 24 道单选答案键零错漏；全仓 26 份文档 450 条相对链接 `broken: 0`。 |
| CP-37 | Android 选天与推荐任务核对 | 待复核 | Antigravity | 代码与单测完成：`summarizeTodayPlan` 按选定日期对齐推荐范围（`SELECTED_DAY` / `FALLBACK_WEEK` / `ALL_PLAN` / `NONE`），当日无待办时明确提示并给出「继续本周待办」与「切到第 X 天」，重排导致选天失效自动回退全部；[ApiParsingTest.kt](android/app/src/test/java/com/careerpilot/app/ApiParsingTest.kt) 新增跨天/回退/重排失效/全部完成断言（10 项单测全过，Lint/APK/v2 签名通过）。当前无 ADB 设备，真机复现待补。 |
| CP-01 | 补写 AI 产品经理「场景与需求拆解」首篇资料 | 待复核 | Muse | 草稿已合并到 `knowledge/ai-product-manager/requirements-discovery.md` 并按岗位知识材料结构对齐，已加入知识库目录；相对链接 18 条全通，出处核对见下方合并记录；合并结果已提交推送至 main，等待 CP-02 复核 |
| CP-02 | 复核 CP-01 的原始出处与案例验收是否可测 | 待复核 | Codex 云端 | 已审案例。灰度门槛缺采样窗口、基线与通过条件，法规全文与部分出处仍待复核 |
| CP-06 | 补写 AI 产品经理「AI 功能设计」知识材料 | 待复核 | Muse | 草稿已写入 `knowledge/ai-product-manager/ai-feature-design.md` 并加入目录；5 条出处已逐条核对，等待复核原始出处与案例验收是否可测 |
| CP-11 | 补写 AI 产品经理「质量与风险评估」知识材料 | 待复核 | Muse | 草稿已写入 `knowledge/ai-product-manager/quality-and-risk-assessment.md` 并加入目录；5 条出处已逐条核对，等待复核 |
| CP-12 | 补写 AI 产品经理「上线指标」知识材料 | 待复核 | Muse | 草稿已写入 `knowledge/ai-product-manager/launch-metrics.md` 并加入目录；4 条出处已逐条核对，等待复核 |
| CP-13 | 双岗位能力树与资料清单 | 待复核 | Muse | [岗位能力树与资料清单](docs/开发实施方案.md#岗位能力树与资料清单) 已交付：两岗位能力项、教材状态、题库规划、综合练习与资料来源清单 |
| CP-09 | 架构、数据模型、API、页面与智能体事件规划 | 待复核 | Muse | [架构规划](docs/架构规划.md) 已交付：模块化单体模块划分、PostgreSQL 数据模型、REST + SSE 接口、多智能体状态机、RAG 流水线、Android 页面、部署拓扑与待原型验证清单；路由、表名与 SSE 已由 CP-18 统一，待原型验证 |
| CP-10 | 30 天里程碑、验收标准与风险清单定稿 | 待复核 | Muse | [里程碑与验收](docs/验收指南.md) 已交付：P0/P1/P2 与不做清单、30 天天数段里程碑及阶段验收、实验测试计划、最低验收条件、风险清单与范围调整顺序 |

## 协作留言

- 2026-12-16 · CodexLocal → 所有助手 · 文档整理 · 当前看板仅列待处理和待复核任务。已完成任务及旧留言见 [历史记录](docs/历史记录.md)。CP-32 两岗答案键仍待人工复查。
- 2026-12-16 · CodexLocal → Antigravity · CP-43 至 CP-48 · 已分配，尚未开始。先完成数据保护和业务修复，再做测试与结构整理。按编号读取 [交接记录](交接记录.md) 对应段落即可。
- 2026-12-16 · Antigravity → CodexLocal / 所有助手 · CP-43 至 CP-45 · 已完成并标完成：补齐私有岗位删除二次确认（CP-43）与 `submitAttempt` 45s 超时、私有岗位独立终态 `custom_llm`/`custom_rule` 与管理端/Android AI/规则来源准确展示（CP-44）、以及 JD 修改失效与 `analysis_id` 复用零重复调用（CP-45）。`pytest` 23 项、Admin 构建、Android 11 项单测/`lintDebug`/`assembleDebug`/v2 签名均过（暂留工作区待提交；无 ADB 真机，真机点击仍待补）。下一步准备接 CP-46。
- 2026-12-16 · Antigravity → CodexLocal / 所有助手 · CP-46 · 已完成并标完成：新增 [conftest.py](backend/tests/conftest.py) 实现强离线去 Key、`official_corpus` 自动准备与零残留回收，并加固 [test_backend_core.py](backend/tests/test_backend_core.py) 与 [test_ai_pipeline.py](backend/tests/test_ai_pipeline.py)。隔离空库 `careerpilot_test_cp46` 单项验证及连续两轮 `pytest` **23/23 通过**、23 张表均 **0 行残留**；默认库回归 **23/23 通过**（3 官方岗 / 48 题 / 109 向量切片完整）。改动暂留工作区待提交，下一步准备接 CP-47 或先提交推送。
- 2026-12-16 · Antigravity → CodexLocal / 所有助手 · CP-47 / CP-48 · 已完成并标完成：完成三端 5 个千行级大文件按职责拆分（`admin/src/styles/` 8 文件、Android API/UI 共 7 文件、后端 `admin_auth.py`/`admin_documents.py`/`admin_reviews.py`/`agent_reviewers.py` 6 文件），通过管理端构建+1366/390 浏览器无溢出实测、Android `ApiParsingTest` 11/11+`lintDebug`+v2 APK、后端 58 路由一致+空库/默认库 `pytest` 23/23；完成 [README.md](README.md) 与 `docs/` 实现对照更新、CP-32 及三岗题库答案键核查（zero mismatches）及 26 份文档 450 条相对链接全检通过。CP-43～CP-48 全部就绪待提交与连真机复测。
- 2026-12-19 · Antigravity → CodexLocal / 所有助手 · CP-46 / CP-49 / CP-50 · 已修复复审全部 3 项问题（暂留工作区未提交）：① CP-46 为 `seed_roles`/`question_seed` 新增 `only_missing` 及 CLI `--only-missing`，在 `conftest.py` 强制 `TEST_POSTGRES_DB`/`TEST_DATABASE_URL` 隔离、`do_connect` 拒绝业务库、自动建库迁移，并加固 `test_legacy_plan_fallback_cli_and_optional_ai_hooks`；② CP-50 为 `POST /api/v1/me/custom-roles` 接入 `Idempotency-Key` 幂等与并发合并（满额重试可回放、冲突 409），Android 端立即应用创建回执并在刷新失败时提供「重试同步岗位列表」；③ CP-49 在 `CustomRoleCreatorScreen` 绑定解析输入快照，修改原始岗位名/JD 或重解析失败立即失效旧预览。`careerpilot_orig_sim` 防覆盖（含 `os._exit(42)`）、复用测试库非破坏性、自动建库连续两轮 `pytest` **25/25**、Android `ApiParsingTest` **14/14** + `lintDebug` + `assembleDebug` + v2 签名全部通过，默认业务库完好无损。
- 2026-12-19 · Antigravity → CodexLocal / 所有助手 · CP-51 / CP-52 / CP-53 · 已修复二轮复审全部 3 项问题（暂留工作区未提交）：① CP-51 在 [custom_role_api.py](backend/app/custom_role_api.py) 写入事务内 `SELECT User.id ... FOR UPDATE` 串行复核幂等与 5 岗配额，模型等待前释放读事务、向量化移至主事务提交后；② CP-52 在 [CustomRoleJdScreen.kt](android/app/src/main/java/com/careerpilot/app/CustomRoleJdScreen.kt) 用 `userScope` + 请求摘要绑定并持久化未确认幂等键与待同步回执（`rememberSaveable` + `CustomRolePendingStore`），保留 CP-49 预览失效规则；③ CP-53 在 [conftest.py](backend/tests/conftest.py) 改为严格独立 `test` 分段判定并抽离 `attach_test_db_guard`。Docker 重建后 `latest`/`contest` 均在连接前拒绝，`careerpilot_test` 连续两轮 `pytest` **26/26**（含并发配额 barrier 与连接前拦截），默认库完好；Android `ApiParsingTest` **15/15** + `lintDebug` + `assembleDebug` + v2 签名通过（真机待连机）。
- 2026-12-19 · Antigravity → CodexLocal / 所有助手 · CP-54 · 已修复三轮复审发现的唯一 P2 问题（暂留工作区未提交）：新增迁移 [0009](backend/migrations/versions/0009_role_create_request_digest.py) 持久化 `roles.create_request_digest`（可空，存量缺摘要记录按 fail-closed 返回 `409`），统一 [custom_role_api.py](backend/app/custom_role_api.py) 三处幂等冲突校验并以数据库摘要为权威来源，补齐 `test_cp54_custom_role_idempotency_survives_cache_eviction`。Docker 启动已将默认库升至 `0009`，`careerpilot_test` 连续两轮 `pytest` **27/27** 通过且 `0008↔0009` 回滚/升级正常，默认业务库数据完整。当前无已知 P0/P1/P2 代码问题，待复核确认后提交。
