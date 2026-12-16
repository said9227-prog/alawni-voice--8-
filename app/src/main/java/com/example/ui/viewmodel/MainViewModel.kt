package com.example.ui.viewmodel

import android.Manifest
import android.app.Application
import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.AlawniApplication
import com.example.command.ActionType
import com.example.command.InstalledAppInfo
import com.example.command.TextNormalizer
import com.example.data.local.AppSettings
import com.example.data.local.CommandAliasEntity
import com.example.data.local.CommandHistoryEntity
import com.example.data.local.KeytermEntity
import com.example.performance.PerformanceSnapshot
import com.example.service.AlawniAccessibilityService
import com.example.service.FloatingVoiceService
import com.example.service.VoiceUiSnapshot
import com.example.speech.ModelDownloadState
import com.example.speech.ModelInstallStatus
import com.example.speech.ModelIntegrityReport
import com.example.speech.ModelManifest
import com.example.speech.ModelVariant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class PermissionStatusSnapshot(
    val recordAudioGranted: Boolean = false,
    val overlayGranted: Boolean = false,
    val notificationsGranted: Boolean = true,
    val accessibilityEnabled: Boolean = false,
    val hasFlashlightHardware: Boolean = false
)

class MainViewModel(application: Application) : AndroidViewModel(application) {

    private val app = application as AlawniApplication

    val settings: StateFlow<AppSettings> = app.settingsRepository.settingsFlow.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = AppSettings()
    )

    val modelStatus: StateFlow<ModelInstallStatus> = app.moonshineEngine.modelStatus
    val modelLastError: StateFlow<String?> = app.moonshineEngine.lastError
    val activeModelVariant: StateFlow<ModelVariant?> = app.moonshineEngine.activeVariant
    val keytermsActiveOnEngine: StateFlow<Boolean> = app.moonshineEngine.keytermsActiveOnEngine
    val activeKeytermsCount: StateFlow<Int> = app.moonshineEngine.activeKeytermsCount
    val downloadState: StateFlow<ModelDownloadState> = app.modelDownloadManager.downloadState
    val voiceSnapshot: StateFlow<VoiceUiSnapshot> = app.voiceCoordinator.uiSnapshot
    val micAmplitude: StateFlow<Float> = app.voiceCoordinator.amplitude
    val performanceSnapshot: StateFlow<PerformanceSnapshot> = app.performanceTracker.snapshot
    val isFloatingRunning: StateFlow<Boolean> = FloatingVoiceService.isRunning
    val isAccessibilityConnected: StateFlow<Boolean> = AlawniAccessibilityService.isConnected

    val aliases: StateFlow<List<CommandAliasEntity>> = app.database.commandAliasDao()
        .observeAll()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val keyterms: StateFlow<List<KeytermEntity>> = app.database.keytermDao()
        .observeAll()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val history: StateFlow<List<CommandHistoryEntity>> = app.database.commandHistoryDao()
        .observeAll()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private val _installedApps = MutableStateFlow<List<InstalledAppInfo>>(emptyList())
    val installedApps: StateFlow<List<InstalledAppInfo>> = _installedApps.asStateFlow()

    private val _installedVariants = MutableStateFlow<List<ModelVariant>>(emptyList())
    val installedVariants: StateFlow<List<ModelVariant>> = _installedVariants.asStateFlow()

    private val _isOnline = MutableStateFlow(false)
    val isOnline: StateFlow<Boolean> = _isOnline.asStateFlow()

    private val _permissions = MutableStateFlow(PermissionStatusSnapshot())
    val permissions: StateFlow<PermissionStatusSnapshot> = _permissions.asStateFlow()

    private val _integrityReport = MutableStateFlow<ModelIntegrityReport?>(null)
    val integrityReport: StateFlow<ModelIntegrityReport?> = _integrityReport.asStateFlow()

    private val _modelManifest = MutableStateFlow<ModelManifest?>(null)
    val modelManifest: StateFlow<ModelManifest?> = _modelManifest.asStateFlow()

    private val _pendingRemoteSizeBytes = MutableStateFlow<Long?>(null)
    val pendingRemoteSizeBytes: StateFlow<Long?> = _pendingRemoteSizeBytes.asStateFlow()

    private val _uiBannerMessage = MutableStateFlow<String?>(null)
    val uiBannerMessage: StateFlow<String?> = _uiBannerMessage.asStateFlow()

    private val _micTestLevel = MutableStateFlow<String>("Idle")
    val micTestLevel: StateFlow<String> = _micTestLevel.asStateFlow()

    init {
        viewModelScope.launch {
            app.commandEngine.ensureSeededAliases()
            app.commandEngine.ensureSeededKeyterms()
            refreshInstalledApps()
            refreshEnvironmentStatus()
            verifyModelState()
        }
        viewModelScope.launch {
            combine(settings, keyterms) { s, terms -> s to terms }.collect { (s, terms) ->
                app.moonshineEngine.updateRuntimeConfig(
                    cpuThreads = s.cpuThreads,
                    autoUnloadSeconds = s.autoUnloadSeconds,
                    preferredModelVariant = s.preferredModelVariant
                )
                val enabledTerms = terms.filter { it.enabled }.map { it.term }
                app.moonshineEngine.updateKeytermsConfig(
                    terms = enabledTerms,
                    enabled = s.keytermBoostEnabled,
                    boostStrength = s.keytermBoostStrength
                )
            }
        }
    }

    fun refreshEnvironmentStatus() {
        val ctx = getApplication<Application>()
        _isOnline.value = checkNetworkOnline(ctx)
        _permissions.value = PermissionStatusSnapshot(
            recordAudioGranted = ContextCompat.checkSelfPermission(
                ctx, Manifest.permission.RECORD_AUDIO
            ) == PackageManager.PERMISSION_GRANTED,
            overlayGranted = Settings.canDrawOverlays(ctx),
            notificationsGranted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                ContextCompat.checkSelfPermission(
                    ctx, Manifest.permission.POST_NOTIFICATIONS
                ) == PackageManager.PERMISSION_GRANTED
            } else true,
            accessibilityEnabled = isAccessibilityServiceEnabled(ctx),
            hasFlashlightHardware = ctx.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_FLASH)
        )
        _installedVariants.value = app.modelStorageManager.detectInstalledVariants()
        app.moonshineEngine.refreshInstallState()
        app.performanceTracker.sampleSystemMetrics()
    }

    fun refreshInstalledApps() {
        viewModelScope.launch {
            val apps = withContext(Dispatchers.IO) {
                app.installedAppsProvider.getAllInstalledApps()
            }
            _installedApps.value = apps
        }
    }

    fun selectModelVariant(variant: ModelVariant) {
        viewModelScope.launch {
            app.settingsRepository.setPreferredModelVariant(variant)
            val report = app.modelStorageManager.verifyInternalModel(variant)
            _integrityReport.value = report
            _modelManifest.value = app.modelStorageManager.readManifest(variant)
            _installedVariants.value = app.modelStorageManager.detectInstalledVariants()
            app.moonshineEngine.refreshInstallState()
        }
    }

    fun getModelStorageLocation(): String {
        val variant = settings.value.preferredModelVariant
        return app.modelStorageManager.getDisplayStorageLocation(settings.value.customModelTreeUri, variant)
    }

    fun checkRemoteModelSize() {
        val variant = settings.value.preferredModelVariant
        viewModelScope.launch {
            _pendingRemoteSizeBytes.value = app.modelDownloadManager.fetchTotalRemoteSizeBytes(variant)
        }
    }

    fun dismissRemoteSizeConfirmation() {
        _pendingRemoteSizeBytes.value = null
    }

    fun startConfirmedModelDownload() {
        _pendingRemoteSizeBytes.value = null
        val variant = settings.value.preferredModelVariant
        viewModelScope.launch {
            val res = app.modelDownloadManager.downloadModel(settings.value.customModelTreeUri, variant)
            res.fold(
                onSuccess = { report ->
                    _integrityReport.value = report
                    _modelManifest.value = app.modelStorageManager.readManifest(variant)
                    _installedVariants.value = app.modelStorageManager.detectInstalledVariants()
                    app.settingsRepository.setInstalledModelVersion(_modelManifest.value?.version ?: variant.modelId)
                    app.moonshineEngine.refreshInstallState()
                    _uiBannerMessage.value = "${variant.displayName} downloaded and verified."
                },
                onFailure = { err ->
                    _uiBannerMessage.value = err.message ?: "Download failed."
                    app.moonshineEngine.refreshInstallState()
                }
            )
        }
    }

    fun cancelDownload() {
        app.modelDownloadManager.cancelDownload()
    }

    fun importModelFiles(uris: List<Uri>) {
        if (uris.isEmpty()) return
        viewModelScope.launch {
            val res = app.modelStorageManager.importFromDocumentUris(uris, settings.value.customModelTreeUri)
            handleImportResult(res)
        }
    }

    fun importModelFolder(treeUri: Uri?) {
        if (treeUri == null) return
        viewModelScope.launch {
            val res = app.modelStorageManager.importFromTreeUri(treeUri, settings.value.customModelTreeUri)
            handleImportResult(res)
        }
    }

    fun scanDownloadsForModel() {
        val preferred = settings.value.preferredModelVariant
        viewModelScope.launch {
            val res = app.modelStorageManager.scanAndImportFromDownloads(settings.value.customModelTreeUri, preferred)
            handleImportResult(res)
        }
    }

    fun setCustomStorageFolder(treeUri: Uri?) {
        if (treeUri == null) return
        viewModelScope.launch {
            runCatching {
                getApplication<Application>().contentResolver.takePersistableUriPermission(
                    treeUri,
                    android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION or
                        android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                )
            }
            app.settingsRepository.setCustomModelTreeUri(treeUri.toString())
            _uiBannerMessage.value = "Updated alternative model storage folder."
        }
    }

    private suspend fun handleImportResult(res: Result<ModelIntegrityReport>) {
        res.fold(
            onSuccess = { report ->
                _integrityReport.value = report
                app.settingsRepository.setPreferredModelVariant(report.variant)
                _modelManifest.value = app.modelStorageManager.readManifest(report.variant)
                _installedVariants.value = app.modelStorageManager.detectInstalledVariants()
                app.settingsRepository.setInstalledModelVersion(_modelManifest.value?.version ?: report.variant.modelId)
                app.moonshineEngine.refreshInstallState()
                _uiBannerMessage.value = "${report.variant.displayName} imported and verified successfully."
            },
            onFailure = { err ->
                _uiBannerMessage.value = "Import failed: ${err.message}"
            }
        )
    }

    fun verifyModelState() {
        val variant = settings.value.preferredModelVariant
        viewModelScope.launch {
            val report = app.modelStorageManager.verifyInternalModel(variant)
            _integrityReport.value = report
            _modelManifest.value = app.modelStorageManager.readManifest(variant)
            _installedVariants.value = app.modelStorageManager.detectInstalledVariants()
            app.moonshineEngine.refreshInstallState()
        }
    }

    fun deleteModel() {
        val variant = settings.value.preferredModelVariant
        viewModelScope.launch {
            app.moonshineEngine.unloadModel()
            app.modelStorageManager.deleteModel(variant)
            val remaining = app.modelStorageManager.detectInstalledVariants()
            _installedVariants.value = remaining
            if (remaining.isEmpty()) {
                app.settingsRepository.setInstalledModelVersion(null)
            }
            _integrityReport.value = null
            _modelManifest.value = null
            app.moonshineEngine.refreshInstallState()
            _uiBannerMessage.value = "${variant.displayName} removed from local storage."
        }
    }

    fun testModelLoad() {
        viewModelScope.launch {
            val res = app.moonshineEngine.ensureLoaded()
            _uiBannerMessage.value = res.fold(
                onSuccess = {
                    val snap = app.performanceTracker.sampleSystemMetrics()
                    val v = activeModelVariant.value?.displayName ?: "Moonshine Tiny"
                    "$v loaded on CPU in ${snap.modelLoadTimeMs} ms."
                },
                onFailure = { it.message ?: "Model failed to load." }
            )
        }
    }

    fun unloadModelNow() {
        viewModelScope.launch {
            app.moonshineEngine.unloadModel()
            app.performanceTracker.sampleSystemMetrics()
            _uiBannerMessage.value = "Model unloaded from RAM."
        }
    }

    fun runQuickMicTest() {
        if (!_permissions.value.recordAudioGranted) {
            _micTestLevel.value = "Permission missing"
            _uiBannerMessage.value = "Grant RECORD_AUDIO permission first."
            return
        }
        viewModelScope.launch {
            _micTestLevel.value = "Testing mic (2s)..."
            var peak = 0f
            app.audioCaptureManager.startCapture(
                scope = viewModelScope,
                silenceAutoStop = false,
                onAutoSilenceDetected = {},
                onError = { _micTestLevel.value = "Error: $it" }
            )
            val collectJob = launch {
                app.audioCaptureManager.amplitude.collect { amp ->
                    if (amp > peak) peak = amp
                    _micTestLevel.value = "Signal: ${(amp * 100).toInt()}%"
                }
            }
            delay(2_000L)
            collectJob.cancel()
            val samples = app.audioCaptureManager.stopAndTakeAudio()
            _micTestLevel.value = if (samples.isNotEmpty()) {
                "Mic OK (${samples.size} samples, peak ${(peak * 100).toInt()}%)"
            } else {
                "No audio captured"
            }
        }
    }

    fun onVoiceTrigger() {
        app.voiceCoordinator.onVoiceTriggerTapped()
    }

    fun cancelVoiceListening() {
        app.voiceCoordinator.cancelListening()
    }

    fun clearPendingVoiceContext() {
        app.voiceCoordinator.clearPendingContext()
    }

    fun runTextCommandTest(commandText: String) {
        app.voiceCoordinator.simulateTypedCommand(commandText)
    }

    fun toggleFloatingButton() {
        val ctx = getApplication<Application>()
        refreshEnvironmentStatus()
        if (FloatingVoiceService.isRunning.value) {
            FloatingVoiceService.stop(ctx)
        } else {
            if (!Settings.canDrawOverlays(ctx)) {
                _uiBannerMessage.value = "Grant 'Display over other apps' permission in Permissions first."
                return
            }
            if (!_permissions.value.recordAudioGranted) {
                _uiBannerMessage.value = "Grant Microphone permission in Permissions first."
                return
            }
            FloatingVoiceService.start(ctx)
        }
    }

    fun addAlias(phrase: String, actionType: ActionType, target: String) {
        val trimmed = phrase.trim()
        if (trimmed.isBlank()) return
        viewModelScope.launch {
            app.database.commandAliasDao().insert(
                CommandAliasEntity(
                    phrase = trimmed,
                    normalizedPhrase = TextNormalizer.normalize(trimmed),
                    actionType = actionType.name,
                    actionTarget = target.trim(),
                    isBuiltIn = false
                )
            )
            _uiBannerMessage.value = "Added alias \"$trimmed\""
        }
    }

    fun updateAlias(entity: CommandAliasEntity, newPhrase: String, newAction: ActionType, newTarget: String) {
        val trimmed = newPhrase.trim()
        if (trimmed.isBlank()) return
        viewModelScope.launch {
            app.database.commandAliasDao().update(
                entity.copy(
                    phrase = trimmed,
                    normalizedPhrase = TextNormalizer.normalize(trimmed),
                    actionType = newAction.name,
                    actionTarget = newTarget.trim(),
                    updatedAt = System.currentTimeMillis()
                )
            )
            _uiBannerMessage.value = "Updated alias \"$trimmed\""
        }
    }

    fun deleteAlias(id: Int) {
        viewModelScope.launch { app.database.commandAliasDao().deleteById(id) }
    }

    fun addKeyterm(term: String, category: String = "CUSTOM") {
        val sanitized = term.replace(",", " ").replace(Regex("\\s+"), " ").trim()
        if (sanitized.isBlank()) return
        val normalized = sanitized.lowercase()
        viewModelScope.launch {
            if (keyterms.value.any { it.normalizedTerm == normalized }) {
                _uiBannerMessage.value = "Keyterm \"$sanitized\" is already in your list."
                return@launch
            }
            app.database.keytermDao().insert(
                KeytermEntity(term = sanitized, normalizedTerm = normalized, category = category, enabled = true)
            )
            _uiBannerMessage.value = "Added keyterm \"$sanitized\""
        }
    }

    fun toggleKeyterm(id: Int, enabled: Boolean) {
        viewModelScope.launch { app.database.keytermDao().setEnabled(id, enabled) }
    }

    fun deleteKeyterm(id: Int) {
        viewModelScope.launch { app.database.keytermDao().deleteById(id) }
    }

    fun setKeytermBoostEnabled(enabled: Boolean) {
        viewModelScope.launch { app.settingsRepository.setKeytermBoostEnabled(enabled) }
    }

    fun setKeytermBoostStrength(strength: Float) {
        viewModelScope.launch { app.settingsRepository.setKeytermBoostStrength(strength) }
    }

    fun createAppCommands(
        appInfo: InstalledAppInfo,
        createOpen: Boolean,
        createClose: Boolean,
        customOpenPhrase: String? = null,
        customClosePhrase: String? = null,
        addToKeyterms: Boolean = true
    ) {
        if (!createOpen && !createClose) return
        viewModelScope.launch {
            val aliasDao = app.database.commandAliasDao()
            val existingAliases = aliasDao.getAll()
            val addedPhrases = mutableListOf<String>()

            suspend fun upsertAppAlias(phrase: String, action: ActionType) {
                val clean = phrase.trim()
                if (clean.isBlank()) return
                val norm = TextNormalizer.normalize(clean)
                val existing = existingAliases.firstOrNull {
                    it.normalizedPhrase == norm && it.actionType == action.name
                }
                if (existing == null) {
                    aliasDao.insert(
                        CommandAliasEntity(
                            phrase = clean,
                            normalizedPhrase = norm,
                            actionType = action.name,
                            actionTarget = appInfo.packageName,
                            isBuiltIn = false
                        )
                    )
                } else {
                    aliasDao.update(
                        existing.copy(actionTarget = appInfo.packageName, updatedAt = System.currentTimeMillis())
                    )
                }
                addedPhrases.add(clean)
            }

            if (createOpen) {
                upsertAppAlias(customOpenPhrase?.takeIf { it.isNotBlank() } ?: "Open ${appInfo.label}", ActionType.OPEN_APP)
            }
            if (createClose) {
                upsertAppAlias(customClosePhrase?.takeIf { it.isNotBlank() } ?: "Close ${appInfo.label}", ActionType.CLOSE_APP)
            }

            if (addToKeyterms) {
                val keytermDao = app.database.keytermDao()
                val existingNorms = keyterms.value.map { it.normalizedTerm }.toMutableSet()
                val candidates = buildList {
                    add(appInfo.label to "APP")
                    addedPhrases.forEach { add(it to "PHRASE") }
                }
                for ((rawTerm, cat) in candidates) {
                    val clean = rawTerm.replace(",", " ").replace(Regex("\\s+"), " ").trim()
                    val norm = clean.lowercase()
                    if (clean.isNotBlank() && existingNorms.add(norm)) {
                        keytermDao.insert(
                            KeytermEntity(term = clean, normalizedTerm = norm, category = cat, enabled = true)
                        )
                    }
                }
            }

            _uiBannerMessage.value = "Saved ${addedPhrases.joinToString(" & ")} for ${appInfo.label}"
        }
    }

    fun deleteHistoryEntry(id: Long) {
        viewModelScope.launch { app.database.commandHistoryDao().deleteById(id) }
    }

    fun clearAllHistory() {
        viewModelScope.launch { app.database.commandHistoryDao().deleteAll() }
    }

    fun updateCpuThreads(threads: Int) {
        viewModelScope.launch { app.settingsRepository.setCpuThreads(threads) }
    }

    fun updateAutoUnloadSeconds(seconds: Int) {
        viewModelScope.launch { app.settingsRepository.setAutoUnloadSeconds(seconds) }
    }

    fun updateSilenceAutoStop(enabled: Boolean) {
        viewModelScope.launch { app.settingsRepository.setSilenceAutoStop(enabled) }
    }

    fun updateSaveHistory(enabled: Boolean) {
        viewModelScope.launch { app.settingsRepository.setSaveHistoryEnabled(enabled) }
    }

    fun samplePerformanceNow() {
        viewModelScope.launch(Dispatchers.Default) { app.performanceTracker.sampleSystemMetrics() }
    }

    fun clearBanner() {
        _uiBannerMessage.value = null
    }

    private fun checkNetworkOnline(context: Context): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
        val network = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(network) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    private fun isAccessibilityServiceEnabled(context: Context): Boolean {
        if (AlawniAccessibilityService.isConnected.value) return true
        val enabledServices = Settings.Secure.getString(
            context.contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
        ) ?: return false
        return enabledServices.contains(context.packageName)
    }
}
