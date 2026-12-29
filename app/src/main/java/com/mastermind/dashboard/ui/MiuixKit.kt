package com.mastermind.dashboard.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import com.mastermind.dashboard.R
import com.mastermind.dashboard.data.model.ProviderKind
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.HorizontalDivider
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.basic.TextFieldDefaults
import top.yukonga.miuix.kmp.theme.MiuixTheme

/** 平台品牌徽标：星芒蓝星标 + 各平台专属配色字母（App 与小组件视觉统一）。 */
@Composable
fun BrandBadge(kind: ProviderKind, size: Dp = 28.dp) {
    val (bg, letter) = when (kind) {
        ProviderKind.DEEPSEEK -> Color(0xFF2B96F3) to ""
        ProviderKind.MIMO -> Color(0xFFFF6A2B) to "M"
        ProviderKind.WORKBUDDY -> Color(0xFF3B6EF6) to "W"
        ProviderKind.TRAE -> Color(0xFF141A26) to "T"
        ProviderKind.QODER -> Color(0xFF15C39A) to "Q"
        ProviderKind.KIMI -> Color(0xFF2D5BFF) to "K"
        ProviderKind.RELAY_NEWAPI -> Color(0xFF8B5CF6) to "N"
        ProviderKind.RELAY_SUB2API -> Color(0xFF8B5CF6) to "S"
        else -> Color(0xFF8B5CF6) to "R"
    }
    Box(
        modifier = Modifier
            .size(size)
            .clip(RoundedCornerShape(8.dp))
            .background(bg),
        contentAlignment = Alignment.Center,
    ) {
        if (kind == ProviderKind.DEEPSEEK) {
            Icon(
                painter = painterResource(R.drawable.ic_star_white),
                contentDescription = null,
                tint = Color.White,
                modifier = Modifier.fillMaxSize(0.62f),
            )
        } else {
            Text(
                text = letter,
                color = Color.White,
                fontWeight = FontWeight.Bold,
                fontSize = MiuixTheme.textStyles.footnote1.fontSize,
            )
        }
    }
}

/** 偏好设置项之间的细分割线（HyperOS 分组列表风格）。 */
@Composable
fun PrefDivider() {
    HorizontalDivider(
        modifier = Modifier.padding(horizontal = 16.dp),
        color = MiuixTheme.colorScheme.dividerLine.copy(alpha = 0.65f),
    )
}

/** 分组卡片：内部承载多个 Preference 项并自动插入分割线。 */
@Composable
fun GroupCard(
    modifier: Modifier = Modifier,
    insideMargin: PaddingValues = PaddingValues(vertical = 4.dp),
    items: List<@Composable () -> Unit>,
) {
    Card(
        modifier = modifier.fillMaxWidth(),
        insideMargin = insideMargin,
    ) {
        items.forEachIndexed { index, item ->
            if (index > 0) PrefDivider()
            item()
        }
    }
}

/** 紧凑 Miuix 表单输入行：小号说明文字在上，圆角灰底输入框在下，密码框可切换显示。 */
@Composable
fun MiuixInput(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String = "",
    secret: Boolean = false,
    numberLike: Boolean = false,
    singleLine: Boolean = true,
    modifier: Modifier = Modifier,
) {
    var visible by remember { mutableStateOf(!secret) }
    Column(modifier = modifier.fillMaxWidth().padding(top = 6.dp, bottom = 4.dp)) {
        Text(
            text = label,
            style = MiuixTheme.textStyles.footnote1,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            modifier = Modifier.padding(start = 4.dp, bottom = 6.dp),
        )
        TextField(
            value = value,
            onValueChange = { raw ->
                onValueChange(if (numberLike) raw.filter { it.isDigit() || it == '.' || it == '-' } else raw)
            },
            label = placeholder,
            useLabelAsPlaceholder = true,
            singleLine = singleLine,
            minLines = if (singleLine) 1 else 2,
            maxLines = if (singleLine) 1 else 5,
            textStyle = MiuixTheme.textStyles.body1,
            insideMargin = DpSize(14.dp, 12.dp),
            cornerRadius = 12.dp,
            colors = TextFieldDefaults.textFieldColors(
                backgroundColor = MiuixTheme.colorScheme.secondaryContainer,
                labelColor = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                borderColor = MiuixTheme.colorScheme.primary,
            ),
            visualTransformation = if (secret && !visible) PasswordVisualTransformation() else VisualTransformation.None,
            trailingIcon = if (secret) {
                {
                    TextButton(
                        text = if (visible) "隐藏" else "显示",
                        onClick = { visible = !visible },
                        minHeight = 28.dp,
                        minWidth = 44.dp,
                        insideMargin = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                    )
                }
            } else null,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}
