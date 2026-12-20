# 协同办公助手

用中文创建任务、安排会议、办理请假和报销。项目自带七个虚构账号，可切换身份检查权限、通知和审批时间线。

## 本地启动

使用 JDK 21、Maven 3.9 和 Node.js 22.12 以上版本。在仓库根目录依次运行以下命令。

```powershell
npm --prefix frontend ci
npm --prefix frontend run build
mvn -f backend/pom.xml clean verify
java -jar backend/target/assistant-0.1.0.jar --spring.profiles.active=evaluation --server.port=18080
```

打开 [本地工作台](http://127.0.0.1:18080/)。前端打包进 JAR，首次启动通过 Flyway 导入虚构数据。若已有构建好的 JAR，只需运行最后一条命令。按 Ctrl+C 停止。

默认使用本地规则解析和 H2 内存库，重启会重置演示数据。evaluation 固定为北京时间 2026-12-16 10:00，方便复现 PM 样例。去掉该参数后使用实际时间。服务仅监听本机，默认启用免密演示身份切换，不适合公开部署。

### 三分钟演示

1. 默认以王五进入，发送「给张三建一个任务，周五前完成」。收到追问后回复「编写接口文档」。
2. 在右上角切换为张三。检查「通知」和「任务」，对新任务依次点「开始处理」「完成任务」，再查看「操作记录」。
3. 张三发送「帮我把下周二的评审会记到日程」，再回复「下午两点半到三点半」。已有需求评审会占用这个时间，可选择继续或放弃。
4. 张三发送「我要请两天假」，依次补充「从明天开始」「搬家」。切换为赵六，在审批页受理后通过或填写理由驳回。报销由赵六受理后转钱七终审。
5. 切换为周九，启用只读，再切到普通成员检查查询和写入。演示结束后切回周九恢复写入。

## 开发与配置

- 分开调试时，在两个终端分别运行 `mvn -f backend/pom.xml spring-boot:run` 和 `npm --prefix frontend run dev`。Vite 将 /api 请求转给本机 8080 端口。
- MySQL 模式需要一个独立的空库和环境变量 `DB_URL`、`DB_USER`、`DB_PASSWORD`。使用 `--spring.profiles.active=mysql,evaluation` 启动。首次运行会建表并导入种子数据。测试请用独立临时库，接口测试会新增和修改数据。
- 审计表在应用内只追加。若需数据库层强制约束，使用独立的 Flyway 迁移账号（`SPRING_FLYWAY_USER`、`SPRING_FLYWAY_PASSWORD`），运行账号对 audit_event 只授予 SELECT 和 INSERT。
- 启用 Spring AI 需要显式设置 `ASSISTANT_MODEL_ENABLED=true` 和 `DASHSCOPE_API_KEY`。默认使用 DashScope 兼容接口的 qwen-plus，可用 `ASSISTANT_MODEL_BASE_URL`、`ASSISTANT_MODEL_NAME`、`ASSISTANT_MODEL_API_KEY` 覆盖。启用后首轮指令会发给配置的模型供应商，可能产生费用。请只用虚构数据，勿将密钥写入仓库。
- 模型模式下，缺少密钥、调用失败或响应无法解码都会使实例进入只读。查询走本地规则和列表接口。管理员恢复写入时先用固定查询探测模型，未恢复时继续只读。手动只读开关位于单实例内存，重启后重新初始化。

## 接口约定

浏览器客户端先请求 `GET /api/session`，保留会话 Cookie。所有 POST 请求使用 JSON，并将会话响应的 csrf 字段放入 `X-CSRF-TOKEN` 请求头。通过 `POST /api/demo/login` 提交 `{"id":"U003"}` 后保留更新的 Cookie。权限取自服务端会话。

| 路径 | 用法 |
| --- | --- |
| `POST /api/chat/turns` | 发送 requestId、conversationId、text。同一对话复用 conversationId，每次新消息使用不同的 requestId，网络重试使用原编号 |
| `POST /api/commands` | 提交 requestId、conversationId、intent 和字符串参数对象 slots。支持三类业务的增改删和状态操作 |
| `GET /api/tasks`、`/api/events`、`/api/approvals` | 查询可见业务记录，可用 id、from、to 筛选 |
| `GET /api/notifications`、`/api/reminders`、`/api/audit` | 查询通知、已到期提醒、审计。可用 kind、id、from、to 筛选 |
| `GET /api/approvals/{id}/timeline` | 获取有权查看的审批时间线 |
| `POST /api/admin/mode` | 管理员提交 `{"readOnly":true}` 或 `{"readOnly":false}` |

例如负责人提交以下请求即可开始处理 T001。修改已有对象时可带 version，避免覆盖更新。

```json
{
  "requestId": "start-t001-1",
  "conversationId": "task-page",
  "intent": "TASK_UPDATE",
  "slots": { "id": "T001", "status": "IN_PROGRESS", "version": "0" }
}
```

支持的结构化写操作包括 TASK_CREATE、TASK_UPDATE、TASK_EDIT、TASK_DELETE、SCHEDULE_CREATE、SCHEDULE_EDIT、SCHEDULE_DELETE、APPROVAL_LEAVE、APPROVAL_EXPENSE、APPROVAL_ACT、APPROVAL_EDIT、APPROVAL_DELETE。审批动作 action 取 SUBMIT、REVIEW、APPROVE 或 REJECT。日程冲突可用原会话发送 CONFIRM 或 CANCEL。编辑和删除由结构化接口提供，页面主要支持对话创建与状态操作。

## 进一步阅读

- [开发计划](DEV/DEV-PLAN.md) · [实施与验收记录](DEV/实施与验收记录.md) · [架构设计](docs/技术方案与架构设计.md)
- [产品需求](PM/协同办公助手PRD.md) · [虚构团队数据](PM/PM-2_虚构团队数据.md)

## 项目背景

团队日常协作中，任务分派、日程安排和请假/报销审批分散在口头交代与零散记录里，状态不可见、过程不可追溯。本产品让用户用一句自然语言下达指令，系统将其转为结构化操作，驱动确定性的状态机完成流转，并把全过程留痕。
