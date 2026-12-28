package com.nessuno6.systemintelligence.ui

import android.Manifest
import android.app.Application
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.nessuno6.systemintelligence.accounts.ConnectedAccountsManager
import com.nessuno6.systemintelligence.accounts.ConnectedAccountsSnapshot
import com.nessuno6.systemintelligence.accounts.YouTubeAuthOutcome
import com.nessuno6.systemintelligence.backup.BackupPassphraseStore
import com.nessuno6.systemintelligence.backup.CloudBackupStorageBreakdown
import com.nessuno6.systemintelligence.backup.DriveAuthOutcome
import com.nessuno6.systemintelligence.backup.EncryptedCloudBackupManager
import com.nessuno6.systemintelligence.backup.GoogleDriveAppDataClient
import com.nessuno6.systemintelligence.data.ClientAppRecord
import com.nessuno6.systemintelligence.data.IndexDatabase
import com.nessuno6.systemintelligence.data.IndexPreferences
import com.nessuno6.systemintelligence.data.IndexRunRecord
import com.nessuno6.systemintelligence.data.IndexStats
import com.nessuno6.systemintelligence.data.IndexedItem
import com.nessuno6.systemintelligence.data.IndexedType
import com.nessuno6.systemintelligence.data.PersonCluster
import com.nessuno6.systemintelligence.data.ProposalStatus
import com.nessuno6.systemintelligence.data.ProposedAction
import com.nessuno6.systemintelligence.data.ProposedActionKind
import com.nessuno6.systemintelligence.data.SearchHit
import com.nessuno6.systemintelligence.indexer.FaceIndexer
import com.nessuno6.systemintelligence.indexer.IndexEstimate
import com.nessuno6.systemintelligence.indexer.IndexEstimator
import com.nessuno6.systemintelligence.indexer.IndexingCoordinator
import com.nessuno6.systemintelligence.indexer.IndexingProgress
import com.nessuno6.systemintelligence.npu.AiCorePromptEngine
import com.nessuno6.systemintelligence.npu.AiCorePromptState
import com.nessuno6.systemintelligence.npu.AiPrivacyMode
import com.nessuno6.systemintelligence.npu.CloudGeminiBroker
import com.nessuno6.systemintelligence.npu.EmbeddingStatus
import com.nessuno6.systemintelligence.npu.EncryptedGeminiKeyStore
import com.nessuno6.systemintelligence.npu.GeminiApiKeyEntry
import com.nessuno6.systemintelligence.npu.LocalLlmManager
import com.nessuno6.systemintelligence.npu.LocalLlmSpec
import com.nessuno6.systemintelligence.npu.LocalLlmUiState
import com.nessuno6.systemintelligence.npu.ModelDownloadPlan
import com.nessuno6.systemintelligence.npu.ModelDownloadService
import com.nessuno6.systemintelligence.npu.ModelSetupEstimator
import com.nessuno6.systemintelligence.npu.NpuAccelerator
import com.nessuno6.systemintelligence.npu.NpuEmbeddingEngine
import com.nessuno6.systemintelligence.npu.NpuInfo
import com.nessuno6.systemintelligence.npu.PersonalReplyGgufEngine
import com.nessuno6.systemintelligence.npu.PersonalReplyGgufUiState
import com.nessuno6.systemintelligence.npu.QwenActionAnalyzer
import com.nessuno6.systemintelligence.npu.ThinkingLevel
import com.nessuno6.systemintelligence.provider.IndexedFilesProvider
import com.nessuno6.systemintelligence.updater.GitHubUpdater
import com.nessuno6.systemintelligence.updater.UpdateInfo
import com.nessuno6.systemintelligence.worker.NighttimeScheduler
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class PermissionSnapshot(
    val mediaImages: Boolean = false,
    val mediaLocation: Boolean = false,
    val allFiles: Boolean = false,
    val contacts: Boolean = false,
    val calendar: Boolean = false,
    val notificationListener: Boolean = false,
    val exactAlarms: Boolean = false,
)

data class MainUiState(
    val stats: IndexStats = IndexStats(),
    val npuInfo: NpuInfo = NpuAccelerator.detect(),
    val embeddingStatus: EmbeddingStatus = EmbeddingStatus(false, "Checking AICore NPU..."),
    val modelDownloadPlan: ModelDownloadPlan = ModelDownloadPlan(),
    val isDownloadingModels: Boolean = false,
    val modelDownloadProgress: Float? = null,
    val modelDownloadStatus: String = "",
    val progress: IndexingProgress = IndexingProgress(),
    val estimate: IndexEstimate = IndexEstimate(),
    val isCharging: Boolean = false,
    val isNightWindow: Boolean = false,
    val nightStartHour: Int = 22,
    val nightEndHour: Int = 7,
    val indexPhotosVideos: Boolean = true,
    val indexFilesDocs: Boolean = true,
    val indexApps: Boolean = true,
    val indexContacts: Boolean = true,
    val indexNotifications24h: Boolean = true,
    val indexCalendar: Boolean = true,
    val showSingleDayFaces: Boolean = false,
    val enableNpuEmbeddings: Boolean = true,
    val enablePhotoOcr: Boolean = true,
    val enableFaceDetection: Boolean = true,
    val lockExternalAccess: Boolean = true,
    val screenPrivacyLock: Boolean = false,
    val appLockEnabled: Boolean = false,
    val isAppUnlocked: Boolean = true,
    val permissions: PermissionSnapshot = PermissionSnapshot(),
    val people: List<PersonCluster> = emptyList(),
    val hiddenPeople: List<PersonCluster> = emptyList(),
    val faceScannedMediaCount: Int = 0,
    val totalFaceScanMediaCount: Int = 0,
    val contacts: List<IndexedItem> = emptyList(),
    val selectedPersonId: Long? = null,
    val inspectingPerson: PersonCluster? = null,
    val inspectingPersonPhotos: List<IndexedItem> = emptyList(),
    val candidatePhotosToAdd: List<IndexedItem> = emptyList(),
    val searchQuery: String = "",
    val searchTypeFilter: IndexedType? = null,
    val searchResults: List<SearchHit> = emptyList(),
    val isSearching: Boolean = false,
    val clientApps: List<ClientAppRecord> = emptyList(),
    val recentRuns: List<IndexRunRecord> = emptyList(),
    val updateInfo: UpdateInfo? = null,
    val updateCheckMessage: String = "",
    val isCheckingUpdate: Boolean = false,
    val downloadProgress: Float? = null,
    val localLlm: LocalLlmUiState = LocalLlmUiState(),
    val personalReplyGguf: PersonalReplyGgufUiState = PersonalReplyGgufUiState(),
    val aiCorePrompt: AiCorePromptState = AiCorePromptState(),
    val proposals: List<ProposedAction> = emptyList(),
    val isAnalyzingProposals: Boolean = false,
    val proposalStatusMessage: String = "",
    // Centralized Cloud AI Keys, Models & Privacy
    val geminiKeys: List<GeminiApiKeyEntry> = emptyList(),
    val geminiModel: String = CloudGeminiBroker.DEFAULT_GEMINI_MODEL,
    val thinkingLevels: Map<String, ThinkingLevel> = emptyMap(),
    val availableModels: List<String> = CloudGeminiBroker.PRESET_MODELS,
    val isLoadingModels: Boolean = false,
    val testingKeyId: String? = null,
    val cloudAiMessage: String = "",
    val aiPrivacyMode: AiPrivacyMode = AiPrivacyMode.PRIVATE_HYBRID,
    val allowCollectionItemsInCloud: Boolean = true,
    val allowCalendarInCloud: Boolean = false,
    val allowNotificationsContactsInCloud: Boolean = false,
    val allowPhotosFilesInCloud: Boolean = false,
    val redactPiiBeforeCloud: Boolean = true,
    val confirmBeforeCloudSend: Boolean = false,
    // Encrypted Google Drive Backup (WhatsApp-style appDataFolder)
    val cloudBackupEnabled: Boolean = false,
    val cloudBackupSignedIn: Boolean = false,
    val hasCloudBackupPassphrase: Boolean = false,
    val cloudBackupLastMs: Long = 0L,
    val cloudBackupSummary: String = "",
    val cloudBackupRemoteBytes: Long = 0L,
    val cloudBackupStorage: CloudBackupStorageBreakdown? = null,
    val isRunningCloudBackup: Boolean = false,
    val isRestoringCloudBackup: Boolean = false,
    val cloudBackupMessage: String = "",
    val pendingDriveConsent: PendingIntent? = null,
    // Connected Accounts (YouTube + Spotify)
    val connectedAccounts: ConnectedAccountsSnapshot = ConnectedAccountsSnapshot(),
    val connectedAccountsMessage: String = "",
    val isSyncingYouTube: Boolean = false,
    val pendingYouTubeConsent: PendingIntent? = null,
)

class SystemIntelligenceViewModel(app: Application) : AndroidViewModel(app) {

    private val ctx = app.applicationContext
    private val db = IndexDatabase.getInstance(ctx)
    private val prefs = IndexPreferences(ctx)
    private val keyStore = EncryptedGeminiKeyStore(ctx)
    private val backupPassphraseStore = BackupPassphraseStore(ctx)
    private val cloudBroker = CloudGeminiBroker(ctx)
    private val queryEngine = NpuEmbeddingEngine(ctx)

    private var pendingDriveAction: PendingDriveAction? = null

    private sealed class PendingDriveAction {
        data object SignInOnly : PendingDriveAction()
        data object BackupNow : PendingDriveAction()
        data class RestoreNow(val passphrase: String) : PendingDriveAction()
    }

    private val _state = MutableStateFlow(
        MainUiState(
            appLockEnabled = prefs.appLockEnabled,
            screenPrivacyLock = prefs.screenPrivacyLock,
            isAppUnlocked = !prefs.appLockEnabled,
        )
    )
    val state: StateFlow<MainUiState> = _state.asStateFlow()

    fun unlockApp() {
        _state.update { it.copy(isAppUnlocked = true) }
    }

    fun lockApp() {
        _state.update { it.copy(isAppUnlocked = false) }
    }

    private var searchJob: Job? = null

    init {
        viewModelScope.launch {
            IndexingCoordinator.progress.collect { prog ->
                _state.update { it.copy(progress = prog) }
                if (!prog.isRunning) {
                    refreshAll()
                }
            }
        }
        viewModelScope.launch {
            LocalLlmManager.state.collect { llm ->
                _state.update { it.copy(localLlm = llm) }
            }
        }
        viewModelScope.launch {
            PersonalReplyGgufEngine.state.collect { gguf ->
                _state.update { it.copy(personalReplyGguf = gguf) }
            }
        }
        viewModelScope.launch(Dispatchers.IO) {
            IndexDatabase.proposalsChangedVersion.collect { version ->
                if (version > 0L) {
                    val updated = db.getProposedActions(limit = 100)
                    _state.update { it.copy(proposals = updated) }
                }
            }
        }
        LocalLlmManager.refreshState(ctx)
        PersonalReplyGgufEngine.refreshState(ctx)
        refreshAll()
        probeNpuStatus()
    }

    fun refreshAll() {
        viewModelScope.launch(Dispatchers.IO) {
            val stats = db.getStats(prefs)
            val runs = db.getRecentRuns(8)
            val clients = loadClientApps()
            val people = db.getPeople(includeSingleDayUnnamed = prefs.showSingleDayFaces)
            val hiddenPeople = db.getHiddenPeople()
            val faceScanned = db.countFaceScannedMedia()
            val totalFaceMedia = db.countTotalFaceScanMedia()
            val contacts = db.getIndexedContacts(500)
            val perms = readPermissions()
            val estimate = IndexEstimator.estimate(ctx, db, prefs, _state.value.npuInfo)
            val charging = NighttimeScheduler.isCharging(ctx)
            val night = NighttimeScheduler.isCurrentlyNightWindow(prefs)
            val proposals = db.getProposedActions(limit = 100)
            val keys = keyStore.loadKeys()
            val model = prefs.geminiModel
            val models = (_state.value.availableModels + model).distinct()

            _state.update {
                it.copy(
                    stats = stats,
                    proposals = proposals,
                    geminiKeys = keys,
                    geminiModel = model,
                    availableModels = models,
                    thinkingLevels = prefs.getAllThinkingLevels(models),
                    aiPrivacyMode = prefs.aiPrivacyMode,
                    allowCollectionItemsInCloud = prefs.allowCollectionItemsInCloud,
                    allowCalendarInCloud = prefs.allowCalendarInCloud,
                    allowNotificationsContactsInCloud = prefs.allowNotificationsContactsInCloud,
                    allowPhotosFilesInCloud = prefs.allowPhotosFilesInCloud,
                    redactPiiBeforeCloud = prefs.redactPiiBeforeCloud,
                    confirmBeforeCloudSend = prefs.confirmBeforeCloudSend,
                    cloudBackupEnabled = prefs.cloudBackupEnabled,
                    cloudBackupSignedIn = prefs.cloudBackupSignedIn,
                    hasCloudBackupPassphrase = backupPassphraseStore.hasPassphrase(),
                    cloudBackupLastMs = prefs.cloudBackupLastMs,
                    cloudBackupSummary = prefs.cloudBackupSummary,
                    cloudBackupRemoteBytes = prefs.cloudBackupRemoteBytes,
                    connectedAccounts = ConnectedAccountsManager.snapshot(ctx),
                    connectedAccountsMessage = ConnectedAccountsManager.lastBanner.value.ifBlank { it.connectedAccountsMessage },
                    estimate = estimate,
                    recentRuns = runs,
                    clientApps = clients,
                    people = people,
                    hiddenPeople = hiddenPeople,
                    faceScannedMediaCount = faceScanned,
                    totalFaceScanMediaCount = totalFaceMedia,
                    contacts = contacts,
                    permissions = perms,
                    isCharging = charging,
                    isNightWindow = night,
                    nightStartHour = prefs.nightStartHour,
                    nightEndHour = prefs.nightEndHour,
                    indexPhotosVideos = prefs.indexPhotosVideos,
                    indexFilesDocs = prefs.indexFilesDocs,
                    indexApps = prefs.indexApps,
                    indexContacts = prefs.indexContacts,
                    indexNotifications24h = prefs.indexNotifications24h,
                    indexCalendar = prefs.indexCalendar,
                    showSingleDayFaces = prefs.showSingleDayFaces,
                    enableNpuEmbeddings = prefs.enableNpuEmbeddings,
                    enablePhotoOcr = prefs.enablePhotoOcr,
                    enableFaceDetection = prefs.enableFaceDetection,
                    lockExternalAccess = prefs.lockExternalAccess,
                    screenPrivacyLock = prefs.screenPrivacyLock,
                    appLockEnabled = prefs.appLockEnabled,
                )
            }
            if (_state.value.searchQuery.isBlank()) {
                val recent = db.hybridSearch("", _state.value.searchTypeFilter, limit = 30)
                _state.update { it.copy(searchResults = recent) }
            }
        }
    }

    private fun probeNpuStatus() {
        viewModelScope.launch(Dispatchers.IO) {
            val status = queryEngine.probeStatus()
            val plan = ModelSetupEstimator.inspect(ctx)
            val aiCore = AiCorePromptEngine.inspectStatus()
            _state.update {
                it.copy(
                    embeddingStatus = status,
                    modelDownloadPlan = plan,
                    aiCorePrompt = aiCore,
                )
            }
        }
    }

    fun downloadAiCorePromptModel() {
        if (_state.value.aiCorePrompt.isDownloading) return
        viewModelScope.launch(Dispatchers.IO) {
            _state.update {
                it.copy(aiCorePrompt = it.aiCorePrompt.copy(label = "Downloading…", isDownloading = true))
            }
            ModelDownloadService.postAuxProgress(ctx, "Downloading AICore model", "Starting…", null)
            try {
                AiCorePromptEngine.downloadIfNeeded { bytes ->
                    val mb = bytes / (1024 * 1024)
                    ModelDownloadService.postAuxProgress(ctx, "Downloading AICore model", "$mb MB downloaded", null)
                }
            } finally {
                ModelDownloadService.clearAuxProgress(ctx)
            }
            val refreshed = AiCorePromptEngine.inspectStatus()
            _state.update { it.copy(aiCorePrompt = refreshed) }
        }
    }

    fun downloadPendingModels() {
        if (_state.value.isDownloadingModels) return
        viewModelScope.launch(Dispatchers.IO) {
            _state.update {
                it.copy(
                    isDownloadingModels = true,
                    modelDownloadProgress = null,
                    modelDownloadStatus = "Preparing model download...",
                )
            }
            ModelDownloadService.postAuxProgress(ctx, "Downloading on-device models", "Preparing…", null)
            val arcFaceDownloaded = try {
                ModelSetupEstimator.downloadAllPending(ctx) { prog, label ->
                    ModelDownloadService.postAuxProgress(ctx, "Downloading on-device models", label, prog)
                    _state.update {
                        it.copy(modelDownloadProgress = prog, modelDownloadStatus = label)
                    }
                }
            } finally {
                ModelDownloadService.clearAuxProgress(ctx)
            }
            if (arcFaceDownloaded) {
                // Clear old 192-dim MobileFaceNet clusters so ArcFace ResNet-50 512-dim builds fresh accurate clusters
                db.resetFacesForReclustering()
            }
            val updatedPlan = ModelSetupEstimator.inspect(ctx)
            val updatedStatus = queryEngine.probeStatus()
            _state.update {
                it.copy(
                    isDownloadingModels = false,
                    modelDownloadProgress = null,
                    modelDownloadStatus = "",
                    modelDownloadPlan = updatedPlan,
                    embeddingStatus = updatedStatus,
                )
            }
        }
    }

    fun triggerManualIndex(onlySource: String? = null) {
        NighttimeScheduler.triggerManualIndexNow(ctx, onlySource)
    }

    fun stopIndexing() {
        NighttimeScheduler.stopActiveIndexing(ctx)
    }

    fun onSearchQueryChanged(query: String) {
        _state.update { it.copy(searchQuery = query, selectedPersonId = null) }
        runSearchDebounced()
    }

    fun onSearchTypeSelected(type: IndexedType?) {
        _state.update { it.copy(searchTypeFilter = type, selectedPersonId = null) }
        runSearchDebounced()
    }

    fun selectPersonForSearch(person: PersonCluster) {
        viewModelScope.launch(Dispatchers.IO) {
            val photos = db.getPhotosForPerson(person.id, limit = 80)
            _state.update {
                it.copy(
                    selectedPersonId = person.id,
                    searchQuery = if (person.isNamed) person.name else "",
                    searchTypeFilter = IndexedType.PHOTO,
                    searchResults = photos.map { item -> SearchHit(item, 1.0, "face") },
                )
            }
        }
    }

    fun openPersonGallery(person: PersonCluster) {
        viewModelScope.launch(Dispatchers.IO) {
            val linked = db.getPhotosForPerson(person.id, limit = 200)
            val linkedIds = linked.mapTo(HashSet()) { it.id }
            val recentAll = db.queryRecent(IndexedType.PHOTO, limit = 160)
                .filter { it.id !in linkedIds }
            _state.update {
                it.copy(
                    inspectingPerson = person,
                    inspectingPersonPhotos = linked,
                    candidatePhotosToAdd = recentAll,
                )
            }
        }
    }

    fun closePersonGallery() {
        _state.update {
            it.copy(
                inspectingPerson = null,
                inspectingPersonPhotos = emptyList(),
                candidatePhotosToAdd = emptyList(),
            )
        }
    }

    fun removePhotoFromPerson(itemId: String, personId: Long) {
        viewModelScope.launch(Dispatchers.IO) {
            db.unlinkPhotoFace(itemId, personId)
            val people = db.getPeople(includeSingleDayUnnamed = prefs.showSingleDayFaces)
            val updatedPerson = people.firstOrNull { it.id == personId }
            val linked = db.getPhotosForPerson(personId, limit = 200)
            val linkedIds = linked.mapTo(HashSet()) { it.id }
            val recentAll = db.queryRecent(IndexedType.PHOTO, limit = 160).filter { it.id !in linkedIds }
            _state.update {
                it.copy(
                    people = people,
                    inspectingPerson = updatedPerson,
                    inspectingPersonPhotos = linked,
                    candidatePhotosToAdd = recentAll,
                )
            }
        }
    }

    fun addPhotoToPerson(itemId: String, personId: Long) {
        viewModelScope.launch(Dispatchers.IO) {
            db.addPhotoToPerson(itemId, personId)
            val people = db.getPeople(includeSingleDayUnnamed = prefs.showSingleDayFaces)
            val updatedPerson = people.firstOrNull { it.id == personId }
            val linked = db.getPhotosForPerson(personId, limit = 200)
            val linkedIds = linked.mapTo(HashSet()) { it.id }
            val recentAll = db.queryRecent(IndexedType.PHOTO, limit = 160).filter { it.id !in linkedIds }
            _state.update {
                it.copy(
                    people = people,
                    inspectingPerson = updatedPerson,
                    inspectingPersonPhotos = linked,
                    candidatePhotosToAdd = recentAll,
                )
            }
        }
    }

    fun setPersonCoverPhoto(personId: Long, photoUri: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val arcFace = com.nessuno6.systemintelligence.npu.ArcFaceEngine(ctx)
            val fallback = com.nessuno6.systemintelligence.npu.MobileFaceNetEngine(ctx)
            try {
                FaceIndexer(ctx, db, arcFace, fallback).use { indexer ->
                    indexer.setCustomCoverFromUri(personId, photoUri)
                }
            } finally {
                arcFace.close()
                fallback.close()
            }
            val people = db.getPeople(includeSingleDayUnnamed = prefs.showSingleDayFaces)
            val updatedPerson = people.firstOrNull { it.id == personId }
            _state.update { it.copy(people = people, inspectingPerson = updatedPerson) }
        }
    }

    fun setPersonHidden(personId: Long, hidden: Boolean) {
        viewModelScope.launch(Dispatchers.IO) {
            db.setPersonHidden(personId, hidden)
            val people = db.getPeople(includeSingleDayUnnamed = prefs.showSingleDayFaces)
            val hiddenPeople = db.getHiddenPeople()
            _state.update { cur ->
                val closeInspecting = hidden && cur.inspectingPerson?.id == personId
                cur.copy(
                    people = people,
                    hiddenPeople = hiddenPeople,
                    inspectingPerson = if (closeInspecting) null else cur.inspectingPerson,
                    inspectingPersonPhotos = if (closeInspecting) emptyList() else cur.inspectingPersonPhotos,
                    candidatePhotosToAdd = if (closeInspecting) emptyList() else cur.candidatePhotosToAdd,
                )
            }
            IndexedFilesProvider.notifyPeopleChanged(ctx)
        }
    }

    fun mergePeople(sourcePersonId: Long, targetPersonId: Long) {
        if (sourcePersonId == targetPersonId) return
        viewModelScope.launch(Dispatchers.IO) {
            val survivingId = db.mergePeople(sourcePersonId, targetPersonId)
            val people = db.getPeople(includeSingleDayUnnamed = prefs.showSingleDayFaces)
            val updatedPerson = people.firstOrNull { it.id == survivingId }
            val linked = db.getPhotosForPerson(survivingId, limit = 200)
            val linkedIds = linked.mapTo(HashSet()) { it.id }
            val recentAll = db.queryRecent(IndexedType.PHOTO, limit = 160).filter { it.id !in linkedIds }
            _state.update {
                it.copy(
                    people = people,
                    inspectingPerson = updatedPerson,
                    inspectingPersonPhotos = linked,
                    candidatePhotosToAdd = recentAll,
                )
            }
            IndexedFilesProvider.notifyPeopleChanged(ctx)
            refreshAll()
        }
    }

    fun renamePerson(
        personId: Long,
        newName: String,
        contactUri: String = "",
        relationship: String? = null,
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            val survivingId = db.renamePerson(personId, newName, contactUri, relationship)
            val people = db.getPeople(includeSingleDayUnnamed = prefs.showSingleDayFaces)
            val curInspecting = _state.value.inspectingPerson
            if (curInspecting != null && (curInspecting.id == personId || curInspecting.id == survivingId)) {
                val updatedPerson = people.firstOrNull { it.id == survivingId }
                val linked = db.getPhotosForPerson(survivingId, limit = 200)
                val linkedIds = linked.mapTo(HashSet()) { it.id }
                val recentAll = db.queryRecent(IndexedType.PHOTO, limit = 160).filter { it.id !in linkedIds }
                _state.update {
                    it.copy(
                        people = people,
                        inspectingPerson = updatedPerson,
                        inspectingPersonPhotos = linked,
                        candidatePhotosToAdd = recentAll,
                    )
                }
            } else {
                _state.update { it.copy(people = people) }
            }
            IndexedFilesProvider.notifyPeopleChanged(ctx)
            refreshAll()
        }
    }

    private fun runSearchDebounced() {
        searchJob?.cancel()
        searchJob = viewModelScope.launch(Dispatchers.IO) {
            delay(180)
            val q = _state.value.searchQuery.trim()
            val filter = _state.value.searchTypeFilter
            _state.update { it.copy(isSearching = true) }

            var queryVec: FloatArray? = null
            var sig = prefs.activeModelSignature
            var dim = prefs.activeEmbeddingDim

            if (q.length >= 2 && prefs.enableNpuEmbeddings && sig.isNotEmpty() && dim > 0) {
                runCatching {
                    NpuEmbeddingEngine(ctx).use { engine ->
                        val ready = engine.acquireReady()
                        if (ready?.available == true) {
                            engine.embedQuery(q)?.let { (vec, s) ->
                                queryVec = vec
                                sig = s
                                dim = vec.size
                            }
                        }
                    }
                }
            }

            val hits = db.hybridSearch(
                query = q,
                typeFilter = filter,
                queryEmbedding = queryVec,
                modelSignature = sig,
                embeddingDim = dim,
                limit = 40,
            )
            _state.update { it.copy(searchResults = hits, isSearching = false) }
        }
    }

    fun setClientAllowed(packageName: String, allowed: Boolean) {
        viewModelScope.launch(Dispatchers.IO) {
            db.setClientAllowed(packageName, allowed)
            _state.update { it.copy(clientApps = loadClientApps()) }
        }
    }

    fun updateNightWindow(startHour: Int, endHour: Int) {
        prefs.nightStartHour = startHour
        prefs.nightEndHour = endHour
        NighttimeScheduler.scheduleNighttimeIndexing(ctx)
        refreshAll()
    }

    fun setSourceEnabled(source: String, enabled: Boolean) {
        when (source) {
            "photos" -> prefs.indexPhotosVideos = enabled
            "files" -> prefs.indexFilesDocs = enabled
            "apps" -> prefs.indexApps = enabled
            "contacts" -> prefs.indexContacts = enabled
            "notif24" -> prefs.indexNotifications24h = enabled
            "calendar" -> prefs.indexCalendar = enabled
            "single_day_faces" -> prefs.showSingleDayFaces = enabled
            "npu" -> prefs.enableNpuEmbeddings = enabled
            "ocr" -> prefs.enablePhotoOcr = enabled
            "faces" -> prefs.enableFaceDetection = enabled
            "lock_external" -> prefs.lockExternalAccess = enabled
            "screen_privacy" -> prefs.screenPrivacyLock = enabled
            "app_lock" -> prefs.appLockEnabled = enabled
        }
        refreshAll()
    }

    fun clearVectorsAndReindex() {
        viewModelScope.launch(Dispatchers.IO) {
            db.clearAllEmbeddings()
            prefs.activeModelSignature = ""
            prefs.activeEmbeddingDim = 0
            refreshAll()
            NighttimeScheduler.triggerManualIndexNow(ctx)
        }
    }

    fun resetAndReclusterFaces() {
        viewModelScope.launch(Dispatchers.IO) {
            db.resetFacesForReclustering()
            java.io.File(ctx.filesDir, "faces").listFiles()?.forEach {
                if (it.name != ".nomedia") it.delete()
            }
            refreshAll()
            NighttimeScheduler.triggerManualIndexNow(ctx)
        }
    }

    fun resetAllContactLinks() {
        viewModelScope.launch(Dispatchers.IO) {
            db.resetAllContactLinks()
            _state.update { it.copy(inspectingPerson = null, inspectingPersonPhotos = emptyList()) }
            IndexedFilesProvider.notifyPeopleChanged(ctx)
            refreshAll()
        }
    }

    fun checkForUpdates() {
        viewModelScope.launch {
            _state.update { it.copy(isCheckingUpdate = true, updateCheckMessage = "Checking GitHub Releases...") }
            val result = GitHubUpdater.checkForUpdate(ctx)
            result.onSuccess { info ->
                _state.update {
                    it.copy(
                        isCheckingUpdate = false,
                        updateInfo = info,
                        updateCheckMessage = if (info.hasUpdate) {
                            "Version ${info.latestVersion} is available!"
                        } else {
                            "Up to date (v${info.currentVersion})"
                        },
                    )
                }
            }.onFailure { err ->
                _state.update {
                    it.copy(
                        isCheckingUpdate = false,
                        updateCheckMessage = "Update check failed: ${err.message}",
                    )
                }
            }
        }
    }

    fun downloadAndInstallUpdate() {
        val url = _state.value.updateInfo?.apkDownloadUrl ?: return
        viewModelScope.launch {
            _state.update { it.copy(downloadProgress = 0f, updateCheckMessage = "Downloading APK...") }
            val result = GitHubUpdater.downloadAndInstallApk(ctx, url) { p ->
                _state.update { it.copy(downloadProgress = p) }
            }
            result.onSuccess {
                _state.update { it.copy(downloadProgress = null, updateCheckMessage = "Installer opened") }
            }.onFailure { err ->
                _state.update {
                    it.copy(
                        downloadProgress = null,
                        updateCheckMessage = "Download failed: ${err.message}",
                    )
                }
            }
        }
    }

    fun openIndexedItem(hit: SearchHit) {
        val item = hit.item
        runCatching {
            val intent = when (item.type) {
                IndexedType.APP -> ctx.packageManager.getLaunchIntentForPackage(item.path)
                IndexedType.NOTIFICATION -> ctx.packageManager.getLaunchIntentForPackage(item.path)
                else -> Intent(Intent.ACTION_VIEW).apply {
                    val uri = Uri.parse(item.uri)
                    if (item.mimeType.isNotBlank() && item.mimeType != "*/*") {
                        setDataAndType(uri, item.mimeType)
                    } else {
                        data = uri
                    }
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
            }
            intent?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (intent != null) ctx.startActivity(intent)
        }
    }

    fun openAllFilesPermissionSettings() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            runCatching {
                val intent = Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION).apply {
                    data = Uri.parse("package:${ctx.packageName}")
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                ctx.startActivity(intent)
            }
        }
    }

    fun openNotificationListenerSettings() {
        runCatching {
            val intent = Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            ctx.startActivity(intent)
        }
    }

    fun openExactAlarmPermissionSettings() {
        NighttimeScheduler.openExactAlarmSettings(ctx)
    }

    private fun readPermissions(): PermissionSnapshot {
        val img = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.READ_MEDIA_IMAGES) == PackageManager.PERMISSION_GRANTED
        } else {
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
        }
        val mediaLoc = ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACCESS_MEDIA_LOCATION) == PackageManager.PERMISSION_GRANTED
        val allFiles = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) Environment.isExternalStorageManager() else img
        val contacts = ContextCompat.checkSelfPermission(ctx, Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED
        val calendar = ContextCompat.checkSelfPermission(ctx, Manifest.permission.READ_CALENDAR) == PackageManager.PERMISSION_GRANTED
        val notif = NotificationManagerCompat.getEnabledListenerPackages(ctx).contains(ctx.packageName)
        val exactAlarms = NighttimeScheduler.canScheduleExactAlarms(ctx)
        return PermissionSnapshot(img, mediaLoc, allFiles, contacts, calendar, notif, exactAlarms)
    }

    private fun loadClientApps(): List<ClientAppRecord> {
        val pm = ctx.packageManager
        val recorded = db.getRecordedClients()
        val found = LinkedHashMap<String, ClientAppRecord>()

        // 1. Discover any installed app that declares <uses-permission android:name="...ACCESS_INDEXED_FILES" />
        val pkgs = runCatching {
            pm.getInstalledPackages(PackageManager.GET_PERMISSIONS)
        }.getOrDefault(emptyList())

        for (pi in pkgs) {
            if (pi.packageName == ctx.packageName) continue
            val req = pi.requestedPermissions ?: continue
            if (IndexedFilesProvider.PERMISSION_ACCESS_INDEXED_FILES in req) {
                val label = pi.applicationInfo?.let { pm.getApplicationLabel(it).toString() } ?: pi.packageName
                val sysGranted = pm.checkPermission(
                    IndexedFilesProvider.PERMISSION_ACCESS_INDEXED_FILES,
                    pi.packageName,
                ) == PackageManager.PERMISSION_GRANTED
                val rec = recorded[pi.packageName]
                found[pi.packageName] = ClientAppRecord(
                    packageName = pi.packageName,
                    appLabel = label,
                    allowed = rec?.first ?: false,
                    hasSystemPermission = sysGranted,
                    queryCount = rec?.second ?: 0,
                    lastQueryMs = rec?.third ?: 0L,
                )
            }
        }

        // 2. Include any package that previously queried the provider
        for ((pkg, rec) in recorded) {
            if (pkg in found) continue
            val label = runCatching {
                pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
            }.getOrDefault(pkg)
            val sysGranted = pm.checkPermission(
                IndexedFilesProvider.PERMISSION_ACCESS_INDEXED_FILES,
                pkg,
            ) == PackageManager.PERMISSION_GRANTED
            found[pkg] = ClientAppRecord(
                packageName = pkg,
                appLabel = label,
                allowed = rec.first,
                hasSystemPermission = sysGranted,
                queryCount = rec.second,
                lastQueryMs = rec.third,
            )
        }

        return found.values.sortedByDescending { it.queryCount }
    }

    fun selectLocalLlm(spec: LocalLlmSpec) {
        LocalLlmManager.selectModel(ctx, spec.id)
    }

    fun downloadLocalLlm(spec: LocalLlmSpec) {
        LocalLlmManager.startDownload(ctx, spec)
    }

    fun cancelLocalLlmDownload() {
        LocalLlmManager.cancelDownload(ctx)
    }

    fun deleteLocalLlm(spec: LocalLlmSpec) {
        viewModelScope.launch {
            LocalLlmManager.deleteModel(ctx, spec)
        }
    }

    fun setLocalLlmUseGpu(useGpu: Boolean) {
        LocalLlmManager.setUseGpu(ctx, useGpu)
    }

    fun importPersonalReplyGguf(uri: Uri) {
        viewModelScope.launch {
            PersonalReplyGgufEngine.importModelFromUri(ctx, uri)
        }
    }

    fun removePersonalReplyGguf() {
        viewModelScope.launch {
            PersonalReplyGgufEngine.removeModel(ctx)
        }
    }

    fun setPersonalReplyGgufEnabled(enabled: Boolean) {
        PersonalReplyGgufEngine.setEnabled(ctx, enabled)
    }

    fun runQwenProposalScan() {
        if (_state.value.isAnalyzingProposals) return
        viewModelScope.launch(Dispatchers.IO) {
            _state.update { it.copy(isAnalyzingProposals = true, proposalStatusMessage = "Analyzing…") }
            val result = QwenActionAnalyzer.analyzeRecentItems(
                context = ctx,
                maxItems = 12,
                mode = QwenActionAnalyzer.ExecutionMode.ON_DEMAND,
            )
            val msg = result.fold(
                onSuccess = { count -> if (count > 0) "$count new proposals" else "No new entries found" },
                onFailure = { err -> err.message ?: "Unable to analyze" },
            )
            val updated = db.getProposedActions(limit = 100)
            _state.update {
                it.copy(
                    isAnalyzingProposals = false,
                    proposals = updated,
                    proposalStatusMessage = msg,
                )
            }
        }
    }

    fun approveProposal(action: ProposedAction) {
        viewModelScope.launch(Dispatchers.IO) {
            db.updateProposalStatus(action.id, ProposalStatus.APPROVED)
            IndexedFilesProvider.notifyProposalsChanged(ctx)
            val updated = db.getProposedActions(limit = 100)
            _state.update { it.copy(proposals = updated) }
        }
        runCatching {
            when (action.kind) {
                ProposedActionKind.CALENDAR -> {
                    val intent = Intent(Intent.ACTION_INSERT).apply {
                        data = android.provider.CalendarContract.Events.CONTENT_URI
                        putExtra(android.provider.CalendarContract.Events.TITLE, action.title)
                        if (action.notes.isNotBlank()) {
                            putExtra(android.provider.CalendarContract.Events.DESCRIPTION, action.notes)
                        }
                        if (action.location.isNotBlank()) {
                            putExtra(android.provider.CalendarContract.Events.EVENT_LOCATION, action.location)
                        }
                        if (action.startEpochMs > 0L) {
                            putExtra(android.provider.CalendarContract.EXTRA_EVENT_BEGIN_TIME, action.startEpochMs)
                            if (action.endEpochMs > action.startEpochMs) {
                                putExtra(android.provider.CalendarContract.EXTRA_EVENT_END_TIME, action.endEpochMs)
                            }
                        }
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    ctx.startActivity(intent)
                }
                ProposedActionKind.REMINDER -> {
                    val text = buildString {
                        append(action.title)
                        if (action.dateTimeLabel.isNotBlank()) append(" — ").append(action.dateTimeLabel)
                        if (action.notes.isNotBlank()) append("\n").append(action.notes)
                    }
                    val samsungReminder = Intent(Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        setPackage("com.samsung.android.app.reminder")
                        putExtra(Intent.EXTRA_SUBJECT, action.title)
                        putExtra(Intent.EXTRA_TEXT, text)
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    val openedSamsung = runCatching {
                        ctx.startActivity(samsungReminder)
                        true
                    }.getOrDefault(false)
                    if (!openedSamsung) {
                        val fallback = Intent(Intent.ACTION_INSERT).apply {
                            data = android.provider.CalendarContract.Events.CONTENT_URI
                            putExtra(android.provider.CalendarContract.Events.TITLE, "Reminder: ${action.title}")
                            putExtra(android.provider.CalendarContract.Events.DESCRIPTION, text)
                            if (action.startEpochMs > 0L) {
                                putExtra(android.provider.CalendarContract.EXTRA_EVENT_BEGIN_TIME, action.startEpochMs)
                            }
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        }
                        ctx.startActivity(fallback)
                    }
                }
                ProposedActionKind.NOTES_LIST -> {
                    val leadingBullet = Regex("^[\\-*•☐☑✓✔]+\\s*|^\\[\\s*[xX]?\\s*]\\s*")
                    val rawLines = action.notes.ifBlank { action.title }
                        .lineSequence()
                        .map { it.trim().replace(leadingBullet, "").trim() }
                        .filter { it.isNotBlank() }
                        .toList()
                    val checklistBody = if (rawLines.isNotEmpty()) {
                        rawLines.joinToString("\n") { "☐ $it" }
                    } else {
                        action.title
                    }
                    val directNewNote = Intent(Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        component = ComponentName(
                            "com.samsung.android.app.notes",
                            "com.samsung.android.app.notes.nativecomposer.NativeComposerActionNewActivity",
                        )
                        putExtra(Intent.EXTRA_SUBJECT, action.title)
                        putExtra(Intent.EXTRA_TEXT, checklistBody)
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    val openedDirect = runCatching {
                        ctx.startActivity(directNewNote)
                        true
                    }.getOrDefault(false)
                    if (!openedDirect) {
                        val pkgFallback = Intent(Intent.ACTION_SEND).apply {
                            type = "text/plain"
                            setPackage("com.samsung.android.app.notes")
                            putExtra(Intent.EXTRA_SUBJECT, action.title)
                            putExtra(Intent.EXTRA_TEXT, checklistBody)
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        }
                        val openedPkg = runCatching {
                            ctx.startActivity(pkgFallback)
                            true
                        }.getOrDefault(false)
                        if (!openedPkg) {
                            val share = Intent(Intent.ACTION_SEND).apply {
                                type = "text/plain"
                                putExtra(Intent.EXTRA_SUBJECT, action.title)
                                putExtra(Intent.EXTRA_TEXT, "${action.title}\n\n$checklistBody")
                            }
                            ctx.startActivity(
                                Intent.createChooser(share, "Save list to Notes").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                            )
                        }
                    }
                }
            }
        }
    }

    fun rejectProposal(action: ProposedAction) {
        viewModelScope.launch(Dispatchers.IO) {
            db.updateProposalStatus(action.id, ProposalStatus.REJECTED)
            IndexedFilesProvider.notifyProposalsChanged(ctx)
            val updated = db.getProposedActions(limit = 100)
            _state.update { it.copy(proposals = updated) }
        }
    }

    fun deleteProposal(action: ProposedAction) {
        viewModelScope.launch(Dispatchers.IO) {
            db.deleteProposedAction(action.id)
            IndexedFilesProvider.notifyProposalsChanged(ctx)
            val updated = db.getProposedActions(limit = 100)
            _state.update { it.copy(proposals = updated) }
        }
    }

    // ─── Centralized Cloud AI Keys, Models & Privacy ─────────────────────────────

    fun addGeminiApiKey(label: String, apiKey: String) {
        val cleanKey = apiKey.trim()
        if (cleanKey.isBlank()) return
        viewModelScope.launch(Dispatchers.IO) {
            val current = keyStore.loadKeys().toMutableList()
            val entry = GeminiApiKeyEntry(
                id = "key_${java.util.UUID.randomUUID().toString().take(8)}",
                label = label.trim().ifBlank { "Gemini Key ${current.size + 1}" },
                apiKey = cleanKey,
                enabled = true,
            )
            current.add(entry)
            keyStore.saveKeys(current)
            refreshAll()
            _state.update { it.copy(cloudAiMessage = "Saved ${entry.label}") }
            testGeminiApiKey(entry.id)
            refreshAvailableModels(silent = true)
        }
    }

    fun toggleGeminiApiKey(keyId: String, enabled: Boolean) {
        viewModelScope.launch(Dispatchers.IO) {
            val updated = keyStore.loadKeys().map { if (it.id == keyId) it.copy(enabled = enabled) else it }
            keyStore.saveKeys(updated)
            refreshAll()
        }
    }

    fun deleteGeminiApiKey(keyId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val updated = keyStore.loadKeys().filterNot { it.id == keyId }
            keyStore.saveKeys(updated)
            refreshAll()
            _state.update { it.copy(cloudAiMessage = "API key removed") }
        }
    }

    fun testGeminiApiKey(keyId: String) {
        val entry = keyStore.loadKeys().firstOrNull { it.id == keyId } ?: return
        viewModelScope.launch(Dispatchers.IO) {
            _state.update { it.copy(testingKeyId = keyId, cloudAiMessage = "Checking ${entry.label}…") }
            val result = cloudBroker.testApiKey(entry.apiKey, prefs.geminiModel)
            val updated = keyStore.loadKeys().map {
                if (it.id == keyId) {
                    it.copy(
                        lastError = result.exceptionOrNull()?.message.orEmpty().take(140),
                        lastUsedMs = System.currentTimeMillis(),
                    )
                } else {
                    it
                }
            }
            keyStore.saveKeys(updated)
            refreshAll()
            val msg = result.fold(
                onSuccess = { "${entry.label} verified (${CloudGeminiBroker.displayNameFor(prefs.geminiModel)})" },
                onFailure = { "Key error: ${it.message ?: "Failed"}" },
            )
            _state.update { it.copy(testingKeyId = null, cloudAiMessage = msg) }
        }
    }

    fun setGeminiModel(model: String) {
        prefs.geminiModel = model
        _state.update { s ->
            val models = (s.availableModels + prefs.geminiModel).distinct()
            s.copy(
                geminiModel = prefs.geminiModel,
                availableModels = models,
                thinkingLevels = prefs.getAllThinkingLevels(models),
            )
        }
    }

    fun setThinkingLevel(modelId: String, level: ThinkingLevel) {
        prefs.setThinkingLevel(modelId, level)
        _state.update { s -> s.copy(thinkingLevels = s.thinkingLevels + (modelId to level)) }
    }

    fun refreshAvailableModels(silent: Boolean = false) {
        viewModelScope.launch(Dispatchers.IO) {
            _state.update { it.copy(isLoadingModels = true) }
            cloudBroker.fetchAvailableModels().fold(
                onSuccess = { fetched ->
                    val merged = (CloudGeminiBroker.PRESET_MODELS + fetched).distinct()
                    _state.update {
                        it.copy(
                            availableModels = merged,
                            thinkingLevels = prefs.getAllThinkingLevels(merged),
                            isLoadingModels = false,
                            cloudAiMessage = if (!silent) "${fetched.size} models loaded" else it.cloudAiMessage,
                        )
                    }
                },
                onFailure = { err ->
                    _state.update {
                        it.copy(
                            isLoadingModels = false,
                            cloudAiMessage = if (!silent) (err.message ?: "Failed to load models") else it.cloudAiMessage,
                        )
                    }
                },
            )
        }
    }

    fun setAiPrivacyMode(mode: AiPrivacyMode) {
        prefs.aiPrivacyMode = mode
        _state.update { it.copy(aiPrivacyMode = mode) }
    }

    fun setAiPrivacyFlag(flag: String, enabled: Boolean) {
        when (flag) {
            "collection" -> prefs.allowCollectionItemsInCloud = enabled
            "calendar" -> prefs.allowCalendarInCloud = enabled
            "notif_contacts" -> prefs.allowNotificationsContactsInCloud = enabled
            "photos_files" -> prefs.allowPhotosFilesInCloud = enabled
            "redact_pii" -> prefs.redactPiiBeforeCloud = enabled
            "confirm_send" -> prefs.confirmBeforeCloudSend = enabled
        }
        _state.update {
            it.copy(
                allowCollectionItemsInCloud = prefs.allowCollectionItemsInCloud,
                allowCalendarInCloud = prefs.allowCalendarInCloud,
                allowNotificationsContactsInCloud = prefs.allowNotificationsContactsInCloud,
                allowPhotosFilesInCloud = prefs.allowPhotosFilesInCloud,
                redactPiiBeforeCloud = prefs.redactPiiBeforeCloud,
                confirmBeforeCloudSend = prefs.confirmBeforeCloudSend,
            )
        }
    }

    // ─── Encrypted Google Drive Backup (WhatsApp-style appDataFolder) ───────────

    fun consumePendingDriveConsent() {
        _state.update { it.copy(pendingDriveConsent = null) }
    }

    fun refreshCloudBackupStorageInfo() {
        viewModelScope.launch {
            val local = EncryptedCloudBackupManager.inspectLocalStorageBreakdown(ctx)
            _state.update { it.copy(cloudBackupStorage = local) }
            if (prefs.cloudBackupSignedIn) {
                val auth = GoogleDriveAppDataClient.authorize(ctx)
                if (auth is DriveAuthOutcome.Authorized) {
                    val remote = GoogleDriveAppDataClient.findLatestBackup(auth.accessToken).getOrNull()
                    if (remote != null) {
                        prefs.cloudBackupRemoteFileId = remote.fileId
                        if (remote.sizeBytes > 0L) prefs.cloudBackupRemoteBytes = remote.sizeBytes
                        _state.update { it.copy(cloudBackupRemoteBytes = remote.sizeBytes) }
                    }
                }
            }
        }
    }

    fun signInGoogleDriveBackup() {
        authorizeAndRun(PendingDriveAction.SignInOnly)
    }

    fun disconnectGoogleDriveBackup() {
        prefs.cloudBackupSignedIn = false
        prefs.cloudBackupEnabled = false
        prefs.cloudBackupRemoteFileId = ""
        EncryptedCloudBackupManager.scheduleNightlyBackup(ctx, false)
        _state.update {
            it.copy(
                cloudBackupSignedIn = false,
                cloudBackupEnabled = false,
                cloudBackupMessage = "Disconnected from Google Drive",
            )
        }
    }

    fun setCloudBackupEnabled(enabled: Boolean) {
        if (enabled && !prefs.cloudBackupSignedIn) {
            _state.update { it.copy(cloudBackupMessage = "Sign in with Google first") }
            return
        }
        if (enabled && !backupPassphraseStore.hasPassphrase()) {
            _state.update { it.copy(cloudBackupMessage = "Set an encryption passphrase first") }
            return
        }
        prefs.cloudBackupEnabled = enabled
        EncryptedCloudBackupManager.scheduleNightlyBackup(ctx, enabled)
        _state.update {
            it.copy(
                cloudBackupEnabled = enabled,
                cloudBackupMessage = if (enabled) "Auto nightly encrypted backup enabled" else "Auto backup paused",
            )
        }
    }

    fun saveCloudBackupPassphrase(passphrase: String) {
        val clean = passphrase.trim()
        if (clean.length < 6) {
            _state.update { it.copy(cloudBackupMessage = "Passphrase must be at least 6 characters") }
            return
        }
        backupPassphraseStore.savePassphrase(clean)
        _state.update {
            it.copy(
                hasCloudBackupPassphrase = true,
                cloudBackupMessage = "Encryption passphrase saved in Android Keystore",
            )
        }
    }

    fun triggerCloudBackupNow() {
        if (_state.value.isRunningCloudBackup) return
        if (!backupPassphraseStore.hasPassphrase()) {
            _state.update { it.copy(cloudBackupMessage = "Set an encryption passphrase first") }
            return
        }
        authorizeAndRun(PendingDriveAction.BackupNow)
    }

    fun triggerCloudRestore(passphrase: String) {
        if (_state.value.isRestoringCloudBackup) return
        val clean = passphrase.trim()
        if (clean.length < 6) {
            _state.update { it.copy(cloudBackupMessage = "Enter your backup passphrase") }
            return
        }
        authorizeAndRun(PendingDriveAction.RestoreNow(clean))
    }

    fun onGoogleDriveConsentResult(data: Intent?) {
        val action = pendingDriveAction
        pendingDriveAction = null
        GoogleDriveAppDataClient.parseConsentResult(ctx, data).fold(
            onSuccess = { token ->
                _state.update { it.copy(cloudBackupSignedIn = true) }
                executeDriveActionWithToken(token, action ?: PendingDriveAction.SignInOnly)
            },
            onFailure = { err ->
                _state.update {
                    it.copy(cloudBackupMessage = "Error: ${err.message ?: "Google Sign-In cancelled"}")
                }
            },
        )
    }

    private fun authorizeAndRun(action: PendingDriveAction) {
        viewModelScope.launch {
            _state.update { it.copy(cloudBackupMessage = "Connecting to Google Drive…") }
            when (val auth = GoogleDriveAppDataClient.authorize(ctx)) {
                is DriveAuthOutcome.Authorized -> {
                    _state.update { it.copy(cloudBackupSignedIn = true) }
                    executeDriveActionWithToken(auth.accessToken, action)
                }
                is DriveAuthOutcome.NeedsConsent -> {
                    pendingDriveAction = action
                    _state.update { it.copy(pendingDriveConsent = auth.pendingIntent) }
                }
                is DriveAuthOutcome.Error -> {
                    _state.update { it.copy(cloudBackupMessage = "Error: ${auth.message}") }
                }
            }
        }
    }

    private fun executeDriveActionWithToken(token: String, action: PendingDriveAction) {
        viewModelScope.launch {
            when (action) {
                is PendingDriveAction.SignInOnly -> {
                    val existing = GoogleDriveAppDataClient.findLatestBackup(token).getOrNull()
                    val msg = if (existing != null) {
                        "Connected · existing encrypted backup found in Google Drive"
                    } else {
                        "Connected to Google Drive appData backup folder"
                    }
                    _state.update { it.copy(cloudBackupSignedIn = true, cloudBackupMessage = msg) }
                }
                is PendingDriveAction.BackupNow -> {
                    val pass = backupPassphraseStore.loadPassphrase()
                    if (pass.isNullOrBlank()) {
                        _state.update { it.copy(cloudBackupMessage = "Set an encryption passphrase first") }
                        return@launch
                    }
                    _state.update { it.copy(isRunningCloudBackup = true, cloudBackupMessage = "Encrypting & uploading…") }
                    try {
                        EncryptedCloudBackupManager.runFullBackup(ctx, token, pass).fold(
                            onSuccess = { res ->
                                if (!prefs.cloudBackupEnabled) {
                                    prefs.cloudBackupEnabled = true
                                    EncryptedCloudBackupManager.scheduleNightlyBackup(ctx, true)
                                }
                                _state.update {
                                    it.copy(
                                        cloudBackupEnabled = prefs.cloudBackupEnabled,
                                        cloudBackupSignedIn = true,
                                        cloudBackupLastMs = res.createdAtMs,
                                        cloudBackupSummary = prefs.cloudBackupSummary,
                                        cloudBackupRemoteBytes = res.encryptedBytes,
                                        cloudBackupMessage = "Backed up ${res.indexedItemsCount} indexed items, ${res.peopleCount} people & ${res.myCollectionItemsCount} collection items (${EncryptedCloudBackupManager.formatBytes(res.encryptedBytes)})",
                                    )
                                }
                                refreshCloudBackupStorageInfo()
                            },
                            onFailure = { err ->
                                _state.update { it.copy(cloudBackupMessage = "Error: ${err.message ?: "Backup failed"}") }
                            },
                        )
                    } finally {
                        _state.update { it.copy(isRunningCloudBackup = false) }
                    }
                }
                is PendingDriveAction.RestoreNow -> {
                    _state.update { it.copy(isRestoringCloudBackup = true, cloudBackupMessage = "Downloading & decrypting…") }
                    try {
                        EncryptedCloudBackupManager.runFullRestore(ctx, token, action.passphrase).fold(
                            onSuccess = { res ->
                                refreshAll()
                                _state.update {
                                    it.copy(
                                        cloudBackupMessage = "Restored index DB, ${res.restoredFaces} avatars, ${res.restoredKeys} keys & ${res.restoredMyCollectionItems} collection items",
                                    )
                                }
                            },
                            onFailure = { err ->
                                _state.update { it.copy(cloudBackupMessage = "Error: ${err.message ?: "Restore failed"}") }
                            },
                        )
                    } finally {
                        _state.update { it.copy(isRestoringCloudBackup = false) }
                    }
                }
            }
        }
    }

    // ── Connected Accounts (YouTube & Spotify) ───────────────────────

    fun consumePendingYouTubeConsent() {
        _state.update { it.copy(pendingYouTubeConsent = null) }
    }

    fun signInYouTubeAccount() {
        viewModelScope.launch {
            _state.update { it.copy(isSyncingYouTube = true, connectedAccountsMessage = "Connecting to YouTube…") }
            when (val auth = ConnectedAccountsManager.authorizeYouTubeGoogle(ctx)) {
                is YouTubeAuthOutcome.Authorized -> {
                    syncYouTubeWithToken(auth.accessToken)
                }
                is YouTubeAuthOutcome.NeedsConsent -> {
                    _state.update {
                        it.copy(
                            isSyncingYouTube = false,
                            pendingYouTubeConsent = auth.pendingIntent,
                        )
                    }
                }
                is YouTubeAuthOutcome.Error -> {
                    _state.update {
                        it.copy(
                            isSyncingYouTube = false,
                            connectedAccountsMessage = "Error: ${auth.message}",
                        )
                    }
                }
            }
        }
    }

    fun onYouTubeConsentResult(data: Intent?) {
        ConnectedAccountsManager.parseYouTubeConsentResult(ctx, data).fold(
            onSuccess = { token ->
                viewModelScope.launch { syncYouTubeWithToken(token) }
            },
            onFailure = { err ->
                _state.update {
                    it.copy(
                        isSyncingYouTube = false,
                        connectedAccountsMessage = "Error: ${err.message ?: "YouTube sign-in cancelled"}",
                    )
                }
            },
        )
    }

    private suspend fun syncYouTubeWithToken(token: String) {
        _state.update { it.copy(isSyncingYouTube = true, connectedAccountsMessage = "Syncing YouTube subscriptions…") }
        ConnectedAccountsManager.syncYouTubeSubscriptionsWithToken(ctx, token).fold(
            onSuccess = { (title, count) ->
                val msg = "Connected to YouTube${if (title.isNotBlank()) " ($title)" else ""} · synced $count subscriptions"
                ConnectedAccountsManager.setBanner(msg)
                _state.update {
                    it.copy(
                        isSyncingYouTube = false,
                        connectedAccounts = ConnectedAccountsManager.snapshot(ctx),
                        connectedAccountsMessage = msg,
                    )
                }
            },
            onFailure = { err ->
                val msg = "Error: ${err.message ?: "YouTube sync failed"}"
                _state.update {
                    it.copy(
                        isSyncingYouTube = false,
                        connectedAccountsMessage = msg,
                    )
                }
            },
        )
    }

    fun disconnectYouTubeAccount() {
        ConnectedAccountsManager.disconnectYouTube(ctx)
        ConnectedAccountsManager.setBanner("")
        _state.update {
            it.copy(
                connectedAccounts = ConnectedAccountsManager.snapshot(ctx),
                connectedAccountsMessage = "Disconnected YouTube account",
            )
        }
    }

    fun addYouTubeChannel(rawInput: String) {
        viewModelScope.launch {
            _state.update { it.copy(isSyncingYouTube = true, connectedAccountsMessage = "Finding channel…") }
            ConnectedAccountsManager.resolveAndAddYouTubeChannel(ctx, rawInput).fold(
                onSuccess = { ch ->
                    _state.update {
                        it.copy(
                            isSyncingYouTube = false,
                            connectedAccounts = ConnectedAccountsManager.snapshot(ctx),
                            connectedAccountsMessage = "Following ${ch.title}",
                        )
                    }
                },
                onFailure = { err ->
                    _state.update {
                        it.copy(
                            isSyncingYouTube = false,
                            connectedAccountsMessage = "Error: ${err.message ?: "Channel not found"}",
                        )
                    }
                },
            )
        }
    }

    fun removeYouTubeChannel(channelId: String) {
        ConnectedAccountsManager.removeYouTubeChannel(ctx, channelId)
        _state.update { it.copy(connectedAccounts = ConnectedAccountsManager.snapshot(ctx)) }
    }

    fun setSpotifyClientId(clientId: String) {
        ConnectedAccountsManager.setSpotifyClientId(ctx, clientId)
        _state.update { it.copy(connectedAccounts = ConnectedAccountsManager.snapshot(ctx)) }
    }

    fun signInSpotifyAccount(activityContext: android.content.Context, clientId: String) {
        ConnectedAccountsManager.startSpotifyOAuth(activityContext, clientId).onFailure { err ->
            _state.update { it.copy(connectedAccountsMessage = "Error: ${err.message ?: "Unable to start Spotify login"}") }
        }
    }

    fun disconnectSpotifyAccount() {
        ConnectedAccountsManager.disconnectSpotify(ctx)
        ConnectedAccountsManager.setBanner("")
        _state.update {
            it.copy(
                connectedAccounts = ConnectedAccountsManager.snapshot(ctx),
                connectedAccountsMessage = "Disconnected Spotify account",
            )
        }
    }

    fun addSpotifyArtist(artist: String) {
        ConnectedAccountsManager.addSpotifyArtist(ctx, artist)
        _state.update { it.copy(connectedAccounts = ConnectedAccountsManager.snapshot(ctx)) }
    }

    fun removeSpotifyArtist(artist: String) {
        ConnectedAccountsManager.removeSpotifyArtist(ctx, artist)
        _state.update { it.copy(connectedAccounts = ConnectedAccountsManager.snapshot(ctx)) }
    }

    fun addSpotifyPlaylist(url: String) {
        ConnectedAccountsManager.addSpotifyPlaylist(ctx, url)
        _state.update { it.copy(connectedAccounts = ConnectedAccountsManager.snapshot(ctx)) }
    }

    fun removeSpotifyPlaylist(url: String) {
        ConnectedAccountsManager.removeSpotifyPlaylist(ctx, url)
        _state.update { it.copy(connectedAccounts = ConnectedAccountsManager.snapshot(ctx)) }
    }

    override fun onCleared() {
        super.onCleared()
        queryEngine.close()
        AiCorePromptEngine.close()
    }
}
