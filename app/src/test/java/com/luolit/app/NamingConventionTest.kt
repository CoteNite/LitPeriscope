package com.luolit.app

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 命名硬约束，对应 `docs/NAMING.md` 第 8 节。
 *
 * 为什么用测试守而不是靠 code review：命名退化是**渐进**的。
 * 单次改动永远只是「多加一个 Manager」，看起来无害；四个 `*Manager` 攒到 1900 行之后，
 * 才发现没人说得清哪个类持有状态、哪个类发请求。等到那时再改名，代价已经不可接受。
 *
 * 这里只守「违反即错」的几条。风格类规则（缩进、行宽、import 顺序）交给 `.editorconfig`，
 * 语义类规则（动词表、后缀表）靠 review，因为机器判不准。
 */
class NamingConventionTest {

    /** 测试的工作目录是 `app/`，core 模块用相对路径。 */
    private val sourceRoots = listOf(
        File("src/main/java"),
        File("src/debug/java"),
        File("../core/data/src/main/java"),
        File("../core/model/src/commonMain/kotlin"),
        File("../core/model/src/androidMain/kotlin"),
        File("../core/designsystem/src/main/java"),
        File("../shared/src/commonMain/kotlin"),
        File("../shared/src/iosMain/kotlin"),
    )

    private val sourceFiles: List<File> by lazy {
        sourceRoots.filter { it.isDirectory }
            .flatMap { root -> root.walkTopDown().filter { it.isFile }.toList() }
    }

    /** 匹配类型声明行，忽略 KDoc 与普通注释（注释里提到 Manager 是合法的）。 */
    private val typeDecl = Regex(
        """^\s*(?:(?:public|internal|private|protected|abstract|open|sealed|data|enum|annotation|value|fun)\s+)*(class|interface|object)\s+(\w+)""",
        RegexOption.MULTILINE,
    )

    private fun declarations(file: File): List<Pair<String, Int>> =
        typeDecl.findAll(file.readText())
            .map { it.groupValues[2] to file.readText().take(it.range.first).count { c -> c == '\n' } + 1 }
            .toList()

    @Test
    fun `源码里不应存在 java 文件`() {
        val java = sourceFiles.filter { it.extension == "java" }
        assertTrue(
            "还有 Java 文件（本项目全部用 Kotlin，混语言会让空安全与扩展函数打折）：\n" +
                java.joinToString("\n") { it.path },
            java.isEmpty(),
        )
    }

    @Test
    fun `文件名应为 PascalCase`() {
        val bad = sourceFiles
            .filter { it.extension == "kt" }
            .filterNot { it.nameWithoutExtension.matches(Regex("[A-Z][A-Za-z0-9]*")) }
        assertTrue(
            "文件名不是 PascalCase：\n" + bad.joinToString("\n") { it.path },
            bad.isEmpty(),
        )
    }

    @Test
    fun `类型名不应带 I 前缀`() {
        val offenders = sourceFiles
            .filter { it.extension == "kt" }
            .flatMap { file ->
                declarations(file)
                    .filter { (name, _) -> name.matches(Regex("I[A-Z]\\w*")) }
                    .map { (name, line) -> "${file.path}:$line  $name" }
            }
        assertTrue(
            "接口/类名带匈牙利前缀 `I`（Kotlin 惯例不加前缀）：\n" + offenders.joinToString("\n"),
            offenders.isEmpty(),
        )
    }

    @Test
    fun `类型名不应以 Manager Helper Util 结尾`() {
        val banned = Regex("\\w+(Manager|Helper|Util|Utils)")
        val offenders = sourceFiles
            .filter { it.extension == "kt" }
            .flatMap { file ->
                declarations(file)
                    .filter { (name, _) -> name.matches(banned) }
                    .map { (name, line) -> "${file.path}:$line  $name" }
            }
        assertTrue(
            "出现了被禁用的类型后缀（职责不清，改用 Controller/Service/Repository）：\n" +
                offenders.joinToString("\n"),
            offenders.isEmpty(),
        )
    }

    @Test
    fun `model 包的 UI 状态应以 UiState 结尾`() {
        val root = File("src/main/java/com/luolit/app/model")
        if (!root.isDirectory) return

        val offenders = root.walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .flatMap { file ->
                declarations(file)
                    .filter { (name, _) -> name.matches(Regex("\\w+Ui")) }
                    .map { (name, line) -> "${file.path}:$line  $name" }
            }
            .toList()

        assertTrue(
            "UI 状态模型应以 `UiState` 结尾（与 GradesUiState 一致）：\n" + offenders.joinToString("\n"),
            offenders.isEmpty(),
        )
    }
}
