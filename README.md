# CareerPilot

CareerPilot 是基于 RAG 与多智能体协作的个性化岗位训练 APP 毕设项目。首版先做 AI 产品经理的训练闭环，大模型评测工程师用于资料准备和检索对比，随后扩展为第二个岗位。

当前工程包含 FastAPI、PostgreSQL 与 Alembic，Android 学员端，以及 React 管理端健康检查页。学员可注册登录、浏览岗位能力，并保存目标岗位和学习画像。

## 启动后端

在仓库根目录运行。默认仅在本机开放 API（8012）与 PostgreSQL（5432），端口和开发数据库设置可参考 `.env.example`。后端容器使用 Python 3.13。

```sh
docker compose up -d --build --wait
docker compose exec api python -m app.seed_roles
curl --fail http://127.0.0.1:8012/api/v1/health/ready
curl --fail http://127.0.0.1:8012/api/v1/roles/ai-product-manager/skills
```

容器启动时执行迁移，岗位导入命令可以重复运行。API 文档在 `http://127.0.0.1:8012/docs`。如果 Cloud 中的 Docker 构建需要信任代理 CA，可用 Compose 覆盖给 API 构建传入 `pip_ca` secret，其文件指向受信任的 CA bundle。Dockerfile 仅在安装依赖时读取它。

## 学员账号与画像

先启动后端并导入岗位。在 Android 端使用邮箱注册，密码长度为 12 至 128 字符。注册后即可选择岗位、填写基础水平、学习目标、每日可投入分钟数及学习偏好。再次登录可读取已保存的画像。

调试接口可在 `http://127.0.0.1:8012/docs` 调用。注册与登录返回 7 天有效的会话令牌，其余学员接口通过 `Authorization: Bearer <token>` 访问。退出会撤销当前会话。开发环境使用单进程限流。

选择「AI 产品经理」并保存画像后，可进入「能力诊断和训练计划」。试用诊断共 8 道单选题，交卷后展示分项得分和错题解析。计划优先安排诊断薄弱项，每天时长来自学习画像。重新打开页面可查询已生成的计划。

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

调试包默认通过 `http://10.0.2.2:8012/api/v1` 从 Android 模拟器访问本机后端。真机用 USB 调试时，运行 `adb reverse tcp:8012 tcp:8012`，构建时附加 `-PcareerpilotDebugApiBaseUrl=http://127.0.0.1:8012/api/v1`。启动并导入岗位后，打开应用即可看到岗位及能力项。「检查服务连接」按钮可单独确认 API 进程是否可达。

[开发实施方案](开发实施方案.md) · [架构规划](架构规划.md) · [岗位知识材料](knowledge/README.md) · [开发交接](交接记录.md) · [多助手协作看板](AGENTS.md)
