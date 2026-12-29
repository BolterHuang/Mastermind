<div align="center">

# Mastermind

**AI 额度与积分聚合看板 · Android**

一个页面看清你在所有 AI 平台的钱包余额、套餐 / 积分余量、按日消费、模型用量与到期时间，外加桌面小组件和快捷方式。

[![License](https://img.shields.io/badge/license-MIT-blue.svg)](LICENSE)
![Platform](https://img.shields.io/badge/platform-Android%208.0%2B-green.svg)
![Language](https://img.shields.io/badge/language-Kotlin-orange.svg)
![UI](https://img.shields.io/badge/UI-Compose%20%2B%20Miuix-purple.svg)
![Release](https://img.shields.io/badge/release-v1.10.2--beta-brightgreen.svg)

**[功能说明](#功能说明) · [已适配平台](#已适配平台) · [适配细节](#各平台适配细节) · [构建与运行](#构建与运行) · [许可证](#许可证) · [致谢](#致谢)**

</div>

---

## 目录

- [简介](#简介)
- [功能说明](#功能说明)
- [已适配平台](#已适配平台)
  - [支持总览](#支持总览)
  - [各平台适配细节](#各平台适配细节)
  - [公共适配机制](#公共适配机制)
  - [新增平台适配指南](#新增平台适配指南)
- [构建与运行](#构建与运行)
- [许可证](#许可证)
- [致谢](#致谢)

## 简介

Mastermind 是一个**本地优先**的 Android 应用：无云端依赖、无账号系统、无中转服务器，App 直接在手机上请求各平台官方接口或用户自行配置的站点接口。所有凭证通过 Android Keystore 加密保存在本机，不上传任何数据。

技术栈为**纯 Kotlin**：

- **UI**：Jetpack Compose + [Miuix](https://github.com/miuix-kotlin-multiplatform/miuix) 组件库（含 Miuix 主题、Monet 动态取色、Overlay 弹窗与导航）
- **网络**：OkHttp（关闭自动重定向，仅允许同源重定向，防止凭据被 302 带到第三方）+ kotlinx.serialization
- **存储**：SQLite 保存账号与非敏感快照（每账号最多保留 300 条历史，供趋势图使用）；EncryptedSharedPreferences 保存所有 Key / Token / Cookie
- **后台**：WorkManager 周期刷新 / 链式刷新 / 每日自动签到；仅打开 App 时通过 GitHub Releases 检查更新
- **平台接入层**：`ProviderAdapter` 插件化架构，`ProviderRegistry` 统一注册；一个平台只需实现 `refresh` / `validate` / 可选 `runAction(CHECKIN)`，即可接入看板、明细、合集、小组件与预警

当前版本：`v1.10.2-beta`（versionCode `17`，`minSdk 26` / Android 8.0+，`targetSdk 37`）。

## 功能说明

### 额度看板

主页面。把所有平台账号聚合成一张张卡片，每张卡片实时显示核心额度：钱包余额（¥ / $）、积分余量、套餐剩余、进度条、到期 / 重置时间。支持：

- **长按拖拽排序**：把最关心的平台放最前面，顺序写入本地数据库并同步小组件
- **下拉刷新 / 底部悬浮刷新按钮 / 顶栏刷新**：强制刷新全部启用账号（最多 3 路并发，避免瞬时请求过多）
- **钱包余额合计**：只汇总 `¥` / `$` 主数值（积分、Credits 百分比等不混加），按币种分别合计
- **每账号预警阈值**：低于阈值时触发低余额提醒（对主数值生效）
- **就绪状态一目了然**：正常 / 部分可用 / 需重新授权 / 网络错误 / 被安全防护拦截 / 解析失败，并标注上次成功时间与错误原因

### 明细与统计

底部「明细」Tab，默认进入**合集 · 全部账号**，也可通过下拉切换到单个账号：

- **合集 · 全部账号**：最近一次使用（优先精确到分钟的逐笔流水，无流水账号回退按日统计并标注「按日统计」）、各账号近 30 天现金与积分消耗、合计消耗、最爱用模型（跨账号聚合调用次数与 Tokens，并标注来源账号）
- **单账号明细**：
  - **统计摘要**：平台、主数值、状态、最近更新与异常说明
  - **积分收支明细**（WorkBuddy / Trae / 有逐笔流水的平台）：近 3 / 7 / 30 天或自定义日期范围筛选，全部 / 支出 / 收入切换，按时间展示金额、标题与来源
  - **按日消费（最近 7 天）**：柱状图 + 每日消费金额、Tokens、调用次数（DeepSeek、MiMo、Kimi 等）
  - **按模型用量（近 30 天）**：逐模型展示消费金额、Tokens、调用次数
  - **余额 / 积分历史趋势**：基于本机 SQLite 快照绘制，不依赖平台历史接口
  - **积分包 / 资源包**：当前剩余与到期倒计时

### 桌面小组件

三种尺寸可钉在桌面：**2×2**、**4×2**、**2×4**。显示各账号主数值、进度、状态色点与「更新于」时间；支持按小组件自定义配色、布局、显示哪些账号；点击小组件直达对应账号编辑 / 详情页。小组件数据由 App 每次刷新后统一写入，长按可重新配置。

### 桌面快捷方式（Shortcuts）

长按桌面上的 Mastermind 图标（或拖到桌面）会出现两个快捷入口：

- **签到**：回到看板并对所有已具备签到凭据的启用账号（有 Cookie 的 WorkBuddy、已授权 Token 的 Trae、已登录网页会话的 Sub2API）依次执行一次手动签到；完成后 Snackbar 提示并推送「快捷签到结果」通知，卡片自动刷新
- **明细**：跳过看板直接打开「明细」Tab；若当前停留在编辑 / 授权二级页面会先退回主界面再切换

快捷方式通过静态 `res/xml/shortcuts.xml` 声明，Intent data 为 `mastermind://shortcut/checkin` 与 `mastermind://shortcut/stats`。

### 一键签到与每日自动签到

- 支持签到的平台：**WorkBuddy**、**Trae**、**Sub2API**（需登录网页会话）
- 卡片上有可用签到按钮时可直接一键签到；已签到账号显示当天已签状态与连续天数
- 每个账号单独开关「自动签到」，设置页可配置每天的自动签到时间（本地时区，精确到分钟）
- 自动签到任务由 WorkManager 每日触发，按顺序执行并逐账号上报进度，结果通过系统通知与 Android 16+ Live Updates 卡片展示

### 后台刷新与网络自适应

- 自动刷新周期可在设置页调整：**1 分钟 ~ 7 天**（1~14 分钟使用交替双链一次性任务 + 固定时间网格对齐；≥15 分钟使用系统周期任务）
- 可选**仅 Wi-Fi 刷新**（`UNMETERED` 约束），省电模式下后台刷新自动让路
- 后台唤醒先等系统网络就绪再请求；DNS 失败、连接被拒、TLS 抖动、超时等瞬时故障会等网络恢复后有限重试；未联网时安静跳过本轮，不把「还没联网」写成账号错误
- 内容未变化的快照不重复写库（15 分钟落库节流），但「更新于」时间每次都刷新
- 多接口账号（WorkBuddy、中转站、Kimi）的关键请求已并行化，前台总超时 60 秒、后台 120 秒

### 低余额预警与实时动态（Live Updates）

- 账号主数值低于设定阈值时触发预警；多个低余额账号合并为一张预警卡，避免互相刷屏；划掉后冷却 10 分钟仍低会再次提醒
- 权限过期会单独提醒
- Android 16 QPR1+（API 36.1）支持将签到进度 / 结果与预警提升为系统「实时动态 / Live Updates」；Android 16 初版（36.0）会识别系统能力并自动回退到普通高优先级通知，不会虚报可用

### 应用内自动更新

- 每次打开 App 或切回前台（`onStart`）时，通过 `gh-proxy.com` 加速访问 GitHub Releases 检查更新；后台 / 杀进程后不检测
- 发现新版本自动下载 APK（校验文件大小与 ZIP 头），在 App 内弹窗引导安装；未授予「安装未知应用」权限时自动跳转系统授权页
- 设置页「应用更新」可查看当前版本、最新版本、下载进度，也可手动检查 / 安装；版本比较支持数字段对齐与后缀自然序（如 `1.10.2-beta`）

### 账户管理与登录授权

- 同一平台可添加任意多个账号，中转站可无限添加不同站点
- 每个账号独立凭据与配置：API Key、Token、Cookie；支持在 App 内 WebView 登录后自动抓取（DeepSeek、WorkBuddy、Kimi、Sub2API、Qoder PAT、Trae OAuth），也支持手动粘贴
- 支持导出**不含凭据**的配置备份 JSON、一键清除全部凭据（保留账号配置）、删除账号
- 首次安装有权限引导页（通知权限、自启动设置、省电策略），之后可在设置页重新打开

### 主题与外观

默认跟随系统 Material You 动态取色（Monet），也可锁定为图标蓝种子色；支持浅色 / 深色 / 跟随系统；整体基于 Miuix 组件库，与 MIUI / HyperOS 风格一致。底部悬浮导航栏为澎湃 OS 风格胶囊滑块，支持按住横向拖动切换页面。

### 本地加密与隐私

所有 Key、Token、Cookie 均通过 EncryptedSharedPreferences（Android Keystore）加密保存在设备本地，卸载 App 即全部清除。不内置任何统计 SDK、不上传任何数据、不经过任何中间服务器。

## 已适配平台

### 支持总览

| 平台 | 凭据 / 登录方式 | 区域 | 看板主数值 | 明细页板块 | 签到 |
|---|---|---|---|---|---|
| **DeepSeek** | 官方 API Key（`sk-…`）+ 可选网页登录抓用量令牌 | — | 总余额（¥ / $） | 按日消费、按模型用量、历史趋势 | — |
| **小米 MiMo** | 官方财务 OpenAPI：按量 Key（`sk-`）+ 可选 Token Plan 专属 Key（`tp-`） | — | 总可用余额（¥） | 按日消费（用量 + 日账单）、按模型用量、历史趋势 | — |
| **WorkBuddy** | App 内 WebView 登录自动提取 Cookie（也支持手动粘贴） | — | 总积分 | 积分收支明细、按日消耗、历史趋势、积分包 | 支持（含自动签到） |
| **Trae（个人版）** | OAuth（PKCE + 本地回环 / 系统浏览器 / App 内 WebView）自动换 Token 与续期 | 国内（首版） | 积分总额 | 积分收支明细、按模型用量、历史趋势、积分包 | 支持（含自动签到） |
| **Qoder** | 官方 Personal Access Token（PAT） | 国内 / 国际 | 个人可用 Credits 合计 | 历史趋势（额度摘要）、Credits 口径 | — |
| **Kimi** | 开放平台 API Key（`sk-…`）+ 可选网页登录（`token` / `rtoken`）+ 可选 Kimi Code 套餐 Key（三类可组合） | 国内 / 国际 | 可用余额（¥ / $）；无余额数据时回退近 30 天消费 | 按日消费、按模型用量、历史趋势、Kimi Code 额度条 | — |
| **New API / One API 中转站** | 站点地址 +「系统访问令牌 + 用户 ID」或 `sk-` 令牌 | — | 钱包余额 / Key 剩余额度 | 历史趋势 | — |
| **Sub2API 中转站** | 站点地址 + API Key（`sk-…`）+ 可选网页登录（`/dashboard`） | — | Key 额度 / 账户余额（$） | 历史趋势、订阅窗口 | 支持（网页会话，含自动签到） |
| **自定义中转站** | 任意 HTTPS（显式允许时支持 HTTP）站点 + 自定义请求与字段映射 | — | 由字段映射决定 | 历史趋势 | — |

> 中转站可无限添加：同一站点可加多个账号，不同站点也可分别配置。区域列标「国内 / 国际」的平台需在编辑页选择「区域」，两站账号体系与 Key 相互独立，混用会返回 401。

### 各平台适配细节

#### DeepSeek

- **凭据**
  - 必填其一：官方 API Key（`sk-…`）或网页用量令牌（`localStorage.userToken`，支持直接粘贴 JSON）。
  - 网页令牌可在编辑页点「登录 platform.deepseek.com 获取用量令牌」：WebView 会自动清理旧会话并加载登录页，手机号验证码 / 密码登录后点「完成登录」自动读取 `userToken`、Cookie、设备号并保存；也支持底部「手动粘贴」。
- **接口**
  - 余额：`GET https://api.deepseek.com/user/balance`（Bearer API Key）
  - 用量：`GET https://platform.deepseek.com/api/v0/usage/by_api_key/amount` 与 `/cost`（近 30 天，`start` / `end` 为 UTC+8 当地整天秒值，携带网页令牌、UA、设备号）
- **看板 / 明细展示**
  - 主数值「总余额」，分列充值余额、赠金余额；余额不足时提示 API 不可用
  - 按日消费（金额、Tokens、调用次数）、按模型用量（模型、费用、Tokens、请求次数，兼容官方 `series → buckets → usage.*` 结构及早期扁平数组结构）
- **口径与限制**
  - 币种取接口返回的 `currency`（CNY → `¥`，USD → `$`）；网页令牌只在调用模型用量接口时使用，过期仅影响用量区，余额不受影响
  - 网页令牌被挤下线 / 风控（`40002` / `40003` / `biz_code != 0`）会降级为「部分可用」并提示重新登录

#### 小米 MiMo

- **凭据**
  - 按量 API Key（`sk-…`）：查钱包余额、日用量、日账单
  - Token Plan 专属 Key（`tp-…`，可选）：查套餐周期额度与剩余 Credits；Token Plan Base URL 默认 `https://token-plan-cn.xiaomimimo.com`，可改
- **接口**
  - 余额：`GET https://api.xiaomimimo.com/v1/platform/balance`
  - 日用量：`GET https://api.xiaomimimo.com/v1/platform/usage/daily?start_date=…&end_date=…`
  - 日账单：`GET https://api.xiaomimimo.com/v1/platform/billing/daily?start_date=…&end_date=…`
  - 套餐：`GET {tokenPlanBaseUrl}/v1/platform/token_plan`（Bearer `tp-` Key）
- **看板 / 明细展示**
  - 主数值「总可用（含授信）」；单独列出授信额度，避免把授信误判为现金；另展示现金 / 赠金 / 冻结余额与 Token Plan 进度条、到期时间
  - 日账单按 UTC 自然日聚合：`实付 = 原价 − 折扣 − 赠金抵扣`；按日展示实付、原价、赠金抵扣、Tokens，按模型展示用量与费用
- **口径与限制**
  - 用量与账单来自官方财务 OpenAPI，不需要网页登录，也不会调用推理接口消耗额度
  - 某一路接口失败时降级为「部分可用」，其余板块继续展示

#### WorkBuddy

- **凭据**
  - App 内 WebView 直达官方登录页（`https://www.workbuddy.cn/login/?platform=agents&state=0&redirect_uri=…`），推荐手机号验证码登录，完成后点「完成登录」自动合并多域名 Cookie 并连同 WebView User-Agent 一起加密保存；也支持手动粘贴 Cookie 或外开浏览器
- **接口**（`https://www.workbuddy.cn`，携带 Cookie + 浏览器 UA + `Origin` / `Referer`）
  - 积分总览：`POST /billing/meter/get-user-resource-summary`
  - 资源包 / 积分包：`POST /billing/meter/get-user-resource`
  - 签到状态：`POST /v2/billing/meter/checkin-activity-status`
  - 签到：`POST /v2/billing/meter/daily-checkin`
  - 消耗流水：`POST /billing/meter/get-user-request-usage`（分页）；按日消耗：`POST /billing/meter/get-user-daily-usage`
- **看板 / 明细展示**
  - 主数值总积分；展示四类积分分组、逐笔资源包与到期倒计时、签到状态与连签天数
  - 明细页：积分收支明细（支出 / 收入逐笔，支持近 3 / 7 / 30 天与自定义日期，默认近 3 天）、按日消耗、历史趋势、积分包列表；模型中「最爱用模型」会从流水标题提取模型名补算调用次数
  - 支持手动签到与每日自动签到
- **口径与限制**
  - 汇总接口成功后，资源包、签到状态、消耗流水、按日消耗、收入流水 5 块 **并行** 拉取，后台弱网下不易被串行请求耗尽超时
  - Cookie 过期会提示「需重新授权」，重新登录即可，不影响历史快照

#### Trae（个人版）

- **凭据与授权**
  - OAuth 2.0 + PKCE：默认跳转系统浏览器授权，登录后回调 `http://127.0.0.1:18080/authorize`（本地回环服务器接收授权码）；也支持 App 内 WebView 授权与手动粘贴回调链接 / `userJwt`
  - 设备号必须是 12~20 位纯数字，绑定后固定；换 Token / 刷新走 `https://api.trae.cn` 的 `/trae/api/v3/oauth/ExchangeToken`（携带 DeviceInfo 与可选 DeviceProof，旧端点不可用时回退免签名 `/cloudide/api/v3/trae/oauth/ExchangeToken`）
  - 支持高级方式：从电脑端客户端 `storage.json` 复制 RefreshToken 与设备私钥粘贴
- **接口**（`https://api.trae.cn`，请求头 `Authorization: Cloud-IDE-JWT <token>`（非 Bearer）+ `X-Cloudide-Token` / `X-Ide-Token` / `x-device-id` / `User-Agent: Trae/<版本>`）
  - 套餐权益：`/trae/api/v2/pay/user_current_entitlement_list`（回退 `/trae/api/v2/pay/ide_user_ent_usage`）
  - 签到状态：`/trae/api/v2/ug/checkin_credits/status`；签到领取：`/trae/api/v2/ug/checkin_credits/claim`
  - 用量：`/trae/api/v1/pay/query_user_usage_primary`、`/trae/api/v1/pay/query_user_usage_group_by_session`、`/trae/api/v2/pay/credit_grant_records`
- **看板 / 明细展示**
  - 主数值积分总额；展示月赠包 / 签到包额度与到期倒计时、签到状态与连签
  - 明细页：积分收支明细（逐笔支出与发放）、按模型用量、历史趋势、积分包
  - 支持手动签到、每日自动签到；AccessToken 过期自动用 RefreshToken 续期
- **口径与限制**
  - 首版仅支持国内个人版（国际版预留）；区域选项固定国内版
  - 本地回环回调提示「127.0.0.1 无法访问」时授权实际已完成，把浏览器地址栏完整链接粘贴回授权页即可

#### Qoder

- **凭据**
  - 官方 Personal Access Token（PAT，`pt-…`）；可在编辑页点「登录 Qoder / 打开官方 PAT 页面」在 WebView 内手机号或阿里云登录后生成 PAT，复制后点「保存 PAT」一键读剪贴板；也支持手动粘贴
  - PAT 只发送到 Qoder 官方 OpenAPI 用于兑换短期 JobToken，JobToken 加密缓存并在过期前 5 分钟自动续期
- **接口**
  - 区域：国内 `https://openapi.qoder.com.cn` / 国际 `https://openapi.qoder.sh`
  - 兑换：`POST /api/v1/jobToken/exchange`
  - 用量：`GET /api/v2/quota/usage`（旧结构回退 `GET /sash/api/v2/me/usage`）
- **看板 / 明细展示**
  - 主数值「个人可用积分合计」= 套餐剩余 + 加购包剩余 + 专用资源包剩余（不含组织共享包，避免重复相加）
  - 分别展示套餐、加购 / 资源包、组织共享包、专用资源包剩余与到期信息；自动过滤 `9999` 哨兵到期时间，显示「长期有效 / 按订阅周期刷新」
- **口径与限制**
  - 响应兼容 `userQuota` / `addOnQuota` / `orgResourcePackage` / `dedicatedResourcePackages`，Free 套餐积分常出现在 `addOnQuota`
  - 401 / 403 时会用 PAT 再换一次 JobToken 重试；仍失败提示「授权已失效」

#### Kimi

Kimi 有**三套相互独立的凭据体系**，可以只填一种，也可以在同一张卡片组合使用（信息越全，看板与明细越完整）：

1. **开放平台 API Key（`sk-…`）—— 查钱包余额**
   - 获取：国内 `platform.kimi.com`（海外 `platform.kimi.ai`）→「API Keys」创建
   - 接口：`GET https://api.moonshot.cn/v1/users/me/balance`（海外 `https://api.moonshot.ai`）
   - 展示：主数值「可用余额」，分列现金余额、代金券余额；现金为负时提示欠费；币种国内 `¥`、国际 `$`
2. **开放平台网页登录（`token` / `rtoken`）—— 查按日消费与按模型用量（与 DeepSeek / MiMo 明细结构一致）**
   - 获取：编辑页点「登录 Kimi 开放平台获取用量明细」→ WebView 打开 `{origin}/login`（国内 `platform.kimi.com`，国际 `platform.kimi.ai`）→ 手机号验证码登录并等页面跳回控制台 → 点「完成登录」自动读取 `localStorage` 的 `token`（访问令牌）与 `rtoken`（刷新令牌）并加密保存；提取后立即清理 WebView 的 Cookie / localStorage，避免多账号串号；也支持手动粘贴 token 或 `{t, r}` JSON
   - 续期：HTTP 401 / 403 或业务 `code` 为 `401` / `20001` 时，自动 `POST {origin}/proxy/usercenter?endpoint=refreshToken`（请求头 `Msh-Authorization: <refreshToken>`，无 Bearer 前缀）换取新令牌并重试一次，新令牌回写本地
   - 接口（`{origin}/api` 前缀，`Authorization: Bearer <token>`、`X-Language`、`Referer: {origin}/console/fee-detail`）：
     - `GET /api/v1/settings/user-info`：取组织列表（`organizations[].organization.id`，默认第一个组织；也支持在 `config.organizationId` 指定）
     - `GET /api/v1/organizations/{oid}/daily-bills?start=…&end=…`：按日消费（`recharge_fee` + `voucher_fee`）
     - `GET /api/v1/organizations/{oid}/product-bills?start=…&end=…`：按产品 / 模型聚合的消费金额
     - `GET /api/v1/organizations/{oid}/requests?start=…&end=…&desc=true&limit=100&cursor=…`：逐笔请求明细（`model_id`、`time`、`pt` / `rt` / `ct` 等），用于汇总按日与按模型的 Tokens 与调用次数
   - **金额口径**：接口金额单位为**毫分**（`1 元 = 100,000 毫分`），展示时精确换算为元 / 美元；消费 = `recharge_fee + voucher_fee`（现金 + 代金券实扣合计）
   - **时间口径**：按 UTC+8（Asia/Shanghai）自然日统计；`start` / `end` 为毫秒时间戳且 `end` 取当天 23:59:59.999。官方账单 **T+1 早 7:00（UTC+8）出账**，因此 App 拉取最近 **30 个已出账自然日**（`today-30 00:00` 至 `yesterday 23:59:59.999`），按日最新一天为昨天，不会因查询今天而触发 `data_not_ready`
   - **无消费 / 刚充值未调用**：业务 `code == 0` 且 `data` 为 `null`（或空数组 / 空对象）时按空列表正常处理，不报错；业务 `code != 0` 时会在提示中展示真实业务码与 `message`，不会把 HTTP 200 当作错误原因
   - **分页上限**：`requests` 最多翻 8 页（800 条）；超出时账单金额仍为完整 30 天口径，Tokens / 调用次数按已拉取请求统计
   - 展示：按日消费柱状图与逐日明细（金额、Tokens、次数）、按模型用量（模型 / 产品名、消费金额、Tokens、次数，含 `$web_search` 等非 Token 计费项）、合集页近 30 天消耗与最爱用模型；若只登录网页会话未填 API Key，看板主数值回退为「近 30 天消费」，无账单时明细页显示「暂无已出账的消费记录」说明
3. **Kimi Code 套餐 Key —— 查编程套餐额度**
   - 获取：Kimi Code 控制台（`https://www.kimi.com/code/console`）创建
   - 接口：`GET https://api.kimi.com/coding/v1/usages`（海外 `https://api.kimi.ai/coding/v1/usages`）
   - 展示：5 小时滚动窗口、每周额度（7 天窗口）、月度总额度、月度编码额度；进度条与剩余百分比、重置时间；月度编码额度会标注「包含在月度总额度内」，不重复计入
   - **新旧结构双兼容**：
     - 旧版：`limits[]`（`window.duration` + `timeUnit`，300 分钟 = 5 小时窗口）+ `usage`（周额度）+ `totalQuota`（计数型 `limit` / `used` / `remaining`）
     - 新版：`usages` 对象或数组（`limit_5h`、`limit_7d`、`limit_month_total`、`limit_month_code` 的 `used_ratio` 比率），与旧版并存时旧版计数优先，只补入缺失窗口
- **单框智能识别**：若把 Kimi Code 套餐 Key 填进了「开放平台 API Key」框，余额接口返回 401/403 且未填单独套餐 Key 时，会自动把它当套餐 Key 查编程额度，无需手动挪位置
- **区域**：国内站（`api.moonshot.cn` / `api.kimi.com` / `platform.kimi.com`）与国际站（`api.moonshot.ai` / `api.kimi.ai` / `platform.kimi.ai`）账号、Key、令牌完全独立，混用会返回 401；请在编辑页选择正确的「区域」
- **降级策略**：三路数据任一路成功即可正常出卡片；某一路失败只把状态降为「部分可用」并在提示中写明原因，不遮挡其他数据；只有网页会话未填 Key 且令牌过期时才会提示重新登录

#### New API / One API 中转站

- **凭据**
  - 方式 A（账户钱包）：系统访问令牌 + 用户 ID（请求头 `Authorization: Bearer <令牌>` + `New-Api-User: <用户 ID>`）；系统访问令牌权限接近账户管理权，请只在本机保存
  - 方式 B（Key 额度）：直接填 `sk-` 令牌，查该令牌自身额度
  - 站点名称从 `GET /api/status` 读取，与主查询并行且最多等待 3 秒，避免慢 `/api/status` 拖垮刷新
- **接口**
  - 账户钱包：`GET {base}/api/user/self`（`Authorization: Bearer <系统访问令牌>` + `New-Api-User: <用户 ID>`）
  - 令牌额度：`GET {base}/api/usage/token/`（`Authorization: Bearer <sk- 令牌>`；依次回退 `/api/token/`、`/api/usage/token`），只查询该 Key 自身额度
- **看板 / 明细展示**
  - 主数值为钱包余额；展示已用 / 剩余额度、Key 额度与到期时间；金额换算 `quota ÷ 除数`，默认 `1 元 = 500000 quota`（可在编辑页修改除数与货币符号）
  - 站点地址可带 `/v1`、`/api` 后缀，会自动规范化；支持局域网 HTTP 站点（需在高级设置显式开启 `allowInsecureHttp`）

#### Sub2API 中转站

- **凭据**
  - 站点根地址 + API Key（`sk-…`）：查 Key 独立配额（5 小时 / 日 / 7 天窗口）、订阅窗口（日 / 周 / 月）或钱包余额，金额单位为美元 `$`
  - 可选网页登录：授权页打开 `{base}/dashboard`，登录后自动提取 `auth_token` / `refresh_token` / 过期时间；登录网页会话后会额外显示账户总钱包余额并解锁「签到」按钮
- **接口**
  - Key 用量：`GET {base}/v1/usage?days=30&timezone=Asia/Shanghai`
  - 网页会话：`GET {base}/api/v1/auth/me`、`GET {base}/api/v1/user/checkin`、`POST {base}/api/v1/user/checkin`、`POST {base}/api/v1/auth/refresh`（401 时自动用 `refresh_token` 续期）
  - 站点名：`GET {base}/` 与 `GET {base}/api/v1/settings/public`（并行探测，最多等待 3 秒）
- **看板 / 明细展示**
  - Key 独立配额与订阅窗口进度条、账户余额、每日签到状态与连签天数、签到奖励金额
  - 支持手动签到、每日自动签到与桌面「签到」快捷方式
- **口径与限制**
  - 只填 `sk-` Key 也能正常查看配额；网页会话过期只影响账户余额与签到，不影响 Key 配额展示
  - 若站点使用自签 / 局域网 HTTP，可在高级设置中开启 `allowInsecureHttp`

#### 自定义中转站

- **配置项**：站点 URL、HTTP 方法（GET / POST 等）、请求体、自定义 Header 列表、主数值 / 已用额度 JSON 字段路径、除数、乘数、小数位
- **换算公式**：`展示值 = 原始值 × 乘数 ÷ 除数`
- **自动探测**：编辑页「探测字段」会依次尝试 `/v1/usage`、`/api/user/self`、`/v1/user/self`、`/api/usage`、`/v1/dashboard/billing/credit_grants`、`/v1/credits`、`/api/usage/token/`、`/api/status`，列出所有数值字段路径供点选，选中后自动回填请求 URL 与字段路径
- **安全限制**：默认只允许 HTTPS；局域网 HTTP 必须显式开启 `allowInsecureHttp`；HTTP 客户端禁用自动跨域重定向，Header 只允许发往用户配置的站点

### 公共适配机制

- **统一状态模型**：`SnapshotStatus` 分为 `OK`（正常）、`PARTIAL`（部分可用）、`AUTH_EXPIRED`（需重新授权）、`NETWORK_ERROR`（网络错误）、`WAF_BLOCKED`（被安全防护拦截）、`PARSE_ERROR`（解析失败）。多接口账号部分失败时保留已完成板块并展示原因；失败且无新数据时回退显示上次成功缓存并标注时间
- **网络层约定**：单请求 connect 12 秒 / read 20 秒 / call 25 秒；账号级总预算前台 60 秒、后台 120 秒；DNS、连接被拒、TLS、超时等瞬时错误自动等网络恢复后重试（后台最多 2 次，超时类后台最多 1 次、前台不重试）；`WorkManager` 非 WiFi-only 任务不加 `CONNECTED` 约束，改由 Worker 内主动 `awaitInternet`
- **凭据自动续期一览**

| 平台 | 续期凭据 | 续期方式 |
|---|---|---|
| DeepSeek | 网页用量令牌 | 过期后提示重新登录（不影响余额） |
| Trae | RefreshToken + 设备私钥 | `/trae/api/v3/oauth/ExchangeToken`（DeviceProof 签名，回退免签名端点） |
| Qoder | PAT | 用 PAT 换 JobToken，过期前 5 分钟自动续期；401 时重试一次 |
| Sub2API | `refresh_token` | `POST /api/v1/auth/refresh`，401 自动续期后重试 |
| Kimi | `rtoken` | `POST {origin}/proxy/usercenter?endpoint=refreshToken`（`Msh-Authorization` 头），401 / 业务码 401·20001 时自动续期并重试 |

- **预警阈值口径**：按各账号「主数值」的单位设置（余额为 ¥ / $，积分为分，Kimi Code 独立账号为百分比），汇总时仅把 `¥` / `$` 主数值分别相加，不混加积分 / Credits / 百分比
- **快照与安全**：`snapshot_json` 只保存非敏感额度与统计信息，不包含任何密钥；`config_json` 不保存凭据；凭据单独加密存储在 EncryptedSharedPreferences，与账号 ID 绑定，删除账号时一并清除

### 新增平台适配指南

1. 在 `data/model/Models.kt` 的 `ProviderKind` 枚举新增一项（`displayName` / `shortLabel` / `credentialHint`），如需新字段在 `AccountConfig`（非敏感配置）或 `StoredCredentials`（敏感凭据）中追加默认值，保持 `@Serializable` 向后兼容
2. 在 `data/remote/provider/` 新建 `XxxAdapter : ProviderAdapter`：
   - `kind`：对应枚举值
   - `validate(account, creds)`：保存前检查必填凭据，返回中文错误或 `null`
   - `refresh(account, creds)`：返回 `RefreshOutcome(snapshot, updatedCredentials?)`，把平台数据映射为 `primary` / `breakdown` / `bars` / `packs` / `nearestExpiry` / `daily` / `modelUsage` / `ledger` / `usage`，这些字段会被看板卡片、明细页各板块、合集统计、小组件与预警自动消费
   - `runAction(account, creds, QuickActionId.CHECKIN)`：可选，支持签到才实现
3. 在 `ProviderRegistry` 注册适配器实例，并补全 `defaultConfig`（默认站点地址、Web 地址等）、`defaultLabel`、`supportsWebAuth`（若支持 App 内 WebView 授权）
4. UI 接入：`EditAccountScreen` 增加平台专属表单与（如需）区域选项；`AuthWebViewScreen` 若支持网页授权则补充 `startUrl`、登录完成提取逻辑与手动粘贴解析；`MiuixKit.BrandBadge` 与 `WidgetRenderer` 补充品牌徽标 / 字母
5. 为解析逻辑补充纯 JVM 单元测试（`app/src/test/...`），确保不依赖 Android 框架即可验证字段兼容与异常分支

## 构建与运行

- **环境**：JDK 21、Android SDK（`compileSdk 37`）、Android Studio 或命令行 Gradle；`minSdk 26`（Android 8.0+）
- **单元测试**（纯 JVM，覆盖各平台解析器、更新逻辑、合集统计、快捷方式 URI 等）：

```bash
./gradlew :app:testDebugUnitTest
# Windows 下若 Git Bash 运行 gradlew 报环境变量过长，改用：
cmd //c "gradlew.bat :app:testDebugUnitTest --console=plain"
```

> 项目使用 AGP 9.x，默认只提供 `testDebugUnitTest` 任务，没有 `testReleaseUnitTest`。

- **构建 Release APK**：

```bash
./gradlew :app:assembleRelease
# Windows：
cmd //c "gradlew.bat :app:assembleRelease --console=plain"
```

- **签名配置**：在项目根目录 `local.properties` 中填写（已被 `.gitignore` 忽略，不会入库）：

```properties
sdk.dir=你的 Android SDK 路径
RELEASE_STORE_FILE=你的 keystore 路径
RELEASE_STORE_PASSWORD=...
RELEASE_KEY_ALIAS=...
RELEASE_KEY_PASSWORD=...
```

未配置 release 签名时会回退使用 debug 签名。发布产物约定放在 `dist/`（不入库），版本号在 `app/build.gradle.kts` 的 `defaultConfig` 中维护（`versionName` / `versionCode`），GitHub Release 标签与 APK 文件名建议与版本号保持一致（如 `v1.10.2-beta` / `Mastermind-1.10.2-beta-release.apk`），客户端自动更新即可识别。

## 许可证

本项目基于 [MIT License](LICENSE) 开源。

## 致谢

- [Miuix](https://github.com/miuix-kotlin-multiplatform/miuix) — 应用内 UI 组件库
- [Jetpack Compose](https://developer.android.com/compose) — 声明式 UI 框架
- [OkHttp](https://github.com/square/okhttp) / [kotlinx.serialization](https://github.com/Kotlin/kotlinx.serialization) — 网络与 JSON 解析
- [WorkManager](https://developer.android.com/jetpack/androidx/releases/work) — 后台任务调度
