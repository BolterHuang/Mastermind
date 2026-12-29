<div align="center">

# Mastermind

**AI 额度与积分聚合看板 · Android**

一个页面看清你在所有 AI 平台的钱包余额、套餐 / 积分余量、按日消费、模型用量与到期时间，外加桌面小组件和快捷方式。

[![License](https://img.shields.io/badge/license-MIT-blue.svg)](LICENSE)
![Platform](https://img.shields.io/badge/platform-Android%208.0%2B-green.svg)
![Language](https://img.shields.io/badge/language-Kotlin-orange.svg)
![UI](https://img.shields.io/badge/UI-Compose%20%2B%20Miuix-purple.svg)
![Release](https://img.shields.io/badge/release-v1.10.2-brightgreen.svg)

**[功能说明](#功能说明) · [已适配平台](#已适配平台) · [许可证](#许可证) · [致谢](#致谢)**

</div>

---

## 目录

- [简介](#简介)
- [功能说明](#功能说明)
- [已适配平台](#已适配平台)
  - [支持总览](#支持总览)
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

当前版本：`v1.10.2`（versionCode `18`，`minSdk 26` / Android 8.0+，`targetSdk 37`）。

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
- 设置页「应用更新」可查看当前版本、最新版本、下载进度，也可手动检查 / 安装；版本比较支持数字段对齐与后缀自然序（如 `1.10.0-a1`、`1.10.2-beta`）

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

## 许可证

本项目基于 [MIT License](LICENSE) 开源。

## 致谢

- [Miuix](https://github.com/miuix-kotlin-multiplatform/miuix) — 应用内 UI 组件库
- [Jetpack Compose](https://developer.android.com/compose) — 声明式 UI 框架
- [OkHttp](https://github.com/square/okhttp) / [kotlinx.serialization](https://github.com/Kotlin/kotlinx.serialization) — 网络与 JSON 解析
- [WorkManager](https://developer.android.com/jetpack/androidx/releases/work) — 后台任务调度
