package com.voidlauncher

import dagger.hilt.android.HiltAndroidApp

import android.app.Application
import com.movtery.zalithlauncher.game.renderer.Renderers
import com.movtery.zalithlauncher.setting.LauncherSettings
import com.movtery.zalithlauncher.setting.RendererSettings
import com.movtery.zalithlauncher.setting.enums.MirrorSourceType
import com.voidlauncher.data.JavaRepository
import com.voidlauncher.data.SettingsRepository
import com.voidlauncher.data.VersionRepository
import com.voidlauncher.engine.EngineRepository
import com.voidlauncher.engine.VoidRendererSelector
import com.voidlauncher.util.TokenVault
import com.voidlauncher.util.VoidPaths

@HiltAndroidApp
class VoidApplication : com.movtery.zalithlauncher.ZLApplication() {
    // App-scoped repositories survive Activity recreation; the foreground service owns long downloads.
    val versions: VersionRepository by lazy { VersionRepository(this) }
    val engines: EngineRepository by lazy { EngineRepository(this) }
    val javaRepo: JavaRepository by lazy { JavaRepository(this) }
    val settings: SettingsRepository by lazy { SettingsRepository(this) }

    override fun onCreate() {
        super.onCreate()
        // VOID replaces Zalith's MainActivity, which was the only place that created the
        // notification channels. Without them every startForeground() call throws
        // "Bad notification for startForeground" and takes the game process down.
        runCatching { com.movtery.zalithlauncher.notification.NotificationManager.initManager(this) }
            .onFailure {
                com.movtery.zalithlauncher.utils.logging.Logger.error(
                    "VoidApplication", "Failed to create notification channels", it,
                )
            }
        // Mirror-first game downloads: avoids the common "Unable to resolve host
        // libraries.minecraft.net" failure and is measurably faster on most networks.
        if (LauncherSettings.gameDownloadSource.getValue() == MirrorSourceType.AUTO) {
            LauncherSettings.gameDownloadSource.save(MirrorSourceType.MIRROR)
        }
        TokenVault.init(this)
        com.voidlauncher.util.NetConfig.onFailure = { message ->
            com.voidlauncher.engine.VoidFailureNotifier.report(this, message)
        }
        val root = VoidPaths.root(this)
        VoidPaths.versions(root)
        VoidPaths.libraries(root)
        VoidPaths.objects(root)
        VoidPaths.indexes(root)
        VoidPaths.natives(root)
        VoidPaths.runtimes(root)
        VoidPaths.logs(root)
        VoidPaths.exports(root)

        // VOID does not launch Zalith's launcher UI, so initialize the engine here.
        runCatching {
            Renderers.init()
            // Never take the first registry entry: that is the modern Krypton wrapper, which
            // renders old versions (1.12.2) at ~1 FPS. Pick a loadable renderer and verify its
            // native library exists before accepting it.
            val selection = VoidRendererSelector.bestFor(
                context = this,
                minecraftVersion = null,
                preferredId = VoidRendererSelector.preferred(),
            )
            if (selection != null) {
                VoidRendererSelector.apply(selection)
            } else {
                com.movtery.zalithlauncher.utils.logging.Logger.error(
                    "VoidApplication",
                    "No loadable renderer found; the game will fail to start until one is installed",
                )
            }
        }
    }
}
