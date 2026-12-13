package org.mohtech.app.sanitization

import java.io.File
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * R1SecurityConfigTest:
 * Static security & release-hardening verification against actual repository configuration
 * and production sources for Milestone 1 (R1).
 */
class R1SecurityConfigTest {

    private fun repoRoot(): File {
        var current: File? = File(".").canonicalFile
        while (current != null && !File(current, "settings.gradle.kts").exists()) {
            current = current.parentFile
        }
        return current ?: File(".").canonicalFile
    }

    private fun readRepoFile(relativePath: String): String {
        val file = File(repoRoot(), relativePath)
        assertTrue(file.exists() && file.isFile, "Expected repository file to exist: $relativePath")
        return file.readText()
    }

    private fun extractBraceBlock(source: String, headerRegex: Regex): String {
        val match = headerRegex.find(source)
            ?: error("Could not locate block matching ${headerRegex.pattern}")
        val openBraceIndex = source.indexOf('{', match.range.first)
        assertTrue(openBraceIndex >= 0, "Expected '{' for block ${headerRegex.pattern}")

        var depth = 0
        for (i in openBraceIndex until source.length) {
            when (source[i]) {
                '{' -> depth++
                '}' -> {
                    depth--
                    if (depth == 0) {
                        return source.substring(openBraceIndex, i + 1)
                    }
                }
            }
        }
        error("Unbalanced braces in block ${headerRegex.pattern}")
    }

    @Test
    fun testAndroidAppReleaseBuildEnablesMinificationAndResourceShrinking() {
        val buildGradle = readRepoFile("androidApp/build.gradle.kts")
        val buildTypesBlock = extractBraceBlock(buildGradle, Regex("""\bbuildTypes\s*\{"""))
        val releaseBlock = extractBraceBlock(buildTypesBlock, Regex("""\brelease\s*\{"""))

        assertTrue(
            Regex("""\bisMinifyEnabled\s*=\s*true\b""").containsMatchIn(releaseBlock),
            "androidApp/build.gradle.kts release block must enable isMinifyEnabled = true"
        )
        assertTrue(
            Regex("""\bisShrinkResources\s*=\s*true\b""").containsMatchIn(releaseBlock),
            "androidApp/build.gradle.kts release block must enable isShrinkResources = true"
        )
        assertTrue(
            releaseBlock.contains("\"proguard-rules.pro\""),
            "androidApp/build.gradle.kts release block must reference proguard-rules.pro"
        )
    }

    @Test
    fun testProguardRulesTightenedAndStripReleaseLogs() {
        val proguard = readRepoFile("androidApp/proguard-rules.pro")

        assertFalse(
            proguard.contains("-keep class org.mohtech.app.ai.whisper.**"),
            "proguard-rules.pro must NOT contain broad wildcard keep for org.mohtech.app.ai.whisper.**"
        )
        assertTrue(
            Regex("""-keep\s+class\s+com\.k2fsa\.sherpa\.onnx\.\*\*""").containsMatchIn(proguard),
            "proguard-rules.pro must keep com.k2fsa.sherpa.onnx.**"
        )
        assertTrue(
            Regex("""-keep\s+class\s+net\.zetetic\.database\.sqlcipher\.\*\*""").containsMatchIn(proguard),
            "proguard-rules.pro must keep net.zetetic.database.sqlcipher.**"
        )
        assertTrue(
            Regex("""-assumenosideeffects\s+class\s+android\.util\.Log\s*\{""").containsMatchIn(proguard),
            "proguard-rules.pro must strip android.util.Log via -assumenosideeffects class android.util.Log"
        )
    }

    @Test
    fun testAndroidManifestDisablesCloudBackup() {
        val manifest = readRepoFile("androidApp/src/main/AndroidManifest.xml")

        assertTrue(
            manifest.contains("""android:allowBackup="false""""),
            "AndroidManifest.xml must declare android:allowBackup=\"false\""
        )
        assertFalse(
            manifest.contains("""android:allowBackup="true""""),
            "AndroidManifest.xml must NOT declare android:allowBackup=\"true\""
        )
    }

    @Test
    fun testZeroBiometricLockUsageInAndroidAppAndSharedSources() {
        val forbiddenBiometricTokens = listOf(
            "BiometricPrompt",
            "androidx.biometric",
            "USE_BIOMETRIC",
            "USE_FINGERPRINT"
        )

        val scopedSources = ProjectSourceInspector.getSourceFileContents().filterKeys { path ->
            path.startsWith("androidApp/") ||
                path.startsWith("shared/src/commonMain/") ||
                path.startsWith("shared/src/androidMain/")
        }
        assertTrue(scopedSources.isNotEmpty(), "Expected androidApp and shared commonMain/androidMain source files")

        val filesToInspect = linkedMapOf<String, String>()
        filesToInspect.putAll(scopedSources)
        filesToInspect["androidApp/build.gradle.kts"] = readRepoFile("androidApp/build.gradle.kts")
        filesToInspect["shared/build.gradle.kts"] = readRepoFile("shared/build.gradle.kts")
        filesToInspect["gradle/libs.versions.toml"] = readRepoFile("gradle/libs.versions.toml")

        val violations = mutableListOf<String>()
        for ((path, content) in filesToInspect) {
            for (token in forbiddenBiometricTokens) {
                if (content.contains(token)) {
                    violations.add("[$path] contains forbidden biometric token: '$token'")
                }
            }
        }

        assertTrue(
            violations.isEmpty(),
            "R1 forbids biometric lock dependencies/permissions, but found:\n" + violations.joinToString("\n")
        )
    }

    @Test
    fun testGitignoreExcludesSigningKeysAndMediaAndLegacyVoiceEngineRemoved() {
        val gitignoreLines = readRepoFile(".gitignore")
            .lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("#") }
            .toSet()

        val requiredIgnores = listOf(
            "*.jks",
            "*.keystore",
            "key.properties",
            "*.mp4",
            "*.wav",
            "*.webm"
        )
        for (pattern in requiredIgnores) {
            assertTrue(
                gitignoreLines.contains(pattern),
                ".gitignore must contain ignore pattern '$pattern'"
            )
        }

        val root = repoRoot()
        val legacyFiles = listOf(
            "shared/src/androidMain/kotlin/org/mohtech/app/ai/audio/AndroidVoiceEngine.kt",
            "shared/src/commonMain/kotlin/org/mohtech/app/ai/audio/VoiceEngine.kt"
        )
        for (relPath in legacyFiles) {
            assertFalse(
                File(root, relPath).exists(),
                "Legacy voice engine file must be removed: $relPath"
            )
        }

        val discovered = ProjectSourceInspector.getSourceFileContents().keys
        assertFalse(
            discovered.any { it.endsWith("/AndroidVoiceEngine.kt") || it.endsWith("/VoiceEngine.kt") },
            "ProjectSourceInspector must not discover legacy AndroidVoiceEngine.kt or VoiceEngine.kt"
        )
    }

    @Test
    fun iosSherpaEngineAndReportBridgeMustBeValidAndWriteBytes() {
        val root = repoRoot()
        val swiftEngine = File(root, "iosApp/iosApp/SherpaOnnxSpeechEngine.swift").readText()
        assertFalse(
            swiftEngine.contains("= null"),
            "SherpaOnnxSpeechEngine.swift must use Swift 'nil', not 'null'"
        )
        val iosBridge = File(root, "shared/src/iosMain/kotlin/org/mohtech/app/feature/reports/PlatformReportBridge.ios.kt").readText()
        assertTrue(
            iosBridge.contains("writeToFile"),
            "PlatformReportBridge.ios.kt writeExportFileToCache must persist bytes to disk"
        )
    }

    @Test
    fun securityHardeningDataExtractionRulesProguardConsoleAndCiAreConfigured() {
        val root = repoRoot()
        val manifest = File(root, "androidApp/src/main/AndroidManifest.xml").readText()
        assertTrue(
            manifest.contains("""android:dataExtractionRules="@xml/data_extraction_rules""""),
            "AndroidManifest.xml must declare dataExtractionRules to block Android 12+ D2D transfer"
        )
        assertTrue(
            File(root, "androidApp/src/main/res/xml/data_extraction_rules.xml").exists(),
            "data_extraction_rules.xml must exist"
        )
        val proguard = File(root, "androidApp/proguard-rules.pro").readText()
        assertTrue(
            proguard.contains("kotlin.io.ConsoleKt"),
            "proguard-rules.pro must strip kotlin.io.ConsoleKt println in release"
        )
        val ci = File(root, ".github/workflows/ci.yml").readText()
        assertFalse(
            ci.contains("ggml-tiny-q5_1.bin"),
            "ci.yml must not download obsolete unverified ggml-tiny-q5_1.bin"
        )
    }

    @Test
    fun performanceAndSizeSherpaLazyInitUnregisterAndNoReleaseUiTooling() {
        val root = repoRoot()
        val sherpa = File(root, "shared/src/androidMain/kotlin/org/mohtech/app/ai/whisper/AndroidSherpaTranscriber.kt").readText()
        val isModelReadyBody = sherpa.substringAfter("override fun isModelReady()").substringBefore("override fun getInstalledModels()")
        assertFalse(
            isModelReadyBody.contains("ensureRecognizerLocked"),
            "isModelReady() must not eagerly preload 125MB ONNX model at startup"
        )
        assertTrue(
            sherpa.contains("unregisterComponentCallbacks"),
            "AndroidSherpaTranscriber.release() must unregister trimCallbacks to prevent Context leak"
        )

        val sharedGradle = File(root, "shared/build.gradle.kts").readText()
        val androidMainBlock = sharedGradle.substringAfter("androidMain.dependencies").substringBefore("commonMain.dependencies")
        assertFalse(
            androidMainBlock.contains("libs.compose.uiTooling)"),
            "shared/build.gradle.kts must not bundle compose.uiTooling in androidMain release dependencies"
        )
    }

    @Test
    fun motionDrawPhaseAndReduceMotionSupportAreConfigured() {
        val root = repoRoot()
        val theme = File(root, "shared/src/commonMain/kotlin/org/mohtech/app/core/theme/Theme.kt").readText()
        assertTrue(theme.contains("LocalReduceMotion"), "Theme.kt must define and provide LocalReduceMotion")

        val ticker = File(root, "shared/src/commonMain/kotlin/org/mohtech/app/core/ui/RollingNumberTicker.kt").readText()
        assertTrue(ticker.contains("LocalReduceMotion"), "RollingNumberTicker must respect LocalReduceMotion")

        val snackbar = File(root, "shared/src/commonMain/kotlin/org/mohtech/app/core/ui/RaqeemSnackbarHost.kt").readText()
        assertFalse(
            snackbar.contains("fillMaxWidth(fraction = progressAnim.value)"),
            "RaqeemSnackbarHost must animate progress in graphicsLayer instead of fillMaxWidth(fraction)"
        )

        val itemCard = File(root, "shared/src/commonMain/kotlin/org/mohtech/app/feature/dashboard/ui/ExpenseItemCard.kt").readText()
        assertFalse(
            itemCard.contains("Modifier.scale(0.85f + progress * 0.25f)"),
            "ExpenseItemCard must animate trash icon scale in graphicsLayer instead of composition-phase Modifier.scale"
        )
    }
}
