import org.jetbrains.intellij.platform.gradle.tasks.VerifyPluginTask

plugins {
    java
    id("org.jetbrains.intellij.platform") version "2.19.0"
}

group = "org.lighteditfolder"
version = providers.gradleProperty("pluginVersion").get()

val localIde = providers.gradleProperty("ideaLocalPath")
val targetVersion = providers.gradleProperty("platformVersion").get()
val targetBuild = providers.gradleProperty("platformBuild").get()

repositories {
    mavenCentral()
    intellijPlatform { defaultRepositories() }
}

dependencies {
    intellijPlatform {
        if (localIde.isPresent) local(localIde) else intellijIdeaUltimate(targetVersion)
        bundledPlugin("Git4Idea")
    }
}

java {
    toolchain.languageVersion.set(JavaLanguageVersion.of(21))
}

tasks.processResources {
    from("LICENSE") { into("META-INF") }
}

intellijPlatform {
    buildSearchableOptions = false
    instrumentCode = false
    pluginConfiguration {
        ideaVersion {
            sinceBuild = targetBuild
            untilBuild = targetBuild
        }
    }
    pluginVerification {
        // Independent LightEdit windows require a small, pinned set of internal references.
        // verifyPlugin also compares these against the reviewed call sites below.
        failureLevel = listOf(
            VerifyPluginTask.FailureLevel.COMPATIBILITY_PROBLEMS,
            VerifyPluginTask.FailureLevel.OVERRIDE_ONLY_API_USAGES,
            VerifyPluginTask.FailureLevel.MISSING_DEPENDENCIES,
            VerifyPluginTask.FailureLevel.INVALID_PLUGIN
        )
        ides {
            if (localIde.isPresent) local(file(localIde.get())) else current()
        }
    }
}

tasks.named<VerifyPluginTask>("verifyPlugin") {
    val internalBaseline = layout.projectDirectory.file("verification/internal-api-baseline.txt").asFile
    val verifierReport = layout.buildDirectory.dir("reports/pluginVerifier").get().asFile
    inputs.file(internalBaseline)
    doLast {
        val reports = verifierReport.walkTopDown().filter { it.isFile }.toList()
        check(reports.any { it.name == "verification-verdict.txt" }) { "No compatibility verdict was produced" }
        val reviewed = internalBaseline.readLines().toSet()
        val usages = reports.filter { it.name == "internal-api-usages.txt" }.flatMap { it.readLines() }
        val unexpected = usages.map { it.substringBefore(". This ").trim() }.filter { it.isNotEmpty() && it !in reviewed }
        check(unexpected.isEmpty()) { "New internal API usage requires review:\\n" + unexpected.joinToString("\\n") }
    }
}

tasks.register("printTargetIde") {
    val targetHome = intellijPlatform.platformPath.toString()
    doLast { println(targetHome) }
}
