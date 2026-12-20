package com.luolit.app.core.model

/**
 * 课程色号：同一门课在任何页面、任何一次启动都得是同一种颜色。
 *
 * 放在 `core:model` 而不是某个页面里，是因为它有两个消费者：
 * 课表页（Compose）和桌面小组件（Glance）。两边各算一遍的话，
 * 用户会看到「课表里编译原理是紫色、桌面上是蓝色」—— 那种不一致很难被当成 bug 报上来，
 * 但会一直让人觉得哪里不对。
 *
 * 算法要求：
 * - **只依赖字符码**，不能用 `hashCode()` —— 后者在不同 JVM / 不同进程之间不保证一致，
 *   而小组件跑在另一个进程里。
 * - **结果非负**：负数下标取模在 Kotlin 里还是负数，直接取色会越界。
 */
object CourseColor {

    /** 色板有几种颜色。页面与小组件各自的色板长度必须与它一致。 */
    const val PALETTE_SIZE = 6

    /** 稳定下标（0 起），**不取模**，交给调用方按自己的色板长度收敛。 */
    fun indexOf(course: String): Int {
        var hash = 0
        for (ch in course) hash = (hash * 31 + ch.code) % 1000
        return hash
    }

    /** 收进 `0 until PALETTE_SIZE`，给「色板固定 6 色」的调用方直接用。 */
    fun slotOf(course: String): Int = indexOf(course) % PALETTE_SIZE
}