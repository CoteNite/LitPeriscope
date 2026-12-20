package com.luolit.app

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 界面语言约束：**Android 正式界面与共享样例不引入 Material / Material3。**
 *
 * 这条约束不是洁癖。两套 UI 语言混用的后果是具体的：同一个 App 里一半页面按下会起水波纹、
 * 一半不起；一半按钮是胶囊、一半是圆角矩形；一半的 Snackbar 从底部顶出来、一半从中间。
 * 用户说不清哪里不对，但会觉得「这个 App 有点糙」。更实际的问题是**改一次设计要改两遍**，
 * 而 Mochi 那边的改动也不会自动作用到 Material 页面上。
 *
 * Android 正式页面使用 Mochi；共享课表样例使用 Compose Foundation。
 * 两边都不引入 Material。
 *
 * 为什么值得用测试守：这条约束最容易被破坏的方式是「顺手 import 一个 Material 组件」，
 * 而且破坏之后不会编译报错、不会有测试变红、代码 review 也容易看漏。
 */
class MochiUiConventionTest {

    /** Mochi 约束只适用于 Android 正式页面（路径相对 `app` 模块）。 */
    private val androidUiRoots = listOf(
        File("src/main/java"),
        File("../core/designsystem/src/main/java"),
    )

    /**
     * 被禁的 import 前缀。
     *
     * `androidx.compose.material3` 与 `androidx.compose.material` 都要挡 ——
     * 前者是 M3，后者是 M2，混进来哪个都一样。
     */
    private val banned = listOf(
        "androidx.compose.material3",
        "androidx.compose.material.",
    )

    @Test
    fun `Android 正式界面和共享样例不引入 Material`() {
        val sharedUiRoots = listOf(File("../shared/src/commonMain/kotlin"), File("../shared/src/iosMain/kotlin"))
        val offenders = (androidUiRoots + sharedUiRoots)
            .filter { it.isDirectory }
            .flatMap { root ->
                root.walkTopDown()
                    .filter { it.isFile && it.extension == "kt" }
                    .flatMap { file ->
                        file.readLines()
                            .withIndex()
                            .filter { (_, line) -> banned.any { line.trimStart().startsWith("import $it") } }
                            .map { (i, line) -> "${file.name}:${i + 1}  ${line.trim()}" }
                    }
            }
            .toList()

        assertTrue(
            "界面里出现了 Material 的 import：\n" + offenders.joinToString("\n"),
            offenders.isEmpty(),
        )
    }

    /**
     * 反过来查一遍：写界面的文件必须真的用了 Mochi。
     *
     * 只禁 Material 是不够的 —— 完全不用任何设计系统、纯 `Box` + `Text` 堆出来的页面
     * 也能通过上面那条。这里要求：**凡是声明了 `@Composable` 的文件，至少 import 一个
     * `ui.feice.mochi` 的东西**（`LitTheme` / `LitIcon` 这类 designsystem 包装件不算，
     * 因为它们本身可能就是纯 Compose，不能证明用的是 Mochi）。
     *
     * **例外：Glance 小组件。** 它虽然也写 `@Composable`，但跑在 `RemoteViews` 上，
     * 没有 Compose 运行时，Mochi 的组件一个都用不了（用 `MochiButton` 会直接崩，
     * 因为它依赖 `MochiTheme` 的 `CompositionLocal`）。唯一能共享的是**配色值** ——
     * 所以小组件从 `LitPalette` / `CoursePalette` 取色，而不是从 Mochi 取组件。
     * 这个例外是语言层面绕不过去的，不是偷懒。
     *
     * **另一个例外：只做副作用、不画界面的 composable。** `LaunchedEffect` /
     * `rememberLauncherForActivityResult` / 事件订阅这些没有可画的 UI，自然也不会
     * 用到 Mochi 组件；它们不绕过设计系统，只是借 composition 拿生命周期。
     * 这类文件以 `*Effects.kt` 命名；`RechargeSheetHost` 画的是 feature 里的
     * `LitRechargeSheet`，自身同样没有 Mochi 组件可 import，一并列在这里。
     */
    @Test
    fun `声明了 Composable 的文件必须用到 Mochi`() {
        val nonDrawingComposables = setOf("RechargeSheetHost.kt")
        val offenders = androidUiRoots
            .filter { it.isDirectory }
            .flatMap { root ->
                root.walkTopDown()
                    .filter { it.isFile && it.extension == "kt" }
                    .filter { file -> file.readLines().any { it.contains("@Composable") } }
                    // Glance 跑在 RemoteViews 上，用不了 Mochi 的组件（见上面的说明）
                    .filterNot { file -> file.readLines().any { it.contains("import androidx.glance") } }
                    // 只挂副作用、不画界面的 composable
                    .filterNot { file -> file.name.endsWith("Effects.kt") || file.name in nonDrawingComposables }
                    .filter { file -> file.readLines().none { it.trimStart().startsWith("import ui.feice.mochi") } }
                    .map { it.path }
            }
            .toList()

        assertTrue(
            "这些文件声明了 @Composable 却没用任何 Mochi 组件：\n" + offenders.joinToString("\n"),
            offenders.isEmpty(),
        )
    }

    /**
     * 受控输入框的 `value` 不许写成字符串字面量。
     *
     * `MochiTextField` / `MochiListTextFieldRow` 内部把 `value` 直接交给 `BasicTextField`，
     * 是**受控**输入框：每敲一个字符，`onValueChange` 拿到新文本，父级却把 `value`
     * 重新传回那个字面量，输入缓冲区于是被重置 —— 界面上的字消失，
     * 落盘的只是**最后一个字符**。
     *
     * 这不是假想的错误：网盘「应用密码」曾写成 `value = ""`，理由是「密码不回显」。
     * 但「不回显」指的是**关掉弹层后不留在屏幕上**，不是「输入时看不见自己打的字」。
     * 正确写法是在 sheet 里放一个 `remember { mutableStateOf("") }` 草稿，
     * 字段绑草稿、`onValueChange` 同时更新草稿与存储（见同文件「昵称」那张 sheet）。
     *
     * 症状是「密码保存不了」：不崩溃、不报错，只是存进去的密码永远不对。
     */
    @Test
    fun `输入框的 value 不许是字面量`() {
        val literal = Regex("""^\s*value\s*=\s*"""")
        val offenders = androidUiRoots
            .filter { it.isDirectory }
            .flatMap { root ->
                root.walkTopDown()
                    .filter { it.isFile && it.extension == "kt" }
                    .flatMap { file ->
                        val lines = file.readLines()
                        lines.withIndex()
                            .filter { (_, line) ->
                                line.contains("MochiTextField(") || line.contains("MochiListTextFieldRow(")
                            }
                            // 参数紧随其后，12 行窗口足够覆盖跨行调用
                            .flatMap { (i, _) ->
                                lines.drop(i + 1).take(12)
                                    .withIndex()
                                    .filter { (_, arg) -> literal.containsMatchIn(arg) }
                                    .map { (j, arg) -> "${file.name}:${i + j + 2}  ${arg.trim()}" }
                            }
                    }
            }
            .toList()

        assertTrue(
            "输入框绑定了字符串字面量，敲进去的字会被立刻重置（只会存下最后一个字符）：\n" +
                offenders.joinToString("\n"),
            offenders.isEmpty(),
        )
    }
}