# 新源村情通（Xinyuan Village Service Mini Program）

> **乡村善治 × 适老化服务 × AI 智能帮办** —— 面向吉林省延边/永吉农村真实基层场景的「微信小程序 + Spring Boot + 多模态大模型」融合服务平台，支持 **简体中文 / 조선어（朝鲜语）** 全链路双语切换。

## 核心亮点

### 1. AI Agent 帮办工作流（业务闭环，非简单聊天框）
- **三步透明推理依据链**：展示「检索政策知识库 → 工具执行核验 → 政策溯源生成」全过程，回答自动附带村务/政策原文卡片，查无依据时诚实告知，降低大模型幻觉。
- **对话式工具调用**：支持直接查询本人诉求与政务办件进度、对话自动提取字段生成「诉求预填草稿」并一键带入表单提交、结合家庭户籍档案自动匹配高龄补贴资格。
- **跨语言对话持久化**：切换简体中文 / 朝鲜语后保留完整对话上下文，并支持历史会话实时译文切换与纯朝鲜语合规回答。

### 2. 多模态适老化交互（拍照识图 + 语音辅助）
- **拍照读通知（GLM-4V 视觉多模态）**：村民拍摄纸质村委通知或医保单据，AI 自动 OCR 提取重点、生成大白话解读，并支持一键语音朗读。
- **拍照自动填表**：在诉求/咨询/建议表单页拍摄现场照片（如路灯损坏、道路积水），AI 自动识别场景并回填标题、描述与分类。
- **按住说话与语音朗读**：支持语音提问输入与 AI 回复语音播报，全局字号采用 `≥ 22rpx` 适老化规范。

### 3. B 端村干部工作台与治理数据看板
- **C/B 双色角色隔离**：C 端采用降饱和朱砂红（`#B8322E`）保留党群辨识度，AI 能力统一钴蓝（`#2563EB`）标识，B 端工作台与数据看板采用沉稳政务深蓝（`#1E3A5F`）。
- **B 端 AI 治理助手**：支持一键生成「AI 今日村情简报」研判待办优先级，在诉求工单详情页支持「✨ AI 帮写回复」一键起草规范回复。
- **实时治理效能看板**：实时聚合展示 AI 累计答疑、政策依据命中率、村民好评率、诉求/办件办结率、高频咨询 Top 5 与网格户籍分布。

### 4. 微信生态深度融合与运营闭环
- **LBS 地图选点与导航**：诉求表单接入 `wx.chooseLocation` 选点，管理员处理工单时支持一键 `wx.openLocation` 导航至现场。
- **订阅消息与 Canvas 2D 政策告知卡**：提交诉求/办件后触发进度订阅提醒；文章与政务指南支持前端 Canvas 2D 生成高清政策告知海报并统计转发触达。
- **村务积分超市 & 线上奶茶会**：构建「每日签到 / 建言献策 / 奶茶会报名 → 累积村务积分 → 兑换生活好礼与核销码（`XY-XXXXXX`）」的长效参与留存闭环。

### 5. 内容安全护栏与自动化评测
- **双重内容安全校验**：覆盖 AI 提问、诉求提交、评价与多模态识图入口，结合本地零误杀规则过滤与微信 `msgSecCheck` v2 服务端校验。
- **自动化评测体系**：内置 16 项端到端 AI 能力与安全边界自动化评测脚本（`backend/tests/ai-eval.mjs`），核心指标 **16/16（100%）通过**。

---

## 目录结构

```text
.
├── backend/                     # Spring Boot 3.2 (Java 17) 后端服务
│   ├── src/main/java/com/xinyuan/village/
│   │   ├── common/              # 统一响应、JWT 鉴权拦截器、内容安全护栏
│   │   ├── config/              # Jackson / AI 多模态配置属性
│   │   └── modules/             # ai(含 agent/multimodal/rag/llm)、gov、request、
│   │                            # points、service、family、workbench、user、system
│   ├── src/main/resources/application.yml
│   ├── tests/                   # 自动化冒烟测试与 16 项 AI 评测脚本 (ai-eval.mjs)
│   ├── .env.example             # 环境变量脱敏模板（复制为 .env 使用）
│   └── run.ps1                  # Windows 一键启动脚本（自动加载 .env）
├── cilent/                      # 微信小程序端（使用微信开发者工具导入此目录）
│   ├── api/                     # 按模块封装的 HTTP / SSE / 上传接口
│   ├── assets/                  # 本地统一色系图标与乡村图片素材
│   ├── pages/                   # 首页、AI 网格员、政务办事、诉求、便民、积分超市、
│   │                            # 家庭成员、个人中心/设置、B 端管理员工作台
│   ├── utils/                   # 统一请求、SSE 流式解析、i18n 双语、微信生态/海报工具
│   └── app.json / app.wxss      # 全局路由、TabBar 与 Design Tokens
├── db/                          # MySQL 8 建表、种子数据与增量迁移脚本
│   ├── schema.sql
│   ├── seed.sql
│   └── migrations/
└── temp/                        # 历史接口契约文档与离线 Mock 辅助工具
```

---

## 快速启动指南

### 环境要求
- JDK 17+、Maven 3.8+（已内置 `mvnw`）
- MySQL 8.0+
- 微信开发者工具（推荐稳定版）
- Node.js 18+（用于运行自动化评测脚本）

### 1. 初始化数据库
在 MySQL 中创建数据库并导入建表、种子数据及积分/奶茶会迁移脚本：
```sql
CREATE DATABASE IF NOT EXISTS xinyuan_village DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
```
按顺序执行：
1. `db/schema.sql`
2. `db/seed.sql`
3. `db/migrations/20261214_m5_points_tea_signup.sql`

### 2. 配置后端环境变量并启动
```powershell
cd backend
Copy-Item .env.example .env
# 编辑 backend/.env，填入你的数据库密码与大模型 API Key（如智谱 glm-4-flash / glm-4v-flash）
.\run.ps1
```
服务默认启动在 `http://127.0.0.1:8080`，健康检查：`GET http://127.0.0.1:8080/api/v1/system/health`。
> 若未配置大模型 API Key，将 `AI_ENABLED=false` 即可自动走本地 RAG 规则引擎离线演示。

### 3. 启动微信小程序
1. 打开 **微信开发者工具** → 导入项目 → 选择仓库内的 `cilent/` 目录；
2. 检查 `cilent/utils/config.js` 中 `USE_MOCK: false` 且 `BASE_URL: 'http://127.0.0.1:8080/api/v1'`；
3. 在开发者工具右上角「详情 → 本地设置」勾选「不校验合法域名」即可编译预览。

### 4. 演示账号
| 角色 | 姓名 | 手机号 / 账号 | 密码 | 说明 |
| :--- | :--- | :--- | :--- | :--- |
| 普通村民 | 王秀兰 | `13843216621` | `123456` | 体验 AI 帮办、政务申报、积分超市、家庭成员 |
| 村干部管理员 | 李建国 | `13843219072` | `123456` | 登录直达 B 端工作台、AI 村情简报与治理看板 |

### 5. 运行自动化 AI 与安全评测
```powershell
cd backend
node tests/ai-eval.mjs
```
