# Mastermind v1.10.2-beta 更新日志（测试版）

> 版本：`v1.10.2-beta`（versionName `1.10.2-beta` / versionCode 17）
> 发布包：`Mastermind-1.10.2-beta-release.apk`
> 校验：SHA-256 `d8b6efdcf735b76321fa60548e3037d46dafc82e1d11dc511339479ab21d444c`

### 追加修复（同版本号重打）
- 修复「刚充值未消费」时 `daily-bills` / `product-bills` 在 HTTP 200 下返回 `data: null` 被误判为失败、并报出误导性文案「日账单 HTTP 200 / 模型账单 HTTP 200」的问题：
  - 业务 `code == 0` 且 `data` 为 `null` 时按空列表正常处理（近 30 天消费 ¥0，不报错、卡片状态为「正常」）；
  - 业务 `code != 0` 时在提示中展示真实业务码与 `message`，不再把 HTTP 200 写进错误原因；
  - 近 30 天暂无账单时「明细」页显示「暂无已出账的消费记录」说明卡片。
> GitHub Release 标签：`v1.10.2-beta`（建议标记为 Pre-release）

## 修正与优化

### Kimi「明细」与 DeepSeek / MiMo 保持一致
- 此前 Kimi 只填充了看板卡片用的余额与进度条，「明细」页只剩摘要和历史趋势。本次补齐 `daily`（按日消费）、`modelUsage`（按模型用量）与 `usage`（消耗汇总），单账号明细页与默认「合集」汇总结构对齐 DeepSeek / MiMo：
  - **按日消费（最近 7 天柱状图 + 逐日明细）**：消费金额、Tokens、调用次数；
  - **按模型用量（近 30 天）**：模型消耗金额、Tokens、调用次数；
  - **合集 · 全部账号**：自动纳入 Kimi 的近 30 天消耗、合计消耗、最近一次使用与最爱用模型；
  - **余额 / 积分历史趋势**：继续保留（并修正 `%` 单位显示成 `%82` 的问题）。
- **新增 Kimi 开放平台网页登录授权**（与 DeepSeek 相同体验）：编辑页点「登录 Kimi 开放平台获取用量明细」→ 手机号登录后等页面进入控制台 → 点「完成登录」自动抓取 `token` / `rtoken` 加密保存，并清理 WebView 本地会话避免多账号串号；支持自动用 `refreshToken`（`rtoken`）续期。也可手动粘贴 token。
- **账单数据口径**：金额取官方控制台 `daily-bills` / `product-bills` 的 `recharge_fee + voucher_fee`（现金 + 代金券实扣，接口单位毫分 `1 元 = 100,000 毫分` 已精确换算）；Tokens 与调用次数由 `/requests` 逐笔明细按 UTC+8 自然日及模型聚合。官方 T+1 早 7:00（UTC+8）出昨日账单，因此按日最新一天为昨天（接口时间窗已按前端逻辑钳制到昨天，避免 `data_not_ready`）。
- 三类凭证可任意组合：API Key 查钱包余额、网页登录查按日/模型消费明细、Kimi Code 套餐 Key 查 5 小时/周/月编程额度；只登录网页会话（不填 API Key）时，卡片主数值显示「近 30 天消费」。任一路失败只把对应板块降级为「部分可用」并在提示中说明原因，不影响其他数据展示。

## 继承自 v1.10.1-beta 的新增

### Kimi 平台支持
- 支持国内版（`platform.kimi.com`）与国际版（`platform.kimi.ai`）区域选择；两类 Key 不通用，主框粘贴 Kimi Code Key 时余额 401 会自动改查套餐额度。

### 桌面快捷方式（App Shortcuts）
- 长按桌面图标显示两个功能入口：
  - **签到**：对所有已具备签到条件的账号（WorkBuddy、Trae、已登录网页会话的 Sub2API）执行手动签到，完成后 Snackbar 提示并推送结果通知；
  - **明细**：直接进入「明细」Tab（若停在二级编辑页会先退回主界面再切换）。

## 说明
- 签名证书与正式版 `v1.10.1` 一致，`versionCode` 递增，可直接覆盖安装 `v1.10.1` / `v1.10.1-beta`。
