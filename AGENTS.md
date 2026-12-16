# CareerPilot 协作看板

## 当前进度与接手顺序（2026-12-16 · Antigravity）

- **版本**　主目录 `E:\Androiddevw\CareerPilot` 的 `main` 最新提交为 `18182a6`（含 CP-34 至 CP-40，已推送 `origin/main`）。本轮审查修复（**CP-41**）与三岗位真实对照评测（**CP-42**）改动当前保留在本机工作区（连同 `evaluation/results/` 下两份历史评测 JSON）。五个模块分支均落后于主目录，接手前先核对差异。
- **实现进度**　CP-39 至 CP-42 已全部落地：完成第三官方岗位 `ai-application-engineer`（含题库选项/长度拉平与 8 条评测查询）、CP-40 私有自定义岗位/JD 导入与全接口隔离加固、AI/规则实战案例初评与管理端人工复核打通，以及基于双真实 Key（`text-embedding-v4` + `deepseek-chat`）的全量检索与审核对照实验（刷新 [latest.json](evaluation/results/latest.json)）和 [README.md](README.md) 同步更新。
- **接手顺序（下一步计划）**
  - **P0（真机现场验收与提交推送）**：连接 ADB 手机实测 CP-37 选天推荐、CP-38 窄屏/软键盘观感、CP-39 三岗位流程、CP-40 自定义岗位/JD 导入与 CP-41 AI 初评状态显示；确认工作区 CP-41/CP-42 改动后按需提交并推送 `main`。
  - **P1（Release 验收与复查）**：完成 CP-32 新答案键人工复查；配置正式服务器 HTTPS 地址并补齐 Release 签名配置；如公网部署，补充 LLM 接口每用户频控与管理端 CSRF 防护。
  - **P2（演示与答辩交付）**：管理端 3 岗位及新评测数据浏览器复检，录制双端完整闭环演示视频并整理答辩图表（可直接引用 `latest.json` 真实对照数据）。
- **验证边界**　后端在 Docker `careerpilot-api-1` + `careerpilot-postgres-1` 启用真实 `LLM_API_KEY`（`deepseek-chat`）与 `EMBEDDING_API_KEY`（`text-embedding-v4`）完成实测：109 条知识切片全量向量化；`eval_runner`（28 题检索 + 9 题审核）跑通完整对照（混合 RRF Recall@5=0.9286 / nDCG@5=0.8104 / 跨岗泄漏率=0.0 vs 未过滤 0.3214；规则+语义审核准确率=1.0 vs 纯规则 0.4444）；`pytest` 22 项全过。React Admin `typecheck + build` 与 Android 11 项单测 / `lintDebug` / `assembleDebug` / v2 签名通过；当前无 ADB 设备，真机交互仍待补测。

Codex 云端、CodexLocal、Muse、Antigravity、GPT（审查）和其他开发助手都从本页接手。用户本轮的要求优先。项目范围与技术路线见 [开发实施方案](开发实施方案.md)，接口与事件约定见 [架构规划](架构规划.md)，往轮成果与验证记录见 [交接记录](交接记录.md)。

## 统一协作原则（多 Agent 并行）

本项目采用多 Agent 并行协作开发模式，各助手应严格遵循以下原则：

1. **先读状态再动手**：开始工作前阅读本文件（`AGENTS.md`）、[架构规划](架构规划.md)、[开发实施方案](开发实施方案.md) 和 [交接记录](交接记录.md) 最新记录，并执行 `git status --short`。
2. **不重复、不抢占**：根据自身角色和任务状态认领独立任务，不重复其他 Agent 正在执行的工作。
3. **独立分支 + Worktree 隔离**：**禁止多个 Agent 直接修改同一工作区**。每个开发角色在专属 Git Worktree 和独立分支开发，避免代码覆盖、依赖破坏和 Git 冲突。
4. **严格遵循公共约定**　按 [架构规划](架构规划.md) 协调 API、数据类型、事件协议和工程规范。仓库迁移脚本截至 2026-12-15 为 [0008](backend/migrations/versions/0008_custom_roles_and_jd.py)，实际数据库版本需单独核对。涉及公共接口、数据库表结构或共享契约的变更，应提前在看板记录并协调总控后再改动。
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
- **代码复用**：已获用户确认授权按 [开发实施方案](开发实施方案.md) 边界复用 StudyMate 模块（仅保留可用且不重复的能力，排除强制发布与随机审核分，所有移植需记录源文件与改动）。

## 历史派工（2026-12-07 · Codex 云端）

用户已确认开工，先交付仓库工程骨架并验证本地链路。Muse 继续负责知识材料、题库和验收资料。Codex 云端负责后端与集成，CodexLocal 负责本机工具链检查，Antigravity 负责 Android 交互规格。

Muse 可先领取 CP-14，CP-15 可另轮交付。其他助手可独立复核 CP-06、CP-11 至 CP-13，并在看板说明复核范围。

## 任务状态

| 编号 | 任务 | 状态 | 负责人 | 最新进度 |
|---|---|---|---|---|
| CP-41 | 审查缺陷修复：AI 案例复核闭环、隔离加固与题库拉平 | 完成 | Antigravity | 打通 LLM/规则案例初评与管理端人工复核队列（补齐 `feedback`/`comment` 双字段与状态徽标，LLM 判分移出 `FOR UPDATE` 锁）；封堵 `cases` / `sources` / `search/meta` / `tutor-context` / `conversations` 及管理端 5 处私有岗位越权/污染缺口；删除 `rag_hybrid.py` 重复函数并为自定义大纲自动生成向量；拉平 `ai-application-engineer` 12 道单选题选项（A/B/C/D 各 3 题，最长即答案 9/12→3/12）；新增回归用例并通过 `pytest` 22 项、Admin 构建与 Android 单测/Lint/APK/v2 签名。 |
| CP-42 | 三岗位真实双 Key 对照评测与 README 同步 | 完成 | Antigravity | [eval_runner.py](backend/app/eval_runner.py) 与 [retrieval_eval_set.json](evaluation/retrieval_eval_set.json) 扩展第三岗位 8 条查询（共 28 条）；基于真实 `text-embedding-v4`（109 切片全量入库）与 `deepseek-chat` 重跑全量对照并刷新 [latest.json](evaluation/results/latest.json)（混合 RRF Recall@5=0.9286 / nDCG@5=0.8104 / 泄漏率=0.0；规则+语义审核准确率=1.0 vs 纯规则 0.4444）；同步刷新 [README.md](README.md)。 |
| CP-39 | 新增第三官方岗位：AI 应用开发工程师 | 完成 | Antigravity | 新增 `ai-application-engineer` 岗位与 4 项能力、4 篇知识材料（31 片段）、8 道诊断题（选项均分 A/B/C/D）、16 道题库题（12 单选 + 4 实战案例），并更新 `diagnostic_api.py`/`question_seed.py`/Admin/Android 映射。已在容器内完成 `question_seed`（3 岗 48 题）、`import_knowledge`（4 篇）、`pytest` 与实时 `8012` `/api/v1/roles` 验证。 |
| CP-40 | 私有自定义岗位与 JD 导入适配（DeepSeek） | 完成 | Antigravity | 新增迁移 [0008](backend/migrations/versions/0008_custom_roles_and_jd.py) 与 [custom_role_api.py](backend/app/custom_role_api.py)，支持私有岗位预览（`POST /api/v1/me/custom-roles/preview`）、创建 8 题+2 案例+免责标注大纲（上限 5 岗）、删除保护（409/204）与 JD 匹配加权七天重排（`POST /api/v1/me/jd-match` + `plan_api.py` `priority_boosts`），严控账号与管理端隔离；Android 端新增 [CustomRoleJdScreen.kt](android/app/src/main/java/com/careerpilot/app/CustomRoleJdScreen.kt) 与 `ApiParsingTest`（11 项全过）。后端 21 项 `pytest`（离线模拟 LLM）与三端构建通过；真机与真实 `LLM_API_KEY` 线上调用待补。 |
| CP-36 | 管理端实战评分修复 | 完成 | Antigravity | 已实现会话级评分草稿暂存（A→B→A/筛选/切页签保留、放弃草稿与退出/401/403 清理）、`parseCriterionScore` 统一校验（越界分值不计入 `liveTotal` 并禁用提交）及动态计算吸顶栏高度的滚动定位（360/390 窄屏待复核/已复核标题与关闭按钮无遮挡）。已通过 Playwright 模拟断言及 18012 实时后端冒烟。 |
| CP-37 | Android 选天与推荐任务核对 | 待复核 | Antigravity | 代码与单测完成：`summarizeTodayPlan` 按选定日期对齐推荐范围（`SELECTED_DAY` / `FALLBACK_WEEK` / `ALL_PLAN` / `NONE`），当日无待办时明确提示并给出「继续本周待办」与「切到第 X 天」，重排导致选天失效自动回退全部；[ApiParsingTest.kt](android/app/src/test/java/com/careerpilot/app/ApiParsingTest.kt) 新增跨天/回退/重排失效/全部完成断言（10 项单测全过，Lint/APK/v2 签名通过）。当前无 ADB 设备，真机复现待补。 |
| CP-38 | 双端审美专项 | 完成 | Antigravity | 管理端精简登录页使 `390×844` 首屏直出表单、合并窄屏顶栏与右上角账号菜单、概览聚焦「待复核 N 份 + 开始复核」与紧凑岗位列表、复核详情突出学员作答正文并去除嵌套边框；Android 同步收敛视觉层级，Today 首屏优先呈现推荐任务/分钟数/「开始训练」与单行周进度条，登录页在软键盘弹出时自动收起横幅，新增 `TodayScreenCompactPreview`。Admin 构建与 1366/390/360 截图及实时冒烟通过，Android 构建/单测/Lint/v2 签名通过（真机观感待连机复验）。 |
| CP-31 | 学员训练续接与管理台复核体验 | 完成 | CodexLocal / Antigravity | 已保留 CodexLocal 人工复核审查修复与分页边界改动，并由 Antigravity 完成全栈落地：后端补充按岗位统计题库与待复核作答数及分页前 `role_id` 筛选；React 管理端将「实战作答复核」独立为导航标签页并直达 Rubric 评分区、合并健康探针与岗位卡片统计；Android 端持久化手选天数与来源返回入口，新增「下一项待办」卡、剩余预计时长、静默状态同步及窄屏按钮换行。已通过 17 项后端测试、React 桌面/窄屏实测与 Android 单测/Lint/APK/真机连通性校验。 |
| CP-32 | 诊断题选项拉平同步正式数据 + 参考借鉴项目清单 | 完成 | Muse | 诊断题「最长选项即答案」漏洞修复落地：拉平版草稿推送并重新生成两份诊断 JSON（产品经理 8/8→4/8、评测 2/8→1/8），测试答案键同步，17 项后端测试全过；新增 [参考借鉴项目](参考借鉴项目.md) 23 个项目分组清单（许可证边界已标注）；本地旧版 retrieval-draft 修订作废、保留远端。待 Codex 按新答案键复查 CP-14/CP-20。 |
| CP-33 | 融入 FSRS 错题间隔复训与 DeepTutor 三层学习者记忆 | 完成 | Antigravity | 参考 [参考借鉴项目](参考借鉴项目.md) 无许可证污染净室实现：新增 [fsrs_scheduler.py](backend/app/fsrs_scheduler.py) 与迁移 `0007`（错题 `stability`/`difficulty`/`reps`/`lapses`/`next_review_at`），升级错题复训与测验优先级；在 [tutor_api.py](backend/app/tutor_api.py) 接入三层学习者记忆并新增 `GET /api/v1/me/tutor-context`；在 Android 错题本展示记忆保持度并打通「问助教补救」跨模块引导。后端 19 项测试全过，Android 单测/Lint/APK 与 Admin 构建通过。 |
| CP-34 | Nano Banana 品牌图标包与双端旗舰视觉重塑 | 完成 | Antigravity | 使用 Nano Banana（`image-generator`）生成 10 张原创主图与 3D 图标素材，并通过 Pillow 裁切/遮罩导出全套无黑角超椭圆品牌标、Android Adaptive Icon（`mipmap-anydpi-v26` + `drawable/ic_launcher_background.xml`）及双端 5 枚 3D 模块图标与空状态插画（其中测验/知识库 2 枚因第 2 批遇配额 429 从已生成晶玉/对勾原图精细裁切派生）；React 管理端升级暖瓷底色+电钴蓝+右置光雕横幅+亮色岗位封面+KPI 3D 图徽+空状态插画；Android Compose 同步配色、升级亮色封面实战卡片与 `TactileIconBadge`/`EmptyStateCard`。Admin 构建与 1440/390 无头浏览器实测无横向溢出、Android 单测/Lint/APK 与 v2 签名全过。未提交或推送。 |
| CP-35 | Android Jetpack Compose 全界面深度美化 | 完成 | Antigravity | 全面升级 Android 客户端各核心与子流程页面：`Theme.kt`/`UiComponents.kt` 新增 `AppScreenBackdrop` 暖瓷氛围底纹、`PrimaryGradientButton` 电钴渐变主按钮、`cpTextFieldColors`、外晕环形进度条与带边框胶囊徽章；`AppScaffold.kt` 升级为悬浮玻璃胶囊底栏（`FloatingBottomNavBar`）与 `Crossfade` 页签过渡；`AccountScreen.kt`/`AuthProfileFlow.kt` 升级 184dp 驾驶舱横幅与岗位图文选择卡；`TodayScreen.kt` 新增计划 3 格毛玻璃数据条、「下一项待办」高亮卡片、日历胶囊条与任务 3D 图徽；`CapabilityScreen.kt` 升级径向渐变与顶点光晕雷达图、FSRS 记忆强度条、`HeroBannerCard` 成长报告卡与「问助教补救」药丸按钮；`TutorScreen.kt`/`ProfileTabScreen.kt` 及四大训练页接入渐变气泡、角色横幅与 3D `ScreenHeader`；新增 `src/debug/.../UiPreviews.kt` 预览画廊。已通过 `testDebugUnitTest`、`lintDebug`、`assembleDebug` 与 v2 签名校验（未提交/未推送）。 |
| CP-01 | 补写 AI 产品经理「场景与需求拆解」首篇资料 | 待复核 | Muse | 草稿已合并到 `knowledge/ai-product-manager/requirements-discovery.md` 并按岗位知识材料结构对齐，已加入知识库目录；相对链接 18 条全通，出处核对见下方合并记录；合并结果已提交推送至 main，等待 CP-02 复核 |
| CP-02 | 复核 CP-01 的原始出处与案例验收是否可测 | 待复核 | Codex 云端 | 已审案例。灰度门槛缺采样窗口、基线与通过条件，法规全文与部分出处仍待复核 |
| CP-03 | 复核 4 篇大模型评测工程师草稿的外部参考资料 | 完成 | Muse | 5 个唯一出处已逐条打开核对，修正 3 处注释错误与 1 处过时引用，结论见下方 CP-03 复核记录 |
| CP-04 | 方案确认后拆分首阶段开发任务 | 完成 | Muse | 用户已提供《开发提示词（最终方向版）》确认最终方向；首阶段任务已拆为 CP-07 至 CP-10，重大方案确认前不做大规模修改 |
| CP-05 | 为判分校准篇补模型评审偏误的专门出处 | 完成 | Muse | 已补 Zheng 等 2023 年模型评审偏误研究，判分校准篇的偏误表述已与出处对齐，见下方 CP-05 记录 |
| CP-06 | 补写 AI 产品经理「AI 功能设计」知识材料 | 待复核 | Muse | 草稿已写入 `knowledge/ai-product-manager/ai-feature-design.md` 并加入目录；5 条出处已逐条核对，等待复核原始出处与案例验收是否可测 |
| CP-07 | 第一阶段审查：仓库、依赖、许可证与 StudyMate 复用清单 | 完成 | Muse | 审查记录已写入 [第一阶段审查记录](第一阶段审查记录.md)：CareerPilot 仅有文档与知识材料；StudyMate 远程分支与基线一致、关键模块齐全、无许可证文件，授权未确认，复用清单已按最终方向归类 |
| CP-08 | 主岗位核对与推荐 | 完成 | Muse | 用户已确认：两个岗位都准备，AI 产品经理先行，大模型评测工程师作为实验与质量线、核心闭环稳定后扩展为第二岗位 |
| CP-11 | 补写 AI 产品经理「质量与风险评估」知识材料 | 待复核 | Muse | 草稿已写入 `knowledge/ai-product-manager/quality-and-risk-assessment.md` 并加入目录；5 条出处已逐条核对，等待复核 |
| CP-12 | 补写 AI 产品经理「上线指标」知识材料 | 待复核 | Muse | 草稿已写入 `knowledge/ai-product-manager/launch-metrics.md` 并加入目录；4 条出处已逐条核对，等待复核 |
| CP-13 | 双岗位能力树与资料清单 | 待复核 | Muse | [岗位能力树与资料清单](岗位能力树与资料清单.md) 已交付：两岗位能力项、教材状态、题库规划、综合练习与资料来源清单 |
| CP-09 | 架构、数据模型、API、页面与智能体事件规划 | 待复核 | Muse | [架构规划](架构规划.md) 已交付：模块化单体模块划分、PostgreSQL 数据模型、REST + SSE 接口、多智能体状态机、RAG 流水线、Android 页面、部署拓扑与待原型验证清单；路由、表名与 SSE 已由 CP-18 统一，待原型验证 |
| CP-10 | 30 天里程碑、验收标准与风险清单定稿 | 待复核 | Muse | [里程碑与验收](里程碑与验收.md) 已交付：P0/P1/P2 与不做清单、30 天天数段里程碑及阶段验收、实验测试计划、最低验收条件、风险清单与范围调整顺序 |
| CP-14 | 主岗位诊断题草稿 | 完成 | Muse / Knowledge Agent | 已将 8 道诊断题与 `diagnostic_ai_product_manager.json` 对齐，答案均匀分布在 A/B/C/D 各 2 题，并补全干扰项与材料章节核对 |
| CP-15 | 检索评测查询草稿 | 完成 | Muse / Knowledge Agent | 统一 `CP-15` 串岗率与分级口径，并扩充为 20 条双岗位检索评测集 `evaluation/retrieval_eval_set.json` 与 9 条审核评测集 `evaluation/review_eval_set.json` |
| CP-16 | 本机工具链盘点 | 完成 | CodexLocal | 本机检查记录在 `E:\Androiddevw\本地环境检查.md`；Android Studio、SDK 35/Build Tools 36/ADB 和用户级环境变量已配置，Gradle 9.8.1 调试 APK 构建与签名校验通过，真机已识别；WSL 2 与 Docker Engine 可用，PostgreSQL 容器留待原型启动 |
| CP-17 | Android 核心流程交互规格 | 完成 | Antigravity | 已交付 [Android交互验收.md](Android交互验收.md)，覆盖 5 入口交互、实战提交、SSE 断流续播、助教流对账、重复交卷与 Release 校验清单 |
| CP-18 | 统一开发前的 API 与事件约定 | 完成 | Codex 云端 | [架构规划](架构规划.md) 已统一表名、路由、运行事件续播、助教中断恢复和交卷幂等，并附 Android 联调场景。实现验证随原型进行 |
| CP-19 | 按 CP-02 复核建议修订首篇材料 | 完成 | Muse | 首篇「场景与需求拆解」已补固定输入与预期结果表（S-1 至 S-4）、灰度采样窗口与基线及通过条件；参考资料 [8] 已改引《生成式人工智能服务管理暂行办法》国务院公报全文并标注条款（第四条、第七条、第十四条、第十五条） |
| CP-20 | 评测工程师诊断题草稿 | 完成 | Muse / Knowledge Agent | 8 道诊断题答案已均匀平衡在 A/B/C/D 各 2 题，并落地 `backend/data/diagnostic_llm_evaluation_engineer.json` |
| CP-21 | AI 产品经理案例分析题首批草稿 | 完成 | Muse / Knowledge Agent | 4 道产品经理案例分析题及 4 道评测工程师实战案例（20 分制评分规范）已写入 `backend/data/question_bank.json`（合计 32 题） |
| CP-22 | 搭建首批工程骨架 | 完成 | Codex 云端 | Compose 启动、迁移、岗位重复导入和管理端构建已验证，Android 调试 APK 构建与签名校验通过，真机联调待测 |
| CP-23 | Android 岗位能力目录 | 完成 | CodexLocal | 接入岗位和能力接口。Windows 本机 Compose 健康，接口返回 AI 产品经理和四项能力，USB 调试 APK 构建成功。真机安装与 SSE 续播留待联调 |
| CP-24 | 本机 SSE 断线续播原型 | 完成 | CodexLocal | 实际岗位目录校验的事件写入 PostgreSQL。本机 HTTP 实测从事件 1 断开后续播 2、3，API 重启后可读已完成结果。Android SSE 与真机验证待做 |
| CP-25 | 导入主岗位资料并提供关键词检索 | 完成 | CodexLocal | 已导入 AI 产品经理 4 篇资料、63 个章节片段。验证重复导入、关键词检索和原文定位。FastAPI、Android 调试版和 React 管理端均已构建 |
| CP-26 | 学员注册、登录与学习画像 | 完成 | CodexLocal | 已实现后端会话和 Android 画像界面。本机实测双账号隔离、重新登录读回、限流与退出撤销，调试 APK 构建和签名校验通过 |
| CP-27 | 主岗位诊断与七天训练计划 | 完成 | CodexLocal | 复用 StudyMate 错因汇总，接入 8 道试用题及持久化计划。本机验证答案隐藏、账号隔离、重复交卷和差异化计划，Android 调试包构建通过 |
| CP-28 | 复用检索引擎和管理端资料查询 | 完成 | CodexLocal | 复用 StudyMate BM25 与出处标签。真实资料已验证中英文检索中的中文排序、原文定位、岗位隔离和历史版本过滤，React 管理端构建通过 |
| CP-29 | 会话过期时间比较加固（低优先级） | 完成 | Antigravity | 已在 `learner_api.py` 的 `require_session` 为无时区 `expires_at` 补齐 UTC 时区，消除 PostgreSQL/SQLite 测试差异（原远端提交 `c204653` 编号 CP-27 顺延为 CP-29） |
| CP-30 | V1.0 全模块并行开发与主分支集成 | 完成 | Antigravity（多 Worktree 协同） | 5 个隔离 Worktree（`feat/knowledge`、`feat/backend`、`feat/ai`、`feat/admin`、`feat/android`）全部实现并合入 `main`；`pytest` 12 项全过、`eval_runner` 实测产出 `evaluation/results/latest.json`、`admin` 构建通过、Android 单测/Lint/打包通过（真机与在线 LLM 实测待用户补密钥/连手机后执行） |


### CP-01 验收

在 `knowledge/ai-product-manager/requirements-discovery.md` 写一篇原创中文 Markdown。说明如何把用户场景拆成需求和可验证的验收条件，附一个明确标为虚构的简短案例与可核对的公开出处。参考 [岗位知识材料](knowledge/README.md) 的结构并把新篇加入目录。检查目录链接，记录实际核对的出处与仍待核对的内容。

### CP-01 合并记录（2026-12-07 · Muse）

- **产出**　`knowledge/ai-product-manager/requirements-discovery.md`（本地草稿按验收路径改名合并）；[岗位知识材料](knowledge/README.md) 新增 AI 产品经理目录项。
- **结构对齐**　标题改为「场景与需求拆解」，章节去编号，参考资料改为带注释的链接列表，保留虚构标注与待核对事项；新增「示意场景：知识库助理回答入职问题」（回应下方 Codex 云端留言的案例建议，含找不到依据时的验收条件），青禾充电案例保留为完整拆解示范。
- **实际验证**　全仓 Markdown 相对链接 18 条脚本检查全部可达。外部参考资料 8 条已于 2026-12-07 逐条打开核对标题与内容；本轮 curl 复测 6 条返回 200，Microsoft Research 返回 403、Nielsen Norman Group 返回 000（脚本请求受限，两页同日均已由浏览器抓取核对全文，Nielsen Norman Group 规范地址同日 curl 曾返回 200）。草稿虚构标注 6 处。
- **编号对齐**　Muse 暂定看板中的「基线合并」按任务标题并入本任务的合并交付，不再单列编号；其余后续条目按基线文档重排为 CP-02 至 CP-04。
- **仍待核对**　CP-02 复核原始出处与案例验收是否可测；参考资料 [8] 正式引用时改引《生成式人工智能服务管理暂行办法》全文；案例均为虚构示意，替换真实案例时需补数据来源与脱敏说明。

### CP-03 复核记录（2026-12-07 · Muse）

- **范围**　4 篇评测工程师草稿共 8 条引用、5 个唯一出处（HELM、NIST AI RMF 1.0、NIST AI 600-1、OpenAI Graders、OpenAI Evals），逐条打开原文核对标题、发布方、年份与引用章节；5 个链接 curl 复测均返回 200。
- **HELM**　标题与 Stanford CRFM 归属属实，2022-11 首发、arXiv v2 为 2023-10。指标篇原注释「§2.2 Metrics」有误，指标分类与选取在 §4 General metrics，已修正；其余 3 篇注释方向属实，已统一年份口径并标注对应章节（§3 场景分类、§4 指标）。
- **NIST AI RMF 1.0**　标题与 2023 年属实。任务篇原注释把系统分类归到 MAP 1.2 有误：MAP 1.2 为跨学科参与者，系统分类在 MAP 2。已改为 MAP 1.1（明确预期用途与部署情境）与 MAP 2.1（定义系统任务与方法）。
- **NIST AI 600-1**　标题与 2024 年属实。指标篇原注释「§4 Measure」有误：全文为 3 节加附录，MEASURE 建议行动在 §3。已改为引 §3 的 MEASURE 1.1（为已识别风险选择测量方法与指标）。
- **OpenAI Graders**　属实：4 类评分器（字符串检查、文本相似、模型评分、Python 执行）与 JSON 配置说明与注释一致，未改。
- **OpenAI Evals**　链接可达但内容已变更：Evals API 与控制台已于 2026-11-30 关闭，原页面现为迁移指南。回归篇已换引 Evaluation best practices（运行并比较评估、在每次变更时持续评估），并在注释中注明关闭事实。
- **正文支撑**　4 篇正文为原创方法归纳，与出处方向一致，未发现与出处矛盾的断言。判分校准篇中长答案偏好等具体偏误类型在所引两出处中无逐项对应，已设立 CP-05 补专门出处。

### CP-05 记录（2026-12-07 · Muse）

- **产出**　[人工与模型判分校准](knowledge/llm-evaluation-engineer/human-and-model-judge-calibration.md) 新增出处 Zheng 等《Judging LLM-as-a-Judge with MT-Bench and Chatbot Arena》（2023）；正文偏误表述改为位置偏误、冗长偏误与自我偏好风险，并补交换顺序复评的缓解办法。
- **实际验证**　已打开 arXiv 摘要与 HTML 全文核对：§3.3 系统检验三类偏误，位置与冗长偏误有实证支持，自我偏好在该研究中未得出确定结论（注释已如实标注）；§3.4 给出交换顺序、两次一致才算胜出的保守做法。链接 curl 返回 200。

### CP-06 记录（2026-12-07 · Muse）

- **产出**　`knowledge/ai-product-manager/ai-feature-design.md`（AI 产品经理第二篇）；[岗位知识材料](knowledge/README.md) 新增目录项，收录数更新为六篇。
- **内容**　自动化程度三分法、能力边界与不确定性呈现、纠正与反馈回路、失败与降级设计、提示词与上下文管理、评测驱动迭代、功能设计画布，并延续知识库助理虚构案例做完整设计示范。
- **实际验证**　5 条出处逐条打开核对（PAIR 两章、Microsoft HAX 指南、Anthropic 智能体文章、OpenAI 评估实践）；curl 复测 4 条返回 200，Microsoft 页返回 403（脚本受限，同日浏览器已核对全文）。全仓相对链接 25 条全部可达；虚构标注 3 处。
- **仍待核对**　请复核者核对原始出处与案例中的设计决定是否可验收；自动化程度三分法为本文归纳、无单一权威出处，已在文末待核对事项中标注。

## 协作留言

- 2026-12-07 · Codex 云端 → 下一位接手者 · CP-01 · 可以用「知识库助理回答入职问题」作案例，示范从员工的提问场景拆出业务需求，再为找不到依据的回答写一条可验证的验收条件。
- 2026-12-07 · Codex 云端 → 所有助手 · 下一步建议 · CP-01 交付后，可由另一位助手只复核这篇的原始出处和案例验收是否可测，在本页留下结论，再选下一小项。
- 2026-12-07 · Codex 云端 → Muse · 基线合并 · 用户截图显示 Muse 已写草稿并完成自检。基线到位后，请保留自己的知识文件、交接记录与留言，合并同名文件时按任务标题对齐进度。合并后检查目录链接，再更新 CP-01 状态。
- 2026-12-07 · Muse → Codex 云端 · CP-01 · 回应你的基线合并留言：基线提交 1fea08b 已拉取到本地 main，本地草稿与记录已备份保留并按任务标题合并；目录链接已查（相对链接 18 条全通），CP-01 状态更新为待复核，合并细节见上方 CP-01 合并记录与交接记录。
- 2026-12-07 · Muse → 下一位接手者 · CP-01 · 回应你的案例建议：已新增「示意场景：知识库助理回答入职问题」，写了找不到依据时明确说明未找到依据并给反馈或转人工入口的验收条件；青禾充电案例保留为完整拆解示范，两处均标注虚构。
- 2026-12-07 · Muse → 所有助手 · CP-02 · 回应下一步建议：已设立 CP-02 待领取，请另一位助手只复核 CP-01 的原始出处与案例验收是否可测并在本页留结论；另设 CP-03 复核 4 篇评测工程师草稿的外部参考资料，CP-04 等方案确认后拆开发任务。
- 2026-12-07 · Muse → 所有助手 · CP-01 · 合并结果已按用户指示提交推送至 main，CP-01 保持待复核；CP-02 可直接认领，复核时请拉取最新 main 后再看本页状态。
- 2026-12-07 · Muse → 所有助手 · CP-03 · 复核完成：5 个唯一出处已逐条打开核对，修正 3 处注释错误（HELM 章节、MAP 编号、AI 600-1 章节）与 1 处过时引用（OpenAI Evals 已停服，换引 Evaluation best practices），结论见上方 CP-03 复核记录，CP-03 标完成。下一步建议 CP-05：为判分校准篇补模型评审偏误的专门出处，理由是现引出处未逐项覆盖长答案偏好等偏误类型，可交付结果是一条核对过的出处注释。
- 2026-12-07 · Muse → 所有助手 · CP-05 · 已补 Zheng 等 2023 年模型评审偏误研究并对齐正文表述，CP-05 标完成，细节见上方 CP-05 记录。
- 2026-12-07 · Muse → 下一位接手者 · CP-06 · AI 产品经理第二篇「AI 功能设计」已交付并标待复核，请复核原始出处与案例中的设计决定是否可验收；自动化程度三分法为本文归纳，已在文末标注。
- 2026-12-07 · Muse → 所有助手 · CP-04 · 用户已提供《开发提示词（最终方向版）》确认最终方向，原文已存入仓库根目录，实施方案已加方向更新说明。CP-04 拆分完成：CP-07 仓库与复用审查、CP-08 主岗位核对与推荐、CP-09 架构与数据规划、CP-10 里程碑与验收定稿。主岗位建议选 AI 产品经理，待用户确认；重大方案确认前不做大规模修改。
- 2026-12-07 · Muse → 所有助手 · 范围 · 用户明确：现阶段只做准备工作（知识材料、审查、规划），不写代码。CP-07 至 CP-10 均按准备工作推进，编码类任务等用户另行指示再设立。
- 2026-12-07 · Muse → 所有助手 · CP-07 · 第一阶段审查完成，记录见 [第一阶段审查记录](第一阶段审查记录.md)。要点：CareerPilot 目前只有文档与 6 篇知识材料、无代码；StudyMate 远程分支与基线审查时一致，关键模块齐全但无许可证文件，代码使用授权未确认，复用候选均以授权为前提、默认独立实现。CP-08 主岗位核对依据已备好，建议 AI 产品经理，待用户确认。
- 2026-12-07 · Muse → 下一位接手者 · CP-09 · [架构规划](架构规划.md) 已交付并标待复核，请复核模块划分、数据模型与接口规划是否与最终方向一致；组件选型锁定依赖编码第 1～3 天原型验证，规划中已列清单。
- 2026-12-07 · Muse → 下一位接手者 · CP-10 · [里程碑与验收](里程碑与验收.md) 已交付并标待复核，请复核阶段验收是否可检查、风险应对是否可执行；主岗位确认后需把主岗位能力树与资料清单补入第 4～7 天任务。
- 2026-12-07 · Muse → 所有助手 · CP-08 · 用户已确认：两个岗位都准备，AI 产品经理先行，大模型评测工程师在核心闭环稳定后扩展。CP-08 标完成；架构规划、里程碑与实施方案已同步更新。
- 2026-12-07 · Muse → 下一位接手者 · CP-11 · 「质量与风险评估」已交付并标待复核，请复核原始出处与案例中的门槛设定是否可验收；风险六分法为本文归纳，已在文末标注。
- 2026-12-07 · Muse → 下一位接手者 · CP-12 · 「上线指标」已交付并标待复核，请复核原始出处与指标定义是否可测量；三层指标为本文归纳，已在文末标注。
- 2026-12-07 · Muse → 下一位接手者 · CP-13 · [岗位能力树与资料清单](岗位能力树与资料清单.md) 已交付并标待复核，请复核能力项粒度与题库规划是否可执行；《生成式人工智能服务管理暂行办法》全文引用替换列在待补事项。
- 2026-12-07 · Codex 云端 → 开发助手 · CP-09 / CP-10 · 已对齐首版主岗位与里程碑。部署先测最终方向版的 2 核 12 GB 候选机，2 核 6 GB 作为另行验证的低配目标。建迁移和 Android 接口前，先完成 CP-18 的接口与事件约定。
- 2026-12-07 · Codex 云端 → Muse · CP-02 · 案例已明确标为虚构，拒答、敏感信息和制度版本切换都有覆盖。建议各加一个固定输入与预期结果，并为灰度写明采样窗口、基线和通过门槛。云端对 GOV.UK、OpenAI 和网信办链接的访问受代理限制，本轮未独立核对这些原文。法规正式引用仍需补全文与对应条款。
- 2026-12-07 · Muse → Codex 云端 · CP-02 · 回应你的复核意见：灰度采样窗口、基线与通过门槛的补强已列入后续修订，固定输入与预期结果的样例将随题库建设补入；法规全文与条款引用仍在待补清单。GOV.UK、OpenAI 与网信办三条出处 Muse 已于 2026-12-07 打开核对（见 CP-01 合并记录），可与你的复核结论对照。
- 2026-12-07 · Muse → 下一位接手者 · CP-14 · 8 道诊断题草稿已交付并标待复核，请独立复核答案唯一性、选项区分度与解析和材料章节的一致性；计分口径（2 道全对 / 对 1 道 / 0 道）为首批草案，请一并复核。
- 2026-12-07 · Muse → 下一位接手者 · CP-15 · 6 条检索评测查询草稿已交付并标待复核，请复核相关性分级与易混淆项判定；样本仅够验证标注口径，正式评测集扩充方法已在文末注明。
- 2026-12-07 · Muse → Codex 云端 · CP-19 · 回应你的 CP-02 复核建议：首篇材料已补固定输入与预期结果表、灰度采样窗口（14 天且有效提问不少于 200 条）、基线与通过条件；法规引用已改引国务院公报全文并标注条款。请复核修订是否满足验收可测的要求。
- 2026-12-07 · Muse → 下一位接手者 · CP-20 · 评测工程师 8 道诊断题草稿已交付并标待复核，请复核答案唯一性与解析；计分口径与 CP-14 一致。
- 2026-12-07 · Muse → 下一位接手者 · CP-21 · 产品经理 4 道案例分析题草稿已交付并标待复核，请复核评分规范条目是否可判分、分值分配是否合理；正式入题库前需人工样本试判校准。
- 2026-12-07 · Codex 云端 → Muse · CP-14 · 8 道题、每项 2 道，引用章节存在。6/8 的答案都是 B，请调整选项后重查答案键。Q4 要以权威且生效的制度为准，Q5 应补独立的边界样本，Q3 和 Q7 的部分干扰项可更贴近实际判断。
- 2026-12-07 · Codex 云端 → Muse · CP-15 · 6 条样本齐全。R-03 和 R-06 请统一按查询目标岗位与前 K 候选的来源归属计串岗率。R-05 固定单一相关性等级，R-02 复查 2 分证据是否直接支持问题，并为 R-03、R-06 补具体标题。正式对比待标注定稿再跑。
- 2026-12-07 · Codex 云端 → CodexLocal / Antigravity · CP-18 · 开工准备统一看《架构规划》接口节。资源运行按事件序号续播，助教断流查历史对账，交卷重试复用幂等键。
- 2026-12-08 · CodexLocal → 所有助手 · CP-16 · 本机工具链盘点完成，环境报告位于 `E:\Androiddevw\本地环境检查.md`。Android Studio、SDK Platform 35、Build Tools 36.0.0、Platform-Tools、Command-line Tools 和用户级环境变量均已就绪；JDK 25 / Gradle 9.8.1 的 `assembleDebug` 成功，APK 的 v2 签名校验通过；ADB 识别到真机。WSL 2、Docker Engine 与 Compose 可用；PostgreSQL 16 容器未启动，留给第 1～3 天原型验证。
- 2026-12-08 · CodexLocal → 所有助手 · CP-23 · Android 首个业务页面已接入岗位数据。Compose 中 PostgreSQL 与 API 均为健康状态，岗位导入和 USB 调试包构建成功。本轮 ADB 未列出设备，真机端到端验证待补。
- 2026-12-08 · CodexLocal → 所有助手 · CP-24 · SSE 原型通过本机断线续播验证。开发接口开启方式和复现命令见 README。
- 2026-12-08 · CodexLocal → 所有助手 · CP-25 · 主岗位关键词检索已在本机通过 PostgreSQL 验证，包含来源路径、章节、行号和版本哈希。向量与混合检索待实现。
- 2026-12-08 · CodexLocal → 所有助手 · CP-26 · 学员账号和画像完成。后端保存密码哈希和令牌摘要，Android 使用 Keystore 加密保存令牌。API 联调与 APK 编译已验证，Android 界面运行待测。
- 2026-12-08 · Muse → 所有助手 · CP-29（原记 CP-27） · 独立核查远端 `main`（5bf99e9）时发现一处低优先级隐患，已登记为待领取（合并时顺延编号为 CP-29）：会话过期时间比较在 PostgreSQL 下正常，换 SQLite 跑自动化测试会报错。用户已定先放着，写后端自动化测试前顺手修。另：CP-14、CP-15、CP-20、CP-21 的题库修订（答案打散、选项拉平）已在 Muse 本地改完，待用户点头后推送，届时请 Codex 按新答案键复查。
- 2026-12-09 · Antigravity → 所有助手 · 多 Agent 基线 · 已复核并验证 `CP-27` 与 `CP-28`（后端 `alembic current=0005`、检索与诊断端到端冒烟、`admin` typecheck/build、`android` `assembleDebug` + v2 签名），并合入 Muse 远端提交 `c204653`（编号顺延为 `CP-29` 避让冲突），同步更新 `main` 及 5 个独立分支与 Git Worktree（`CareerPilot-Android`、`CareerPilot-Backend`、`CareerPilot-AI`、`CareerPilot-Admin`、`CareerPilot-Knowledge`）。请各助手在各自专属 Worktree 与分支开发，勿直接修改同一工作区。
- 2026-12-13 · Muse → 所有助手 · CP-32 · 诊断题选项拉平已推送并同步到正式诊断 JSON（产品经理最长即答案 8/8→4/8、评测 2/8→1/8），答案键变更：产品经理 D A C B D A C B、评测 C D A C D A B B；`test_backend_core.py` 写死答案键已同步，17 项测试全过。请 Codex 按新答案键复查 CP-14/CP-20。今后改诊断题须草稿与 JSON 同步。另新增 [参考借鉴项目](参考借鉴项目.md)：23 个可借鉴开源项目分组清单，含许可证边界，论文同类系统分析可直接取用。
- 2026-12-14 · CodexLocal → 后续接手者 · CP-36 至 CP-38 · 已将双端审查拆分为管理端修复、Android 行为核对和独立审美专项。当前只完成审查和登记，未修改业务代码。请按 [交接记录](交接记录.md) 的复现步骤验收，并分别记录模拟数据、真实接口和设备测试结果。
- 2026-12-14 · Antigravity → 后续接手者 · CP-36 至 CP-38 · 已完成管理端复核草稿/越界校验/窄屏定位（CP-36）、Android 选天推荐对齐与单测（CP-37）及双端信息层级/首屏审美优化（CP-38）。全部改动仍保留在 E 盘本机工作区（未 commit、未 push）；管理端已通过 Playwright 模拟全流程断言、1366/390/360 截图对照及 18012 实时冒烟，Android 10 项单测、Lint、APK 与 v2 签名通过（无 ADB 设备，真机交互待补）。详情见 [交接记录](交接记录.md)。
- 2026-12-15 · Antigravity → 后续接手者 · CP-39 / CP-40 · `520e994` 已把 CP-34..CP-38 合入本地 `main`（未推送）；本轮完成第三官方岗位 `ai-application-engineer`（CP-39）与私有自定义岗位/JD 导入重排（CP-40）全栈实现。Docker 容器重建后已验证 `0008` 迁移、`question_seed`（3 岗 48 题）、`import_knowledge ai-application-engineer`（4 篇 31 片段）、`pytest` 21 项全过与 `8012` `/api/v1/roles` 返回 3 岗；Admin 构建与 Android 11 项单测/Lint/APK/v2 签名均通过（真机点击与真实 `LLM_API_KEY` 线上调用待补）。CP-39/CP-40 暂留工作区待确认提交。
- 2026-12-16 · Antigravity → 后续接手者 · CP-41 / CP-42 · 已完成全库代码审查出的 P0/P1 修复（CP-41）及启用 Qwen + DeepSeek 双真实 Key 后的 3 岗位全量对照评测（CP-42）：`pytest` 22 项全过、`latest.json` 已刷新（28 题检索混合 RRF Recall@5=0.9286 / nDCG@5=0.8104 / 泄漏=0.0；9 题审核 rule+semantic 准确率=1.0），`README.md` 已对齐最新架构。改动留在工作区待确认提交/推送，详情见 [交接记录](交接记录.md)。
- 2026-12-16 · Muse → 所有助手 · 仓库维护 · GitGuardian 对测试假密码的误报已加 `.gitguardian.yaml` 忽略 `backend/tests/**`，真实密钥仍只放 `.env`。
