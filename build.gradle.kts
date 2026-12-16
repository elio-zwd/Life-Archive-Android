plugins {
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.kotlin.serialization) apply false
    alias(libs.plugins.ksp) apply false
    alias(libs.plugins.hilt) apply false
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.kotlin.android) apply false
    alias(libs.plugins.kotlin.compose) apply false
}

apply(from = "gradle/cubism-sdk.gradle.kts")

// 编译依赖是架构边界；新模块必须在这里声明允许的直接依赖。
val allowedModules = mapOf(
    ":app" to setOf(":core:designsystem", ":core:preferences", ":core:backup", ":domain:notes", ":data:notes", ":core:document", ":domain:sync", ":data:sync", ":domain:jianyu", ":data:jianyu", ":domain:ai", ":data:ai", ":domain:pet", ":data:pet", ":core:live2d"),
    ":core:designsystem" to emptySet(),
    ":core:live2d" to emptySet(),
    ":core:document" to emptySet(),
    ":core:markdown" to setOf(":core:document"),
    ":domain:ai" to emptySet(),
    ":data:ai" to setOf(":domain:ai"),
    ":domain:pet" to setOf(":domain:ai"),
    ":data:pet" to setOf(":domain:pet", ":domain:ai"),
    ":feature:pet" to setOf(":domain:pet", ":domain:ai", ":core:live2d"),
    ":domain:jianyu" to setOf(":domain:ai"),
    ":data:jianyu" to setOf(":domain:jianyu", ":data:ai"),
    ":feature:jianyu" to setOf(":domain:jianyu", ":core:markdown"),
    ":core:backup" to emptySet(),
    ":core:preferences" to setOf(":core:backup"),
    ":domain:notes" to setOf(":core:document"),
    ":data:notes" to setOf(":domain:notes", ":core:document", ":core:backup"),
    ":feature:notes" to setOf(":domain:notes", ":core:designsystem", ":core:preferences"),
    ":feature:editor" to setOf(":domain:notes", ":core:document", ":core:designsystem", ":core:preferences", ":core:markdown"),
    ":feature:settings" to setOf(":domain:notes", ":domain:sync", ":core:preferences", ":core:backup", ":core:designsystem"),
    ":domain:sync" to setOf(":domain:notes"),
    ":data:sync" to setOf(":domain:sync", ":domain:notes", ":core:document", ":core:backup"),
)
// 同步集成测试需要创建真实笔记库，正式代码只能通过笔记领域契约访问。
val unitTestOnlyModules = mapOf(":data:sync" to setOf(":data:notes"))

tasks.register("checkArchitecture") {
    group = "verification"
    val boundaries = allowedModules
    val testBoundaries = unitTestOnlyModules
    // 配置阶段提取依赖信息，执行时只读取普通值和源文件。
    val modules = subprojects.filter { it.buildFile.isFile }
    val dependenciesByScope = modules.associate { p ->
        p.path to p.configurations.flatMap { c ->
            c.dependencies.withType<org.gradle.api.artifacts.ProjectDependency>()
                .filter { it.path != p.path }.map { c.name to it.path }
        }.toSet()
    }
    val graph = dependenciesByScope.mapValues { (_, dependencies) ->
        dependencies.map { it.second }.toSet()
    }
    val pureModules = modules.filter { it.path.startsWith(":domain:") || it.path == ":core:document" }
    val androidModules = pureModules.filter {
        it.plugins.hasPlugin("com.android.library") || it.plugins.hasPlugin("com.android.application")
    }.map { it.path }
    val forbidden = pureModules.associate { p ->
        p.path to p.configurations.flatMap { it.dependencies }.filter { dep ->
            dep.group?.let { it.startsWith("androidx") || it.startsWith("com.android") || it.startsWith("com.google.dagger") } == true
        }.map { it.toString() }
    }
    val sources = pureModules.map { it.fileTree("src").matching { include("**/*.kt") } }
    val productionSources = modules.map { it.fileTree("src/main").matching { include("**/*.kt") } }
    val projectRoot = rootDir
    doLast {
        check(androidModules.isEmpty()) { "纯 Kotlin 模块应用了 Android 插件：$androidModules" }
        forbidden.forEach { (path, deps) -> check(deps.isEmpty()) { "$path 依赖了平台库 $deps" } }
        sources.forEach { tree ->
            tree.forEach { file ->
                check(!Regex("(?m)^\\s*import\\s+(android\\.|androidx\\.|dagger\\.)").containsMatchIn(file.readText())) { "平台引用：$file" }
            }
        }
        graph.forEach { (path, edges) ->
            if (path.startsWith(":feature:")) {
                check(edges.none { it.startsWith(":data:") || it.startsWith(":feature:") }) { "$path 禁止依赖 data 或其他 feature：$edges" }
            }
            val allowed = boundaries[path] ?: error("请为 $path 明确声明依赖边界")
            dependenciesByScope.getValue(path).forEach { (scope, target) ->
                val unitTestOnly = scope == "testImplementation" && target in testBoundaries[path].orEmpty()
                check(target in allowed || unitTestOnly || (path == ":app" && target.startsWith(":feature:"))) {
                    "$path 的 $scope 存在越界依赖：$target"
                }
            }
        }
        fun visit(node: String, stack: Set<String>) {
            check(node !in stack) { "循环依赖：$stack -> $node" }
            graph[node].orEmpty().forEach { visit(it, stack + node) }
        }
        graph.keys.forEach { visit(it, emptySet()) }

        // 行数用于提示复核职责，不因单一职责的长文件阻断构建。
        val sizes = productionSources.flatMap { tree ->
            tree.map { file -> file.relativeTo(projectRoot).invariantSeparatorsPath to file.useLines { it.count() } }
        }
        val overTarget = sizes.filter { it.second > 500 }.sortedByDescending { it.second }
        val reviewCount = overTarget.count { it.second > 600 }
        logger.lifecycle("Kotlin 生产文件共 ${sizes.size} 个，501～600 行 ${overTarget.size - reviewCount} 个，超过 600 行 $reviewCount 个")
        overTarget.forEach { (path, lines) ->
            if (lines > 600) logger.warn("请复核文件职责  $lines 行  $path")
            else logger.info("超过建议长度  $lines 行  $path")
        }
    }
}

tasks.register("verifyFoundation") {
    group = "verification"
    description = "仅电脑验证架构、核心底层与编辑样板、Lint 和 APK 构建，不连接设备"
    dependsOn(
        "checkArchitecture", ":core:document:test", ":core:backup:test", ":core:markdown:testDebugUnitTest", ":core:markdown:lintDebug",
        ":data:notes:testDebugUnitTest", ":core:preferences:testDebugUnitTest", ":app:testDebugUnitTest",
        ":app:lintDebug", ":core:designsystem:lintDebug", ":data:notes:lintDebug", ":core:preferences:lintDebug",
        ":app:assembleDebug", ":app:assembleDebugAndroidTest", ":app:compileReleaseKotlin",
        ":feature:notes:testDebugUnitTest", ":feature:editor:testDebugUnitTest",
        ":feature:notes:lintDebug", ":feature:editor:lintDebug",
    )
}

tasks.register("verifyEditorPrototype") {
    group = "verification"
    description = "验证一期编辑器样板及底层回归，不安装 APK 或调用 ADB"
    dependsOn("verifyFoundation")
}
tasks.register<Exec>("testReader") {
    group = "verification"
    dependsOn(":feature:editor:readerAssets", ":core:document:test")
    workingDir(layout.projectDirectory.dir("reader"))
    commandLine("node", "test/reader.test.mjs")
}

tasks.register<Exec>("testMarkdownFragments") {
    group = "verification"
    dependsOn(":core:markdown:readerAssets", ":core:document:test")
    workingDir(layout.projectDirectory.dir("reader"))
    commandLine("node", "test/fragment.test.mjs")
}
tasks.register("verifyPhaseOne") {
    group = "verification"
    description = "一期功能、迁移与本地阅读脚本验证；不连接设备"
    dependsOn("verifyFoundation", "testReader", ":feature:settings:testDebugUnitTest", ":feature:settings:lintDebug")
}
tasks.register("verifyPhaseThree") {
    group = "verification"
    description = "三期同步与实际 PC HTTP 往返、一期回归、Lint 和 APK；仅合成资料，不连接设备"
    dependsOn("verifyPhaseOne", ":domain:sync:test", ":data:sync:testDebugUnitTest", ":data:sync:lintDebug")
}
tasks.register("verifyNoteOrganization") {
    group = "verification"
    description = "四期笔记分类、内容时间与真实同步回归；仅临时合成资料，不操作设备"
    dependsOn("verifyPhaseThree", ":domain:notes:test")
}
