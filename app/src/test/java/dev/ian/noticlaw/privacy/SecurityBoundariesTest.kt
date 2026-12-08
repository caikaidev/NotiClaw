package dev.ian.noticlaw.privacy

import dev.ian.noticlaw.BuildConfig
import dev.ian.noticlaw.ai.remote.ChatCompletionRequest
import dev.ian.noticlaw.ai.remote.RemoteAiConfig
import dev.ian.noticlaw.forward.BarkConfig
import dev.ian.noticlaw.forward.ForwardHttpRequest
import dev.ian.noticlaw.forward.OkHttpForwardSender
import dev.ian.noticlaw.forward.TelegramConfig
import dev.ian.noticlaw.forward.WebhookConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

class SecurityBoundariesTest {

    @Test
    fun flavorBuildConfigEnforcesPrivacyBoundaries() {
        assertFalse("Telemetry must be disabled in all flavors", BuildConfig.TELEMETRY_ENABLED)
        when (BuildConfig.DISTRIBUTION) {
            "oss", "play" -> {
                assertFalse("Remote AI must be disabled in ${BuildConfig.DISTRIBUTION}", BuildConfig.REMOTE_AI_ENABLED)
                assertFalse("SMS broadcast must be disabled in ${BuildConfig.DISTRIBUTION}", BuildConfig.SMS_BROADCAST_ENABLED)
            }
            "dev" -> {
                assertTrue(BuildConfig.REMOTE_AI_ENABLED)
                assertTrue(BuildConfig.SMS_BROADCAST_ENABLED)
            }
            else -> error("Unknown distribution flavor: ${BuildConfig.DISTRIBUTION}")
        }
    }

    @Test
    fun smsPermissionsAreIsolatedToDevManifest() {
        val mainManifest = appFile("src/main/AndroidManifest.xml").readText()
        val playManifest = appFile("src/play/AndroidManifest.xml").readText()
        val devManifest = appFile("src/dev/AndroidManifest.xml").readText()

        for ((label, text) in listOf("main" to mainManifest, "play" to playManifest)) {
            assertFalse("$label manifest must not declare RECEIVE_SMS", text.contains("RECEIVE_SMS"))
            assertFalse("$label manifest must not declare READ_PHONE_STATE", text.contains("READ_PHONE_STATE"))
        }
        assertTrue(devManifest.contains("android.permission.RECEIVE_SMS"))
        assertTrue(devManifest.contains("android.permission.READ_PHONE_STATE"))
        assertTrue(devManifest.contains("android.permission.BROADCAST_SMS"))
        assertTrue(
            "Play manifest must strip REQUEST_IGNORE_BATTERY_OPTIMIZATIONS",
            playManifest.contains("REQUEST_IGNORE_BATTERY_OPTIMIZATIONS") &&
                playManifest.contains("tools:node=\"remove\"")
        )
    }

    @Test
    fun exportedComponentsAreRestrictedAndGuarded() {
        val allowedServicePermissions = setOf(
            "android.permission.BIND_NOTIFICATION_LISTENER_SERVICE"
        )
        val allowedReceiverPermissions = setOf(
            "android.permission.BROADCAST_SMS"
        )

        listOf(
            appFile("src/main/AndroidManifest.xml"),
            appFile("src/dev/AndroidManifest.xml")
        ).forEach { manifestFile ->
            val doc = parseXml(manifestFile)
            val providers = doc.getElementsByTagName("provider")
            for (i in 0 until providers.length) {
                val el = providers.item(i) as Element
                assertFalse(
                    "Exported content provider prohibited in ${manifestFile.path}",
                    el.getAttribute("android:exported") == "true"
                )
            }
            val services = doc.getElementsByTagName("service")
            for (i in 0 until services.length) {
                val el = services.item(i) as Element
                if (el.getAttribute("android:exported") == "true") {
                    val perm = el.getAttribute("android:permission")
                    assertTrue(
                        "Exported service ${el.getAttribute("android:name")} lacks required system permission",
                        perm in allowedServicePermissions
                    )
                }
            }
            val receivers = doc.getElementsByTagName("receiver")
            for (i in 0 until receivers.length) {
                val el = receivers.item(i) as Element
                if (el.getAttribute("android:exported") == "true") {
                    val perm = el.getAttribute("android:permission")
                    assertTrue(
                        "Exported receiver ${el.getAttribute("android:name")} lacks required system permission",
                        perm in allowedReceiverPermissions
                    )
                }
            }
        }
    }

    @Test
    fun secretPreferencesAreExcludedFromCloudAndDeviceBackups() {
        val expectedSecretPrefs = setOf("forward_config.xml", "remote_ai_config.xml")

        val backupDoc = parseXml(appFile("src/main/res/xml/backup_rules.xml"))
        val backupExcluded = excludedSharedPrefs(backupDoc.documentElement)
        assertTrue(
            "backup_rules.xml must exclude $expectedSecretPrefs, found $backupExcluded",
            backupExcluded.containsAll(expectedSecretPrefs)
        )

        val extractionDoc = parseXml(appFile("src/main/res/xml/data_extraction_rules.xml"))
        val cloudBackup = extractionDoc.getElementsByTagName("cloud-backup").item(0) as Element
        val deviceTransfer = extractionDoc.getElementsByTagName("device-transfer").item(0) as Element
        assertTrue(
            "cloud-backup must exclude $expectedSecretPrefs",
            excludedSharedPrefs(cloudBackup).containsAll(expectedSecretPrefs)
        )
        assertTrue(
            "device-transfer must exclude $expectedSecretPrefs",
            excludedSharedPrefs(deviceTransfer).containsAll(expectedSecretPrefs)
        )
    }

    @Test
    fun forwardingClientDisablesRedirects() {
        val client = OkHttpForwardSender.defaultClient()
        assertFalse("HTTP redirects must be disabled", client.followRedirects)
        assertFalse("SSL redirects must be disabled", client.followSslRedirects)
    }

    @Test
    fun noAnalyticsOrCrashReportingSdkInBuildFiles() {
        val forbiddenTokens = listOf(
            "firebase-analytics",
            "firebase-crashlytics",
            "io.sentry",
            "com.amplitude",
            "com.mixpanel",
            "com.bugsnag",
            "com.appsflyer",
            "com.adjust.sdk",
            "com.flurry"
        )
        val buildFiles = listOf(
            appFile("build.gradle.kts"),
            repoRootFile("gradle/libs.versions.toml")
        )
        for (file in buildFiles) {
            val content = file.readText().lowercase()
            for (token in forbiddenTokens) {
                assertFalse(
                    "${file.name} must not include analytics/crash SDK '$token'",
                    content.contains(token)
                )
            }
        }
    }

    @Test
    fun noBundledModelFilesExistInResourcesOrAssets() {
        val modelExtensions = setOf("litertlm", "tflite", "task")
        val searchDirs = listOf(
            File(appDir(), "src/main/assets"),
            File(appDir(), "src/main/res")
        ).filter(File::exists)

        val bundled = searchDirs.flatMap { dir ->
            dir.walkTopDown().filter { it.isFile && it.extension.lowercase() in modelExtensions }.toList()
        }
        assertEquals(
            "No model files may be bundled without MODEL_LICENSES.md review",
            emptyList<File>(),
            bundled
        )
    }

    @Test
    fun gitignoreCoversLocalPropertiesAndSourcesContainNoCommittedSecrets() {
        val gitignore = repoRootFile(".gitignore").readText()
        assertTrue(".gitignore must exclude local.properties", gitignore.contains("local.properties"))

        val secretPatterns = listOf(
            Regex("""sk-[A-Za-z0-9]{20,}"""),
            Regex("""AIza[0-9A-Za-z_-]{35}"""),
            Regex("""-----BEGIN (RSA |EC |OPENSSH )?PRIVATE KEY-----"""),
            Regex("""\b\d{8,10}:AA[0-9A-Za-z_-]{33}\b""")
        )
        val sourceRoots = listOf(
            File(appDir(), "src/main"),
            File(appDir(), "src/dev"),
            File(appDir(), "src/play"),
            File(appDir(), "src/test")
        ).filter(File::exists)

        val violations = mutableListOf<String>()
        for (root in sourceRoots) {
            root.walkTopDown()
                .filter { it.isFile && it.extension in setOf("kt", "xml", "json", "properties") }
                .forEach { file ->
                    val text = file.readText()
                    secretPatterns.forEach { pattern ->
                        if (pattern.containsMatchIn(text)) {
                            violations += "${file.path} matched ${pattern.pattern}"
                        }
                    }
                }
        }
        assertEquals("Committed secrets detected", emptyList<String>(), violations)
    }

    @Test
    fun secretBearingConfigsAndRequestsRedactToString() {
        val barkSecret = "BARK_SECRET_999"
        val webhookSecret = "https://hook.example.com/secret-token-999"
        val telegramSecret = "123456:TELEGRAM_SECRET_999"
        val apiSecret = "API_KEY_SECRET_999"
        val promptSecret = "PRIVATE_NOTIFICATION_BODY_999"

        assertFalse(BarkConfig(deviceKey = barkSecret).toString().contains(barkSecret))
        assertFalse(WebhookConfig(url = webhookSecret).toString().contains(webhookSecret))
        assertFalse(TelegramConfig(botToken = telegramSecret, chatId = "42").toString().contains(telegramSecret))
        assertFalse(
            RemoteAiConfig(
                enabled = true,
                baseUrl = "https://llm.example.com",
                apiKey = apiSecret,
                model = "test-model"
            ).toString().contains(apiSecret)
        )
        val completionString = ChatCompletionRequest(
            endpoint = "https://llm.example.com/v1/chat/completions",
            apiKey = apiSecret,
            model = "test-model",
            prompt = promptSecret,
            maxOutputTokens = 64
        ).toString()
        assertFalse(completionString.contains(apiSecret))
        assertFalse(completionString.contains(promptSecret))
        assertFalse(
            ForwardHttpRequest(
                url = webhookSecret,
                body = promptSecret
            ).toString().contains(webhookSecret)
        )
    }

    private fun excludedSharedPrefs(parent: Element): Set<String> {
        val nodes = parent.getElementsByTagName("exclude")
        val excluded = mutableSetOf<String>()
        for (i in 0 until nodes.length) {
            val el = nodes.item(i) as Element
            if (el.getAttribute("domain") == "sharedpref") {
                excluded += el.getAttribute("path")
            }
        }
        return excluded
    }

    private fun parseXml(file: File) = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file)

    private fun repoRoot(): File {
        val cwd = File("").absoluteFile
        return listOfNotNull(cwd, cwd.parentFile)
            .firstOrNull { File(it, "settings.gradle.kts").exists() }
            ?: error("Could not locate repo root from ${cwd.path}")
    }

    private fun appDir(): File = File(repoRoot(), "app")

    private fun repoRootFile(relativePath: String): File =
        File(repoRoot(), relativePath).also {
            check(it.exists()) { "Missing expected file ${it.path}" }
        }

    private fun appFile(relativePath: String): File =
        File(appDir(), relativePath).also {
            check(it.exists()) { "Missing expected file ${it.path}" }
        }
}
