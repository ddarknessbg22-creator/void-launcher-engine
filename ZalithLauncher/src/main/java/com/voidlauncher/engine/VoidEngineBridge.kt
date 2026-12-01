package com.voidlauncher.engine

import android.app.Activity
import android.content.Context
import com.movtery.zalithlauncher.game.account.Account
import com.movtery.zalithlauncher.game.account.AccountType as ZalithAccountType
import com.movtery.zalithlauncher.game.account.AccountsManager
import com.movtery.zalithlauncher.game.launch.GameLaunchFlow
import com.movtery.zalithlauncher.game.renderer.Renderers
import com.movtery.zalithlauncher.setting.RendererSettings
import com.movtery.zalithlauncher.setting.enums.ResolutionRule
import com.movtery.zalithlauncher.game.version.installed.SettingState
import com.movtery.zalithlauncher.game.version.installed.VersionsManager
import com.movtery.zalithlauncher.ui.toAndroidString
import com.movtery.zalithlauncher.viewmodel.ErrorViewModel
import com.voidlauncher.model.AccountType as VoidAccountType
import com.voidlauncher.model.LaunchSettings
import com.voidlauncher.model.VoidAccount
import com.voidlauncher.util.TokenVault
import com.voidlauncher.util.VoidPaths
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.suspendCancellableCoroutine
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Launches Minecraft inside this APK using Zalith's native engine. */
object VoidEngineBridge {
    suspend fun launchInstalledVersion(
        context: Context,
        versionId: String,
        account: VoidAccount,
        settings: LaunchSettings,
    ) = coroutineScope {
        val activity = context as? Activity
            ?: error("VOID needs an Activity context to start the game")
        TokenVault.init(context.applicationContext)
        // Ensure the engine renderer registry is initialized before GameLaunchFlow.
        com.voidlauncher.engine.VoidGameReady.reset()
        Renderers.init()

        val gameHome = VoidPaths.root(context).absolutePath
        val version = VersionsManager.loadVersion(gameHome, versionId)
            ?: error("Minecraft $versionId is not installed under $gameHome")
        check(File(version.getVersionPath(), "$versionId.json").isFile) { "Missing version JSON" }
        check(version.getClientJar().isFile) { "Missing client JAR" }

        // Renderer choice is per version: the modern Krypton wrapper that the registry lists
        // first renders 1.12.2 at ~1 FPS, while GL4ES is the fast path there. The selection also
        // verifies the renderer's native library is actually present before launch.
        val selection = VoidRendererSelector.bestFor(
            context = context,
            minecraftVersion = versionId.substringBefore('-'),
            preferredId = VoidRendererSelector.preferred(),
        ) ?: error("No loadable renderer found. Install a renderer plugin in Settings → System.")

        if (!VoidRendererSelector.apply(selection)) {
            error("Could not activate the ${selection.name} renderer")
        }

        version.getVersionConfig().apply {
            isolationType = SettingState.ENABLE
            skipGameIntegrityCheck = SettingState.ENABLE
            jvmArgs = optimizedJvmArgs(settings.jvmArgs)
            ramAllocation = settings.memoryMb
            // GameLaunchFlow re-selects the renderer from this per-version value, and falls back to
            // the first registry entry when it does not resolve. Writing the renderer we validated
            // for this exact Minecraft version stops a stale override from silently picking an
            // incompatible one (the old 1 FPS / crash path).
            renderer = selection.id
            runCatching { save() }
        }

        // Fill rate, not chunk count, is the real mobile bottleneck: the engine was rendering the
        // full 2400x1080 panel through GL4ES. Rendering at 70% and capping FPS removes the spikes
        // without exposing another launcher setting.
        runCatching {
            RendererSettings.resolutionRule.save(ResolutionRule.PERCENTAGE)
            RendererSettings.resolutionRatio.save(70)
        }
        runCatching {
            val options = com.movtery.zalithlauncher.game.launch.MCOptions
            options.setup(context, version)
            options.set("maxFps", "60")
            options.set("renderClouds", "false")
            options.set("ao", "0")
            options.set("mipmapLevels", "0")
            options.set("prioritizeChunkUpdates", "0")
            options.save()
        }

        val zalithAccount = account.toZalithAccount()
        AccountsManager.suspendSaveAccount(zalithAccount)
        AccountsManager.setCurrentAccount(zalithAccount)
        AccountsManager.markSessionValidated(zalithAccount)
        check(AccountsManager.currentAccountFlow.value != null) { "Failed to activate account" }

        val scope = this
        suspendCancellableCoroutine<Unit> { cont ->
            val finished = AtomicBoolean(false)
            fun succeed() {
                if (finished.compareAndSet(false, true) && cont.isActive) cont.resume(Unit)
            }
            fun fail(th: Throwable) {
                if (finished.compareAndSet(false, true) && cont.isActive) cont.resumeWithException(th)
            }
            val flow = GameLaunchFlow(scope)
            cont.invokeOnCancellation { flow.cancel() }
            flow.launch(
                context = activity,
                version = version,
                skipAccountRefresh = true,
                isRunning = { fail(IllegalStateException("A launch is already in progress")) },
                exitActivity = {
                    // Do NOT finish the launcher here. GameLaunchFlow calls this right after it
                    // starts VMActivity, before the game has rendered anything. Finishing the only
                    // Activity made any game-side failure look like "VOID crashed to desktop".
                    // Keeping it underneath gives the user a way back when the game exits/fails.
                    com.voidlauncher.engine.VoidExitGate.mark()
                },
                onRendererDeclined = { succeed() },
                onReloginRequired = { fail(IllegalStateException("Microsoft re-login required in VOID")) },
                onRefreshFailed = { _, th -> fail(th) },
                onComplete = { succeed() },
                onError = { message: ErrorViewModel.ThrowableMessage ->
                    fail(IllegalStateException(message.message.toAndroidString(activity)))
                },
            )
        }
    }

    /**
     * Engine-side GC tuning. No launcher setting/config is exposed for this.
     *
     * Only non-experimental flags may appear here. `-XX:G1NewSizePercent` was removed because it
     * is experimental: without `-XX:+UnlockExperimentalVMOptions` first, the JVM refuses to start
     * and the game dies immediately with exit code 1.
     */
    fun optimizedJvmArgs(user: String): String =
        (listOf(user) + listOf(
            "-XX:+UseG1GC",
            "-XX:MaxGCPauseMillis=40",
            "-XX:+ParallelRefProcEnabled",
        )).flatMap { it.trim().split(Regex("\\s+")) }
            .filter { it.isNotBlank() }
            .distinct()
            .joinToString(" ")

    private fun VoidAccount.toZalithAccount(): Account {
        val microsoft = type == VoidAccountType.MICROSOFT
        val alias = tokenAlias.orEmpty()
        return Account(
            uniqueUUID = id,
            accessToken = if (microsoft) TokenVault.read(alias).orEmpty() else "0",
            refreshToken = if (microsoft) TokenVault.read("${alias}_refresh").orEmpty() else "0",
            expiresAt = if (microsoft) Long.MAX_VALUE else 0L,
            clientToken = "0",
            username = username,
            profileId = uuid.ifBlank { id },
            xUid = xuid,
            accountType = if (microsoft) ZalithAccountType.MICROSOFT.tag
                          else ZalithAccountType.LOCAL.tag,
        )
    }
}
