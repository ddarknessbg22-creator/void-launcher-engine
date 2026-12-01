package com.voidlauncher.ui

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.voidlauncher.auth.MicrosoftAuthRepository
import com.voidlauncher.data.AccountRepository
import com.voidlauncher.data.JavaRepository
import com.voidlauncher.data.ModsRepository
import com.voidlauncher.data.SettingsRepository
import com.voidlauncher.data.VersionRepository
import com.voidlauncher.engine.EngineRepository
import com.voidlauncher.DownloadService
import com.voidlauncher.model.AccountType
import com.voidlauncher.model.AdvancedSettings
import com.voidlauncher.model.DownloadState
import com.voidlauncher.model.EngineInfo
import com.voidlauncher.model.InstalledVersion
import com.voidlauncher.model.JavaRuntime
import com.voidlauncher.model.LaunchProfile
import com.voidlauncher.model.LaunchSettings
import com.voidlauncher.model.ModEntry
import com.voidlauncher.model.VersionSummary
import com.voidlauncher.model.VoidAccount
import com.voidlauncher.util.VoidPaths
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

data class UiState(
    val accounts: List<VoidAccount> = emptyList(),
    val selectedAccountId: String? = null,
    val versions: List<VersionSummary> = emptyList(),
    val latestRelease: String = "",
    val versionLoading: Boolean = false,
    val versionError: String? = null,
    val search: String = "",
    val typeFilter: String = "All",
    val installedIds: Set<String> = emptySet(),
    val installedVersions: List<InstalledVersion> = emptyList(),
    val download: DownloadState = DownloadState(),
    val settings: LaunchSettings = LaunchSettings(),
    val advanced: AdvancedSettings = AdvancedSettings(),
    val javaDownload: DownloadState = DownloadState(),
    val profiles: List<LaunchProfile> = emptyList(),
    val selectedProfileId: String? = null,
    val selectedVersionId: String? = null,
    val javaRuntimes: List<JavaRuntime> = emptyList(),
    val engines: List<EngineInfo> = emptyList(),
    val preferredEngine: String? = null,
    val mods: List<ModEntry> = emptyList(),
    val modsVersionId: String? = null,
    val msBusy: Boolean = false,
    val snackbar: String? = null,
    val lastLaunchMessage: String = "",
    val offlineNotice: Boolean = true,
    val loaderOptions: List<com.voidlauncher.engine.VoidLoaderOption> = emptyList(),
    val activeLoader: String = "Vanilla",
    val loaderBaseVersion: String? = null,
    val loaderBusy: Boolean = false,
    val loaderLoading: Boolean = false,
    val loaderTasks: List<String> = emptyList(),
    val loaderProgress: com.voidlauncher.engine.VoidLoaderInstaller.LoaderProgress =
        com.voidlauncher.engine.VoidLoaderInstaller.LoaderProgress("", 0f),
    val modsLoadedFor: String? = null,
    val modQuery: String = "",
    val modResults: List<com.voidlauncher.engine.VoidModResult> = emptyList(),
    val modSearching: Boolean = false,
    val modVersions: List<com.voidlauncher.engine.VoidModVersionOption> = emptyList(),
    val modVersionLoading: Boolean = false,
    val modDownloadActive: Boolean = false,
    val modDownloadStage: String = "",
    val modDownloadProgress: Float = 0f,
    val modDownloadBytes: Long = 0L,
    val modDownloadTotal: Long = 0L,
    val modSelected: com.voidlauncher.engine.VoidModResult? = null,
    val modDetail: com.voidlauncher.engine.VoidModDetail? = null,
    val modDetailLoading: Boolean = false,
    val modVersionsFor: String? = null,
    val installedModFiles: Set<String> = emptySet(),
) {
    /** Loader inferred from an installed version id such as "1.12.2-forge". */
    val loaderOfSelectedVersion: String
        get() {
            val id = selectedVersionId ?: return "Vanilla"
            return when {
                id.contains("fabric", true) -> "Fabric"
                id.contains("quilt", true) -> "Quilt"
                id.contains("neoforge", true) -> "NeoForge"
                id.contains("forge", true) -> "Forge"
                else -> "Vanilla"
            }
        }
}

class VoidViewModel(
    private val appContext: Context,
    private val accounts: AccountRepository,
    private val versions: VersionRepository,
    private val settingsRepo: SettingsRepository,
    private val javaRepo: JavaRepository,
    private val modsRepo: ModsRepository,
    private val engines: EngineRepository,
    private val msAuth: MicrosoftAuthRepository,
) : ViewModel() {

    private val _ui = MutableStateFlow(UiState())
    val ui: StateFlow<UiState> = _ui.asStateFlow()

    private val root = VoidPaths.root(appContext)
    private var launchActivity: java.lang.ref.WeakReference<Activity>? = null

    fun attachActivity(activity: Activity) { launchActivity = java.lang.ref.WeakReference(activity) }
    fun detachActivity(activity: Activity) {
        if (launchActivity?.get() === activity) launchActivity = null
    }
    private var pendingAutoLaunch = false
    private var pendingHandoffVersion: String?
        get() = settingsRepo.pendingHandoffVersion
        set(value) { settingsRepo.pendingHandoffVersion = value }
    private val launching = java.util.concurrent.atomic.AtomicBoolean(false)

    init {
        viewModelScope.launch {
            accounts.state.collect { store ->
                _ui.update {
                    it.copy(
                        accounts = store.accounts,
                        selectedAccountId = store.selectedId,
                    )
                }
            }
        }
        viewModelScope.launch {
            versions.manifest.collect { manifest ->
                _ui.update {
                    it.copy(
                        versions = manifest?.versions ?: emptyList(),
                        latestRelease = manifest?.latest?.release ?: "",
                    )
                }
                // First run: preselect an installed version or the latest release.
                if (settingsRepo.selectedVersionId == null) {
                    val installed = versions.installed.value.firstOrNull()?.id
                    val choice = installed ?: manifest?.latest?.release
                    choice?.let { selectVersion(it) }
                }
            }
        }
        viewModelScope.launch {
            versions.installed.collect { list ->
                _ui.update {
                    it.copy(
                        installedIds = list.map { v -> v.id }.toSet(),
                        installedVersions = list,
                    )
                }
                val current = settingsRepo.selectedVersionId
                if (list.isNotEmpty() && (current == null || list.none { it.id == current })) {
                    selectVersion(list.first().id)
                }
            }
        }
        viewModelScope.launch {
            versions.download.collect { state ->
                _ui.update { it.copy(download = state) }
                if (pendingAutoLaunch && state.success) {
                    pendingAutoLaunch = false
                    proceedToEngine()
                }
            }
        }
        viewModelScope.launch {
            settingsRepo.settings.collect { s -> _ui.update { it.copy(settings = s) } }
        }
        viewModelScope.launch {
            settingsRepo.installedMods.collect {
                _ui.update { state ->
                    state.copy(installedModFiles = settingsRepo.installedFileNames(state.selectedVersionId.orEmpty()))
                }
            }
        }
        viewModelScope.launch {
            settingsRepo.advanced.collect { a ->
                _ui.update { it.copy(advanced = a) }
                com.voidlauncher.util.NetConfig.autoRetry = a.autoRetry
                com.voidlauncher.util.NetConfig.maxAttempts = if (a.autoRetry) 3 else 1
                com.voidlauncher.util.NetConfig.parallelDownloads = a.downloadThreads
                com.voidlauncher.util.NetConfig.verifyDownloads = a.verifyDownloads
                    }
        }
        viewModelScope.launch {
            javaRepo.download.collect { d ->
                _ui.update { it.copy(javaDownload = d) }
                // Only continue the pending handoff when the runtime actually arrived. Resuming on
                // failure re-entered proceedToEngine, which requested the same download again and
                // hammered the network with an endless retry loop.
                if (d.success && pendingHandoffVersion != null) {
                    pendingHandoffVersion = null
                    proceedToEngine()
                } else if (d.error != null && pendingHandoffVersion != null) {
                    pendingHandoffVersion = null
                    notify("Java runtime download failed: ${d.error}")
                }
            }
        }
        viewModelScope.launch {
            settingsRepo.profiles.collect { p ->
                _ui.update { it.copy(profiles = p.profiles, selectedProfileId = p.selectedId) }
            }
        }

        _ui.update {
            it.copy(
                selectedVersionId = settingsRepo.selectedVersionId,
                preferredEngine = settingsRepo.preferredEngine,
                lastLaunchMessage = settingsRepo.lastLaunchMessage,
                offlineNotice = settingsRepo.onboardingDone.not(),
            )
        }
        settingsRepo.selectedVersionId?.let { loadMods(it) }
        // Engine detection and Java scanning touch the filesystem; keep them off the main thread
        // so the first screen draws immediately.
        viewModelScope.launch {
            val detected = withContext(Dispatchers.IO) {
                engines.detect() to (javaRepo.scan() + com.voidlauncher.engine.VoidRuntimes.installed())
                    .distinctBy { it.path }
                    .sortedByDescending { it.majorVersion }
            }
            _ui.update { it.copy(engines = detected.first, javaRuntimes = detected.second) }
        }
        refreshVersions()
        // A queued launch is only resumed when the user actually presses Play.
        pendingHandoffVersion = null

        // Repair version JSONs written by older VOID builds so the engine can parse them.
        viewModelScope.launch {
            val repaired = versions.repairVersionJson()
            if (repaired > 0) {
                versions.refreshInstalledFromDisk()
                notify("Repaired $repaired version file(s)")
            }
        }
    }

    // ---------------------------------------------------------------- account

    fun createOffline(username: String) {
        accounts.createOffline(username)
            .onSuccess { notify("Offline profile '$username' created") }
            .onFailure { notify(it.message ?: "Could not create profile") }
    }

    fun renameAccount(id: String, username: String) {
        accounts.rename(id, username)
            .onSuccess { notify("Profile renamed to ${it.username}") }
            .onFailure { notify(it.message ?: "Could not rename profile") }
    }

    fun deleteAccount(id: String) {
        val name = accounts.byId(id)?.username ?: "Profile"
        if (accounts.delete(id)) notify("$name removed") else notify("Could not remove profile")
    }

    fun selectAccount(id: String) {
        accounts.select(id)
    }

    fun microsoftLoginIntent() = msAuth.loginIntent()

    suspend fun completeMicrosoftLogin(code: String) {
        _ui.update { it.copy(msBusy = true) }
        val result = msAuth.completeLogin(code)
        result.onSuccess { session ->
            if (!session.uuid.isBlank()) {
                val account = accounts.addMicrosoftAccount(
                    username = session.username,
                    uuid = session.uuid,
                    accessToken = session.accessToken,
                    refreshToken = session.refreshToken,
                    xuid = session.xuid,
                    email = session.email,
                    entitlement = session.entitlement,
                )
                notify("Signed in as ${account.username}")
            } else {
                notify("Microsoft account has no Minecraft profile / entitlement")
            }
        }.onFailure { notify(it.message ?: "Microsoft sign-in failed") }
        _ui.update { it.copy(msBusy = false) }
    }

    fun dismissOfflineNotice() {
        settingsRepo.onboardingDone = true
        _ui.update { it.copy(offlineNotice = false) }
    }

    // ---------------------------------------------------------------- version

    fun refreshVersions() {
        _ui.update { it.copy(versionLoading = true, versionError = null) }
        viewModelScope.launch {
            val result = versions.refreshManifest()
            result.onFailure { notify("Offline: showing cached version list") }
            _ui.update {
                it.copy(
                    versionLoading = false,
                    versionError = result.exceptionOrNull()?.message,
                )
            }
        }
    }

    fun setSearch(value: String) = _ui.update { it.copy(search = value) }
    fun setTypeFilter(value: String) = _ui.update { it.copy(typeFilter = value) }

    fun selectVersion(id: String) {
        settingsRepo.selectedVersionId = id
        settingsRepo.lastLaunchMessage = ""
        _ui.update { it.copy(selectedVersionId = id, modsVersionId = id, lastLaunchMessage = "") }
        loadMods(id, force = true)
    }

    fun installVersion(id: String) {
        versions.install(id)
        notify("Installing $id — this downloads the real game files")
    }

    fun cancelInstall() {
        versions.cancelInstall()
        notify("Installation cancelled")
    }

    fun clearDownload() = versions.clearDownloadState()
    fun clearJavaDownload() = _ui.update { it.copy(javaDownload = com.voidlauncher.model.DownloadState()) }

    fun removeVersion(id: String) {
        if (versions.uninstall(id)) {
            if (_ui.value.selectedVersionId == id) {
                settingsRepo.selectedVersionId = null
                _ui.update { it.copy(selectedVersionId = null) }
            }
            notify("$id removed from library")
        }
    }

    // ---------------------------------------------------------------- settings

    fun updateSettings(transform: (LaunchSettings) -> LaunchSettings) {
        settingsRepo.updateSettings(transform)
    }

    fun updateAdvanced(transform: (AdvancedSettings) -> AdvancedSettings) {
        settingsRepo.updateAdvanced(transform)
    }

    /** Sets a renderer that actually exists in the engine registry and whose native library is present. */
    fun setRenderer(uniqueId: String) {
        val ok = com.voidlauncher.engine.VoidRenderers.select(uniqueId)
        if (!ok) {
            notify("That renderer is not available on this device")
            return
        }
        settingsRepo.updateAdvanced { it.copy(glImplementation = uniqueId) }
        _ui.update { it.copy(preferredEngine = uniqueId) }
        val name = com.voidlauncher.engine.VoidRenderers.options(appContext)
            .firstOrNull { it.uniqueId == uniqueId }?.name ?: uniqueId
        val mc = com.voidlauncher.engine.VoidModBrowser
            .baseMinecraftVersion(_ui.value.selectedVersionId)
        val compatible = com.voidlauncher.engine.VoidRendererSelector.isCompatible(appContext, uniqueId, mc)
        notify(
            if (compatible) "Renderer changed to $name"
            else "$name selected, but it does not support ${mc ?: "this version"} — VOID will use a compatible renderer when launching"
        )
    }

    fun createProfile(name: String) {
        val accountId = _ui.value.selectedAccountId
        val versionId = _ui.value.selectedVersionId
        if (accountId == null || versionId == null) {
            notify("Select an account and a version first")
            return
        }
        val entries = modsRepo.list(versionId)
        settingsRepo.createProfile(
            name = name,
            accountId = accountId,
            versionId = versionId,
            loader = _ui.value.activeLoader,
            mods = entries.filter { it.enabled }.map { it.fileName },
        )
            .onSuccess { notify("Profile '${it.name}' saved") }
            .onFailure { notify(it.message ?: "Could not save profile") }
    }

    fun deleteProfile(idOrName: String) {
        val profile = settingsRepo.profiles.value.profiles.firstOrNull { it.id == idOrName }
            ?: settingsRepo.profiles.value.profiles.firstOrNull { it.name.equals(idOrName, true) }
        if (profile == null) {
            notify("Profile not found")
            return
        }
        if (settingsRepo.deleteProfile(profile.id)) notify("Profile '${profile.name}' deleted")
        else notify("Could not delete profile")
    }

    fun selectProfile(id: String) {
        settingsRepo.selectProfile(id)
        settingsRepo.profiles.value.profiles.firstOrNull { it.id == id }?.let { profile ->
            settingsRepo.selectedVersionId = profile.versionId
            settingsRepo.updateSettings { it.copy(memoryMb = profile.memoryMb, jvmArgs = profile.jvmArgs) }
            accounts.select(profile.accountId)
            _ui.update {
                it.copy(
                    selectedVersionId = profile.versionId,
                    modsVersionId = profile.versionId,
                    activeLoader = profile.loader,
                )
            }
            loadMods(profile.versionId)
            applyProfileMods(profile)
        }
    }

    /** Applies a saved profile's mod selection to the version's mods folder. */
    private fun applyProfileMods(profile: LaunchProfile) {
        val entries = modsRepo.list(profile.versionId)
        entries.forEach { entry ->
            val shouldEnable = entry.fileName in profile.mods
            if (entry.enabled != shouldEnable) modsRepo.toggle(profile.versionId, entry.fileName)
        }
        loadMods(profile.versionId)
    }

    fun setLoader(name: String) {
        _ui.update {
            it.copy(
                activeLoader = name,
                loaderOptions = emptyList(),
                loaderLoading = name != "Vanilla",
            )
        }
        val version = _ui.value.selectedVersionId
        _ui.update { it.copy(loaderBaseVersion = version) }
        if (name == "Vanilla" || version == null) {
            _ui.update { it.copy(loaderLoading = false) }
            return
        }
        viewModelScope.launch {
            // Fetches can take a while on slow networks; keep a loading state and retry once.
            var options = com.voidlauncher.engine.VoidLoaderInstaller.list(name, version)
            if (options.isEmpty()) {
                kotlinx.coroutines.delay(1200)
                options = com.voidlauncher.engine.VoidLoaderInstaller.list(name, version)
            }
            _ui.update { it.copy(loaderOptions = options, loaderLoading = false) }
            if (options.isEmpty()) notify("No $name build listed for $version")
        }
    }

    init {
        viewModelScope.launch {
            com.voidlauncher.engine.VoidLoaderInstaller.loaderTasks.collect { tasks ->
                _ui.update { it.copy(loaderTasks = tasks) }
            }
            com.voidlauncher.engine.VoidLoaderInstaller.loaderProgress.collect { progress ->
                _ui.update { it.copy(loaderProgress = progress) }
            }
        }
    }

    fun installLoader(loader: String, loaderVersion: String) {
        val version = _ui.value.selectedVersionId ?: return
        if (_ui.value.loaderBusy) return
        _ui.update {
            it.copy(
                loaderBusy = true,
                loaderProgress = com.voidlauncher.engine.VoidLoaderInstaller.LoaderProgress("Starting", 0.04f),
            )
        }
        // The engine leaves stages indeterminate for long stretches; drive the bar from the UI
        // as well so it never appears frozen while work is happening.
        val progressJob = viewModelScope.launch {
            val startedAt = System.currentTimeMillis()
            while (isActive && _ui.value.loaderBusy) {
                val elapsed = System.currentTimeMillis() - startedAt
                val ramp = (0.04f + elapsed / 12_000f).coerceIn(0f, 0.9f)
                _ui.update { state ->
                    if (state.loaderProgress.fraction >= ramp) state
                    else state.copy(loaderProgress = state.loaderProgress.copy(fraction = ramp))
                }
                kotlinx.coroutines.delay(120)
            }
        }
        viewModelScope.launch {
            runCatching {
                com.voidlauncher.engine.VoidLoaderInstaller.install(
                    context = appContext,
                    scope = viewModelScope,
                    loader = loader,
                    loaderVersion = loaderVersion,
                    minecraftVersion = version,
                )
            }.onSuccess { created ->
                versions.refreshInstalledFromDisk()
                selectVersion(created)
                _ui.update { it.copy(activeLoader = loader) }
                loadMods(created)
                notify("$loader $loaderVersion installed as $created")
            }.onFailure { notify(it.message ?: "Loader install failed") }
            progressJob.cancel()
            _ui.update {
                it.copy(
                    loaderBusy = false,
                    loaderProgress = com.voidlauncher.engine.VoidLoaderInstaller.LoaderProgress("Done", 1f),
                )
            }
        }
    }

    fun setModQuery(value: String) {
        _ui.update { it.copy(modQuery = value) }
    }

    fun searchMods() {
        val query = _ui.value.modQuery.trim()
        if (query.isEmpty()) {
            _ui.update { it.copy(modResults = emptyList(), modSearching = false) }
            return
        }
        viewModelScope.launch {
            _ui.update { it.copy(modSearching = true) }
            val outcome = runCatching {
                com.voidlauncher.engine.VoidModBrowser.search(query, _ui.value.selectedVersionId)
            }
            val search = outcome.getOrNull()
            val results = search?.results.orEmpty().map { result ->
                val installed = result.id in settingsRepo.installedProjectIds(_ui.value.selectedVersionId.orEmpty())
                result.copy(installed = installed)
            }
            _ui.update { it.copy(modResults = results, modSearching = false) }
            outcome.onFailure { notify(it.message ?: "Mod search failed") }
            if (outcome.isSuccess) {
                // Report a provider that failed instead of showing an empty list with no reason.
                search?.warnings?.firstOrNull()?.let { notify(it) }
                if (results.isEmpty() && search?.warnings?.isEmpty() == true) {
                    notify("No results for \"$query\"")
                }
            }
        }
    }

    fun downloadMod(result: com.voidlauncher.engine.VoidModResult) = loadModVersions(result, force = true)

    fun loadModVersions(
        result: com.voidlauncher.engine.VoidModResult,
        force: Boolean = false,
    ) {
        if (_ui.value.loaderOfSelectedVersion == "Vanilla") {
            notify("Select a mod loader first to download mods")
            return
        }
        if (!force && _ui.value.modVersionsFor == result.id && _ui.value.modVersions.isNotEmpty()) return
        _ui.update {
            it.copy(
                modSelected = result,
                modVersionLoading = true,
                modVersionsFor = result.id,
            )
        }
        viewModelScope.launch {
            runCatching {
                com.voidlauncher.engine.VoidModInstaller.listVersions(
                    projectId = result.id,
                    platform = result.platformKind,
                    minecraftVersion = com.voidlauncher.engine.VoidModBrowser
                        .baseMinecraftVersion(_ui.value.selectedVersionId).orEmpty(),
                    installedFiles = settingsRepo.installedFileNames(_ui.value.selectedVersionId.orEmpty()),
                ).mapIndexed { index, option ->
                    // The first result is already sorted by installed > compatible > version,
                    // so mark it as the recommended download.
                    option.copy(recommended = index == 0 && option.compatible && !option.installed)
                }
            }.onSuccess { versions ->
                _ui.update { it.copy(modVersions = versions, modVersionLoading = false) }
                if (versions.isEmpty()) notify("No files found for this Minecraft version")
            }.onFailure { th ->
                _ui.update { it.copy(modVersionLoading = false) }
                notify(th.message ?: "Could not load mod versions")
            }
        }
    }

    fun installModVersion(option: com.voidlauncher.engine.VoidModVersionOption) {
        val selected = _ui.value.modSelected ?: return
        val versionId = _ui.value.selectedVersionId ?: return
        if (_ui.value.modVersionLoading || _ui.value.modDownloadActive) return
        _ui.update {
            it.copy(
                modDownloadActive = true,
                modDownloadStage = "Preparing download",
                modDownloadProgress = 0f,
                modDownloadBytes = 0L,
                modDownloadTotal = 0L,
            )
        }
        viewModelScope.launch {
            runCatching {
                com.voidlauncher.engine.VoidModInstaller.downloadExact(
                    context = appContext,
                    projectId = selected.id,
                    platform = selected.platformKind,
                    option = option,
                    minecraftVersion = com.voidlauncher.engine.VoidModBrowser
                        .baseMinecraftVersion(versionId).orEmpty(),
                    installedVersionId = versionId,
                    onProgress = { done, total ->
                        _ui.update { state ->
                            state.copy(
                                modDownloadStage = "Downloading",
                                modDownloadBytes = done,
                                modDownloadTotal = total,
                                modDownloadProgress = if (total > 0) done.toFloat() / total else 0f,
                            )
                        }
                    },
                )
            }.onSuccess { (fileName, projectId) ->
                settingsRepo.markModInstalled(versionId, projectId, fileName)
                loadMods(versionId, force = true)
                _ui.update { state ->
                    state.copy(
                        installedModFiles = settingsRepo.installedFileNames(versionId),
                        modVersions = state.modVersions.map {
                            if (it.id == option.id) it.copy(installed = true) else it
                        },
                        modResults = state.modResults.map {
                            if (it.id == projectId) it.copy(installed = true) else it
                        },
                    )
                }
                notify("$fileName installed")
            }.onFailure { th ->
                notify(th.message ?: "Mod download failed")
            }
            _ui.update {
                it.copy(
                    modVersionLoading = false,
                    modDownloadActive = false,
                    modDownloadStage = "",
                    modDownloadProgress = 0f,
                )
            }
        }
    }

    fun openMod(result: com.voidlauncher.engine.VoidModResult) {
        _ui.update { it.copy(modSelected = result, modVersions = emptyList(), modVersionsFor = null) }
        loadModVersions(result)
    }

    fun closeMod() {
        _ui.update {
            it.copy(
                modSelected = null,
                modDetail = null,
                modDetailLoading = false,
                modVersions = emptyList(),
                modVersionsFor = null,
            )
        }
    }

    private fun resolveDisplayName(uri: Uri, fallback: String): String {
        appContext.contentResolver.query(
            uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null,
        )?.use { cursor ->
            if (cursor.moveToFirst()) {
                val index = cursor.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
                if (index >= 0) cursor.getString(index)?.let { return it }
            }
        }
        return fallback
    }

    // ---------------------------------------------------------------- meta

    fun verifyInstalls(): Int {
        val list = versions.installed.value
        val valid = list.count { versions.verifyInstalled(it.id) }
        notify("$valid of ${list.size} installations verified")
        return valid
    }

    fun clearCaches(context: Context) {
        var removed = 0
        val candidates = listOf(
            File(com.voidlauncher.util.VoidPaths.root(context), "libraries"),
            File(com.voidlauncher.util.VoidPaths.root(context), "assets"),
        )
        candidates.forEach { dir ->
            dir.walkTopDown().filter { it.name.endsWith(".part") }.forEach { file ->
                if (file.delete()) removed++
            }
        }
        notify(if (removed == 0) "No partial downloads to clean" else "Cleaned $removed partial file(s)")
    }


    fun scanJava() {
        // Walks every runtime directory and opens each candidate's release file.
        viewModelScope.launch {
            val found = withContext(Dispatchers.IO) {
                (javaRepo.scan() + com.voidlauncher.engine.VoidRuntimes.installed())
                    .distinctBy { it.path }
                    .sortedByDescending { it.majorVersion }
            }
            _ui.update { it.copy(javaRuntimes = found) }
            notify(if (found.isEmpty()) "No Java runtime unpacked yet - it unpacks on first launch" else "Found ${found.size} runtime(s)")
        }
    }

    fun addJavaPath(path: String) {
        if (javaRepo.addCustomPath(path.trim())) notify("Java runtime added") else notify("Path does not exist")
    }

    fun removeJavaPath(path: String) {
        javaRepo.removeCustomPath(path)
        notify("Runtime removed")
    }

    // ---------------------------------------------------------------- engines

    fun refreshEngines() {
        val found = engines.detect()
        _ui.update { it.copy(engines = found) }
        clearStaleEngineMessage()
        notify("${found.count { it.installed }} compatible engine(s) found")
    }

    private fun clearStaleEngineMessage() {
        val message = settingsRepo.lastLaunchMessage
        if (message.contains("No compatible game engine", true) && engines.installedEngines().isNotEmpty()) {
            settingsRepo.lastLaunchMessage = ""
            _ui.update { it.copy(lastLaunchMessage = "") }
        }
    }

    fun setPreferredEngine(packageName: String?) {
        settingsRepo.preferredEngine = packageName
        _ui.update { it.copy(preferredEngine = packageName) }
        notify("Engine preference saved")
    }

    fun openEngineSource() {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(EngineRepository.ENGINE_SOURCE_URL))
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { appContext.startActivity(intent) }
            .onFailure { notify("Open ${EngineRepository.ENGINE_SOURCE_URL} to download VOID Engine") }
    }

    fun downloadVoidEngine() {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(EngineRepository.VOID_ENGINE_URL))
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { appContext.startActivity(intent) }
            .onFailure { notify("Open ${EngineRepository.VOID_ENGINE_URL} to get VOID Engine") }
    }

    /**
     * Prepares a real launch plan (paths, account, Java runtime, options, mods) and
     * hands the session to an installed engine. No success is claimed unless the
     * engine activity actually opens.
     */
    /** One tap: auto-select defaults, auto-install the game, auto-get the engine, then hand off. */
    fun launchGame() {
        if (!launching.compareAndSet(false, true)) return
        viewModelScope.launch {
            try {
                val state = _ui.value
                val account = accounts.byId(state.selectedAccountId) ?: accounts.accounts.firstOrNull()
                if (account == null) {
                    notify("Create an offline profile first")
                    return@launch
                }
                val versionId = state.selectedVersionId
                    ?: state.versions.firstOrNull { it.type.equals("release", true) }?.id
                if (versionId.isNullOrBlank()) {
                    notify("No Minecraft version available yet")
                    return@launch
                }
                if (state.selectedAccountId != account.id) accounts.select(account.id)
                if (state.selectedVersionId != versionId) selectVersion(versionId)

                // Hashing a 10-70 MB jar off emulated storage must never run on the main thread.
                val installed = withContext(Dispatchers.IO) { versions.verifyInstalled(versionId) }
                if (!installed) {
                    if (state.advanced.autoInstallGame) {
                        pendingAutoLaunch = true
                        DownloadService.startVersion(appContext, versionId)
                        notify("Auto-installing $versionId - Minecraft will open when it finishes")
                    } else {
                        notify("$versionId is not installed. Install it from Versions first.")
                    }
                    return@launch
                }
                proceedToEngine()
            } finally {
                launching.set(false)
            }
        }
    }

    private suspend fun proceedToEngine() {
        val state = _ui.value
        val versionId = state.selectedVersionId ?: return
        val account = accounts.byId(state.selectedAccountId) ?: accounts.accounts.firstOrNull() ?: return

        // Reading version metadata and selecting a runtime touch the filesystem and the network.
        val details = withContext(Dispatchers.IO) {
            runCatching { versions.detailsForInstalled(versionId) }.getOrNull()
        }
        if (details != null) {
            val major = JavaRepository.requiredMajor(details)
            val runtime = withContext(Dispatchers.IO) {
                javaRepo.selectFor(details, state.javaRuntimes, state.advanced.javaPath)
            }
            if (runtime == null && major <= 17) {
                pendingHandoffVersion = versionId
                notify("Java $major missing - downloading ARM64 runtime")
                DownloadService.startJava(appContext, JavaRepository.componentFor(details, major), major)
                return
            }
        }

        // Self-heal installs left incomplete by a DNS/library failure. A version can otherwise be
        // marked installed while a required jar (e.g. Forge's launchwrapper) is missing, which
        // crashes the game immediately with ClassNotFoundException.
        try {
            val repaired = withContext(Dispatchers.IO) { versions.repairMissingFiles(versionId) }
            if (repaired > 0) notify("Repaired $repaired missing game file(s)")
        } catch (th: kotlinx.coroutines.CancellationException) {
            throw th
        } catch (th: Throwable) {
            android.util.Log.e("VoidViewModel", "Could not repair missing files for $versionId", th)
            notify("Game files are missing and could not be downloaded: ${th.message ?: th::class.simpleName}")
            return
        }

        val activity = launchActivity?.get()
        if (activity == null || activity.isFinishing || activity.isDestroyed) {
            notify("Open VOID to start the game")
            return
        }
        accounts.touch(account.id)
        runCatching {
            // Bounded wait: if the engine never resumes its continuation the guard must still be
            // released, otherwise the Play button stays dead until the app restarts.
            kotlinx.coroutines.withTimeout(120_000) {
                com.voidlauncher.engine.VoidEngineBridge.launchInstalledVersion(
                    context = activity,
                    versionId = versionId,
                    account = account,
                    settings = state.settings,
                )
            }
        }.onSuccess {
            settingsRepo.lastLaunchMessage = "Launched $versionId in-process as ${account.username}"
            _ui.update { it.copy(lastLaunchMessage = settingsRepo.lastLaunchMessage) }
            notify("Launched $versionId")
        }.onFailure { th ->
            android.util.Log.e("VoidViewModel", "Launch failed for $versionId", th)
            settingsRepo.lastLaunchMessage = "Launch failed: ${th.message ?: th::class.simpleName}"
            _ui.update { it.copy(lastLaunchMessage = settingsRepo.lastLaunchMessage) }
            notify(th.message ?: "Launch failed")
        }
    }

    private fun buildLaunchPlan(
        account: VoidAccount,
        versionId: String,
        state: UiState,
    ): Map<String, Any?> {
        val details = versions.detailsForInstalled(versionId)
        val runtime = javaRepo.selectFor(details, state.javaRuntimes)
        val mods = modsRepo.list(versionId).filter { it.enabled }.map { it.fileName }
        return mapOf(
            "format" to "void-launch-plan/1",
            "createdAt" to System.currentTimeMillis(),
            "account" to mapOf(
                "name" to account.username,
                "uuid" to account.uuid,
                "type" to account.type.name,
                "offline" to (account.type == AccountType.OFFLINE),
            ),
            "minecraft" to mapOf(
                "version" to versionId,
                "gameDirectory" to VoidPaths.versionDir(root, versionId).absolutePath,
                "librariesDirectory" to VoidPaths.libraries(root).absolutePath,
                "assetsDirectory" to VoidPaths.assets(root).absolutePath,
                "mainClass" to details.mainClass,
            ),
            "java" to mapOf(
                "path" to runtime?.path,
                "version" to runtime?.version,
                "requiredMajor" to JavaRepository.requiredMajor(details),
                "forcedPath" to state.advanced.javaPath.takeIf { state.advanced.javaMode == "Choose" },
                "selectionMode" to state.advanced.javaMode,
            ),
            "options" to mapOf(
                "memoryMb" to state.settings.memoryMb,
                "jvmArgs" to state.settings.jvmArgs,
            ),
            "advanced" to state.advanced,
            "mods" to mods,
            "note" to "Native rendering and touch input are supplied by the external engine.",
        )
    }

    private fun writeLaunchPlan(versionId: String, plan: Map<String, Any?>): File {
        val file = File(VoidPaths.exports(root), "void-session-$versionId.json")
        val json = org.json.JSONObject()
        plan.forEach { (key, value) -> json.put(key, value) }
        file.writeText(json.toString(2))
        return file
    }

    fun shareLaunchPlan(context: Context) {
        val file = File(VoidPaths.exports(root), "void-session-${_ui.value.selectedVersionId ?: "latest"}.json")
        if (!file.exists()) {
            notify("Open a session first to create a launch plan")
            return
        }
        val uri: Uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "application/json"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        runCatching { context.startActivity(Intent.createChooser(intent, "Share VOID launch plan")) }
            .onFailure { notify("No app available to share the plan") }
    }

    // ---------------------------------------------------------------- mods

    fun loadMods(versionId: String, force: Boolean = false) {
        if (!force && _ui.value.modsLoadedFor == versionId && _ui.value.modsVersionId == versionId) return
        // Listing opens each jar to detect its loader, so keep it off the main thread.
        viewModelScope.launch {
            val entries = withContext(Dispatchers.IO) { modsRepo.list(versionId) }
            _ui.update {
                it.copy(mods = entries, modsVersionId = versionId, modsLoadedFor = versionId)
            }
        }
    }

    fun toggleMod(fileName: String) {
        val versionId = _ui.value.modsVersionId ?: return
        modsRepo.toggle(versionId, fileName)
            .onSuccess { enabled -> notify(if (enabled) "Mod enabled" else "Mod disabled") }
            .onFailure { notify(it.message ?: "Could not toggle mod") }
        // Re-read the directory: toggling renamed the file, so a cached list would still show the
        // old "On" state and the next tap would use a filename that no longer exists.
        loadMods(versionId, force = true)
    }

    fun deleteMod(fileName: String) {
        val versionId = _ui.value.modsVersionId ?: return
        if (modsRepo.delete(versionId, fileName)) notify("Mod deleted") else notify("Could not delete mod")
        loadMods(versionId, force = true)
    }

    fun importMod(uri: Uri, displayName: String) {
        val versionId = _ui.value.modsVersionId ?: _ui.value.selectedVersionId
        if (versionId.isNullOrBlank()) {
            notify("Select an installed version first")
            return
        }
        viewModelScope.launch {
            val realName = resolveDisplayName(uri, displayName)
            modsRepo.import(versionId, uri, realName)
                .onSuccess { notify("Added ${it.name} (${it.loader})") }
                .onFailure { notify(it.message ?: "Could not import mod") }
            loadMods(versionId, force = true)
        }
    }



    fun notify(message: String) {
        _ui.update { it.copy(snackbar = message) }
    }

    fun consumeSnackbar() = _ui.update { it.copy(snackbar = null) }

    fun refreshAll() {
        refreshVersions()
        refreshEngines()
        scanJava()
        _ui.value.selectedVersionId?.let { loadMods(it) }
    }

    fun refreshAccountToken(accountId: String) {
        val account = accounts.byId(accountId) ?: return
        val refresh = accounts.refreshTokenFor(account) ?: return
        viewModelScope.launch {
            msAuth.refresh(refresh)
                .onSuccess { session ->
                    accounts.updateTokens(accountId, session.accessToken, session.refreshToken)
                    accounts.setEntitlement(accountId, session.entitlement)
                    notify("Session refreshed")
                }
                .onFailure { notify(it.message ?: "Refresh failed") }
        }
    }

    override fun onCleared() {
        launchActivity = null
        pendingAutoLaunch = false
        pendingHandoffVersion = null
        super.onCleared()
    }
}
