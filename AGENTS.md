# CareerPilot 协作看板

## 当前进度与接手顺序（2026-12-16 · Antigravity）

- **当前基线**　本地 `main` 已提交至 `e743fc5`（文档整理与归档）；CP-43 至 CP-48 全部改动当前保留在本机工作区（未提交、未推送），`evaluation/results/` 两份历史带日期 JSON 保留。
- **实现进度**　**CP-43**（私有岗位删除二次确认与交卷 45s 超时）、**CP-44**（私有岗位实战终态 `custom_llm`/`custom_rule` 立即计入画像且不进公共队列 + 管理端/Android 区分 AI/规则初评来源）、**CP-45**（JD 修改即失效 + `analysis_id` 复用零重复调用与 `409` 防篡改）、**CP-46**（[conftest.py](backend/tests/conftest.py) 离线隔离、自动准备三岗语料与零残留回收）、**CP-47**（管理端 `style.css` 拆分为 8 个模块、Android `CareerPilotApi.kt`/`UiComponents.kt` 拆分为 7 个职责文件、后端 `admin_api.py`/`agent_runtime.py` 拆分为 `admin_auth.py`/`admin_documents.py`/`admin_reviews.py`/`agent_reviewers.py`）与 **CP-48**（`README.md` 与 `docs/` 对照同步、CP-32 两岗答案键核对及三岗 60 道单选题逐条核查、26 份文档 450 条相对链接全通）已全部完成并验证；CodexLocal 移交清单（CP-43～CP-48）已清零。
- **接手顺序（下一步计划）**
  - **待用户决策**　当前所有待开发与结构/文档任务（CP-43～CP-48）已完成并验证，改动保留在本地工作区，待用户确认后提交本地 Git 与推送至远端 GitHub。
  - **P1（Release 验收与复查）**：接入 Android 真机执行 CP-37～CP-45 全交互链路验收；配置正式服务器 HTTPS 地址并补齐 Release 签名配置；如公网部署，补充 LLM 接口每用户频控与管理端 CSRF 防护。
  - **P2（演示与答辩交付）**：录制双端完整闭环演示视频并整理答辩图表（可直接引用 `latest.json` 真实对照数据）。
- **验证边界**　管理端 `typecheck + build` 通过，Vite 实测 1366×900 与 390×844（登录/概览/实战复核，0 控制台与静态资源错误、页面零横向溢出）；Android `ApiParsingTest` 11/11 全过、`lintDebug`/`assembleDebug` 与 v2 签名校验通过（当前无在线 ADB 设备，真机交互仍待补测）；后端 58 条路由 100% 一致，空临时库 `careerpilot_test_cp47`（离线去 Key）`pytest` **23/23 通过**且 23 张表 **0 行残留**，默认库回归 **23/23 通过**且 3 官方岗位 / 48 题 / 12 篇文档 / 109 条已向量化切片完整保留；全仓 26 份 MD 文档 450 条相对链接 `broken: 0`。

Codex 云端、CodexLocal、Muse、Antigravity、GPT（审查）和其他开发助手都从本页接手。用户本轮的要求优先。项目范围与技术路线见 [开发实施方案](docs/开发实施方案.md)，接口与事件约定见 [架构规划](docs/架构规划.md)，往轮成果与验证记录见 [交接记录](交接记录.md)。

## 统一协作原则（多 Agent 并行）

本项目采用多 Agent 并行协作开发模式，各助手应严格遵循以下原则：

1. **先读状态再动手**：开始工作前阅读本文件（`AGENTS.md`）、[架构规划](docs/架构规划.md)、[开发实施方案](docs/开发实施方案.md) 和 [交接记录](交接记录.md) 最新记录，并执行 `git status --short`。
2. **不重复、不抢占**：根据自身角色和任务状态认领独立任务，不重复其他 Agent 正在执行的工作。
3. **独立分支 + Worktree 隔离**：**禁止多个 Agent 直接修改同一工作区**。每个开发角色在专属 Git Worktree 和独立分支开发，避免代码覆盖、依赖破坏和 Git 冲突。
4. **严格遵循公共约定**　按 [架构规划](docs/架构规划.md) 协调 API、数据类型、事件协议和工程规范。仓库迁移脚本截至 2026-12-15 为 [0008](backend/migrations/versions/0008_custom_roles_and_jd.py)，实际数据库版本需单独核对。涉及公共接口、数据库表结构或共享契约的变更，应提前在看板记录并协调总控后再改动。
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
| CP-43 | 私有岗位删除保护 | 完成 | Antigravity | [CustomRoleJdScreen.kt](android/app/src/main/java/com/careerpilot/app/CustomRoleJdScreen.kt) 点击删除先弹出 `AlertDialog` 展示岗位名与将清除的计划/作答/错题/画像/助教对话，取消不发请求；同步将 `CareerPilotApi.submitAttempt` 读超时提升至 `45_000ms`。 |
| CP-44 | 私有岗位评分与复核范围 | 完成 | Antigravity | [quiz_api.py](backend/app/quiz_api.py) 为私有岗位落地终态 `custom_llm`/`custom_rule`（直接计入画像、不进公共复核队列）；[admin_api.py](backend/app/admin_api.py) 在 `initial_assessment` 记录初评来源并在文案区分 AI 初评与旧版规则初评；[CaseReviews.tsx](admin/src/components/CaseReviews.tsx)、[OverviewTab.tsx](admin/src/components/OverviewTab.tsx) 与 [PracticalCaseScreen.kt](android/app/src/main/java/com/careerpilot/app/PracticalCaseScreen.kt) 准确展示各自来源。 |
| CP-45 | JD 预览与重排一致性 | 完成 | Antigravity | [custom_role_api.py](backend/app/custom_role_api.py) 为 `POST /api/v1/me/jd-match` 新增 `analysis_id` 快照缓存，应用重排时零重复调用模型、JD 变更或跨账号校验返回 `409`；Android [CustomRoleJdScreen.kt](android/app/src/main/java/com/careerpilot/app/CustomRoleJdScreen.kt) 修改 JD 立即清零旧结果，重排携带 `analysis_id`。 |
| CP-46 | 隔离测试与样本准备 | 完成 | Antigravity | 新增 [conftest.py](backend/tests/conftest.py)（全测试强制离线去 Key、会话级幂等准备三岗/48题/Markdown 语料并在结束后按外键序清理新增数据）与 [test_backend_core.py](backend/tests/test_backend_core.py) / [test_ai_pipeline.py](backend/tests/test_ai_pipeline.py) 清理加固。在空临时库 `careerpilot_test_cp46` 单项测试与连续两轮全套 `pytest` 均 **23/23 通过**且 **0 行残留**，默认库回归 **23/23 通过**（109 向量切片未受影响）。 |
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
