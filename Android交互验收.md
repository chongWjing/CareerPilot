# CareerPilot Android 交互规格与验收清单（CP-17）

> 对应协作看板：`CP-17`（分支 `feat/android`）  
> 接口契约基线：[接口契约补充.md](接口契约补充.md) · [架构规划.md](架构规划.md)

本文件定义 CareerPilot Android 学员端 V1.0 的完整信息架构、5-Tab 核心业务交互路径、SSE 断线续播与助教 EOF 对账规则，以及加载/空态/错误/弱网/返回键/软键盘（IME）与打包签名验收清单。所有页面均严守“不伪造 LLM/Embedding 输出与审核状态”原则，服务端缺失模型密钥或发生中断时如实呈现状态与恢复入口。

---

## 1. 总体信息架构与认证拦截

### 1.1 认证与首次建档流（Auth & Onboarding）

1. **会话恢复（冷启动）**：
   - 应用启动后先从 `SessionStore`（Android Keystore `AES/GCM/NoPadding` + AAD 绑定 `API_BASE_URL`）读取本地加密令牌。
   - 若读取成功且不为空，调用 `GET /api/v1/me/profile` 与 `GET /api/v1/roles` 校验令牌并同步画像。
   - 若 Keystore 解密失败或服务端返回 `401`，自动清除本地令牌并展示登录/注册界面，附带明确提示文案。
2. **登录 / 注册（`AuthScreen`）**：
   - 邮箱格式校验 + 密码长度校验（12–128 字符），提交期间锁定按钮防重复提交。
   - 注册调用 `POST /api/v1/auth/register`，登录调用 `POST /api/v1/auth/login`，成功后加密写入 `SessionStore`。
   - 未登录状态下提供「检查服务连接」（`GET /api/v1/health/live`）用于真机联调网络排障。
3. **首次画像建档拦截（Onboarding Gate）**：
   - 登录成功但 `profile == null` 时，强制引导进入「建立学习画像」流程（不可跳过进入 5-Tab 业务页），需选择目标岗位、基础水平（`beginner` / `intermediate` / `advanced`）、学习目标（1–500 字）、每日可投入分钟数（5–480）及选填偏好。
   - 建档页提供「查看岗位与能力目录」入口（只读浏览 `GET /api/v1/roles` 与 `GET /api/v1/roles/{id}/skills`），保存成功后自动进入 5-Tab 主界面。

### 1.2 5-Tab 主导航架构

建立有效画像后进入 Bottom Navigation（Material 3 `NavigationBar`）5 个一级入口：

| Tab | 名称 | 核心职责 | 一级入口子流 |
|---|---|---|---|
| Tab 1 | **今日** | 目标岗位、当前 7 天计划进度、当日/按天任务切换、一键开始训练与重排计划 | 跳转至训练运行/资源阅读、实战作答、阶段测验 |
| Tab 2 | **训练** | 统一训练中心：能力诊断、岗位实战任务、阶段强化测验、训练运行 SSE 与资源阅读 | `DiagnosticScreen` / `PracticalCaseScreen` / `QuizScreen` / `RunResourceScreen` |
| Tab 3 | **助教** | AI 助教多轮流式对话（会话列表/新建、SSE `meta`/`delta`/`done`/`error`、停止生成、EOF 对账、引用溯源） | 会话切换面板、引用原文弹窗 |
| Tab 4 | **能力** | 动态能力掌握度条、错题本筛选与标记已解决、成长报告与计划调整历史 | 技能筛选、错题详情展开 |
| Tab 5 | **我的** | 个人学习画像编辑、岗位切换、岗位能力目录浏览、服务连通性检测、退出登录 | `RoleCatalogScreen` |

---

## 2. 核心业务流程与交互验收

### 2.1 Tab 1 · 今日（7 天计划与任务驱动）

- **前置数据**：`GET /api/v1/plans/current`、`GET /api/v1/me/profile`、`GET /api/v1/roles`。
- **交互路径**：
  1. 顶部展示当前目标岗位徽章、计划版本 `version`、每日时长 `daily_minutes`、最近重排原因 `replan_reason`，以及总体完成进度条（`已完成任务数 / 总任务数`）。
  2. 提供按天筛选芯片（全部 / 第 1 天 … 第 7 天），每张任务卡显示：`task_type` 徽章（`study` 学习 / `practical_case` 实战 / `quiz` 测验）、`title`、`skill_name`、`minutes`、`difficulty`（`basic` / `medium` / `challenge`）、`status`（`pending` / `completed` / `skipped`）与 `source_path`。
  3. **状态切换**：点击「标记完成 / 恢复待办 / 跳过」调用 `PATCH /api/v1/tasks/{task_id}`，成功后局部更新任务状态并刷新进度条。
  4. **开始训练**：
     - `study` 任务：跳转到 Tab 2 的训练运行与资源阅读页，携带 `task_id` 发起 `POST /api/v1/tasks/{task_id}/runs`。
     - `practical_case` 任务：跳转到 Tab 2 的岗位实战任务页，自动按 `task.skill_id` + `task.id` 创建实战作答。
     - `quiz` 任务：跳转到 Tab 2 的阶段强化测验页，按 `task.skill_id` + `task.id` 组卷（最多 5 题）。
  5. **调整每日时间并重排计划**：点击「调整每日时间并重排计划」弹出对话框，输入新分钟数（5–480）及可选重排原因，调用 `POST /api/v1/plans/recalculate`，返回新版本计划后刷新列表（保留已完成任务，重排未完成任务）。
- **空状态**：`plan == null` 时展示引导卡片，提供「前往能力诊断生成计划」按钮直达 Tab 2 能力诊断。

### 2.2 Tab 2 · 训练 · 能力诊断（Diagnostic）

- **接口**：`POST /api/v1/attempts`（`kind="diagnostic"`, `Idempotency-Key`）、`GET /api/v1/attempts/{id}`、`POST /api/v1/attempts/{id}/submit`（`Idempotency-Key`）。
- **交互与幂等验收**：
  1. 进入页面保留 `attemptId`、`startKey`、`submitKey` 与作答映射（`rememberSaveable`），旋转屏幕或切后台恢复后不丢失未提交选择。
  2. 未交卷前题干与选项不包含答案字段；必须全部作答后方可点击提交；提交期间锁定选项与按钮，若网络失败保留同一 `submitKey`，按钮文案变为「重试提交」，确保服务端行锁 + 幂等键只计分一次。
  3. 若同键异答案触发 `409`，明确提示「该作答已提交且内容不一致」，并提供刷新记录入口。
  4. 交卷后展示：`correct / total` 总分、分技能得分列表、`error_focus` 错因汇总、错题解析以及新生成的 7 天训练计划摘要，并同步通知「今日」Tab 刷新当前计划。

### 2.3 Tab 2 · 训练 · 岗位实战任务（Practical Case）

- **接口**：`GET /api/v1/cases?role_id=`、`POST /api/v1/attempts`（`kind="practical_case"`, `question_id` / `skill_id` / `task_id`）、`POST /api/v1/attempts/{id}/submit`。
- **交互路径**：
  1. 展示当前岗位已审核通过（`review_status="approved"`）的实战案例列表，显示难度、`skill_name`、题干摘要与 `source_path`。
  2. 选择案例（或从「今日」实战任务直达）后调用 `POST /api/v1/attempts` 创建作答，界面完整展示案例题干与分项评分规范（`rubric` 列表：评分维度 `criterion`、满分 `max_score`、作答指导 `guidance`）。
  3. 学员在多行文本框输入解决方案（支持最小非空校验与 `imePadding` 避让），使用独立 `submitKey` 幂等提交。
  4. 提交成功后展示：总分 `total_score / max_score`、`grading_mode` 状态徽章、`rubric_breakdown` 逐条得分与评语、改进建议 `suggestions`，以及更新后的计划状态（若有返回）。
  5. **真实评分模式提示**：当 `grading_mode == "rule_pending_review"` 时，明确展示横幅提示「当前使用确定性规则覆盖校验评分，该结果已标记待人工复核，未调用外部大模型」，不伪装 AI 评语。

### 2.4 Tab 2 · 训练 · 阶段强化测验（Quiz）

- **接口**：`POST /api/v1/attempts`（`kind="quiz"`, 可选 `skill_id` 与 `task_id`）、`POST /api/v1/attempts/{id}/submit`。
- **交互路径**：
  1. 支持按「综合薄弱项」或指定具体能力项发起最多 5 题的阶段测验（后端含错题复训加权）。
  2. 逐题单选作答与 `submitKey` 幂等提交，流程与防重复机制同能力诊断。
  3. 交卷后展示得分、逐题正误反馈（`selected_option_id` vs `correct_option_id`、`explanation`、`error_tags`），并提示「掌握度与后续计划已更新」，支持一键跳转到「能力 → 错题本」或「今日」查看最新计划。

### 2.5 Tab 2 · 训练 · SSE 训练运行与资源阅读（Run & Resource & Citation）

- **接口**：`POST /api/v1/tasks/{task_id}/runs`（`202` + `Idempotency-Key` + 可选 `retry_of_run_id`）、`GET /api/v1/runs/{run_id}`、`GET /api/v1/runs/{run_id}/events`（`Last-Event-ID`）、`GET /api/v1/resources/{resource_id}`、`GET /api/v1/sources/{chunk_id}`。
- **SSE 帧解析与 `Last-Event-ID` 断线续播验收**：
  1. **标准 SSE 行状态机（`SseLineParser`）**：
     - 忽略以 `:` 开头的注释心跳帧（如 `: keep-alive`）。
     - 累计多行 `data:`（按 `\n` 拼接），识别 `id:` 与 `event:`，遇到空行派发一帧完整事件并重置帧缓冲；连接正常关闭时若仍有未派发缓冲也予以收尾派发。
  2. **去重与游标推进**：
     - 维护 `lastSeq`（取事件 `id:` 或 JSON 内 `seq` 的最大值）。收到事件时若 `seq <= lastSeq` 则忽略去重；仅处理递增序号事件。
  3. **断线与切后台对账**：
     - 若流意外中断（`IOException` 或非正常 EOF），保留当前已渲染的阶段、返工次数 `rework_count` 与事件历史，界面显示「流式连接中断」与「从序号 `#N` 续播」按钮（并支持自动/手动带 `Last-Event-ID: <lastSeq>` 重连 `GET /api/v1/runs/{run_id}/events`）。
     - 若服务端返回 `204 No Content`、收到 `done`/`error` 终态，或用户返回该运行详情页时，先调用 `GET /api/v1/runs/{run_id}` 获取最新持久化快照对账；若仍为 `queued`/`running`，继续携带最新 `lastSeq` 订阅 SSE。
  4. **状态真实呈现**：
     - 如实展示 `status`（`queued` / `running` / `published` / `failed` / `interrupted`）、`stage`、`rework_count` 及历史事件时间线。
     - 若服务端未配置 `LLM_API_KEY` 导致 `failed` 或收到 `event: error`，直接显示服务端返回的 `error_message`（如“模型密钥未配置…”）与「带原运行 ID 重试生成」（`retry_of_run_id`）按钮，不伪造资源内容。
- **资源阅读与引用弹窗验收**：
  1. 当运行包含有效 `resource_id`（通常为 `published` 终态）时，调用 `GET /api/v1/resources/{resource_id}` 加载结构化资源：
     - 讲义（`lecture_markdown`）：按标题层级、列表、引用块、代码块进行清晰可滚动排版。
     - 实战指南（`case_guide_markdown`）：展示操作步骤与注意事项。
     - 配套练习（`exercise_json`）：结构化展示练习题或原始校验视图。
     - 审核报告（`review_report`）与发布状态（`published`、`manual_review_note`）。
  2. **引用溯源弹窗**：
     - 资源底部的引用列表及正文引用 `[n]` 标签可点击，点击后以弹窗形式加载 `GET /api/v1/sources/{chunk_id}`（若无 `chunk_id` 则退回展示 citation 自带摘要），清晰展示文档标题 `title`、章节 `heading`、仓库路径 `source_path`、起始行号 `start_line` 与原文片段 `text`，支持复制/关闭弹窗。

### 2.6 Tab 3 · 助教（多轮流式对话与 EOF 对账）

- **接口**：`GET /api/v1/conversations`、`POST /api/v1/conversations`、`GET /api/v1/conversations/{id}/messages`、`POST /api/v1/conversations/{id}/messages`（`text/event-stream`）。
- **交互与异常恢复验收**：
  1. **会话管理**：顶部提供当前会话切换下拉/芯片栏与「新建会话」按钮（按当前画像 `role_id` 创建），切换会话后从 `GET /messages` 拉取完整持久化历史。
  2. **发送与流式渲染**：
     - 每次发送前在客户端生成唯一 UUID `client_message_id` 并插入一条本地乐观气泡（或等待流式回复气泡），防止双连击发送。
     - 逐帧消费 POST SSE：
       - `meta`：记录服务端 `message_id`、`retrieval_mode`（如 `hybrid` / `lexical` / `semantic`）与初步 `citations`。
       - `delta`：追加增量文本 `text` 并实时刷新流式回答卡片。
       - `done`：更新最终 `citations`、标记 `completed`，并用持久化数据替换临时流状态。
       - `error`：展示服务端错误 `message`（例如未配置 `LLM_API_KEY` 时的诚实提示），保留已输入问题并支持重试。
  3. **停止生成（Cancel）**：
     - 流式输出期间输入栏右侧显示「停止」按钮；点击后立即取消协程并 `disconnect()` HTTP 连接，保留已接收到的片段文本，同时标注「已停止生成」并提供「同步服务端历史」按钮。
  4. **意外 EOF 对账与 409 去重**：
     - 若流在未收到 `done` 或 `error` 的情况下意外 EOF 或网络报错，自动调用 `GET /api/v1/conversations/{id}/messages` 按 `client_message_id` 对账：
       - 若服务端已落库 `assistant` 消息且 `status == "completed"`，直接展示完整持久化消息与引用；
       - 若未完成或状态为 `interrupted`/`failed`，明确标出中断状态并允许用户用新的 `client_message_id` 重试发送。
     - 若 `POST /messages` 返回 `HTTP 409`（同一 `client_message_id` 重复提交），客户端自动拉取历史消息对账而不视为未知崩溃。
  5. **助教引用核验**：回答卡片下方展示 `retrieval_mode` 标签与可点击的 `[n]` 引用芯片，点击弹出 `GET /api/v1/sources/{chunk_id}` 原文定位对话框。

### 2.7 Tab 4 · 能力（动态掌握度、错题本与成长报告）

- **接口**：`GET /api/v1/me/mastery`、`GET /api/v1/me/mistakes?skill_id=&resolved=`、`PATCH /api/v1/me/mistakes/{id}`、`GET /api/v1/me/report`。
- **交互验收**：
  1. **能力掌握度区**：为当前岗位每项能力展示进度条（当前分 `score` vs 目标线 `target_mastery`）、权重、`sample_count` 与置信度标签（`low` 低置信度 / `medium` 中 / `high` 高）。
  2. **错题本区**：
     - 支持按「全部技能 / 具体技能」和「全部 / 未解决 / 已解决」过滤，调用 `GET /api/v1/me/mistakes` 实时查询。
     - 每条错题展示题干 `prompt`、我的答案 `selected_answer`、正确答案 `correct_answer`、解析 `explanation`、错因标签 `error_tags`，并提供「标记已解决 / 恢复未解决」开关（`PATCH /api/v1/me/mistakes/{id}`）。
  3. **成长报告与重排历史区**：
     - 展示总任务完成率（`completed_tasks / total_tasks`）。
     - 展示 `changes` 列表：能力名称、来源类型（诊断/测验/实战）、变化前后分值（`before_score -> after_score`）、变化原因与时间。
     - 展示 `plan_history` 列表：计划版本号 `version`、每日分钟数 `daily_minutes`、当前生效标志 `active` 与重排原因 `replan_reason`。

### 2.8 Tab 5 · 我的（画像编辑、岗位目录与退出）

- **接口**：`GET /api/v1/me/profile`、`PUT /api/v1/me/profile`、`GET /api/v1/roles`、`GET /api/v1/roles/{id}/skills`、`GET /api/v1/health/live`、`POST /api/v1/auth/logout`。
- **交互验收**：
  1. 展示当前目标岗位与学习参数摘要，支持在页内修改岗位、基础水平、学习目标、每日时间与学习偏好并保存；切换目标岗位保存后提示「目标岗位已更新，建议重新诊断或刷新计划」。
  2. 提供「浏览岗位与能力目录」进入 `RoleCatalogScreen`，切换查看不同岗位的能力权重与目标掌握度。
  3. 提供「检查服务连接」按钮与「退出登录」按钮；退出时调用 `POST /api/v1/auth/logout`（即使服务端返回 401 也继续清理），彻底清空 `SessionStore` 与内存业务状态并回到登录页。

---

## 3. 通用异常、导航与工程验收清单

### 3.1 加载态 / 空态 / 错误态检查表

| 场景 | 预期可验证行为 |
|---|---|
| **加载态（Loading）** | 冷启动读 Keystore、Tab 首屏拉取、提交/生成请求期间展示 `LinearProgressIndicator` 或内联进度提示；所有写操作期间禁用重复点击（`busy == true`）。 |
| **空状态（Empty）** | 无学习计划、当天无任务、无实战案例、无错题、无对话历史、无掌握度变化记录时，均展示明确空态说明及下一步操作引导，不出现空白白屏。 |
| **错误体兼容解析** | `CareerPilotApi` 同时解析后端 `{"code","message"}` 与 FastAPI `{"detail": string | list}` 结构，无消息体时按 HTTP 状态码回退中文提示。 |
| **401 会话过期** | 任意受保护 REST 或 SSE 接口返回 `401` 时，立即清理 `SessionStore` 与页面状态，回到登录页并保留“登录已失效，请重新登录”提示。 |
| **409 / 422 / 429 / 503** | 409 在注册提示“邮箱已注册”，在交卷提示幂等冲突，在助教触发历史对账；422 提示检查输入；429 提示操作过于频繁；503/超时提供“重试”按钮并保留用户输入草稿。 |
| **离线 / 弱网恢复** | 断网不崩溃、不丢失已填问卷/实战作答/助教输入；SSE 断线保留已收帧并允许 `Last-Event-ID` 续播或助教历史对账。 |

### 3.2 Android 系统返回键（BackHandler）与安全区 / 软键盘（IME）验收

| 检查项 | 预期可验证行为 |
|---|---|
| **弹窗优先关闭** | 当引用原文弹窗（`SourceChunkDialog`）或时间重排弹窗打开时，点击返回键或弹窗关闭按钮先关闭弹窗，不退出当前页面。 |
| **子页面逐级返回** | 在诊断、实战、测验、运行与资源、岗位目录子页按系统返回键：非提交锁定状态下返回所属一级 Tab 主页；提交中（`busy`）防误退出丢失结果。 |
| **一级 Tab 返回行为** | 在「训练」「助教」「能力」「我的」Tab 首页按系统返回键，先切换回「今日」Tab；在「今日」Tab 首页按系统返回键由系统默认处理退出应用。 |
| **安全区与防遮挡** | 根容器与底部栏正确适配 `WindowInsets.safeDrawing`；所有含输入表单的页面（登录注册、画像表单、实战作答、重排弹窗、助教输入栏）使用 `imePadding()` 与可滚动布局，软键盘弹出时不遮挡当前输入框与发送/提交按钮。 |

### 3.3 Release 地址校验与构建签名验收

- **Debug 构建**：默认使用 `http://10.0.2.2:8012/api/v1`，可通过 `-PcareerpilotDebugApiBaseUrl=http://127.0.0.1:8012/api/v1` 覆盖，`usesCleartextTraffic="true"`。
- **Release 构建**：`usesCleartextTraffic="false"`；当执行 Release 相关构建任务（如 `assembleRelease` / `bundleRelease`）或显式传入 `-PcareerpilotReleaseApiBaseUrl` 时，Gradle 强制校验其为 `HTTPS` 且路径以 `/api/v1` 结尾（不含 query/fragment），否则构建立即失败；执行 `assembleDebug` / `lintDebug` / `testDebugUnitTest` 时允许未传 Release 地址且不阻塞构建。
- **构建与验证命令**：
  ```powershell
  cd android
  .\gradlew.bat testDebugUnitTest lintDebug assembleDebug --no-daemon
  E:\Androiddevw\android-sdk\build-tools\36.0.0\apksigner.bat verify --verbose app\build\outputs\apk\debug\app-debug.apk
  ```
