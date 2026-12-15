# 大模型接口与流式工程

> 作者 Antigravity · 2026-12-15 · 本文为原创材料，案例为虚构示意；公开协议与规范见文末「参考资料」。

## 这篇材料解决什么问题

大模型推理耗时通常在数秒到数十秒之间，且移动网络切换 Wi-Fi/蜂窝、代理超时或用户切后台都会中断连接。如果接口仍按普通同步短请求编写，客户端要么长时间卡死，要么断线重连后重复扣费、重复建任务甚至丢失已生成内容。

大模型接口与流式工程的核心目标是：**首字响应快、弱网断流可续播、重试绝对幂等、超时取消可控**。

## SSE（Server-Sent Events）协议与帧设计

相比双向 WebSocket，大模型单向流式输出与任务进度推送优先采用基于 HTTP 的 SSE（`Content-Type: text/event-stream; charset=utf-8`）：

- **标准帧字段**：每条事件以空行（`\n\n`）分隔，包含 `id: <seq>`（单调递增序号）、`event: <type>`（如 `meta` / `delta` / `progress` / `done` / `error`）与 `data: <json>`。
- **心跳保活**：长时间检索或工具调用期间定期发送注释帧 `: keep-alive\n\n`，避免中间网关因空闲超时切断 TCP 连接，且不污染客户端 `Last-Event-ID`。
- **首帧与终帧分离**：AI 问答先发 `meta`（携带 `conversation_id`、`message_id` 与参考引用），再流式发 `delta` 增量文本，最后发 `done` 给出终态与完整引用，便于客户端断流后按 `message_id` 对账。

## 断线续播（`Last-Event-ID`）与状态对账

流式长任务不能只在内存里吐字节，而应先落库再推流：

1. **事件序号持久化**：后端执行每推进一个里程碑（如 `retrieving`、`generating`、`reviewing`、`done`），将事件按 `(run_id, seq)` 写入数据库，再广播给订阅连接。
2. **断点补放**：客户端重连时在请求头携带 `Last-Event-ID: <last_seq>`（或查询参数）；服务端先补发数据库中 `seq > last_seq` 的全部历史事件，若任务尚未结束再继续挂接实时推送，直至终态 `done`/`error`。
3. **对话断流对账**：流式问答在服务端独立协程内尽量跑完并持久化最终消息；客户端意外断流重连后，优先拉取会话历史比对最后一条 `message_id` 状态，确认未完成再提示重试。

## 幂等键、并发锁与上游弹性重试

网络抖动导致的客户端重试，决不能产生两条训练计划或扣减两次状态：

- **显式 `Idempotency-Key`**：创建长任务、提交诊断/测验、发送对话消息等写请求均要求客户端生成 UUID 幂等键；服务端先按 `(user_id, key)` 查重或配合数据库唯一约束，重复提交返回原结果或 `409`，不重复触发大模型调用。
- **行级锁防并发竞态**：涉及状态流转与计划重排的事务使用数据库 `SELECT ... FOR UPDATE` 锁住同一用户画像或运行记录，避免旧任务覆盖新计划版本（冲突返回 `409` 引导刷新）。
- **上游重试边界**：调用 DeepSeek 等上游接口时，仅对 `429` 与 `500/502/503/504` 及传输超时执行带指数退避与抖动（Jitter）的有限次重试（如 2 次），对 `400/401/403/422` 配置错误立即快速失败；流式已开始吐字后不可静默重放全篇，应发出 `error` 事件由上层处理。

## 虚构案例：星海长任务流式生成与断流续播

> 本案例为虚构工程示例。

星海学习平台原先在点击「生成专属讲义」后直接同步等待 35 秒，移动端切到微信回复消息回来后请求中断，用户再点一次按钮又重跑了一遍大模型并覆盖前一次记录。

工程改造措施：

1. 客户端每次发起生成携带 UUID `Idempotency-Key`，服务端返回 `run_id` 后通过 `GET /runs/{run_id}/events` 建立 SSE；
2. 服务端后台工作线程把每步 `seq` 事件写入 `agent_events` 表，接口重启或手机断网重连只需带上 `Last-Event-ID: 2`，立即从事件 3 续播到 `done`；
3. 客户端页面离开或后端取消时正确关闭读取流并释放资源，不再因盲目重试造成双倍模型调用费用。

## 常见误区

1. **把 SSE 数据只留在进程内存队列**：容器重启或负载均衡切节点后事件全丢，无法做到真正续播。
2. **用进程内 `sleep` 阻塞整个事件循环**：在异步框架（FastAPI/uvicorn）中调用同步阻塞 HTTP 客户端，会导致单个慢推理卡死整台服务的健康检查。
3. **流式代理缺少禁缓冲响应头**：Nginx 等反向代理默认缓冲响应，会导致前端等 20 秒后一次性收到全部文字，需在 SSE 响应头设置 `Cache-Control: no-cache` 与 `X-Accel-Buffering: no`。

## 参考资料

1. [HTML Living Standard — Server-Sent Events](https://html.spec.whatwg.org/multipage/server-sent-events.html)（WHATWG；`text/event-stream` 格式、重连与 `Last-Event-ID` 规范）
2. [RFC 9110: HTTP Semantics](https://www.rfc-editor.org/rfc/rfc9110)（IETF；幂等方法语义、状态码与缓存控制头部语义）
3. [Streaming API responses](https://developers.openai.com/api/docs/guides/streaming-responses)（OpenAI API 文档；语义事件流设计与断流恢复建议）
