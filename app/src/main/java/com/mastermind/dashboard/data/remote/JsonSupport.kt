package com.mastermind.dashboard.data.remote

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

val AppJson: Json = Json {
    ignoreUnknownKeys = true
    isLenient = true
    explicitNulls = false
    encodeDefaults = true
}

fun String.parseJsonOrNull(): JsonElement? = runCatching { AppJson.parseToJsonElement(this) }.getOrNull()

fun String.parseJsonObjectOrNull(): JsonObject? = parseJsonOrNull() as? JsonObject

fun JsonElement?.jsonObj(): JsonObject? = this as? JsonObject

fun JsonElement?.jsonArray(): JsonArray? = this as? JsonArray

/** 对象取字段，先精确匹配，再忽略大小写匹配。 */
fun JsonObject.field(name: String): JsonElement? {
    this[name]?.let { return it }
    val lower = name.lowercase(Locale.ROOT)
    return entries.firstOrNull { it.key.lowercase(Locale.ROOT) == lower }?.value
}

fun JsonElement?.str(name: String): String? = jsonObj()?.field(name)?.asStringOrNull()

fun JsonElement?.obj(name: String): JsonObject? = jsonObj()?.field(name)?.jsonObj()

fun JsonElement?.arr(name: String): JsonArray? = jsonObj()?.field(name)?.jsonArray()

/** 先精确后忽略大小写取任意对象字段 */
fun JsonObject.anyField(vararg names: String): JsonElement? {
    for (n in names) field(n)?.let { return it }
    return null
}

fun JsonElement.asStringOrNull(): String? = when (this) {
    is JsonNull -> null
    is JsonPrimitive -> when {
        isString -> content
        else -> content.takeIf { it != "null" }
    }
    else -> null
}

fun JsonElement.asBigDecimalOrNull(): BigDecimal? = when (this) {
    is JsonNull -> null
    is JsonPrimitive -> {
        val raw = content.trim()
        if (raw.isEmpty() || raw == "null") null
        else raw.toBigDecimalOrNull()
    }
    else -> null
}

fun JsonElement.asLongOrNull(): Long? = when (this) {
    is JsonNull -> null
    is JsonPrimitive -> {
        if (content.trim() == "null") return null
        longOrNull ?: doubleOrNull?.toLong()
    }
    else -> null
}

fun JsonElement.asIntOrNull(): Int? = asLongOrNull()?.toInt()

fun JsonElement.asBooleanOrNull(): Boolean? = when (this) {
    is JsonNull -> null
    is JsonPrimitive -> booleanOrNull ?: content.toBooleanStrictOrNull()
    else -> null
}

/** 深度优先查找第一个匹配 key（忽略大小写）的值，用于容忍未知嵌套层级。 */
fun JsonElement.findKey(vararg names: String): JsonElement? {
    val targets = names.map { it.lowercase(Locale.ROOT) }
    fun search(el: JsonElement): JsonElement? {
        when (el) {
            is JsonObject -> {
                for ((k, v) in el) {
                    if (k.lowercase(Locale.ROOT) in targets && v !is JsonNull) return v
                }
                for (v in el.values) search(v)?.let { return it }
            }
            is JsonArray -> for (v in el) search(v)?.let { return it }
            else -> Unit
        }
        return null
    }
    return search(this)
}

fun JsonElement.findArrayByKeys(vararg names: String): JsonArray? {
    val v = findKey(*names)
    return v as? JsonArray
}

/**
 * 点路径取值，支持数组下标：`data.quota`、`balance_infos.0.total_balance`。
 * 兼容 `$` 前缀；数组下标越界/字段缺失返回 null。
 */
fun JsonElement?.byPath(path: String): JsonElement? {
    val clean = path.trim().removePrefix("$").removePrefix(".")
    if (clean.isEmpty()) return this
    var current: JsonElement? = this
    for (seg in clean.split('.')) {
        val el = current ?: return null
        val index = seg.toIntOrNull()
        current = when {
            el is JsonArray && index != null -> el.getOrNull(index)
            el is JsonObject -> el.field(seg)
            else -> null
        }
    }
    return current
}

/** 列出所有数值叶子节点的点路径（用于自定义中转站字段探测）。 */
fun collectNumericPaths(root: JsonElement, maxDepth: Int = 5): List<Pair<String, BigDecimal>> {
    val out = mutableListOf<Pair<String, BigDecimal>>()
    fun walk(el: JsonElement, prefix: String, depth: Int) {
        if (depth > maxDepth || out.size > 120) return
        when (el) {
            is JsonObject -> el.forEach { (k, v) -> walk(v, if (prefix.isEmpty()) k else "$prefix.$k", depth + 1) }
            is JsonArray -> el.forEachIndexed { i, v -> walk(v, if (prefix.isEmpty()) "$i" else "$prefix.$i", depth + 1) }
            is JsonPrimitive -> {
                val num = el.asBigDecimalOrNull()
                if (num != null && prefix.isNotEmpty()) out += prefix to num
            }
            else -> Unit
        }
    }
    walk(root, "", 0)
    return out
}

fun BigDecimal.divideSafe(divisor: BigDecimal?): BigDecimal {
    val d = divisor ?: return this
    if (d.compareTo(BigDecimal.ZERO) == 0) return this
    return this.divide(d, 8, RoundingMode.HALF_UP)
}

fun BigDecimal.normalize(): BigDecimal = stripTrailingZeros().let {
    if (it.scale() < 0) it.setScale(0, RoundingMode.HALF_UP) else it
}

fun BigDecimal.money(decimals: Int = 2): String = setScale(decimals, RoundingMode.HALF_UP).toPlainString()

/** 金额格式化：加千分位，去掉多余尾零（用于积分/Token 等）。 */
fun formatCount(value: BigDecimal?, decimals: Int = 0): String {
    if (value == null) return "-"
    val scaled = value.setScale(decimals, RoundingMode.HALF_UP)
    return java.text.DecimalFormat("#,##0.##").format(scaled)
}

fun formatTokens(value: Long?): String {
    if (value == null) return "-"
    return when {
        value >= 1_000_000_000L -> String.format(Locale.US, "%.2fB", value / 1_000_000_000.0)
        value >= 1_000_000L -> String.format(Locale.US, "%.2fM", value / 1_000_000.0)
        value >= 10_000L -> String.format(Locale.US, "%.1fK", value / 1_000.0)
        else -> value.toString()
    }
}

/**
 * 解析各种时间表示为毫秒时间戳：
 * - 秒 / 毫秒时间戳数字（或数字字符串，13 位以上视为毫秒）
 * - ISO-8601（带 Z / 偏移）
 * - "yyyy-MM-dd HH:mm:ss"（按 [assumeUtc] 决定时区）
 * - "yyyy-MM-dd"
 */
fun parseTimeToMillis(raw: JsonElement?, assumeUtc: Boolean = false): Long? {
    if (raw == null || raw is JsonNull) return null
    if (raw is JsonPrimitive) {
        val text = raw.content.trim()
        if (text.isEmpty() || text == "null") return null
        text.toLongOrNull()?.let { num ->
            return if (num > 100_000_000_000L) num else num * 1000L
        }
        text.toBigDecimalOrNull()?.let { dec ->
            val num = dec.toLong()
            return if (num > 100_000_000_000L) num else num * 1000L
        }
        return parseTimeString(text, assumeUtc)
    }
    return null
}

fun parseTimeString(text: String, assumeUtc: Boolean = false): Long? {
    val t = text.trim()
    if (t.isEmpty()) return null
    t.toLongOrNull()?.let { num -> return if (num > 100_000_000_000L) num else num * 1000L }
    runCatching { return OffsetDateTime.parse(t).toInstant().toEpochMilli() }
    runCatching { return Instant.parse(t).toEpochMilli() }
    val zone = if (assumeUtc) ZoneOffset.UTC else ZoneId.systemDefault()
    runCatching {
        return LocalDateTime.parse(t, DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")).atZone(zone).toInstant().toEpochMilli()
    }
    runCatching {
        return LocalDateTime.parse(t, DateTimeFormatter.ISO_LOCAL_DATE_TIME).atZone(zone).toInstant().toEpochMilli()
    }
    runCatching {
        return LocalDate.parse(t).atStartOfDay(zone).toInstant().toEpochMilli()
    }
    return null
}

fun daysUntil(timestampMs: Long, now: Long = System.currentTimeMillis()): Int =
    ((timestampMs - now) / 86_400_000.0).let { if (it >= 0) Math.ceil(it).toInt() else Math.floor(it).toInt() }

/** 从 API 错误响应中提取可读消息 */
fun extractErrorMessage(body: String): String? {
    val obj = body.parseJsonObjectOrNull() ?: return null
    for (key in listOf("message", "msg", "errorMessage", "error_description")) {
        obj.field(key)?.asStringOrNull()?.takeIf { it.isNotBlank() }?.let { return it }
    }
    // 火山/字节系网关信封：{"ResponseMetadata":{"Error":{"Code":"20101","Message":"..."}}}
    val meta = obj.field("ResponseMetadata") ?: obj.field("response_metadata")
    if (meta is JsonObject) {
        val mErr = meta.field("Error") ?: meta.field("error")
        if (mErr is JsonObject) {
            for (key in listOf("Message", "message", "msg", "Code", "code")) {
                mErr.field(key)?.asStringOrNull()?.takeIf { it.isNotBlank() }?.let { return it }
            }
        }
    }
    val err = obj.field("error")
    if (err is JsonObject) {
        for (key in listOf("message", "msg", "code")) {
            err.field(key)?.asStringOrNull()?.takeIf { it.isNotBlank() }?.let { return it }
        }
    } else {
        err?.asStringOrNull()?.takeIf { it.isNotBlank() }?.let { return it }
    }
    return null
}

fun extractErrorCode(body: String): String? {
    val obj = body.parseJsonObjectOrNull() ?: return null
    obj.field("code")?.asStringOrNull()?.let { return it }
    obj.field("errorCode")?.asStringOrNull()?.let { return it }
    obj.field("error")?.let { e ->
        if (e is JsonObject) e.field("code")?.asStringOrNull()?.let { return it }
        e.asStringOrNull()?.let { return it }
    }
    return null
}
