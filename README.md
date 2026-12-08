# CareerPilot

CareerPilot 是基于 RAG 与多智能体协作的个性化岗位训练 APP 毕设项目。首版先做 AI 产品经理的训练闭环，大模型评测工程师用于资料准备和检索对比，随后扩展为第二个岗位。

当前工程包含 FastAPI 与 PostgreSQL、Alembic 首次迁移、AI 产品经理岗位数据、原生 Compose 连通性页面，以及 React 管理端健康检查页。

## 启动后端

在仓库根目录运行。默认仅在本机开放 API（8012）与 PostgreSQL（5432），端口和开发数据库设置可参考 `.env.example`。后端容器使用 Python 3.13。

```sh
docker compose up -d --build --wait
docker compose exec api python -m app.seed_roles
curl --fail http://127.0.0.1:8012/api/v1/health/ready
curl --fail http://127.0.0.1:8012/api/v1/roles/ai-product-manager/skills
```

容器启动时执行迁移，岗位导入命令可以重复运行。API 文档在 `http://127.0.0.1:8012/docs`。如果 Cloud 中的 Docker 构建需要信任代理 CA，可用 Compose 覆盖给 API 构建传入 `pip_ca` secret，其文件指向受信任的 CA bundle。Dockerfile 仅在安装依赖时读取它。

## 启动管理端

使用 Node.js 22 或 24。在 `admin/` 中运行：

```sh
npm ci
npm run dev
```

Vite 默认将 `/api` 代理到 `http://127.0.0.1:8012`。API 端口有变化时，通过 `admin/.env.local` 中的 `VITE_API_PROXY_TARGET` 指定实际地址。运行 `npm run build` 可生成静态文件。

## 构建 Android 调试包

使用完整 JDK 25，并在 Android Studio 中将 Gradle JDK 设为该 JDK。构建版本为 Gradle Wrapper 9.8.1、AGP 9.4.1、Kotlin/Compose 插件 2.5.0。安装 Android SDK Platform 35、Build Tools 36.0.0、Platform-Tools 和 Command-line Tools。在 `android/` 中运行 `./gradlew assembleDebug`，Windows 使用 `gradlew.bat assembleDebug`。APK 路径是 `android/app/build/outputs/apk/debug/app-debug.apk`。

调试包默认连接 Android 模拟器上的 `http://10.0.2.2:8012/api/v1`。真机用 USB 调试时，可运行 `adb reverse tcp:8012 tcp:8012`，构建时附加 `-PcareerpilotDebugApiBaseUrl=http://127.0.0.1:8012/api/v1`。应用的「检查服务连接」按钮会实际请求存活接口。

[开发实施方案](开发实施方案.md) · [架构规划](架构规划.md) · [岗位知识材料](knowledge/README.md) · [开发交接](交接记录.md) · [多助手协作看板](AGENTS.md)
