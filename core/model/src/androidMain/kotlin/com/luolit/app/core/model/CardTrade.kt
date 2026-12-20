package com.luolit.app.core.model

import kotlinx.serialization.Serializable

/**
 * 校园卡单条消费/充值流水记录。
 *
 * [amount] 以元为单位，消费为负（如 `-13.0`），充值为正（如 `10.0`）；
 * [amountText] 保留服务端原始两位小数文本，展示时直接复用避免浮点格式化偏差。
 */
@Serializable
data class CardTrade(
    val merchant: String,
    val amount: Double,
    val amountText: String,
    /** 格式：`yyyy-MM-dd HH:mm:ss`。 */
    val time: String,
) {
    /** 是否为充值/入账。 */
    val isIncome: Boolean get() = amount > 0.0

    /** 日期部分（`yyyy-MM-dd`），用于按天分组。 */
    val dateKey: String get() = time.substringBefore(' ').trim()

    /** 时分部分（`HH:mm`），用于行内副标题展示。 */
    val clockLabel: String
        get() = time.substringAfter(' ', "")
            .trim()
            .take(5)
}
