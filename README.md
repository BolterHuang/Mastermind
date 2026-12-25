<div align="center">

# Mastermind

**AI 额度与积分聚合看板 · Android**

一个页面看清你在所有 AI 平台的钱包余额、套餐 / 积分余量、用量明细与到期时间，外加一块钉在桌面的实时小组件。

[![License](https://img.shields.io/badge/license-MIT-blue.svg)](LICENSE)
![Platform](https://img.shields.io/badge/platform-Android%208.0%2B-green.svg)
![Language](https://img.shields.io/badge/language-Kotlin-orange.svg)
![UI](https://img.shields.io/badge/UI-Compose%20%2B%20Miuix-purple.svg)
![Release](https://img.shields.io/badge/release-v1.0.10-brightgreen.svg)

**[功能](#功能说明) · [适配平台](#已适配平台) · [许可证](#许可证) · [致谢](#致谢)**

</div>

---

## 目录

- [简介](#简介)
- [功能说明](#功能说明)
- [已适配平台](#已适配平台)
- [许可证](#许可证)
- [致谢](#致谢)

## 简介

Mastermind 是一个**本地优先**的 Android 应用：无云端依赖、无账号系统、无中转服务器，App 直接在手机上请求各平台官方或用户配置的接口。所有凭证加密保存在本地设备中，不上传任何数据。

技术上采用**纯 Kotlin** 实现：UI 为 Jetpack Compose + [Miuix](https://github.com/miuix-kotlin-multiplatform/miuix) 组件库，网络层为 OkHttp + kotlinx-serialization，后台刷新基于 WorkManager。平台接入层采用 **Provider Adapter 插件化架构**，新增平台只需实现一个接口。

## 功能说明

### 额度看板

App 的主页面。把你所有 AI 平台的账户聚合成一张张卡片，每张卡片实时显示该账户的核心额度信息——余额、积分余量、套餐剩余、到期时间一目了然。不用再挨个打开各平台的官网或 App 查额度，打开 Mastermind 一屏看完所有账户。卡片支持**长按拖拽排序**，把最关心的平台放在最前面。

### 用量统计

单独的统计页，查看各账户的消耗明细：今日 / 本月的 Token 用量与消费金额、按日用量、账单明细（含折扣、赠金抵扣、实付金额）。用来回答"这个月花了多少""哪天用得最多"这类问题。

### 桌面小组件

可以把额度卡片直接钉在安卓桌面上，不打开 App 也能随时看到余额和积分余量。小组件随后台刷新自动更新，样式可自定义（配色、布局、显示哪些账户），长按小组件即可进入配置页面调整。

### 账户管理

支持添加任意多个账户：同一平台可以加多个账号（比如多个 DeepSeek Key），中转站可以无限添加不同站点。每个账户独立配置鉴权方式——填 API Key、粘贴 Token，或者直接在 App 内弹出的 WebView 里登录，登录完成后凭证自动提取并加密保存，全程不需要手动抓 Cookie。

### 后台刷新与通知

基于 WorkManager 的周期性后台刷新，按设定的频率自动拉取各平台最新额度。额度变动、套餐即将到期时可通过系统通知提醒，避免"积分过期了才发现"的情况。

### 一键签到

对支持签到的平台（如 WorkBuddy、Trae），可以在 App 内直接触发签到，领取每日积分。签到状态会同步显示在看板卡片上，当天是否已签一眼可见。

### 主题与外观

默认跟随系统 Material You 动态取色（Monet），壁纸变了主题跟着变；也可以锁定为应用主题蓝。整体视觉基于 Miuix 组件库，与 MIUI / HyperOS 系统风格一致。

### 本地加密与隐私

所有 Key、Token、Cookie 均通过 EncryptedSharedPreferences 加密存储在设备本地，卸载 App 即全部清除。不内置任何统计 SDK、不上传任何数据、不经过任何中间服务器——你的额度数据只有你和平台本身知道。


## 已适配平台

| 平台 | 适配方式 | 可查看内容 |
|---|---|---|
| **DeepSeek** | 官方 API Key（余额）+ WebView 登录取网页 Token（用量） | 充值 / 赠金余额、今日 / 本月 Token 与消费、按日用量明细 |
| **小米 MiMo** | 官方财务 OpenAPI（`sk-` / `tp-` Key） | 按量钱包（现金 / 赠金 / 冻结 / 授信）、日用量、日账单、Token Plan 剩余 Credits |
| **WorkBuddy** | App 内 WebView 登录自动提取 Cookie | 总积分、四类积分分组、逐笔到期倒计时、签到状态与签到 |
| **Trae** | OAuth 本地回环换 Token + 自动续期 | 积分总额、月赠包 / 签到包额度与到期、签到状态与签到 |
| **Qoder** | 官方 PAT（Personal Access Token） | 个人套餐 Credits、加购 / 资源包 Credits、到期 / 重置信息 |
| **New API / One API 中转站** | 站点地址 + API Token | 账户余额、Key 额度、已用额度 |
| **Sub2API 中转站** | 站点地址 + Token | 订阅 / 时间窗口额度 |
| **自定义中转站** | URL + Header + JSON 字段路径 + 除数换算 | 依站点返回结构而定 |

> 中转站可无限添加：同一站点可加多个账号，不同站点也可分别配置。


## 许可证

本项目基于 [MIT License](LICENSE) 开源。

## 致谢

- [Miuix](https://github.com/miuix-kotlin-multiplatform/miuix) — 应用内 UI 组件库
- [Jetpack Compose](https://developer.android.com/compose) — 声明式 UI 框架
- [OkHttp](https://github.com/square/okhttp) / [kotlinx.serialization](https://github.com/Kotlin/kotlinx.serialization) — 网络与 JSON 解析
- [WorkManager](https://developer.android.com/jetpack/androidx/releases/work) — 后台任务调度
