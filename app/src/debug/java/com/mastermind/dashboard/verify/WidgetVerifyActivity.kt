package com.mastermind.dashboard.verify

import android.app.Activity
import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.RemoteViews
import android.widget.TextView
import com.mastermind.dashboard.widget.MastermindWidgetProvider
import com.mastermind.dashboard.widget.MastermindWidgetProviderTall
import com.mastermind.dashboard.widget.MastermindWidgetProviderWide
import com.mastermind.dashboard.widget.WidgetItem
import com.mastermind.dashboard.widget.WidgetItemState
import com.mastermind.dashboard.widget.WidgetRenderer
import java.util.Calendar

class WidgetVerifyActivity : Activity() {

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        recreate()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val dark = intent.getBooleanExtra("dark", false)
        val cfg = Configuration(resources.configuration)
        cfg.uiMode = (cfg.uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or
            (if (dark) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO)
        val ctx: Context = createConfigurationContext(cfg)
        window.statusBarColor = if (dark) Color.parseColor("#121316") else Color.parseColor("#F4F7FB")
        window.navigationBarColor = if (dark) Color.parseColor("#121316") else Color.parseColor("#F4F7FB")

        val density = ctx.resources.displayMetrics.density
        fun dp(v: Int) = (v * density + 0.5f).toInt()

        val root = FrameLayout(ctx).apply {
            setBackgroundColor(if (dark) Color.parseColor("#0E1622") else Color.parseColor("#F4F7FB"))
        }

        fun addLabel(text: String, xDp: Int, yDp: Int) {
            val tv = TextView(ctx).apply {
                this.text = text
                textSize = 10f
                setTextColor(if (dark) Color.parseColor("#AAB6C8") else Color.parseColor("#4A5568"))
                typeface = Typeface.DEFAULT_BOLD
            }
            val lp = FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            lp.leftMargin = dp(xDp)
            lp.topMargin = dp(yDp)
            root.addView(tv, lp)
        }

        fun addCard(shape: WidgetRenderer.Shape, items: List<WidgetItem>, xDp: Int, yDp: Int, wDp: Int, hDp: Int, id: Int, provider: Class<*>) {
            val card = FrameLayout(ctx)
            val lp = FrameLayout.LayoutParams(dp(wDp), dp(hDp))
            lp.leftMargin = dp(xDp)
            lp.topMargin = dp(yDp)
            root.addView(card, lp)
            val cal = Calendar.getInstance().apply { set(Calendar.HOUR_OF_DAY, 14); set(Calendar.MINUTE, 30); set(Calendar.SECOND, 0) }
            val rv: RemoteViews = WidgetRenderer.build(ctx, shape, id, provider, items, cal.timeInMillis)
            card.addView(rv.apply(ctx, card))
        }

        val all = mockItems()
        val n22 = intent.getIntExtra("n22", intent.getIntExtra("count", 1))
        val n42 = intent.getIntExtra("n42", intent.getIntExtra("count", 2))
        val n24 = intent.getIntExtra("n24", intent.getIntExtra("count", 6))
        val state22 = intent.getStringExtra("state22") ?: "NORMAL"

        val list22 = all.take(n22.coerceIn(0, 6)).toMutableList()
        if (list22.isNotEmpty() && state22 != "NORMAL") {
            list22[0] = stateOverride(list22[0], state22)
        }
        val list42 = all.take(n42.coerceIn(0, 6))
        val list24 = all.take(n24.coerceIn(0, 6))

        addLabel("2×2  · n=$n22  state=$state22  170×170dp", 12, 12)
        addCard(WidgetRenderer.Shape.SQUARE, list22, 12, 32, 170, 170, 9101, MastermindWidgetProvider::class.java)

        addLabel("2×4  纵向多平台  n=$n24", 198, 12)
        addCard(WidgetRenderer.Shape.TALL, list24, 198, 32, 170, 370, 9102, MastermindWidgetProviderTall::class.java)

        addLabel("4×2  横向宽卡  n=$n42  370×170dp", 12, 416)
        addCard(WidgetRenderer.Shape.WIDE, list42, 12, 434, 370, 170, 9103, MastermindWidgetProviderWide::class.java)

        setContentView(root)
    }

    private fun stateOverride(a: WidgetItem, state: String): WidgetItem = when (state) {
        "WARNING" -> a.copy(primaryLabel = "可用余额", primaryText = "3.20", unitText = "¥", progressFraction = 0.08f, state = WidgetItemState.WARNING, secondaryText = "低于预警阈值 ¥5.00")
        "AUTH_EXPIRED" -> a.copy(primaryLabel = "余额暂不可用", primaryText = "需重登", unitText = "", progressFraction = 0f, state = WidgetItemState.AUTH_EXPIRED, secondaryText = "点击打开 App 重新授权")
        "STALE" -> a.copy(primaryLabel = "可用余额（离线缓存）", primaryText = "25.60", unitText = "¥", progressFraction = 0.65f, state = WidgetItemState.STALE, secondaryText = "更新于 14:30 · 网络超时")
        else -> a
    }

    private fun mockItems() = listOf(
        WidgetItem("mock-1", "DEEPSEEK", "DeepSeek", "DS", "25.60", "¥", "可用余额", 0.65f, "充值 15.60 · 赠金 10.00", state = WidgetItemState.NORMAL),
        WidgetItem("mock-2", "MIMO", "MiMo", "M", "12.80", "¥", "套餐剩余", 0.48f, "Pro · 3 天后到期", state = WidgetItemState.NORMAL),
        WidgetItem("mock-3", "WORKBUDDY", "WorkBuddy", "WB", "8.40", "", "剩余积分", 0.12f, "低于预警阈值", state = WidgetItemState.WARNING),
        WidgetItem("mock-4", "TRAE", "Trae", "T", "需重登", "", "授权过期", 0f, "点击重新授权", state = WidgetItemState.AUTH_EXPIRED),
        WidgetItem("mock-5", "QODER", "Qoder", "Q", "1,240", "", "credits", 0.72f, "离线缓存", state = WidgetItemState.STALE),
        WidgetItem("mock-6", "RELAY_NEWAPI", "YS-relay-hub", "NewAPI", "12.80", "$", "可用余额", 0.55f, "New API", state = WidgetItemState.NORMAL),
    )
}
