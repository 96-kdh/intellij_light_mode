import org.jetbrains.intellij.platform.gradle.IntelliJPlatformType
import org.jetbrains.intellij.platform.gradle.tasks.VerifyPluginTask

plugins {
    java
    id("org.jetbrains.intellij.platform") version "2.19.0"
}

group = "org.lighteditfolder"
version = providers.gradleProperty("pluginVersion").get()

val localIde = providers.gradleProperty("ideaLocalPath")
val supportedIdes = providers.gradleProperty("supportedIdes").get().split(",").associate {
    it.substringBefore(":") to it.substringAfter(":")
}
val targetVersion = providers.gradleProperty("platformVersion").orElse(supportedIdes.keys.first()).get()
val verificationPaths = providers.gradleProperty("verificationIdePaths")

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
            sinceBuild = supportedIdes.values.first()
            untilBuild = supportedIdes.values.last()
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
            if (verificationPaths.isPresent) {
                verificationPaths.get().split(File.pathSeparatorChar).forEach { local(file(it)) }
            } else {
                supportedIdes.keys.forEach { version ->
                    if (version == targetVersion && !localIde.isPresent) current()
                    else create(IntelliJPlatformType.IntellijIdeaUltimate, version)
                }
            }
        }
    }
}

tasks.named<VerifyPluginTask>("verifyPlugin") {
    val internalBaseline = layout.projectDirectory.file("verification/internal-api-baseline.txt").asFile
    val verifierReport = layout.buildDirectory.dir("reports/pluginVerifier").get().asFile
    val sdkReports = supportedIdes.values.map { verifierReport.resolve("IU-$it/plugins/org.lighteditfolder/${project.version}") }
    inputs.file(internalBaseline)
    doLast {
        sdkReports.forEach { check(it.resolve("verification-verdict.txt").isFile) { "Missing compatibility verdict in $it" } }
        val reviewed = internalBaseline.readLines().toSet()
        val usages = sdkReports.map { it.resolve("internal-api-usages.txt") }.filter { it.isFile }.flatMap { it.readLines() }
        val unexpected = usages.map { it.substringBefore(". This ").trim() }.filter { it.isNotEmpty() && it !in reviewed }
        check(unexpected.isEmpty()) { "New internal API usage requires review:\n" + unexpected.distinct().joinToString("\n") }
    }
}

tasks.register("printTargetIde") {
    val targetHome = intellijPlatform.platformPath.toString()
    doLast { println(targetHome) }
}
