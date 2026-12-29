package com.mastermind.dashboard.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.mastermind.dashboard.MastermindApp
import com.mastermind.dashboard.data.model.AccountConfig
import com.mastermind.dashboard.data.model.HeaderPair
import com.mastermind.dashboard.data.model.ProviderKind
import com.mastermind.dashboard.data.model.QuotaAccount
import com.mastermind.dashboard.data.model.Region
import com.mastermind.dashboard.data.model.SnapshotStatus
import com.mastermind.dashboard.data.model.StoredCredentials
import com.mastermind.dashboard.data.model.maskSecret
import com.mastermind.dashboard.data.remote.provider.CustomRelayParser
import com.mastermind.dashboard.data.remote.provider.ProbeResult
import com.mastermind.dashboard.data.remote.provider.ProviderRegistry
import com.mastermind.dashboard.data.remote.provider.TraeAdapter
import com.mastermind.dashboard.data.remote.provider.TraeParser
import com.mastermind.dashboard.data.repo.QuotaRepository
import com.mastermind.dashboard.ui.theme.AppColors
import com.mastermind.dashboard.work.WorkScheduler
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.HorizontalDivider
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.SmallTopAppBar
import top.yukonga.miuix.kmp.basic.Surface
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.extended.Back
import top.yukonga.miuix.kmp.overlay.OverlayDialog
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.preference.OverlayDropdownPreference
import top.yukonga.miuix.kmp.preference.SwitchPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
fun EditAccountScreen(
    accountId: String?,
    onBack: () -> Unit,
    onOpenAuth: (ProviderKind, String) -> Unit,
) {
    val repo = MastermindApp.repository
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val workingId = rememberSaveable(accountId) { accountId ?: QuotaRepository.newAccountId() }
    val existing = remember(workingId) { repo.accounts.value.firstOrNull { it.id == workingId } }
    val isNew = existing == null
    val retained = remember(workingId) { if (EditDraftStore.workingId == workingId) EditDraftStore else null }
    val initAccount = retained?.account ?: existing
    val initKind = initAccount?.kind ?: ProviderKind.DEEPSEEK
    val initCfg = initAccount?.config ?: ProviderRegistry.defaultConfig(initKind)

    var closing by remember { mutableStateOf(false) }
    var kind by remember { mutableStateOf(initKind) }
    var label by remember { mutableStateOf(initAccount?.label ?: "") }
    var region by remember { mutableStateOf(initAccount?.region ?: Region.CN) }
    var enabled by remember { mutableStateOf(initAccount?.enabled ?: true) }
    var autoCheckin by remember { mutableStateOf(initAccount?.autoCheckin ?: false) }
    var warnThreshold by remember { mutableStateOf(initAccount?.warnThreshold ?: "") }
    var config by remember { mutableStateOf(initCfg) }
    var headersText by remember {
        mutableStateOf(initCfg.customHeaders.joinToString("\n") { "${it.name}: ${it.value}" })
    }
    var creds by remember {
        mutableStateOf(retained?.credentials ?: existing?.let { repo.credStore.get(it.id) } ?: StoredCredentials())
    }
    var message by remember { mutableStateOf<String?>(null) }
    var testing by remember { mutableStateOf(false) }
    var errorDialog by remember { mutableStateOf<String?>(null) }
    var pendingSave by remember { mutableStateOf<Pair<QuotaAccount, StoredCredentials>?>(null) }
    var showDeleteDialog by remember { mutableStateOf(false) }
    var probeResults by remember { mutableStateOf<List<ProbeResult>?>(null) }
    var probing by remember { mutableStateOf(false) }

    val lastAuth by AuthFlow.lastResult.collectAsState()
    LaunchedEffect(lastAuth) {
        val r = lastAuth
        if (r != null && r.accountId == workingId) {
            creds = r.credentials
            message = r.message
            AuthFlow.clearResult()
            if (r.credentials.webToken.isNotBlank() && existing != null ||
                (kind == ProviderKind.KIMI && r.credentials.accessToken.isNotBlank() && existing != null)
            ) {
                runCatching { repo.refreshAccount(workingId, force = true) }
            }
        }
    }
    if (accountId != null && existing == null) {
        // 账号可能已删除
        LaunchedEffect(Unit) {
            message = "未找到该账号，可能已被删除"
        }
    }

    fun parseHeaders(raw: String): List<HeaderPair> = raw.lines().mapNotNull { line ->
        val t = line.trim()
        if (t.isEmpty() || t.startsWith("#")) return@mapNotNull null
        val idx = t.indexOf(':')
        if (idx <= 0) return@mapNotNull null
        HeaderPair(t.substring(0, idx).trim(), t.substring(idx + 1).trim())
    }

    fun buildAccount(): QuotaAccount {
        val cfg = config.copy(
            baseUrl = config.baseUrl.trim(),
            tokenPlanBaseUrl = config.tokenPlanBaseUrl.trim(),
            userId = config.userId.trim(),
            quotaDivisor = config.quotaDivisor.trim().ifBlank { "500000" },
            currencySymbol = config.currencySymbol.trim(),
            customHeaders = parseHeaders(headersText),
            primaryPath = config.primaryPath.trim(),
            usedPath = config.usedPath.trim(),
            divisor = config.divisor.trim().ifBlank { "1" },
            multiplier = config.multiplier.trim().ifBlank { "1" },
            webUrl = config.webUrl.trim(),
            clientVersion = config.clientVersion.trim(),
            deviceId = config.deviceId.trim(),
        )
        return QuotaAccount(
            id = workingId,
            kind = kind,
            label = label.trim().ifBlank { ProviderRegistry.defaultLabel(kind) },
            region = region,
            enabled = enabled,
            autoCheckin = autoCheckin && supportsAutoCheckin(kind),
            warnThreshold = warnThreshold.trim().ifBlank { null },
            config = cfg,
        )
    }

    fun closeScreen() {
        closing = true
        if (EditDraftStore.workingId == workingId) EditDraftStore.clear()
        if (AuthFlow.draftAccount?.id == workingId) AuthFlow.draftAccount = null
        AuthFlow.clearResult()
        onBack()
    }

    SideEffect {
        if (!closing) {
            EditDraftStore.workingId = workingId
            EditDraftStore.account = buildAccount()
            EditDraftStore.credentials = creds
        }
    }

    BackHandler { closeScreen() }

    fun openAuth() {
        var acc = buildAccount()
        if (acc.kind == ProviderKind.TRAE) {
            if (!TraeParser.isValidDeviceId(acc.config.deviceId)) {
                val generated = TraeAdapter.generateDeviceId()
                acc = acc.copy(config = acc.config.copy(deviceId = generated))
                config = config.copy(deviceId = generated)
            }
        }
        if (acc.kind == ProviderKind.RELAY_SUB2API && acc.config.baseUrl.isBlank()) {
            message = "请先填写站点根地址"
            return
        }
        AuthFlow.draftAccount = acc
        AuthFlow.draftCredentials = creds
        AuthFlow.clearResult()
        onOpenAuth(acc.kind, workingId)
    }

    fun save(acc: QuotaAccount, finalCreds: StoredCredentials) {
        scope.launch {
            repo.saveAccount(acc, finalCreds)
            WorkScheduler.reschedule(context)
            runCatching { repo.refreshAccount(acc.id, force = true) }
            closeScreen()
        }
    }

    fun testAndSave() {
        if (testing) return
        message = null
        val acc = buildAccount()
        val validation = ProviderRegistry.adapter(acc.kind).validate(acc, creds)
        if (validation != null) {
            errorDialog = validation
            pendingSave = null
            return
        }
        testing = true
        scope.launch {
            try {
                val outcome = repo.testAccount(acc, creds)
                val snap = outcome.snapshot
                val ok = snap.status == SnapshotStatus.OK || (snap.status == SnapshotStatus.PARTIAL && snap.primary != null)
                if (ok) {
                    val finalCreds = outcome.updatedCredentials ?: creds
                    creds = finalCreds
                    repo.saveAccountWithSnapshot(acc, finalCreds, snap)
                    WorkScheduler.reschedule(context)
                    closeScreen()
                } else {
                    errorDialog = snap.staleNote ?: "连接测试失败：${statusLabel(snap.status)}"
                    pendingSave = acc to (outcome.updatedCredentials ?: creds)
                }
            } catch (e: Exception) {
                errorDialog = "连接测试异常：${e.message ?: e.javaClass.simpleName}"
                pendingSave = acc to creds
            } finally {
                testing = false
            }
        }
    }

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        topBar = {
            SmallTopAppBar(
                title = if (isNew) "添加账号" else "编辑账号",
                navigationIcon = {
                    IconButton(onClick = { closeScreen() }) {
                        Icon(MiuixIcons.Back, contentDescription = "返回")
                    }
                },
            )
        },
        bottomBar = {
            Surface(color = MiuixTheme.colorScheme.surface) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                ) {
                    Button(
                        onClick = { testAndSave() },
                        modifier = Modifier.fillMaxWidth(),
                        enabled = !testing,
                        colors = ButtonDefaults.buttonColorsPrimary(),
                    ) {
                        Text(if (testing) "正在测试连接…" else "测试连接并保存")
                    }
                }
            }
        },
    ) { padding ->
        Box(modifier = Modifier.fillMaxSize()) {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(
                    start = 16.dp, end = 16.dp,
                    top = padding.calculateTopPadding() + 6.dp,
                    bottom = padding.calculateBottomPadding() + 24.dp,
                ),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                message?.let { msg ->
                    item {
                        Card(insideMargin = PaddingValues(horizontal = 16.dp, vertical = 10.dp)) {
                            Text(msg, style = MiuixTheme.textStyles.body2, color = MiuixTheme.colorScheme.primary)
                        }
                    }
                }

                // 平台类型
                if (isNew) {
                    item {
                        Card(insideMargin = PaddingValues(vertical = 4.dp)) {
                            val officialKinds = listOf(
                                ProviderKind.DEEPSEEK, ProviderKind.MIMO, ProviderKind.WORKBUDDY,
                                ProviderKind.TRAE, ProviderKind.QODER, ProviderKind.KIMI,
                            )
                            val platformItems = officialKinds.map { it.displayName } + "中转站"
                            val relayKindsList = listOf(ProviderKind.RELAY_SUB2API, ProviderKind.RELAY_NEWAPI, ProviderKind.RELAY_CUSTOM)
                            val selectedPlatformIndex = officialKinds.indexOf(kind).let { if (it >= 0) it else officialKinds.size }
                            OverlayDropdownPreference(
                                title = "平台类型",
                                summary = if (kind in relayKindsList) "中转站统一接入入口" else kind.credentialHint,
                                items = platformItems,
                                selectedIndex = selectedPlatformIndex,
                                insideMargin = PaddingValues(horizontal = 4.dp, vertical = 10.dp),
                                onSelectedIndexChange = { idx ->
                                    val newKind = if (idx < officialKinds.size) {
                                        officialKinds.getOrElse(idx) { ProviderKind.DEEPSEEK }
                                    } else {
                                        if (kind in relayKindsList) kind else ProviderKind.RELAY_SUB2API
                                    }
                                    if (newKind != kind) {
                                        kind = newKind
                                        autoCheckin = false
                                        config = ProviderRegistry.defaultConfig(newKind)
                                        headersText = ""
                                        creds = StoredCredentials()
                                        message = null
                                        if (newKind != ProviderKind.TRAE) region = Region.CN
                                    }
                                },
                            )
                        }
                    }
                } else {
                    item {
                        Card(insideMargin = PaddingValues(horizontal = 16.dp, vertical = 10.dp)) {
                            Column {
                                Text(kind.displayName, style = MiuixTheme.textStyles.subtitle, color = MiuixTheme.colorScheme.onSurface)
                                Text("平台类型创建后不可更改；如需更换请删除后重新添加。", style = MiuixTheme.textStyles.footnote2, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                            }
                        }
                    }
                }

                // 基础信息
                item {
                    Card(insideMargin = PaddingValues(horizontal = 16.dp, vertical = 10.dp)) {
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            FormField(label.trim().let { if (it.isBlank()) "备注名（可选，如：主用 DeepSeek）" else "备注名" }, label) { label = it }
                            FormField("预警阈值（可选，低于时通知）", warnThreshold, numberLike = true) {
                                warnThreshold = it.filter { ch -> ch.isDigit() || ch == '.' }
                            }
                            if (kind == ProviderKind.QODER || kind == ProviderKind.TRAE || kind == ProviderKind.KIMI) {
                                OverlayDropdownPreference(
                                    title = "区域",
                                    summary = when (kind) {
                                        ProviderKind.TRAE -> "Trae 首版仅支持国内个人版（国际版预留）"
                                        ProviderKind.KIMI -> "须与 Key 所属站点一致（国内 platform.kimi.com / 海外 platform.kimi.ai 的 Key 不通用）"
                                        else -> "决定官方 PAT 页面与 OpenAPI 域名"
                                    },
                                    items = if (kind == ProviderKind.TRAE) listOf("国内版（首版支持）") else Region.entries.map { it.displayName },
                                    selectedIndex = if (kind == ProviderKind.TRAE) 0 else region.ordinal,
                                    insideMargin = PaddingValues(horizontal = 4.dp, vertical = 10.dp),
                                onSelectedIndexChange = { idx ->
                                        if (kind != ProviderKind.TRAE) {
                                            region = Region.entries.getOrElse(idx) { Region.CN }
                                            if (kind == ProviderKind.KIMI) {
                                                config = config.copy(webUrl = com.mastermind.dashboard.data.remote.provider.KimiAdapter.openPlatformWebUrl(region))
                                            }
                                        }
                                    },
                                )
                            }
                            SwitchPreference(
                                title = "启用自动刷新",
                                insideMargin = PaddingValues(horizontal = 4.dp, vertical = 10.dp),
                                checked = enabled,
                                onCheckedChange = { enabled = it },
                            )
                            if (supportsAutoCheckin(kind)) {
                                SwitchPreference(
                                    title = "自动签到",
                                    summary = if (kind == ProviderKind.TRAE) {
                                        "每天 ${repo.settings.autoCheckinTimeText()} 执行一次（可在设置页修改时间）；风控敏感，失败只通知不重试"
                                    } else {
                                        "每天 ${repo.settings.autoCheckinTimeText()} 执行一次并通知结果（可在设置页修改时间）"
                                    },
                                    insideMargin = PaddingValues(horizontal = 4.dp, vertical = 10.dp),
                                    checked = autoCheckin,
                                    onCheckedChange = { checked ->
                                        autoCheckin = checked
                                        if (!isNew) {
                                            val toSave = buildAccount().copy(autoCheckin = checked)
                                            scope.launch {
                                                repo.saveAccount(toSave, creds)
                                                message = if (checked) "已开启该账号自动签到" else "已关闭该账号自动签到"
                                            }
                                        } else {
                                            message = if (checked) "已勾选自动签到，保存账号后生效" else null
                                        }
                                    },
                                )
                            }
                        }
                    }
                }

                // 中转站统一入口内部：选择站点接入方式（底层保留各自 ProviderKind）
                if (kind == ProviderKind.RELAY_SUB2API || kind == ProviderKind.RELAY_NEWAPI || kind == ProviderKind.RELAY_CUSTOM) {
                    item {
                        Card(insideMargin = PaddingValues(vertical = 4.dp)) {
                            val relayModes = listOf(ProviderKind.RELAY_SUB2API, ProviderKind.RELAY_NEWAPI, ProviderKind.RELAY_CUSTOM)
                            OverlayDropdownPreference(
                                title = "接入方式",
                                summary = "选择站点程序的接口类型",
                                items = listOf("Sub2API", "New API / One API", "自定义接口"),
                                selectedIndex = relayModes.indexOf(kind).coerceAtLeast(0),
                                insideMargin = PaddingValues(horizontal = 4.dp, vertical = 10.dp),
                                onSelectedIndexChange = { idx ->
                                    val newKind = relayModes.getOrElse(idx) { ProviderKind.RELAY_SUB2API }
                                    if (newKind != kind) {
                                        val keepBaseUrl = config.baseUrl
                                        val keepInsecure = config.allowInsecureHttp
                                        kind = newKind
                                        autoCheckin = false
                                        config = ProviderRegistry.defaultConfig(newKind).copy(
                                            baseUrl = keepBaseUrl,
                                            allowInsecureHttp = keepInsecure,
                                        )
                                        headersText = ""
                                        creds = StoredCredentials()
                                        message = null
                                    }
                                },
                            )
                        }
                    }
                }

                // 各平台专属表单
                when (kind) {
                    ProviderKind.DEEPSEEK -> item {
                        Card(insideMargin = PaddingValues(horizontal = 16.dp, vertical = 10.dp)) {
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                FormField("API Key（sk-…，查余额）", creds.apiKey, secret = true) { creds = creds.copy(apiKey = it.trim()) }
                                FormField("网页用量 Token（可选，自动抓取或手动粘贴）", creds.webToken, secret = true) { creds = creds.copy(webToken = it.trim()) }
                                AuthButton("登录 platform.deepseek.com 获取用量令牌") { openAuth() }
                                Hint("登录页已做浏览器兼容处理，输入手机号验证码登录后点「完成登录」自动读取用量令牌；若仍无法登录，可点页面底部「手动粘贴」填入令牌。余额走官方公开 API，用量令牌过期只影响用量区。")
                            }
                        }
                    }

                    ProviderKind.MIMO -> item {
                        Card(insideMargin = PaddingValues(horizontal = 16.dp, vertical = 10.dp)) {
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                FormField("按量 API Key（sk-…，查钱包、日用量、日账单）", creds.apiKey, secret = true) { creds = creds.copy(apiKey = it.trim()) }
                                FormField("Token Plan 专属 Key（tp-…，可选，查套餐余量）", creds.planApiKey, secret = true) { creds = creds.copy(planApiKey = it.trim()) }
                                FormField("Token Plan Base URL", config.tokenPlanBaseUrl) { config = config.copy(tokenPlanBaseUrl = it) }
                                Hint("MiMo 官方财务 OpenAPI：钱包余额主数值为「总可用（含授信）」，并单独列出授信额度避免误判为现金；日账单按 UTC 自然日，实付 = 原价 - 折扣 - 赠金抵扣。")
                            }
                        }
                    }

                    ProviderKind.WORKBUDDY -> item {
                        Card(insideMargin = PaddingValues(horizontal = 16.dp, vertical = 10.dp)) {
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text(
                                    if (creds.cookie.isBlank()) "尚未获取 WorkBuddy 登录 Cookie" else "已获取 Cookie：${maskSecret(creds.cookie)}",
                                    style = MiuixTheme.textStyles.body2,
                                    color = if (creds.cookie.isBlank()) AppColors.Warn else AppColors.Good,
                                )
                                AuthButton(if (creds.cookie.isBlank()) "登录 WorkBuddy 获取 Cookie" else "重新登录 WorkBuddy") { openAuth() }
                                if (creds.cookie.isNotBlank()) {
                                    TextButton(text = "清除已保存的 Cookie", onClick = { creds = creds.copy(cookie = "", userAgent = "") })
                                }
                                Hint("已进入官方登录直达页，推荐点「手机号」验证码登录（微信扫码需另一台设备扫码）。登录页加载约需 5~20 秒，顶部有进度条；登录完成后点底部「完成登录」自动提取 Cookie，也可「手动粘贴」Cookie 或外开浏览器。积分按 BigDecimal 精确解析。")
                            }
                        }
                    }

                    ProviderKind.TRAE -> item {
                        Card(insideMargin = PaddingValues(horizontal = 16.dp, vertical = 10.dp)) {
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                FormField("设备号（12~20 位纯数字，绑定后固定）", config.deviceId, numberLike = true) {
                                    config = config.copy(deviceId = it.filter { ch -> ch.isDigit() })
                                }
                                TextButton(text = "重新生成设备号", onClick = { config = config.copy(deviceId = TraeAdapter.generateDeviceId()) })
                                AuthButton("登录 Trae 授权（新 PKCE 协议）") { openAuth() }
                                val hasToken = creds.accessToken.isNotBlank() || creds.refreshToken.isNotBlank()
                                Text(
                                    if (!hasToken) "尚未授权"
                                    else "已授权：accessToken ${maskSecret(creds.accessToken)} · refreshToken ${maskSecret(creds.refreshToken)}" +
                                        (if (creds.expiresAt > 0) " · 有效期至 ${formatDateTime(creds.expiresAt)}" else ""),
                                    style = MiuixTheme.textStyles.footnote1,
                                    color = if (hasToken) AppColors.Good else AppColors.Warn,
                                )
                                if (hasToken) {
                                    TextButton(text = "清除 Trae 授权", onClick = { creds = creds.copy(accessToken = "", refreshToken = "", expiresAt = 0, userId = "", tokenHost = "", clientId = "", devicePrivateKey = "", deviceInfoJson = "") })
                                }
                                HorizontalDivider(color = MiuixTheme.colorScheme.dividerLine)
                                Hint("高级：也可从电脑端客户端 storage.json 手动复制后粘贴（RefreshToken 用于自动续期，需与设备号匹配）。")
                                FormField("accessToken（手动导入，可选）", creds.accessToken, secret = true) { creds = creds.copy(accessToken = it.trim()) }
                                FormField("refreshToken（手动导入，可选）", creds.refreshToken, secret = true) { creds = creds.copy(refreshToken = it.trim()) }
                                Hint("默认跳转系统浏览器完成授权（避免内置网页跳转被拦截），登录后会自动跳回本 App 保存 Token；若浏览器提示 127.0.0.1 无法访问，复制浏览器地址栏完整链接回授权页粘贴即可。也可切换 App 内网页登录。查询请求头使用 Cloud-IDE-JWT 前缀（非 Bearer）+ x-device-id。")
                            }
                        }
                    }

                    ProviderKind.QODER -> item {
                        Card(insideMargin = PaddingValues(horizontal = 16.dp, vertical = 10.dp)) {
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                FormField("Personal Access Token（PAT）", creds.pat, secret = true) { creds = creds.copy(pat = it.trim()) }
                                AuthButton("登录 Qoder / 打开官方 PAT 页面") { openAuth() }
                                if (creds.jobToken.isNotBlank()) {
                                    Text(
                                        "JobToken 已缓存：${maskSecret(creds.jobToken)}" +
                                            (if (creds.jobTokenExpiresAt > 0) "（有效期至 ${formatDateTime(creds.jobTokenExpiresAt)}）" else ""),
                                        style = MiuixTheme.textStyles.footnote2,
                                        color = AppColors.Good,
                                    )
                                }
                                Hint("登录页可直接手机号登录后生成 PAT，也可点「阿里云登录」；拿到 PAT 后复制，回到登录页底部粘贴框（支持一键读剪贴板）点保存即自动返回。PAT 只在兑换时发送到 Qoder 官方 OpenAPI，自动缓存短期 JobToken 并在过期前 5 分钟续期。额度会合并读取 userQuota 与 addOnQuota（Free 套餐积分常在 addOnQuota），9999 哨兵到期时间显示为「长期有效 / 按订阅周期刷新」。")
                            }
                        }
                    }

                    ProviderKind.KIMI -> item {
                        Card(insideMargin = PaddingValues(horizontal = 16.dp, vertical = 10.dp)) {
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(
                                    if (creds.accessToken.isBlank()) "未登录网页会话（登录后可查看按日消费与按模型用量明细）"
                                    else "已获取网页用量令牌：${maskSecret(creds.accessToken)}" + (if (creds.refreshToken.isNotBlank()) " · 支持自动续期" else ""),
                                    style = MiuixTheme.textStyles.body2,
                                    color = if (creds.accessToken.isBlank()) AppColors.Warn else AppColors.Good,
                                )
                                AuthButton(if (creds.accessToken.isBlank()) "登录 Kimi 开放平台获取用量明细" else "重新登录 Kimi 开放平台") { openAuth() }
                                if (creds.accessToken.isNotBlank()) {
                                    TextButton(text = "清除网页用量令牌", onClick = { creds = creds.copy(accessToken = "", refreshToken = "", userAgent = "") })
                                }
                                FormField("开放平台 API Key（可选，sk-… 查可用 / 现金 / 代金券余额）", creds.apiKey, secret = true) { creds = creds.copy(apiKey = it.trim()) }
                                FormField("Kimi Code 套餐 Key（可选，查 5 小时 / 周 / 月编程额度）", creds.planApiKey, secret = true) { creds = creds.copy(planApiKey = it.trim()) }
                                Hint("三类来源可组合使用：① 点「登录 Kimi 开放平台」手机号登录后点「完成登录」，即可在「明细」页看到和 DeepSeek / MiMo 一致的按日消费柱状图、按模型用量（Tokens/次数/金额）与合集消耗统计；② API Key 在 platform.kimi.com（海外 platform.kimi.ai）「API Keys」创建，查钱包余额；③ Kimi Code 套餐 Key 在 kimi.com/code/console 创建，查编程套餐窗口。账单官方 T+1 早 7 点出账，按日最新一天为昨天。国内/国际站完全独立，请先选对「区域」。")
                            }
                        }
                    }

                    ProviderKind.RELAY_NEWAPI -> item {
                        Card(insideMargin = PaddingValues(horizontal = 16.dp, vertical = 10.dp)) {
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                FormField("站点根地址（https://…）", config.baseUrl) { config = config.copy(baseUrl = it.trim()) }
                                FormField("用户 ID（New-Api-User，数字）", config.userId, numberLike = true) { config = config.copy(userId = it.trim()) }
                                FormField("系统访问令牌（查整个账户钱包，推荐）", creds.accessToken, secret = true) { creds = creds.copy(accessToken = it.trim()) }
                                FormField("sk- 令牌（可选，查单个令牌额度）", creds.apiKey, secret = true) { creds = creds.copy(apiKey = it.trim()) }
                                FormField("quota 换算除数（默认 500000）", config.quotaDivisor, numberLike = true) { config = config.copy(quotaDivisor = it.trim()) }
                                FormField("币种符号（¥ 或 $，默认 ¥）", config.currencySymbol) { config = config.copy(currencySymbol = it.trim()) }
                                FormField("官网地址（可选，点卡片跳转用）", config.webUrl) { config = config.copy(webUrl = it.trim()) }
                                SwitchPreference(title = "允许 HTTP 明文（仅局域网自用）", checked = config.allowInsecureHttp, insideMargin = PaddingValues(horizontal = 4.dp, vertical = 10.dp),
                                    onCheckedChange = { config = config.copy(allowInsecureHttp = it) })
                                Hint("安全提示：系统访问令牌权限接近账户管理权，请只在本机保存；泄露后请到站点控制台重新生成。金额 = quota ÷ 除数（默认 1 元 = 500000 quota，可改）。")
                            }
                        }
                    }

                    ProviderKind.RELAY_SUB2API -> item {
                        Card(insideMargin = PaddingValues(horizontal = 16.dp, vertical = 10.dp)) {
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                FormField("站点根地址（https://…）", config.baseUrl) { config = config.copy(baseUrl = it.trim()) }
                                FormField("API Key（sk-…，查 Key 额度 / 订阅窗口）", creds.apiKey, secret = true) { creds = creds.copy(apiKey = it.trim()) }
                                Text(
                                    if (creds.accessToken.isBlank()) "未登录网页会话（可选：登录后可看账户钱包余额与每日签到）"
                                    else "已获取网页会话：${maskSecret(creds.accessToken)}" + (if (creds.refreshToken.isNotBlank()) " · 含刷新令牌" else ""),
                                    style = MiuixTheme.textStyles.footnote1,
                                    color = if (creds.accessToken.isBlank()) MiuixTheme.colorScheme.onSurfaceVariantSummary else AppColors.Good,
                                )
                                AuthButton(if (creds.accessToken.isBlank()) "登录站点（可选：账户余额与签到）" else "重新登录站点") { openAuth() }
                                if (creds.accessToken.isNotBlank()) {
                                    TextButton(text = "清除网页会话", onClick = { creds = creds.copy(accessToken = "", refreshToken = "", expiresAt = 0) })
                                }
                                FormField("官网地址（可选）", config.webUrl) { config = config.copy(webUrl = it.trim()) }
                                SwitchPreference(title = "允许 HTTP 明文（仅局域网自用）", checked = config.allowInsecureHttp, insideMargin = PaddingValues(horizontal = 4.dp, vertical = 10.dp),
                                    onCheckedChange = { config = config.copy(allowInsecureHttp = it) })
                                Hint("只填 sk- 即可用 /v1/usage 查看 Key 独立配额（5小时/日/7天窗口）、订阅窗口（日/周/月）或钱包余额；登录网页会话（/dashboard）后会额外显示账户总钱包余额并解锁「签到」按钮（POST /api/v1/user/checkin），会话 401 时自动用 refresh_token 续期。金额单位为美元 $。")
                            }
                        }
                    }

                    ProviderKind.RELAY_CUSTOM -> item {
                        Card(insideMargin = PaddingValues(horizontal = 16.dp, vertical = 10.dp)) {
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                FormField("请求 URL（https://…，可填完整余额接口）", config.baseUrl) { config = config.copy(baseUrl = it.trim()) }
                                OverlayDropdownPreference(
                                    title = "HTTP 方法",
                                    items = listOf("GET", "POST"),
                                    selectedIndex = if (config.httpMethod.equals("POST", true)) 1 else 0,
                                    insideMargin = PaddingValues(horizontal = 4.dp, vertical = 10.dp),
                                onSelectedIndexChange = { idx -> config = config.copy(httpMethod = if (idx == 1) "POST" else "GET") },
                                )
                                if (config.httpMethod.equals("POST", true)) {
                                    FormField("请求体 JSON（可留空发 {}）", config.requestBody) { config = config.copy(requestBody = it) }
                                }
                                FormField("主指标 JSON 字段路径（如 data.balance）", config.primaryPath) { config = config.copy(primaryPath = it.trim()) }
                                FormField("已用额度字段路径（可选）", config.usedPath) { config = config.copy(usedPath = it.trim()) }
                                FormField("除数（默认 1）", config.divisor, numberLike = true) { config = config.copy(divisor = it.trim()) }
                                FormField("乘数（默认 1）", config.multiplier, numberLike = true) { config = config.copy(multiplier = it.trim()) }
                                FormField("小数位（默认 2，0~6）", config.decimalPlaces.toString(), numberLike = true) {
                                    config = config.copy(decimalPlaces = it.filter { ch -> ch.isDigit() }.toIntOrNull()?.coerceIn(0, 6) ?: 2)
                                }
                                FormField("币种符号（¥ / $ / 积分）", config.currencySymbol) { config = config.copy(currencySymbol = it.trim()) }
                                FormField("API Key（用于 {{apiKey}} 占位符，可留空）", creds.apiKey, secret = true) { creds = creds.copy(apiKey = it.trim()) }
                                FormField("访问令牌（用于 {{accessToken}} 占位符，可留空）", creds.accessToken, secret = true) { creds = creds.copy(accessToken = it.trim()) }
                                Text("自定义请求头（每行 Name: value，支持 {{apiKey}} / {{accessToken}} / {{userId}} / {{pat}} 占位符）", style = MiuixTheme.textStyles.footnote2, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                                MiuixInput(
                                    label = "自定义请求头（每行 Name: value）",
                                    value = headersText,
                                    placeholder = "Authorization: Bearer {{apiKey}}",
                                    singleLine = false,
                                    onValueChange = { headersText = it },
                                )
                                SwitchPreference(title = "允许 HTTP 明文（仅局域网自用）", checked = config.allowInsecureHttp, insideMargin = PaddingValues(horizontal = 4.dp, vertical = 10.dp),
                                    onCheckedChange = { config = config.copy(allowInsecureHttp = it) })
                                TextButton(
                                    text = if (probing) "正在探测常见接口…" else "自动探测常见余额接口并选择字段",
                                    enabled = !probing && config.baseUrl.isNotBlank(),
                                    onClick = {
                                        if (probing) return@TextButton
                                        probing = true
                                        message = null
                                        val acc = buildAccount()
                                        scope.launch {
                                            try {
                                                probeResults = CustomRelayParser.probe(acc, creds)
                                            } catch (e: Exception) {
                                                probeResults = listOf(ProbeResult(acc.config.baseUrl, emptyList(), e.message ?: "探测失败"))
                                            } finally {
                                                probing = false
                                            }
                                        }
                                    },
                                )
                                Hint("换算公式：展示值 = 原始值 × 乘数 ÷ 除数。自动探测会依次尝试 /v1/usage、/api/user/self、/v1/user/self、/api/usage、/v1/dashboard/billing/credit_grants、/v1/credits、/api/usage/token/、/api/status，并把数值字段列出来供点选（选中后会同时回填请求 URL 与字段路径）。")
                            }
                        }
                    }
                }

                if (!isNew) {
                    item {
                        Card(insideMargin = PaddingValues(4.dp)) {
                            ArrowPreference(
                                title = "删除该账号",
                                summary = "同时删除该账号的加密凭据与历史快照",
                                onClick = { showDeleteDialog = true },
                            )
                        }
                    }
                }
            }

            if (errorDialog != null) {
                OverlayDialog(
                    show = true,
                    title = "连接测试失败",
                    summary = errorDialog,
                    onDismissRequest = { errorDialog = null },
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = { errorDialog = null },
                            modifier = Modifier.fillMaxWidth(),
                            colors = ButtonDefaults.buttonColorsPrimary(),
                        ) { Text("返回修改") }
                        if (pendingSave != null) {
                            TextButton(
                                text = "仍然保存（不推荐，刷新时依然会报错）",
                                onClick = {
                                    val pair = pendingSave
                                    errorDialog = null
                                    pendingSave = null
                                    if (pair != null) save(pair.first, pair.second)
                                },
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }
                }
            }

            if (showDeleteDialog) {
                OverlayDialog(
                    show = true,
                    title = "确认删除账号？",
                    summary = "将删除「${label.ifBlank { kind.displayName }}」的配置、加密凭据与历史快照，无法恢复。",
                    onDismissRequest = { showDeleteDialog = false },
                ) {
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        TextButton(
                            text = "取消",
                            onClick = { showDeleteDialog = false },
                            modifier = Modifier.weight(1f),
                        )
                        Button(
                            onClick = {
                                showDeleteDialog = false
                                scope.launch {
                                    repo.deleteAccount(workingId)
                                    closeScreen()
                                }
                            },
                            modifier = Modifier.weight(1f),
                            colors = ButtonDefaults.buttonColorsPrimary(),
                        ) { Text("确认删除") }
                    }
                }
            }

            probeResults?.let { results ->
                val candidates = results.flatMap { r ->
                    r.candidates.take(8).map { r.endpoint to it }
                }.take(18)
                val errors = results.filter { it.error != null }
                OverlayDialog(
                    show = true,
                    title = "选择余额字段（点击填入）",
                    summary = if (candidates.isEmpty()) "未找到可用数值字段" else "共 ${candidates.size} 个候选（来自 ${results.count { it.candidates.isNotEmpty() }} 个接口）",
                    onDismissRequest = { probeResults = null },
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(420.dp)
                            .verticalScroll(rememberScrollState()),
                    ) {
                        if (candidates.isEmpty()) {
                            Text(
                                errors.joinToString("\n") { "${it.endpoint}：${it.error}" }.ifBlank { "请检查 URL、Key 与请求头" },
                                style = MiuixTheme.textStyles.footnote1,
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            )
                        }
                        candidates.forEach { (endpoint, cand) ->
                            ArrowPreference(
                                title = cand.path,
                                summary = "当前值 ${cand.value} · $endpoint",
                                onClick = {
                                    config = config.copy(baseUrl = endpoint, primaryPath = cand.path)
                                    probeResults = null
                                },
                            )
                        }
                        Spacer(Modifier.height(6.dp))
                        TextButton(
                            text = "关闭",
                            onClick = { probeResults = null },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun FormField(
    label: String,
    value: String,
    secret: Boolean = false,
    numberLike: Boolean = false,
    onValueChange: (String) -> Unit,
) {
    val shortLabel = when {
        label.startsWith("备注名") -> "备注名（可选）"
        label.startsWith("预警阈值") -> "预警阈值（可选）"
        else -> label
    }
    val placeholder = when {
        label.contains("API Key") -> "sk-..."
        label.contains("Token") || label.contains("令牌") -> "粘贴令牌 / Token"
        label.contains("PAT") -> "粘贴 Personal Access Token"
        label.contains("URL") || label.contains("地址") -> "https://"
        label.contains("用户 ID") || label.contains("设备号") -> "纯数字"
        numberLike -> "0"
        secret -> "请输入"
        else -> "选填"
    }
    MiuixInput(
        label = shortLabel,
        value = value,
        onValueChange = onValueChange,
        placeholder = placeholder,
        secret = secret,
        numberLike = numberLike,
        modifier = Modifier.padding(vertical = 2.dp),
    )
}

@Composable
private fun AuthButton(text: String, onClick: () -> Unit) {
    Button(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
        colors = ButtonDefaults.buttonColors(),
    ) {
        Text(text, style = MiuixTheme.textStyles.button)
    }
}

@Composable
private fun Hint(text: String) {
    Text(
        text,
        style = MiuixTheme.textStyles.footnote2,
        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        modifier = Modifier.padding(top = 4.dp, bottom = 2.dp),
    )
}

private fun supportsAutoCheckin(kind: ProviderKind): Boolean =
    kind == ProviderKind.WORKBUDDY || kind == ProviderKind.TRAE || kind == ProviderKind.RELAY_SUB2API
