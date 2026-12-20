plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.android.kotlin.multiplatform.library) apply false
    alias(libs.plugins.compose.multiplatform) apply false
    alias(libs.plugins.kotlin.multiplatform) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.kotlin.serialization) apply false
}

/**
 * 发布前校验：`luolit.versionName` 必须是语义化三段式，且当前 commit 的 tag 与之一致。
 *
 * 版本号规范：vMAJOR.MINOR.PATCH（v1 大版本不兼容、v1.1 功能更新、v1.1.1 优化与修复）。
 * 日期不再进版本号 —— 以前 `1.0-20261107` 这种写法会让「是否更新」依赖发布那天，
 * 同一天发两次修复只能靠改日期区分，版本比较还得猜哪一段是日期。
 *
 * 「检查更新」是拿远端 release 的 tag 和包内 versionName 比版本号的。两者不同源时，
 * 会出现「远端 tag 比包内新一天 → 提示更新 → 下载到的还是同一个包 → 再提示」的死循环
 * （v1.0 的 tag 是 1.0-20261107，包内却是 1.0-20261106，线上就踩过）。
 *
 * 没打 tag 时跳过 tag 校验，日常构建不受影响；但三段式格式任何时候都校验。
 */
tasks.register("checkVersionTag") {
    group = "verification"
    description = "校验 luolit.versionName 是语义化版本，且与 git tag 一致"

    doLast {
        if (providers.gradleProperty("luolit.skipVersionCheck").getOrElse("false").toBoolean()) {
            logger.lifecycle("已跳过版本号校验（-Pluolit.skipVersionCheck=true）")
            return@doLast
        }
        val version = providers.gradleProperty("luolit.versionName").getOrElse("")

        val semver = Regex("""\d+\.\d+\.\d+""")
        if (!semver.matches(version)) {
            throw GradleException(
                "luolit.versionName（${version.ifEmpty { "空" }}）不是语义化版本号。\n" +
                    "请写成三段式数字（如 1.1.1），不要带 v 前缀或日期；" +
                    "大版本不兼容升 MAJOR，功能更新升 MINOR，优化与修复升 PATCH。",
            )
        }

        val proc = ProcessBuilder("git", "describe", "--tags", "--exact-match", "HEAD")
            .directory(rootDir)
            .redirectErrorStream(true)
            .start()
        val out = proc.inputStream.bufferedReader().use { it.readText() }.trim()
        if (proc.waitFor() != 0 || out.isEmpty()) {
            logger.lifecycle("当前提交没有 tag，跳过 tag 校验（日常构建）")
            return@doLast
        }
        val tag = out.removePrefix("v")
        if (tag != version) {
            throw GradleException(
                "git tag（$tag）与 luolit.versionName（$version）不一致。\n" +
                    "检查更新按 tag 比较版本，两者不同会让用户反复收到同一个版本；" +
                    "请把 tag 改成 v$version 再发布。",
            )
        }
        logger.lifecycle("版本号校验通过：v$tag")
    }
}
