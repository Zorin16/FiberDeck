package app.fiberdeck.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.fiberdeck.BuildConfig
import app.fiberdeck.data.ActionLogEntry
import app.fiberdeck.data.ActionLogLogic
import app.fiberdeck.data.ActionLogStore
import app.fiberdeck.data.DashboardPresence
import app.fiberdeck.data.TrafficPresence
import app.fiberdeck.data.WifiPresence
import app.fiberdeck.data.AppLock
import app.fiberdeck.data.LogFeature
import app.fiberdeck.data.LiveRates
import app.fiberdeck.data.LiveStatsLogic
import app.fiberdeck.data.LogUploader
import app.fiberdeck.data.AppSchedule
import app.fiberdeck.data.CredentialStore
import app.fiberdeck.data.OtaCheckResult
import app.fiberdeck.data.OtaUpdater
import app.fiberdeck.data.PingEngine
import app.fiberdeck.data.PingLogic
import app.fiberdeck.data.PingMethod
import app.fiberdeck.data.PingSample
import app.fiberdeck.data.ScheduleConfig
import app.fiberdeck.data.ScheduleStore
import app.fiberdeck.data.SettingsStore
import app.fiberdeck.data.SpeedProgress
import app.fiberdeck.data.SpeedResult
import app.fiberdeck.data.SpeedTestEngine
import app.fiberdeck.data.ThemeMode
import app.fiberdeck.data.UsageSample
import app.fiberdeck.data.UsageStore
import app.fiberdeck.data.WifiScan
import app.fiberdeck.data.WidgetSnapshot
import app.fiberdeck.data.WidgetSnapshotStore
import app.fiberdeck.data.DeviceHistoryEntry
import app.fiberdeck.data.DeviceProfile
import app.fiberdeck.data.DeviceStore
import app.fiberdeck.data.Gateway
import app.fiberdeck.data.HistoryEvent
import app.fiberdeck.data.NewDeviceAlerts
import app.fiberdeck.data.RouterProfile
import app.fiberdeck.data.WakeOnLan
import app.fiberdeck.router.CheckedPage
import app.fiberdeck.router.ConnectedDevice
import app.fiberdeck.router.CounterProbeResult
import app.fiberdeck.router.DeviceControlState
import app.fiberdeck.router.DhcpReservation
import app.fiberdeck.router.PageResult
import app.fiberdeck.router.PanelWrite
import app.fiberdeck.router.RouterClient
import app.fiberdeck.router.RouterException
import app.fiberdeck.router.RebootResult
import app.fiberdeck.router.RouterActionsState
import app.fiberdeck.router.RouterSnapshot
import app.fiberdeck.router.SsidChanges
import app.fiberdeck.router.TrafficCounter
import app.fiberdeck.router.TrafficCounters
import app.fiberdeck.router.probeTrafficCounters
import app.fiberdeck.router.readTrafficCounters
import app.fiberdeck.router.WifiLoadState
import app.fiberdeck.router.WriteResult
import app.fiberdeck.router.applySsidChanges
import app.fiberdeck.router.changeLoginPassword
import app.fiberdeck.router.loadRouterActionsState
import app.fiberdeck.router.loadWifiState
import app.fiberdeck.router.rebootRouter
import app.fiberdeck.router.setParentalTemplateEnabled
import app.fiberdeck.router.setRadioEnabled
import app.fiberdeck.router.setWifiAdvanced
import app.fiberdeck.router.setWifiChannel
import app.fiberdeck.router.addDhcpReservation
import app.fiberdeck.router.deleteDhcpReservation
import app.fiberdeck.router.editDhcpReservation
import app.fiberdeck.router.loadDeviceControlState
import app.fiberdeck.router.setInternetBlocked
import app.fiberdeck.router.setMacBlocked
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

enum class MainTab { DASHBOARD, DEVICES, WIFI, TRAFFIC, ROUTER }

/** Tile/widget deep link (Batch 4). */
data class NavRequest(val tab: String?, val rebootConfirm: Boolean)

enum class TrafficStatus {
    IDLE, PROBING, LIVE, UNAVAILABLE, SESSION_EXPIRED, UNREACHABLE, ERROR,
}

data class RatePoint(val atMillis: Long, val downBps: Double, val upBps: Double)

data class TrafficUiState(
    val status: TrafficStatus = TrafficStatus.IDLE,
    val counters: List<TrafficCounter> = emptyList(),
    val checkedPages: List<CheckedPage> = emptyList(),
    val selectedCounterId: String? = null,
    val downBps: Double? = null,
    val upBps: Double? = null,
    /** Live rates incl. packet rates for the dashboard (v1.8.0). */
    val liveRates: LiveRates? = null,
    val rateHistory: List<RatePoint> = emptyList(),
    val message: String? = null,
    val lastReadAtMillis: Long? = null,
    val polling: Boolean = false,
) {
    val selected: TrafficCounter?
        get() = counters.firstOrNull { it.id == selectedCounterId }
            ?: counters.firstOrNull()
}

data class SpeedUiState(
    val running: Boolean = false,
    val progress: SpeedProgress? = null,
    val result: SpeedResult? = null,
    val error: String? = null,
)

/**
 * Live dashboard ping/loss (v1.8.0): real probes to the internet and
 * the gateway, rolling window. Loss is measured (sent vs replies),
 * never read from the router.
 */
data class DashboardLiveUiState(
    val running: Boolean = false,
    val internetMethod: PingMethod? = null,
    val gatewayMethod: PingMethod? = null,
    val internetSamples: List<PingSample> = emptyList(),
    val gatewaySamples: List<PingSample> = emptyList(),
    val lastProbeAtMillis: Long? = null,
)

data class PingUiState(
    val running: Boolean = false,
    val host: String = "",
    val method: PingMethod? = null,
    val samples: List<PingSample> = emptyList(),
    val error: String? = null,
)

data class OtaUiState(
    val checking: Boolean = false,
    val result: OtaCheckResult? = null,
    val downloading: Boolean = false,
    val downloadProgress: Float? = null,
    val downloadedVersion: String? = null,
    val message: String? = null,
)

enum class RebootPhase { IDLE, WAITING, BACK, TIMEOUT }

enum class ActionMessageKind { CONFIRMED, UNCONFIRMED, UNAVAILABLE, FAILED, INFO }

data class ActionMessage(
    val id: Long,
    val kind: ActionMessageKind,
    val text: String,
)

data class UiState(
    val screen: Screen = Screen.LOGIN,
    val tab: MainTab = MainTab.DASHBOARD,
    val connecting: Boolean = false,
    val refreshing: Boolean = false,
    val snapshot: RouterSnapshot? = null,
    val error: String? = null,
    val loginDiagnostics: String? = null,
    val fullDiagnostics: String? = null,
    val actionLog: List<ActionLogEntry> = emptyList(),
    val autoSendLogs: Boolean = true,
    val lastLogSentMillis: Long = 0L,
    val host: String = Gateway.DEFAULT_HOST,
    val username: String = "telecomadmin",
    val hasSavedProfile: Boolean = false,
    val onWifi: Boolean = true,
    val detectedGateway: String? = null,
    // Batch 2: device detail + local enrichment/history + control state.
    val selectedMac: String? = null,
    val selectedDevice: ConnectedDevice? = null,
    val profiles: Map<String, DeviceProfile> = emptyMap(),
    val history: Map<String, DeviceHistoryEntry> = emptyMap(),
    val historyEvents: List<HistoryEvent> = emptyList(),
    val controlState: DeviceControlState? = null,
    val controlLoading: Boolean = false,
    val busyAction: String? = null,
    val actionMessage: ActionMessage? = null,
    val newDeviceMacs: List<String> = emptyList(),
    val alertsEnabled: Boolean = false,
    val alertIntervalMinutes: Int = 30,
    val notificationsAllowed: Boolean = false,
    // Batch 3: Wi-Fi control, router actions, scan, schedule.
    val wifiState: WifiLoadState? = null,
    val wifiLoading: Boolean = false,
    val routerActions: RouterActionsState? = null,
    val routerActionsLoading: Boolean = false,
    val scanOutcome: WifiScan.ScanOutcome? = null,
    val scanning: Boolean = false,
    val rebootPhase: RebootPhase = RebootPhase.IDLE,
    val rebootElapsedSeconds: Int = 0,
    val loginPasswordUnverified: Boolean = false,
    val scheduleConfig: ScheduleConfig = ScheduleConfig(),
    // Batch 4: traffic, speed/ping, settings, OTA, app lock.
    val traffic: TrafficUiState = TrafficUiState(),
    val dashboardLive: DashboardLiveUiState = DashboardLiveUiState(),
    val usageSamples: List<UsageSample> = emptyList(),
    val speed: SpeedUiState = SpeedUiState(),
    val ping: PingUiState = PingUiState(),
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    val appLockEnabled: Boolean = false,
    val locked: Boolean = false,
    val settingsOpen: Boolean = false,
    val rebootConfirmRequested: Boolean = false,
    val ota: OtaUiState = OtaUiState(),
    val updateBannerDismissed: Boolean = false,
) {
    enum class Screen { LOGIN, MAIN }
}

class FiberViewModel(app: Application) : AndroidViewModel(app) {

    private val store = CredentialStore(app)
    private val deviceStore = DeviceStore(app)
    private val scheduleStore = ScheduleStore(app)
    private val settingsStore = SettingsStore(app)
    private val usageStore = UsageStore(app)
    private val widgetStore = WidgetSnapshotStore(app)
    private val otaUpdater = OtaUpdater(app)
    private val actionLogStore = ActionLogStore(app)
    private val speedEngine = SpeedTestEngine()
    private val pingEngine = PingEngine()
    private var rebootJob: kotlinx.coroutines.Job? = null
    private var trafficJob: kotlinx.coroutines.Job? = null
    private var speedJob: kotlinx.coroutines.Job? = null
    private var pingJob: kotlinx.coroutines.Job? = null
    private var dashboardLiveJob: kotlinx.coroutines.Job? = null
    private var dashboardLiveLogged = false
    private var dashboardLiveStartedAtMillis = 0L
    private var dashboardLiveStopSummaryPending = false
    /** Last discovery probe that found no counters (re-probe guard). */
    private var lastEmptyProbeAtMillis = 0L
    private var logUploadJob: kotlinx.coroutines.Job? = null
    /** Pages known to carry counters; null = not probed, empty = none. */
    private var counterPages: List<String>? = null
    private var previousCounters: Map<String, TrafficCounter> = emptyMap()
    private var previousReadAtMillis: Long? = null
    private var downloadedApk: java.io.File? = null
    private var backgroundedAtMillis: Long? = null
    private var trafficResumePending: Boolean = false
    private var client: RouterClient? = null
    private var lastFailedDiagnostics: String? = null
    private var activeProfile: RouterProfile? = null
    private var messageCounter = 0L

    private val _state = MutableStateFlow(UiState())
    val state: StateFlow<UiState> = _state

    init {
        val network = Gateway.detect(app)
        val saved = store.lastProfile()
        _state.update {
            it.copy(
                host = saved?.host ?: network.gatewayIp ?: Gateway.DEFAULT_HOST,
                username = saved?.username ?: "telecomadmin",
                hasSavedProfile = saved != null,
                onWifi = network.onWifi,
                detectedGateway = network.gatewayIp,
                profiles = deviceStore.profiles(),
                history = deviceStore.history(),
                historyEvents = deviceStore.events(),
                alertsEnabled = deviceStore.alertsEnabled,
                alertIntervalMinutes = deviceStore.alertIntervalMinutes,
                notificationsAllowed = NewDeviceAlerts.notificationsAllowed(app),
                scheduleConfig = scheduleStore.config,
                themeMode = settingsStore.themeMode,
                appLockEnabled = settingsStore.appLockEnabled,
                // Cold start with app lock on starts locked.
                locked = settingsStore.appLockEnabled,
                usageSamples = usageStore.samples(),
                actionLog = actionLogStore.entries(),
                autoSendLogs = settingsStore.autoSendLogs,
                lastLogSentMillis = settingsStore.lastLogSentMillis,
            )
        }
        // Keep the opt-in jobs in sync with their stored settings.
        if (deviceStore.alertsEnabled) NewDeviceAlerts.schedule(app)
        if (scheduleStore.config.enabled) AppSchedule.schedule(app)
        // One automatic attempt with the saved profile; on failure we land
        // on the login screen and never retry credentials on our own
        // (the panel locks logins after repeated failures).
        if (saved != null) connect(saved, remember = true, automatic = true)
        // Automatic OTA check, throttled to once a day. Failure is
        // recorded for Settings but never shown as "up to date".
        val lastCheck = settingsStore.lastOtaCheckMillis
        if (System.currentTimeMillis() - lastCheck > 24 * 60 * 60 * 1000L) {
            checkForUpdates(manual = false)
        }
    }

    fun selectTab(tab: MainTab) = _state.update { it.copy(tab = tab) }

    fun clearError() = _state.update { it.copy(error = null, loginDiagnostics = null) }

    fun connect(host: String, username: String, password: String, remember: Boolean) {
        val profile = RouterProfile(
            id = activeProfile?.id ?: store.lastProfile()?.id ?: UUID.randomUUID().toString(),
            name = host,
            host = host.trim(),
            username = username.trim(),
            password = password,
        )
        connect(profile, remember = remember, automatic = false)
    }

    private fun connect(profile: RouterProfile, remember: Boolean, automatic: Boolean) {
        if (_state.value.connecting) return
        _state.update { it.copy(connecting = true, error = null, loginDiagnostics = null) }
        viewModelScope.launch {
            val newClient = RouterClient(
                profile.host, profile.username, profile.password,
                cachedPages = store.identifiedPages(profile.id),
                onPagesIdentified = { pages ->
                    store.saveIdentifiedPages(profile.id, pages)
                },
            )
            try {
                val snapshot = newClient.snapshot()
                client?.close()
                client = newClient
                activeProfile = profile
                if (remember) store.save(profile)
                val newMacs = recordHistory(snapshot)
                _state.update {
                    it.copy(
                        connecting = false,
                        fullDiagnostics = currentReport(),
                        screen = UiState.Screen.MAIN,
                        snapshot = snapshot,
                        host = profile.host,
                        username = profile.username,
                        hasSavedProfile = remember || it.hasSavedProfile,
                        error = null,
                        newDeviceMacs = newMacs,
                        wifiState = null,
                        routerActions = null,
                        scanOutcome = null,
                        rebootPhase = RebootPhase.IDLE,
                        loginPasswordUnverified = false,
                    )
                }
                logAction(
                    LogFeature.LOGIN, true, "connect",
                    "login + dashboard snapshot ok",
                )
                logDashboard(snapshot, "load")
                saveWidgetSnapshot(snapshot)
                recordCountersOnce()
                loadControlState(light = true)
            } catch (e: RouterException) {
                logAction(
                    LogFeature.LOGIN, false, "connect",
                    friendlyError(e, automatic),
                )
                lastFailedDiagnostics = newClient.fullDiagnostics()
                newClient.close()
                _state.update {
                    it.copy(
                        connecting = false,
                        screen = UiState.Screen.LOGIN,
                        error = friendlyError(e, automatic),
                        loginDiagnostics = e.diagnostics,
                    )
                }
            } catch (e: Exception) {
                newClient.close()
                _state.update {
                    it.copy(
                        connecting = false,
                        screen = UiState.Screen.LOGIN,
                        error = "Unexpected error: ${e.message ?: e.javaClass.simpleName}",
                    )
                }
            }
        }
    }

    fun refresh() {
        val current = client ?: return
        if (_state.value.refreshing || _state.value.connecting) return
        _state.update { it.copy(refreshing = true) }
        viewModelScope.launch {
            try {
                val snapshot = current.snapshot()
                val newMacs = recordHistory(snapshot)
                _state.update { state ->
                    state.copy(
                        fullDiagnostics = currentReport(),
                        refreshing = false,
                        snapshot = snapshot,
                        error = null,
                        newDeviceMacs = (state.newDeviceMacs + newMacs).distinct(),
                        selectedDevice = state.selectedMac?.let { mac ->
                            (snapshot.devices as? PageResult.Ok)?.value
                                ?.firstOrNull { PanelWrite.macEquals(it.macAddress, mac) }
                                ?: state.selectedDevice
                        } ?: state.selectedDevice,
                    )
                }
                logDashboard(snapshot, "refresh")
                saveWidgetSnapshot(snapshot)
                recordCountersOnce()
                loadControlState(light = true)
            } catch (e: RouterException) {
                logAction(
                    LogFeature.DASHBOARD, false, "refresh",
                    friendlyError(e, automatic = false),
                )
                _state.update {
                    it.copy(
                        refreshing = false,
                        error = friendlyError(e, automatic = false),
                        screen = if (e is RouterException.BadCredentials ||
                            e is RouterException.LockedOut
                        ) {
                            UiState.Screen.LOGIN
                        } else {
                            it.screen
                        },
                    )
                }
            } catch (e: Exception) {
                _state.update {
                    it.copy(
                        refreshing = false,
                        error = "Unexpected error: ${e.message ?: e.javaClass.simpleName}",
                    )
                }
            }
        }
    }

    /** Local disconnect: closes our session; saved profile stays. */
    fun disconnect() {
        rebootJob?.cancel()
        rebootJob = null
        stopDashboardLive()
        stopTrafficPolling()
        cancelSpeedTest()
        stopPing()
        counterPages = null
        previousCounters = emptyMap()
        previousReadAtMillis = null
        client?.close()
        client = null
        _state.update {
            it.copy(
                screen = UiState.Screen.LOGIN,
                snapshot = null,
                error = null,
                tab = MainTab.DASHBOARD,
                selectedMac = null,
                selectedDevice = null,
                controlState = null,
                actionMessage = null,
                wifiState = null,
                routerActions = null,
                scanOutcome = null,
                rebootPhase = RebootPhase.IDLE,
                loginPasswordUnverified = false,
                traffic = TrafficUiState(),
                settingsOpen = false,
            )
        }
    }

    fun forgetSavedProfile() {
        store.profiles().forEach { store.delete(it.id) }
        activeProfile = null
        // Background checks need a saved profile; stop them too.
        if (deviceStore.alertsEnabled) setAlertsEnabled(false)
        if (scheduleStore.config.enabled) {
            saveSchedule(scheduleStore.config.copy(enabled = false))
        }
        _state.update { it.copy(hasSavedProfile = false) }
    }

    // ---- Batch 2: history + enrichment --------------------------------------

    /** Records app-seen history; returns never-seen MACs (not baseline). */
    private fun recordHistory(snapshot: RouterSnapshot): List<String> {
        val devices = (snapshot.devices as? PageResult.Ok)?.value ?: return emptyList()
        val result = deviceStore.recordSnapshot(devices)
        _state.update {
            it.copy(
                history = deviceStore.history(),
                historyEvents = deviceStore.events(),
                profiles = deviceStore.profiles(),
            )
        }
        return result.newMacs
    }

    fun dismissNewDevices() = _state.update { it.copy(newDeviceMacs = emptyList()) }

    fun saveDeviceProfile(profile: DeviceProfile) {
        deviceStore.saveProfile(profile)
        _state.update { it.copy(profiles = deviceStore.profiles()) }
        showMessage(
            ActionMessageKind.INFO,
            "Saved on this phone. The custom name and icon are local to " +
                "FiberDeck and do not change anything on the router.",
        )
    }

    // ---- Batch 2: device detail + control actions -----------------------------

    fun openDevice(device: ConnectedDevice) {
        val mac = PanelWrite.normalizeMac(device.macAddress)
        _state.update {
            it.copy(
                selectedMac = mac,
                selectedDevice = device,
                actionMessage = null,
            )
        }
        loadControlState()
    }

    fun closeDevice() {
        _state.update {
            it.copy(selectedMac = null, selectedDevice = null, actionMessage = null)
        }
    }

    /** Keeps the copyable diagnostics current after every tab load. */
    private fun refreshDiagnostics() {
        _state.update { it.copy(fullDiagnostics = currentReport()) }
    }

    /** Probes every feature family, then refreshes the report. */
    fun prepareFullDiagnostics() {
        val current = client ?: return
        viewModelScope.launch {
            runCatching { current.probeAllFeaturePages() }
            refreshDiagnostics()
        }
    }

    fun loadControlState(light: Boolean = false) {
        val current = client ?: return
        if (_state.value.controlLoading) return
        _state.update { it.copy(controlLoading = true) }
        viewModelScope.launch {
            try {
                val control = current.loadDeviceControlState(light = light)
                _state.update { state ->
                    val merged = if (light &&
                        control.reservations is PageResult.Unavailable &&
                        state.controlState?.reservations is PageResult.Ok
                    ) {
                        control.copy(
                            reservations = state.controlState.reservations,
                            lan = state.controlState.lan,
                        )
                    } else {
                        control
                    }
                    state.copy(controlLoading = false, controlState = merged)
                }
                refreshDiagnostics()
            } catch (e: RouterException) {
                _state.update { it.copy(controlLoading = false) }
                showMessage(ActionMessageKind.FAILED, friendlyError(e, automatic = false))
            } catch (e: Exception) {
                _state.update { it.copy(controlLoading = false) }
                showMessage(
                    ActionMessageKind.FAILED,
                    "Could not load device controls: ${e.message ?: e.javaClass.simpleName}",
                )
            }
        }
    }

    fun setMacBlocked(blocked: Boolean) {
        val device = _state.value.selectedDevice ?: return
        val mac = PanelWrite.normalizeMac(device.macAddress) ?: return
        runWriteAction(if (blocked) "macBlock" else "macUnblock") { current ->
            current.setMacBlocked(mac, device.ssid, blocked)
        }
    }

    fun setInternetBlocked(blocked: Boolean) {
        val device = _state.value.selectedDevice ?: return
        val mac = PanelWrite.normalizeMac(device.macAddress) ?: return
        runWriteAction(if (blocked) "ipBlock" else "ipUnblock") { current ->
            current.setInternetBlocked(mac, device.ipAddress, blocked)
        }
    }

    fun addReservation(ip: String) {
        val mac = _state.value.selectedMac ?: return
        runWriteAction("reservationAdd") { current -> current.addDhcpReservation(mac, ip) }
    }

    fun editReservation(reservation: DhcpReservation, newIp: String) {
        runWriteAction("reservationEdit") { current ->
            current.editDhcpReservation(reservation, newIp)
        }
    }

    fun deleteReservation(reservation: DhcpReservation) {
        runWriteAction("reservationDelete") { current ->
            current.deleteDhcpReservation(reservation)
        }
    }

    private fun featureForAction(actionKey: String): LogFeature = when {
        actionKey.startsWith("mac") || actionKey.startsWith("ip") ||
            actionKey.startsWith("reservation") -> LogFeature.DEVICE_BLOCK
        actionKey.startsWith("ssid") || actionKey == "radio" ||
            actionKey == "channel" || actionKey == "wifiAdvanced" ||
            actionKey == "parental" -> LogFeature.WIFI
        else -> LogFeature.DASHBOARD
    }

    private fun runWriteAction(
        actionKey: String,
        reload: () -> Unit = { loadControlState() },
        action: suspend (RouterClient) -> WriteResult,
    ) {
        val current = client
        if (current == null) {
            showMessage(
                ActionMessageKind.UNAVAILABLE,
                "Not connected to the router. Connect first, then try again.",
            )
            return
        }
        if (_state.value.busyAction != null) return
        _state.update { it.copy(busyAction = actionKey, actionMessage = null) }
        viewModelScope.launch {
            try {
                val result = action(current)
                logAction(
                    featureForAction(actionKey),
                    when (result) {
                        is WriteResult.Confirmed -> true
                        is WriteResult.SentButUnconfirmed -> null
                        is WriteResult.Unavailable -> false
                        is WriteResult.Failed -> false
                    },
                    actionKey,
                    result.message,
                )
                showMessage(
                    when (result) {
                        is WriteResult.Confirmed -> ActionMessageKind.CONFIRMED
                        is WriteResult.SentButUnconfirmed -> ActionMessageKind.UNCONFIRMED
                        is WriteResult.Unavailable -> ActionMessageKind.UNAVAILABLE
                        is WriteResult.Failed -> ActionMessageKind.FAILED
                    },
                    result.message,
                )
            } catch (e: RouterException) {
                logAction(
                    featureForAction(actionKey), false, actionKey,
                    friendlyError(e, automatic = false),
                )
                showMessage(ActionMessageKind.FAILED, friendlyError(e, automatic = false))
            } catch (e: Exception) {
                logAction(
                    featureForAction(actionKey), false, actionKey,
                    "Unexpected error: ${e.message ?: e.javaClass.simpleName}",
                )
                showMessage(
                    ActionMessageKind.FAILED,
                    "Unexpected error: ${e.message ?: e.javaClass.simpleName}",
                )
            } finally {
                _state.update { it.copy(busyAction = null) }
                // Read the relevant pages again so every state shown is
                // router-read, not assumed from the write.
                reload()
            }
        }
    }

    fun wakeOnLan() {
        val device = _state.value.selectedDevice ?: return
        val mac = PanelWrite.normalizeMac(device.macAddress) ?: return
        if (_state.value.busyAction != null) return
        _state.update { it.copy(busyAction = "wol", actionMessage = null) }
        viewModelScope.launch {
            val result = WakeOnLan.wake(mac, _state.value.host, device.ipAddress)
            when (result) {
                is WakeOnLan.Result.Sent ->
                    showMessage(ActionMessageKind.UNCONFIRMED, result.detail)
                is WakeOnLan.Result.Failed ->
                    showMessage(ActionMessageKind.FAILED, result.reason)
            }
            _state.update { it.copy(busyAction = null) }
        }
    }

    fun dismissActionMessage() = _state.update { it.copy(actionMessage = null) }

    private fun showMessage(kind: ActionMessageKind, text: String) {
        _state.update {
            it.copy(actionMessage = ActionMessage(++messageCounter, kind, text))
        }
    }

    /**
     * Persistent redacted action log (v1.7.0): every feature action
     * lands here so one share-sheet report replaces copy-pasting.
     */
    private fun logAction(
        feature: LogFeature,
        ok: Boolean?,
        stage: String,
        detail: String,
    ) {
        val entries = actionLogStore.record(feature, ok, stage, detail)
        _state.update { it.copy(actionLog = entries) }
        refreshDiagnostics()
        scheduleLogUpload()
    }

    /** Value-presence verdict for a dashboard snapshot (v1.9.0). */
    private fun dashboardPresence(snapshot: RouterSnapshot): DashboardPresence {
        val wan = snapshot.internetWan
        return DashboardPresence(
            wanIp = wan?.ipAddress != null,
            gateway = wan?.gateway != null,
            dns = wan?.dnsServers?.isNotEmpty() == true,
            opticalRx = (snapshot.optical as? PageResult.Ok)
                ?.value?.rxPowerDbm != null,
            model = (snapshot.deviceInfo as? PageResult.Ok)
                ?.value?.productName != null,
            devicesOnline = snapshot.onlineDeviceCount,
            internetUp = wan?.status?.let { wan.isConnected },
        )
    }

    private fun logDashboard(snapshot: RouterSnapshot, stage: String) {
        val presence = dashboardPresence(snapshot)
        logAction(
            LogFeature.DASHBOARD, presence.working, stage, presence.detail(),
        )
    }

    private fun wifiPresence(state: WifiLoadState): WifiPresence {
        val wlan = (state.wlan as? PageResult.Ok)?.value
        val ssids = wlan?.ssids.orEmpty()
        return WifiPresence(
            ssidPresent = ssids.any { !it.name.isNullOrBlank() },
            channelPresent = wlan?.channel != null ||
                ssids.any { it.channel != null },
            securityPresent = ssids.any {
                !it.beaconType.isNullOrBlank() ||
                    !it.authMode.isNullOrBlank() ||
                    !it.encryption.isNullOrBlank()
            },
            enabledKnown = wlan?.radioEnabled != null ||
                ssids.any { it.enabled != null },
            ssidCount = ssids.size,
        )
    }

    fun setAutoSendLogs(enabled: Boolean) {
        settingsStore.autoSendLogs = enabled
        _state.update { it.copy(autoSendLogs = enabled) }
        if (enabled) scheduleLogUpload()
    }

    /**
     * Debounced live-log upload (v1.7.0): 5 s after the last action,
     * only on validated internet; offline/failed stays queued and
     * retries on the next action, foreground, or background flush.
     */
    private fun scheduleLogUpload(immediate: Boolean = false) {
        if (!settingsStore.autoSendLogs) return
        logUploadJob?.cancel()
        logUploadJob = viewModelScope.launch {
            if (!immediate) kotlinx.coroutines.delay(5_000)
            val app = getApplication<Application>()
            if (!LogUploader.hasInternet(app)) {
                settingsStore.logUploadPending = true
                return@launch
            }
            val sent = kotlinx.coroutines.withContext(
                kotlinx.coroutines.Dispatchers.IO,
            ) { LogUploader.upload(currentReport()) }
            if (sent) {
                settingsStore.logUploadPending = false
                settingsStore.lastLogSentMillis = System.currentTimeMillis()
                _state.update {
                    it.copy(
                        lastLogSentMillis = settingsStore.lastLogSentMillis,
                    )
                }
            } else {
                settingsStore.logUploadPending = true
            }
        }
    }

    fun clearActionLog() {
        actionLogStore.clear()
        _state.update { it.copy(actionLog = emptyList()) }
        refreshDiagnostics()
    }

    /** Full redacted report: health + diagnostics + action log. */
    fun currentReport(): String = ActionLogLogic.report(
        appVersion = BuildConfig.VERSION_NAME,
        diagnostics = client?.fullDiagnostics() ?: lastFailedDiagnostics,
        entries = _state.value.actionLog,
    )

    // ---- Batch 2: new-device alerts -------------------------------------------

    fun setAlertsEnabled(enabled: Boolean) {
        deviceStore.alertsEnabled = enabled
        if (enabled) {
            NewDeviceAlerts.schedule(getApplication())
        } else {
            NewDeviceAlerts.cancel(getApplication())
        }
        _state.update {
            it.copy(
                alertsEnabled = enabled,
                notificationsAllowed =
                    NewDeviceAlerts.notificationsAllowed(getApplication()),
            )
        }
    }

    fun setAlertInterval(minutes: Int) {
        deviceStore.alertIntervalMinutes = minutes
        if (deviceStore.alertsEnabled) NewDeviceAlerts.schedule(getApplication())
        _state.update { it.copy(alertIntervalMinutes = deviceStore.alertIntervalMinutes) }
    }

    fun refreshNotificationPermission() {
        _state.update {
            it.copy(
                notificationsAllowed =
                    NewDeviceAlerts.notificationsAllowed(getApplication()),
            )
        }
    }

    // ---- Batch 3: Wi-Fi control ---------------------------------------------

    fun loadWifiState(force: Boolean = false, quiet: Boolean = false) {
        val current = client ?: return
        if (_state.value.wifiLoading) return
        if (!force && _state.value.wifiState != null) return
        _state.update { it.copy(wifiLoading = true) }
        viewModelScope.launch {
            try {
                val wifi = current.loadWifiState()
                val presence = wifiPresence(wifi)
                logAction(
                    LogFeature.WIFI, presence.working, "load",
                    presence.detail(),
                )
                _state.update { it.copy(wifiLoading = false, wifiState = wifi) }
                refreshDiagnostics()
            } catch (e: RouterException) {
                logAction(
                    LogFeature.WIFI, false, "load",
                    friendlyError(e, automatic = false),
                )
                _state.update { it.copy(wifiLoading = false) }
                if (!quiet) {
                    showMessage(ActionMessageKind.FAILED, friendlyError(e, automatic = false))
                }
            } catch (e: Exception) {
                _state.update { it.copy(wifiLoading = false) }
                if (!quiet) {
                    showMessage(
                        ActionMessageKind.FAILED,
                        "Could not load Wi-Fi settings: " +
                            (e.message ?: e.javaClass.simpleName),
                    )
                }
            }
        }
    }

    private fun wifiReload() = loadWifiState(force = true, quiet = true)

    fun applySsidChanges(index: Int, changes: SsidChanges) {
        runWriteAction("ssid$index", reload = ::wifiReload) { current ->
            current.applySsidChanges(index, changes)
        }
    }

    fun setRadioEnabled(enabled: Boolean) {
        runWriteAction("radio", reload = ::wifiReload) { current ->
            current.setRadioEnabled(enabled)
        }
    }

    fun setWifiChannel(auto: Boolean, channel: Int?) {
        runWriteAction("channel", reload = ::wifiReload) { current ->
            current.setWifiChannel(auto, channel)
        }
    }

    fun setWifiAdvanced(txPower: String?, mode: String?, width: String?) {
        runWriteAction("wifiAdvanced", reload = ::wifiReload) { current ->
            current.setWifiAdvanced(txPower, mode, width)
        }
    }

    fun setParentalEnabled(templateDomain: String?, enabled: Boolean) {
        runWriteAction("parental", reload = ::wifiReload) { current ->
            current.setParentalTemplateEnabled(templateDomain, enabled)
        }
    }

    fun scanChannels() {
        if (_state.value.scanning) return
        _state.update { it.copy(scanning = true) }
        viewModelScope.launch {
            val outcome = WifiScan.scan(getApplication())
            _state.update { it.copy(scanning = false, scanOutcome = outcome) }
            logAction(
                LogFeature.WIFI,
                outcome is WifiScan.ScanOutcome.Results,
                "channel-scan",
                when (outcome) {
                    is WifiScan.ScanOutcome.Results ->
                        "networks=${outcome.networks.size} fresh=${outcome.fresh}"
                    is WifiScan.ScanOutcome.PermissionNeeded ->
                        "permission needed"
                    is WifiScan.ScanOutcome.LocationOff -> "location off"
                    is WifiScan.ScanOutcome.WifiOff -> "wifi off"
                    is WifiScan.ScanOutcome.Throttled ->
                        "throttled cached=${outcome.cached != null}"
                    is WifiScan.ScanOutcome.Failed -> outcome.reason
                },
            )
        }
    }

    // ---- Batch 3: router actions ----------------------------------------------

    fun loadRouterActionsState(force: Boolean = false) {
        val current = client ?: return
        if (_state.value.routerActionsLoading) return
        if (!force && _state.value.routerActions != null) return
        _state.update { it.copy(routerActionsLoading = true) }
        viewModelScope.launch {
            try {
                val actions = current.loadRouterActionsState()
                _state.update {
                    it.copy(routerActionsLoading = false, routerActions = actions)
                }
                refreshDiagnostics()
            } catch (e: RouterException) {
                // Never leave the cards stuck on "Checking…" (v2.2.0).
                _state.update {
                    it.copy(
                        routerActionsLoading = false,
                        routerActions = RouterActionsState(
                            rebootAvailable = false,
                            rebootReason = friendlyError(e, automatic = false),
                            loginPasswordAvailable = false,
                            loginPasswordReason =
                                friendlyError(e, automatic = false),
                        ),
                    )
                }
                showMessage(ActionMessageKind.FAILED, friendlyError(e, automatic = false))
            } catch (e: Exception) {
                val reason = "Could not load router actions: " +
                    (e.message ?: e.javaClass.simpleName)
                _state.update {
                    it.copy(
                        routerActionsLoading = false,
                        routerActions = RouterActionsState(
                            rebootAvailable = false,
                            rebootReason = reason,
                            loginPasswordAvailable = false,
                            loginPasswordReason = reason,
                        ),
                    )
                }
                showMessage(ActionMessageKind.FAILED, reason)
            }
        }
    }

    /**
     * Sends the reboot POST exactly once, then polls for the panel's
     * return (reachability probe only — no login attempts while it
     * boots) and re-logs in once when it answers.
     */
    fun rebootRouter() {
        val current = client
        if (current == null) {
            showMessage(
                ActionMessageKind.UNAVAILABLE,
                "Not connected to the router. Connect first, then try again.",
            )
            return
        }
        if (_state.value.busyAction != null ||
            _state.value.rebootPhase == RebootPhase.WAITING
        ) {
            return
        }
        _state.update { it.copy(busyAction = "reboot", actionMessage = null) }
        viewModelScope.launch {
            try {
                when (val result = current.rebootRouter()) {
                    is RebootResult.Unavailable -> {
                        logAction(LogFeature.REBOOT, false, "send", result.reason)
                        showMessage(ActionMessageKind.UNAVAILABLE, result.reason)
                    }
                    is RebootResult.Failed -> {
                        logAction(LogFeature.REBOOT, false, "send", result.reason)
                        showMessage(ActionMessageKind.FAILED, result.reason)
                    }
                    is RebootResult.Sent -> {
                        logAction(
                            LogFeature.REBOOT, null, "send",
                            "reboot sent, waiting for panel return",
                        )
                        _state.update {
                            it.copy(
                                rebootPhase = RebootPhase.WAITING,
                                rebootElapsedSeconds = 0,
                            )
                        }
                        pollForRouterReturn(current)
                    }
                }
            } catch (e: RouterException) {
                showMessage(ActionMessageKind.FAILED, friendlyError(e, automatic = false))
            } catch (e: Exception) {
                showMessage(
                    ActionMessageKind.FAILED,
                    "Unexpected error: ${e.message ?: e.javaClass.simpleName}",
                )
            } finally {
                _state.update { it.copy(busyAction = null) }
            }
        }
    }

    private fun pollForRouterReturn(current: RouterClient) {
        rebootJob?.cancel()
        rebootJob = viewModelScope.launch {
            val timeoutSeconds = 180
            var elapsed = 0
            // Give the router a moment to actually go down before the
            // first probe, so a still-answering panel is not mistaken
            // for "already back".
            kotlinx.coroutines.delay(8_000)
            elapsed += 8
            while (elapsed < timeoutSeconds) {
                _state.update { it.copy(rebootElapsedSeconds = elapsed) }
                if (current.probePanel()) {
                    _state.update {
                        it.copy(
                            rebootPhase = RebootPhase.BACK,
                            rebootElapsedSeconds = elapsed,
                        )
                    }
                    showMessage(
                        ActionMessageKind.CONFIRMED,
                        "The router panel answered again after about " +
                            "$elapsed seconds. FiberDeck is logging in " +
                            "once and refreshing.",
                    )
                    // Fresh session: the old one died with the reboot.
                    current.close()
                    refresh()
                    loadWifiState(force = true, quiet = true)
                    loadRouterActionsState(force = true)
                    return@launch
                }
                kotlinx.coroutines.delay(3_000)
                elapsed += 3
            }
            _state.update {
                it.copy(
                    rebootPhase = RebootPhase.TIMEOUT,
                    rebootElapsedSeconds = elapsed,
                )
            }
            showMessage(
                ActionMessageKind.UNCONFIRMED,
                "The reboot command was sent, but the panel did not " +
                    "answer within 3 minutes. The router may still be " +
                    "booting, or this phone may not have rejoined the " +
                    "home Wi-Fi (check Wi-Fi settings and mobile data). " +
                    "FiberDeck did not resend the reboot. Use Refresh " +
                    "once the network is back.",
            )
        }
    }

    fun dismissRebootPhase() =
        _state.update { it.copy(rebootPhase = RebootPhase.IDLE) }

    /**
     * Change router login password, then verify with exactly one login
     * using the new password. Only a verified change updates the
     * encrypted stored profile automatically.
     */
    fun changeLoginPassword(oldPassword: String, newPassword: String) {
        val current = client
        if (current == null) {
            showMessage(
                ActionMessageKind.UNAVAILABLE,
                "Not connected to the router. Connect first, then try again.",
            )
            return
        }
        if (_state.value.busyAction != null) return
        _state.update { it.copy(busyAction = "loginPassword", actionMessage = null) }
        viewModelScope.launch {
            try {
                when (val result = current.changeLoginPassword(oldPassword, newPassword)) {
                    is WriteResult.Unavailable -> showMessage(
                        ActionMessageKind.UNAVAILABLE, result.reason,
                    )
                    is WriteResult.Failed -> showMessage(
                        ActionMessageKind.FAILED, result.reason,
                    )
                    is WriteResult.Confirmed -> showMessage(
                        ActionMessageKind.CONFIRMED, result.detail,
                    )
                    is WriteResult.SentButUnconfirmed -> verifyLoginPasswordChange(
                        current, newPassword,
                    )
                }
            } catch (e: RouterException) {
                showMessage(ActionMessageKind.FAILED, friendlyError(e, automatic = false))
            } catch (e: Exception) {
                showMessage(
                    ActionMessageKind.FAILED,
                    "Unexpected error: ${e.message ?: e.javaClass.simpleName}",
                )
            } finally {
                _state.update { it.copy(busyAction = null) }
            }
        }
    }

    private suspend fun verifyLoginPasswordChange(
        current: RouterClient,
        newPassword: String,
    ) {
        val profile = activeProfile
        val verifyClient = RouterClient(
            _state.value.host, _state.value.username, newPassword,
        )
        try {
            verifyClient.login()
            // Verified: swap session and update the stored profile.
            client?.close()
            client = verifyClient
            if (profile != null) {
                val updated = profile.copy(password = newPassword)
                activeProfile = updated
                if (_state.value.hasSavedProfile) store.save(updated)
            }
            _state.update { it.copy(loginPasswordUnverified = false) }
            showMessage(
                ActionMessageKind.CONFIRMED,
                "Router login password changed and verified by logging " +
                    "in with the new password." +
                    if (_state.value.hasSavedProfile) {
                        " Your saved FiberDeck profile was updated " +
                            "automatically."
                    } else {
                        " Remember the new password — no profile is saved " +
                            "on this phone."
                    },
            )
            loadRouterActionsState(force = true)
        } catch (e: RouterException.BadCredentials) {
            verifyClient.close()
            _state.update { it.copy(loginPasswordUnverified = true) }
            showMessage(
                ActionMessageKind.FAILED,
                "The change was sent, but logging in with the new " +
                    "password was rejected, so it probably did not " +
                    "apply (the current password may have been wrong). " +
                    "FiberDeck did not update your saved profile and " +
                    "will not keep retrying — the router locks logins " +
                    "after repeated failures. Verify in the router " +
                    "panel which password works; if the new one works " +
                    "there, update the saved profile below.",
            )
        } catch (e: RouterException) {
            verifyClient.close()
            _state.update { it.copy(loginPasswordUnverified = true) }
            showMessage(
                ActionMessageKind.UNCONFIRMED,
                "The password change was sent, but verification could " +
                    "not complete (${friendlyError(e, automatic = false)}) " +
                    "FiberDeck did not update your saved profile. " +
                    "Verify in the router panel which password works; " +
                    "if the new one works there, update the saved " +
                    "profile below.",
            )
        }
    }

    /** Manual saved-profile password update after an unverified change. */
    fun updateSavedProfilePassword(newPassword: String) {
        val profile = activeProfile ?: store.lastProfile()
        if (profile == null) {
            showMessage(
                ActionMessageKind.UNAVAILABLE,
                "No saved profile to update. Connect with the new " +
                    "password and choose to remember it.",
            )
            return
        }
        val updated = profile.copy(password = newPassword)
        activeProfile = updated
        store.save(updated)
        _state.update {
            it.copy(hasSavedProfile = true, loginPasswordUnverified = false)
        }
        showMessage(
            ActionMessageKind.INFO,
            "Saved profile password updated on this phone. It will be " +
                "used the next time FiberDeck connects; if the router " +
                "rejects it, FiberDeck stops instead of retrying.",
        )
    }

    // ---- Batch 3: app-side schedule fallback ------------------------------------

    fun saveSchedule(config: ScheduleConfig) {
        if (config.enabled && !_state.value.hasSavedProfile) {
            showMessage(
                ActionMessageKind.UNAVAILABLE,
                "The app-side schedule needs a saved router profile so " +
                    "the background job can log in. Connect once with " +
                    "\"remember\" enabled, then turn the schedule on.",
            )
            return
        }
        scheduleStore.config = config
        if (config.enabled) {
            AppSchedule.schedule(getApplication())
        } else {
            AppSchedule.cancel(getApplication())
        }
        _state.update { it.copy(scheduleConfig = config) }
        showMessage(
            ActionMessageKind.INFO,
            if (config.enabled) {
                "App-side schedule on. It runs from this phone: keep it " +
                    "powered and on the home Wi-Fi, or the schedule " +
                    "cannot apply. Each change logs in to the router, " +
                    "which ends any other panel session."
            } else {
                "App-side schedule off. Any internet block it already " +
                    "applied stays in place — remove it from that " +
                    "device's page (Restore internet)."
            },
        )
    }

    // ---- Batch 4: navigation, settings, app lock ---------------------------

    fun handleNavRequest(request: NavRequest) {
        val tab = when (request.tab) {
            app.fiberdeck.AppNavigation.TAB_TRAFFIC -> MainTab.TRAFFIC
            app.fiberdeck.AppNavigation.TAB_ROUTER -> MainTab.ROUTER
            else -> MainTab.DASHBOARD
        }
        _state.update {
            it.copy(
                tab = tab,
                selectedMac = null,
                selectedDevice = null,
                settingsOpen = false,
                // The reboot tile only opens the confirmation; it stays
                // pending through login so the dialog appears once the
                // Router tab is actually reachable.
                rebootConfirmRequested = request.rebootConfirm ||
                    it.rebootConfirmRequested,
            )
        }
    }

    fun consumeRebootConfirm() =
        _state.update { it.copy(rebootConfirmRequested = false) }

    fun openSettings() = _state.update { it.copy(settingsOpen = true) }

    fun closeSettings() = _state.update { it.copy(settingsOpen = false) }

    fun setThemeMode(mode: ThemeMode) {
        settingsStore.themeMode = mode
        _state.update { it.copy(themeMode = mode) }
    }

    /** Enabling requires a successful auth first (done in the UI). */
    fun setAppLockEnabled(enabled: Boolean) {
        settingsStore.appLockEnabled = enabled
        _state.update {
            it.copy(appLockEnabled = enabled, locked = if (enabled) it.locked else false)
        }
    }

    fun unlockApp() = _state.update { it.copy(locked = false) }

    fun appWentToBackground() {
        backgroundedAtMillis = System.currentTimeMillis()
        // No background polling: live traffic stops with the UI.
        // Stop first so the dashboard-live stop summary is in the
        // log before the background upload flush reads it.
        stopDashboardLive()
        stopTrafficPolling()
        scheduleLogUpload(immediate = true)
    }

    fun appCameToForeground() {
        if (settingsStore.logUploadPending) scheduleLogUpload()
        val backgroundedAt = backgroundedAtMillis
        backgroundedAtMillis = null
        if (!_state.value.appLockEnabled || _state.value.locked) return
        if (backgroundedAt != null &&
            System.currentTimeMillis() - backgroundedAt > AppLock.RELOCK_AFTER_MILLIS
        ) {
            _state.update { it.copy(locked = true) }
        }
    }

    // ---- Batch 4: traffic counters, live bandwidth, usage ------------------

    private fun saveWidgetSnapshot(snapshot: RouterSnapshot) {
        widgetStore.save(
            WidgetSnapshot(
                internetConnected = snapshot.internetWan?.isConnected,
                devicesOnline = snapshot.onlineDeviceCount,
                rxPowerDbm = (snapshot.optical as? PageResult.Ok)
                    ?.value?.rxPowerDbm,
                host = _state.value.host,
                updatedAtMillis = snapshot.fetchedAtMillis,
            ),
        )
        app.fiberdeck.widget.FiberWidgetProvider.refreshAll(getApplication())
    }

    /**
     * One counter read after connect/refresh so usage history accrues
     * even when the Traffic tab is never opened. Full discovery runs at
     * most once per session; a firmware with no counters is not
     * re-probed on every refresh (manual re-check lives in Traffic).
     */
    private fun recordCountersOnce() {
        val current = client ?: return
        if (trafficJob?.isActive == true) return
        if (counterPages?.isEmpty() == true) return
        viewModelScope.launch {
            try {
                val result = if (counterPages == null) {
                    current.probeTrafficCounters()
                } else {
                    current.readTrafficCounters(counterPages.orEmpty())
                }
                applyCounterResult(result, polling = false)
            } catch (_: Exception) {
                // Opportunistic recording must never surface as an error
                // on the dashboard; the Traffic tab reports properly.
            }
        }
    }

    /** Manual (re-)discovery from the Traffic tab. */
    fun probeTraffic() {
        val current = client
        if (current == null) {
            _state.update {
                it.copy(
                    traffic = it.traffic.copy(
                        status = TrafficStatus.ERROR,
                        message = "Not connected to the router. Connect first.",
                    ),
                )
            }
            return
        }
        if (_state.value.traffic.status == TrafficStatus.PROBING) return
        _state.update {
            it.copy(
                traffic = it.traffic.copy(
                    status = TrafficStatus.PROBING, message = null,
                ),
            )
        }
        viewModelScope.launch {
            try {
                val result = current.probeTrafficCounters()
                applyCounterResult(result, polling = trafficJob?.isActive == true)
                val chosen = result.primary
                val presence = TrafficPresence(
                    counterChosen = chosen != null,
                    byteCounters = chosen?.rxBytes != null,
                    packetCounters = chosen?.rxPackets != null,
                )
                logAction(
                    LogFeature.TRAFFIC,
                    presence.working,
                    "probe",
                    "counters=${result.counters.size} " +
                        "checkedPages=${result.checkedPages.size} " +
                        "counterSource=${chosen?.sourcePage ?: "none"} " +
                        "constructor=${chosen?.constructor ?: "none"} " +
                        presence.detail(),
                )
            } catch (e: RouterException) {
                applyTrafficError(e)
            } catch (e: Exception) {
                _state.update {
                    it.copy(
                        traffic = it.traffic.copy(
                            status = TrafficStatus.ERROR,
                            message = "Counter check failed: " +
                                (e.message ?: e.javaClass.simpleName),
                        ),
                    )
                }
            }
        }
    }

    /**
     * Live polling, ~every 2 s. Started/stopped by the Traffic screen's
     * lifecycle (visible + foregrounded only). Single session, sequential
     * reads; stops on session expiry / unreachable instead of retrying.
     */
    fun startTrafficPolling() {
        val current = client ?: return
        if (trafficJob?.isActive == true) return
        // One empty discovery must not disable live counters for the
        // whole session (v1.9.0): a fresh entry re-probes the
        // fallback chain, guarded so tab-flipping cannot storm the
        // panel (at most one re-probe per 30 s after an empty one).
        if (counterPages?.isEmpty() == true &&
            System.currentTimeMillis() - lastEmptyProbeAtMillis > 30_000
        ) {
            counterPages = null
        }
        _state.update { it.copy(traffic = it.traffic.copy(polling = true)) }
        trafficJob = viewModelScope.launch {
            try {
                if (!current.loggedIn) {
                    // Never log in from the poll loop (that would kick
                    // whoever took the single session). Resume waits
                    // for the refresh it triggered to re-login first.
                    if (trafficResumePending) {
                        var waited = 0
                        while (!current.loggedIn && waited < 30_000) {
                            kotlinx.coroutines.delay(500)
                            waited += 500
                        }
                        trafficResumePending = false
                    }
                    if (!current.loggedIn) {
                        applyTrafficError(RouterException.SessionExpired())
                        return@launch
                    }
                }
                while (true) {
                    val result = if (counterPages == null) {
                        current.probeTrafficCounters()
                    } else if (counterPages!!.isEmpty()) {
                        // Known: no counters. One honest state, no polling.
                        _state.update {
                            it.copy(
                                traffic = it.traffic.copy(
                                    status = TrafficStatus.UNAVAILABLE,
                                    polling = false,
                                ),
                            )
                        }
                        return@launch
                    } else {
                        current.readTrafficCounters(counterPages.orEmpty())
                    }
                    applyCounterResult(result, polling = true)
                    if (!result.hasCounters) {
                        _state.update {
                            it.copy(traffic = it.traffic.copy(polling = false))
                        }
                        return@launch
                    }
                    kotlinx.coroutines.delay(2_000)
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: RouterException) {
                applyTrafficError(e)
            } catch (e: Exception) {
                _state.update {
                    it.copy(
                        traffic = it.traffic.copy(
                            status = TrafficStatus.ERROR,
                            polling = false,
                            message = "Live bandwidth stopped: " +
                                (e.message ?: e.javaClass.simpleName),
                        ),
                    )
                }
            }
        }
    }

    fun stopTrafficPolling() {
        trafficJob?.cancel()
        trafficJob = null
        if (_state.value.traffic.polling) {
            _state.update { it.copy(traffic = it.traffic.copy(polling = false)) }
        }
    }

    /**
     * Live dashboard stats (v1.8.0), started/stopped by the dashboard's
     * lifecycle (visible + foregrounded only): counter polling via the
     * existing traffic loop (~2 s, confirmed pages only) plus one ping
     * probe to the internet and one to the gateway per cycle. Loss is
     * measured from probe replies over a rolling window. Everything
     * stops in background; no probe storms, no re-login from the loop.
     */
    fun startDashboardLive() {
        if (dashboardLiveJob?.isActive == true) return
        dashboardLiveLogged = false
        dashboardLiveStopSummaryPending = true
        dashboardLiveStartedAtMillis = System.currentTimeMillis()
        startTrafficPolling()
        _state.update {
            it.copy(dashboardLive = it.dashboardLive.copy(running = true))
        }
        dashboardLiveJob = viewModelScope.launch {
            var sequence = _state.value.dashboardLive.internetSamples.size
            var cycles = 0
            while (true) {
                val gateway = _state.value.host
                val (internetMethod, internetMs) =
                    pingEngine.pingOnce("1.1.1.1")
                val (gatewayMethod, gatewayMs) = pingEngine.pingOnce(gateway)
                sequence++
                cycles++
                _state.update { state ->
                    val live = state.dashboardLive
                    state.copy(
                        dashboardLive = live.copy(
                            running = true,
                            internetMethod = internetMethod,
                            gatewayMethod = gatewayMethod,
                            internetSamples = (live.internetSamples +
                                PingSample(sequence, internetMs))
                                .takeLast(LiveStatsLogic.PING_WINDOW),
                            gatewaySamples = (live.gatewaySamples +
                                PingSample(sequence, gatewayMs))
                                .takeLast(LiveStatsLogic.PING_WINDOW),
                            lastProbeAtMillis = System.currentTimeMillis(),
                        ),
                    )
                }
                if (!dashboardLiveLogged) {
                    // Log only after the first counter probe completes
                    // (v1.9.0 race fix: the first ping used to win and
                    // log counterSource=none FAIL before wlaninfo /
                    // ethinfo had even answered). A terminal traffic
                    // status or a 25 s timeout also completes it; the
                    // periodic summary corrects health afterwards.
                    val traffic = _state.value.traffic
                    val probeDone =
                        (traffic.lastReadAtMillis ?: 0L) >=
                            dashboardLiveStartedAtMillis ||
                            traffic.status == TrafficStatus.UNAVAILABLE ||
                            traffic.status == TrafficStatus.SESSION_EXPIRED ||
                            traffic.status == TrafficStatus.UNREACHABLE ||
                            traffic.status == TrafficStatus.ERROR
                    val timedOut = System.currentTimeMillis() -
                        dashboardLiveStartedAtMillis > 25_000
                    if (probeDone || timedOut) {
                        dashboardLiveLogged = true
                        logDashboardLiveSummary("dashboard-live")
                    }
                } else if (cycles % 15 == 0) {
                    // ~30 s periodic summary, not every 2 s.
                    logDashboardLiveSummary("dashboard-live-summary")
                }
                kotlinx.coroutines.delay(2_000)
            }
        }
    }

    /**
     * One dashboard-live summary entry: chosen counter source plus
     * rolling ping avg/loss and gateway avg. OK only when a counter
     * source is chosen; otherwise FAIL naming the missing field.
     */
    private fun logDashboardLiveSummary(stage: String) {
        val counter = _state.value.traffic.selected
        val live = _state.value.dashboardLive
        val internet = LiveStatsLogic.rollingPing(live.internetSamples)
        val gatewayStats = LiveStatsLogic.rollingPing(live.gatewaySamples)
        val presence = TrafficPresence(
            counterChosen = counter != null,
            byteCounters = counter?.rxBytes != null,
            packetCounters = counter?.rxPackets != null,
        )
        fun fmt(value: Double?): String =
            value?.let { "%.1f".format(it) } ?: "unknown"
        logAction(
            LogFeature.TRAFFIC,
            presence.working,
            stage,
            "counterSource=${counter?.sourcePage ?: "none"} " +
                "constructor=${counter?.constructor ?: "none"} " +
                "scope=${counter?.scope?.name ?: "none"} " +
                "trafficStatus=${_state.value.traffic.status.name} " +
                presence.detail() + " " +
                "pingAvgMs=${fmt(internet.avgMs)} " +
                "pingLossPercent=${fmt(
                    if (internet.sent == 0) null else internet.lossPercent,
                )} " +
                "pingSent=${internet.sent} pingReceived=${internet.received} " +
                "gatewayAvgMs=${fmt(gatewayStats.avgMs)} " +
                "pingInternet=${live.internetMethod?.name ?: "unknown"} " +
                "pingGateway=${live.gatewayMethod?.name ?: "unknown"}",
        )
    }

    fun stopDashboardLive() {
        val wasRunning = dashboardLiveJob?.isActive == true ||
            _state.value.dashboardLive.running
        dashboardLiveJob?.cancel()
        dashboardLiveJob = null
        stopTrafficPolling()
        if (_state.value.dashboardLive.running) {
            _state.update {
                it.copy(
                    dashboardLive = it.dashboardLive.copy(running = false),
                )
            }
        }
        if (wasRunning && dashboardLiveStopSummaryPending &&
            _state.value.dashboardLive.internetSamples.isNotEmpty()
        ) {
            dashboardLiveStopSummaryPending = false
            logDashboardLiveSummary("dashboard-live-stop")
        }
    }

    private fun applyTrafficError(e: RouterException) {
        val (status, message) = when (e) {
            is RouterException.SessionExpired -> TrafficStatus.SESSION_EXPIRED to
                "The router session expired (one admin session at a time; " +
                "a browser login or idle timeout ends FiberDeck's). Live " +
                "bandwidth stopped instead of logging in again and " +
                "kicking the other session. Tap Resume to reconnect."
            is RouterException.Unreachable -> TrafficStatus.UNREACHABLE to
                "The router at ${e.host} stopped answering. Live " +
                "bandwidth stopped — check this phone is still on the " +
                "home Wi-Fi, then tap Resume."
            else -> TrafficStatus.ERROR to friendlyError(e, automatic = false)
        }
        _state.update {
            it.copy(
                traffic = it.traffic.copy(
                    status = status, polling = false, message = message,
                ),
            )
        }
    }

    /** Resume after expiry/unreachable: refresh session, then poll. */
    fun resumeTraffic() {
        _state.update {
            it.copy(
                traffic = it.traffic.copy(
                    status = TrafficStatus.PROBING, message = null,
                ),
            )
        }
        trafficResumePending = true
        refresh()
        startTrafficPolling()
    }

    private fun applyCounterResult(result: CounterProbeResult, polling: Boolean) {
        counterPages = result.counterPages
        if (result.discovery && !result.hasCounters) {
            lastEmptyProbeAtMillis = result.fetchedAtMillis
        }
        if (result.discovery) {
            // Per-source attempt evidence (INFO: health is decided by
            // the probe / dashboard-live verdict that follows).
            for (attempt in result.attempts) {
                logAction(
                    LogFeature.TRAFFIC, null, "counter-probe",
                    attempt.detail(result.primary),
                )
            }
        }
        usageStore.record(result)
        val previous = previousCounters
        val previousAt = previousReadAtMillis
        val selectedId = _state.value.traffic.selectedCounterId
            ?: result.primary?.id
        val selected = result.counters.firstOrNull { it.id == selectedId }
            ?: result.primary
        var downBps: Double? = null
        var upBps: Double? = null
        var liveRates: LiveRates? = null
        var history = _state.value.traffic.rateHistory
        if (selected != null && previousAt != null) {
            val before = previous[selected.id]
            if (before != null) {
                val elapsed = result.fetchedAtMillis - previousAt
                downBps = if (before.rxBytes != null && selected.rxBytes != null) {
                    TrafficCounters.rateBytesPerSecond(
                        TrafficCounters.diff(before.rxBytes, selected.rxBytes),
                        elapsed,
                    )
                } else {
                    null
                }
                upBps = if (before.txBytes != null && selected.txBytes != null) {
                    TrafficCounters.rateBytesPerSecond(
                        TrafficCounters.diff(before.txBytes, selected.txBytes),
                        elapsed,
                    )
                } else {
                    null
                }
                liveRates = LiveStatsLogic.rates(before, selected, elapsed)
                if (downBps != null && upBps != null && elapsed in 500..10_000) {
                    history = (history + RatePoint(
                        result.fetchedAtMillis, downBps, upBps,
                    )).takeLast(60)
                }
            }
        }
        previousCounters = result.counters.associateBy { it.id }
        previousReadAtMillis = result.fetchedAtMillis
        _state.update {
            it.copy(
                usageSamples = usageStore.samples(),
                traffic = it.traffic.copy(
                    status = if (result.hasCounters) {
                        TrafficStatus.LIVE
                    } else {
                        TrafficStatus.UNAVAILABLE
                    },
                    counters = result.counters,
                    checkedPages = result.checkedPages.ifEmpty {
                        it.traffic.checkedPages
                    },
                    selectedCounterId = selected?.id,
                    downBps = downBps ?: it.traffic.downBps,
                    upBps = upBps ?: it.traffic.upBps,
                    liveRates = liveRates ?: it.traffic.liveRates,
                    rateHistory = history,
                    message = null,
                    lastReadAtMillis = result.fetchedAtMillis,
                    polling = polling && result.hasCounters,
                ),
            )
        }
    }

    fun selectCounter(counterId: String) {
        _state.update {
            it.copy(
                traffic = it.traffic.copy(
                    selectedCounterId = counterId,
                    rateHistory = emptyList(),
                    downBps = null,
                    upBps = null,
                ),
            )
        }
    }

    fun clearUsageHistory() {
        usageStore.clear()
        _state.update { it.copy(usageSamples = emptyList()) }
        showMessage(
            ActionMessageKind.INFO,
            "Usage history cleared on this phone. Recording starts again " +
                "from the next counter read; nothing on the router changed.",
        )
    }

    // ---- Batch 4: speed test ------------------------------------------------

    fun startSpeedTest() {
        if (_state.value.speed.running) return
        _state.update {
            it.copy(speed = SpeedUiState(running = true))
        }
        speedJob = viewModelScope.launch {
            try {
                val result = speedEngine.run { progress ->
                    _state.update {
                        it.copy(
                            speed = it.speed.copy(
                                running = true, progress = progress,
                            ),
                        )
                    }
                }
                _state.update {
                    it.copy(
                        speed = SpeedUiState(
                            running = false,
                            progress = it.speed.progress,
                            result = result,
                        ),
                    )
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                _state.update {
                    it.copy(
                        speed = it.speed.copy(
                            running = false,
                            error = "Speed test cancelled. Partial results " +
                                "are not shown as a measurement.",
                        ),
                    )
                }
            } catch (e: Exception) {
                _state.update {
                    it.copy(
                        speed = it.speed.copy(
                            running = false,
                            error = e.message
                                ?: "Speed test failed (${e.javaClass.simpleName}).",
                        ),
                    )
                }
            }
        }
    }

    fun cancelSpeedTest() {
        speedEngine.cancel()
        speedJob?.cancel()
    }

    // ---- Batch 4: ping test ---------------------------------------------------

    fun startPing(host: String) {
        if (_state.value.ping.running) return
        val trimmed = host.trim()
        if (!PingLogic.isValidHost(trimmed)) {
            _state.update {
                it.copy(
                    ping = it.ping.copy(
                        error = "Enter a valid host or IP address, like " +
                            "${_state.value.host} or 1.1.1.1.",
                    ),
                )
            }
            return
        }
        _state.update {
            it.copy(
                ping = PingUiState(running = true, host = trimmed),
            )
        }
        pingJob = viewModelScope.launch {
            try {
                pingEngine.run(
                    host = trimmed,
                    onMethod = { method ->
                        _state.update {
                            it.copy(ping = it.ping.copy(method = method))
                        }
                    },
                    onSample = { sample ->
                        _state.update {
                            it.copy(
                                ping = it.ping.copy(
                                    samples = (it.ping.samples + sample)
                                        .takeLast(120),
                                ),
                            )
                        }
                    },
                )
                _state.update { it.copy(ping = it.ping.copy(running = false)) }
            } catch (e: kotlinx.coroutines.CancellationException) {
                _state.update { it.copy(ping = it.ping.copy(running = false)) }
            } catch (e: Exception) {
                _state.update {
                    it.copy(
                        ping = it.ping.copy(
                            running = false,
                            error = "Ping failed: " +
                                (e.message ?: e.javaClass.simpleName),
                        ),
                    )
                }
            }
        }
    }

    fun stopPing() {
        pingEngine.stop()
        pingJob?.cancel()
        if (_state.value.ping.running) {
            _state.update { it.copy(ping = it.ping.copy(running = false)) }
        }
    }

    // ---- Batch 4: OTA updates -------------------------------------------------

    fun checkForUpdates(manual: Boolean) {
        if (_state.value.ota.checking) return
        _state.update {
            it.copy(
                ota = it.ota.copy(checking = true, message = null),
                updateBannerDismissed = if (manual) {
                    false
                } else {
                    it.updateBannerDismissed
                },
            )
        }
        viewModelScope.launch {
            val result = otaUpdater.check()
            logAction(
                LogFeature.OTA,
                result !is OtaCheckResult.Failed,
                if (manual) "check-manual" else "check-auto",
                when (result) {
                    is OtaCheckResult.UpToDate ->
                        "up to date (${result.latestVersion})"
                    is OtaCheckResult.UpdateAvailable ->
                        "update available (${result.latestVersion})"
                    is OtaCheckResult.Failed -> result.reason
                },
            )
            settingsStore.lastOtaCheckMillis = System.currentTimeMillis()
            _state.update {
                it.copy(ota = it.ota.copy(checking = false, result = result))
            }
        }
    }

    fun dismissUpdateBanner() =
        _state.update { it.copy(updateBannerDismissed = true) }

    fun downloadUpdate() {
        val update = _state.value.ota.result
            as? OtaCheckResult.UpdateAvailable ?: return
        if (_state.value.ota.downloading) return
        _state.update {
            it.copy(
                ota = it.ota.copy(
                    downloading = true, downloadProgress = 0f, message = null,
                ),
            )
        }
        viewModelScope.launch {
            try {
                val apk = otaUpdater.download(update) { progress ->
                    _state.update {
                        it.copy(
                            ota = it.ota.copy(downloadProgress = progress),
                        )
                    }
                }
                logAction(
                    LogFeature.OTA, true, "download",
                    "update ${update.latestVersion} downloaded",
                )
                downloadedApk = apk
                _state.update {
                    it.copy(
                        ota = it.ota.copy(
                            downloading = false,
                            downloadProgress = 1f,
                            downloadedVersion = update.latestVersion,
                            message = "FiberDeck ${update.latestVersion} " +
                                "downloaded. Tap Install and confirm in " +
                                "the system installer.",
                        ),
                    )
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                _state.update {
                    it.copy(ota = it.ota.copy(downloading = false))
                }
            } catch (e: Exception) {
                _state.update {
                    it.copy(
                        ota = it.ota.copy(
                            downloading = false,
                            message = e.message
                                ?: "Download failed (${e.javaClass.simpleName}).",
                        ),
                    )
                }
            }
        }
    }

    /**
     * Hands the downloaded APK to the system installer, or opens the
     * "install unknown apps" settings first when permission is missing.
     */
    fun installUpdate() {
        val app = getApplication<Application>()
        if (!otaUpdater.canInstall()) {
            _state.update {
                it.copy(
                    ota = it.ota.copy(
                        message = "Android needs your permission for " +
                            "FiberDeck to install updates. Allow \"install " +
                            "unknown apps\" for FiberDeck, then tap " +
                            "Install again.",
                    ),
                )
            }
            runCatching { app.startActivity(otaUpdater.installPermissionIntent()) }
            return
        }
        val apk = downloadedApk
        if (apk == null || !apk.exists()) {
            _state.update {
                it.copy(
                    ota = it.ota.copy(
                        downloadedVersion = null,
                        message = "The downloaded update is no longer on " +
                            "the phone. Download it again.",
                    ),
                )
            }
            return
        }
        runCatching { app.startActivity(otaUpdater.installIntent(apk)) }
            .onFailure { error ->
                _state.update {
                    it.copy(
                        ota = it.ota.copy(
                            message = "Could not open the installer: " +
                                (error.message ?: error.javaClass.simpleName),
                        ),
                    )
                }
            }
    }

    private fun friendlyError(e: RouterException, automatic: Boolean): String = when (e) {
        is RouterException.Unreachable ->
            if (e.stage != null) {
                "Router stopped answering during ${e.stage}" +
                    (e.kind?.let { " ($it)" } ?: "") +
                    ". Your password was not necessarily wrong — wait a " +
                    "few seconds and tap Connect once more. If it keeps " +
                    "failing at the same step, send a screenshot of this " +
                    "message."
            } else {
                "Router at ${e.host} did not answer. Make sure this phone is on the " +
                    "home Wi-Fi (not mobile data) and the gateway address is right."
            }
        is RouterException.BadCredentials ->
            if (automatic) {
                "Saved password was rejected by the router. Enter the current " +
                    "password to connect again — FiberDeck will not keep retrying, " +
                    "because the router locks logins after repeated failures."
            } else {
                "Username or password rejected by the router. Check both and " +
                    "try once more; repeated wrong attempts lock the login." +
                    (e.detail?.let { " ($it — send a screenshot of this message.)" }
                        ?: "")
            }
        is RouterException.LockedOut ->
            e.waitSeconds?.let {
                "Router login is locked after repeated failures. Wait about " +
                    "${(it + 59) / 60} minute(s), then try again."
            } ?: "Router login is temporarily locked after repeated failures. " +
                "Wait a minute, then try again."
        is RouterException.SessionExpired ->
            "The router ended the session (it allows one admin session at a " +
                "time, and times out when idle). Connect again."
        is RouterException.NotARouterPanel ->
            "${e.host} answered, but it does not look like a Huawei HG panel. " +
                "Check the gateway address."
        is RouterException.HttpError ->
            "Router returned HTTP ${e.code}. Try connecting again."
        is RouterException.SchemeNotUnderstood ->
            "FiberDeck could not read this router's login scheme, so it " +
                "did NOT send a login attempt (your password was not " +
                "tried and cannot lock). Tap Copy login diagnostics " +
                "and send that text."
    }

    override fun onCleared() {
        stopTrafficPolling()
        cancelSpeedTest()
        stopPing()
        client?.close()
        super.onCleared()
    }
}
