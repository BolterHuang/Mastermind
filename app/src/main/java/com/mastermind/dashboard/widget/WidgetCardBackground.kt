package com.mastermind.dashboard.widget

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import com.mastermind.dashboard.R
import kotlin.math.min

/**
 * 按 `widget-design-preview.html` 绘制卡片底图：
 * 22dp 圆角白卡、顶部 3dp 星芒蓝渐变细线、底部浅蓝椭圆弧面（CSS .arc-bg 比例）。
 * 位图尺寸受控（<500KB），避免 RemoteViews Binder 传输超限。
 */
object WidgetCardBackground {
    // 卡片底图是纯静态渐变（只随深/浅色资源变化），缓存复用避免每次刷新都分配 ~300KB Bitmap 并 GC
    private val bitmapCache = mutableMapOf<Pair<WidgetRenderer.Shape, Boolean>, Bitmap>()

    fun create(context: Context, shape: WidgetRenderer.Shape): Bitmap {
        val nightMask = android.content.res.Configuration.UI_MODE_NIGHT_MASK
        val isNight = (context.resources.configuration.uiMode and nightMask) == android.content.res.Configuration.UI_MODE_NIGHT_YES
        val cacheKey = shape to isNight
        synchronized(bitmapCache) {
            bitmapCache[cacheKey]?.let { return it }
        }
        val bmp = render(context, shape)
        synchronized(bitmapCache) { bitmapCache[cacheKey] = bmp }
        return bmp
    }

    private fun render(context: Context, shape: WidgetRenderer.Shape): Bitmap {
        val (bw, bh) = when (shape) {
            WidgetRenderer.Shape.SQUARE -> 300 to 300
            WidgetRenderer.Shape.WIDE -> 480 to 240
            WidgetRenderer.Shape.TALL -> 240 to 480
        }
        val bmp = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val w = bw.toFloat()
        val h = bh.toFloat()
        val unit = min(w, h) / 170f
        val r = 15.5f * unit
        val path = Path().apply { addRoundRect(RectF(0f, 0f, w, h), r, r, Path.Direction.CW) }

        canvas.drawPath(
            path,
            Paint(Paint.ANTI_ALIAS_FLAG).apply { color = context.getColor(R.color.widget_card_bg) },
        )

        canvas.save()
        canvas.clipPath(path)

        // 顶部渐变细线：brand 0% -> #7CC4FF 48% -> transparent 100%
        val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                0f, 0f, w, 0f,
                intArrayOf(
                    context.getColor(R.color.widget_accent_start),
                    context.getColor(R.color.widget_accent_end),
                    Color.TRANSPARENT,
                ),
                floatArrayOf(0f, 0.48f, 1f),
                Shader.TileMode.CLAMP,
            )
        }
        linePaint.alpha = 217
        canvas.drawRect(0f, 0f, w, 2.2f * unit, linePaint)

        // 浅蓝弧面（对应 CSS .arc-bg 的 left/right/bottom/height）
        val (hRatio, bottomRatio) = when (shape) {
            WidgetRenderer.Shape.SQUARE -> 0.62f to -0.46f
            WidgetRenderer.Shape.WIDE -> 0.48f to -0.52f
            WidgetRenderer.Shape.TALL -> 0.32f to -0.45f
        }
        val arcBottom = h * (1f - bottomRatio)
        val arcTop = arcBottom - h * hRatio
        val arcLeft = -0.18f * w
        val arcRight = 1.18f * w
        val arcW = arcRight - arcLeft
        val arcH = arcBottom - arcTop
        canvas.drawRoundRect(
            RectF(arcLeft, arcTop, arcRight, arcBottom),
            arcW / 2f,
            arcH / 2f,
            Paint(Paint.ANTI_ALIAS_FLAG).apply { color = context.getColor(R.color.widget_arc); alpha = 217 },
        )
        canvas.restore()

        // 细腻描边（模拟设计稿投影边界）
        canvas.drawPath(
            path,
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = 1.1f * unit
                color = context.getColor(R.color.widget_card_border)
            },
        )
        return bmp
    }
}
