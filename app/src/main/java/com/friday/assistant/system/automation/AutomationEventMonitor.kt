package com.friday.assistant.system.automation

import android.Manifest
import android.app.Activity
import android.app.Application
import android.bluetooth.*
import android.content.*
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.net.*
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.CalendarContract
import androidx.core.content.ContextCompat
import com.friday.assistant.core.automation.*
import com.friday.assistant.settings.SettingsRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class AutomationEventMonitor @Inject constructor(
    @ApplicationContext private val context: Context,
    private val store: AutomationStore,
    private val settings: SettingsRepository,
    private val source: AutomationContextSource,
    private val voice: AutomationVoiceGateway
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val started = AtomicBoolean()
    private val sampleMutex = Mutex()
    private var debounce: Job? = null
    private val receivers = mutableListOf<BroadcastReceiver>()
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    private var observer: ContentObserver? = null
    @Volatile private var enabledRules = emptyList<AutomationRule>()
    @Volatile private var paused = true

    fun start() {
        if (!started.compareAndSet(false, true)) return
        voice.register { utterance ->
            if (paused) false else {
                val matched = enabledRules.filter { (it.trigger as? AutomationTrigger.VoicePhrase)?.let { trigger ->
                    AutomationEventPolicy.phraseMatches(trigger.phrase, utterance) } == true }
                matched.forEach { rule ->
                    scope.launch { sampleMutex.withLock { runCatching { observeAndQueue(rule, "voice:" + UUID.randomUUID()) } } }
                }
                matched.isNotEmpty()
            }
        }
        (context.applicationContext as Application).registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            private val active = AtomicInteger()
            override fun onActivityStarted(activity: Activity) { source.foreground = active.incrementAndGet() > 0; requestSample() }
            override fun onActivityStopped(activity: Activity) { source.foreground = active.decrementAndGet().coerceAtLeast(0) > 0 }
            override fun onActivityResumed(activity: Activity) { requestRefresh() }
            override fun onActivityCreated(activity: Activity, state: Bundle?) {}
            override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) {}
            override fun onActivityPaused(activity: Activity) {}
            override fun onActivityDestroyed(activity: Activity) {}
        })
        launchSafely {
            combine(store.observeRules().map { rules -> rules.map { listOf(it.id, it.instanceId, it.revision, it.enabled,
                it.executionCount >= it.maxExecutions) } }.distinctUntilChanged(),
                settings.settings.map { Triple(it.privateMode, it.automationsSuspended, it.automationResumeAfterMs) }
                    .distinctUntilChanged()) { _, _ -> Unit }
                .collect { try { refresh() } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) {} }
        }
    }

    private fun requestRefresh() { launchSafely { refresh() } }
    private fun launchSafely(block: suspend () -> Unit): Job = scope.launch {
        try { block() } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) {}
    }
    private fun requestSample() {
        debounce?.cancel()
        debounce = launchSafely { delay(350); sampleAll() }
    }

    private suspend fun refresh() {
        // Registration happens on main; observers perform no provider/database work on callback threads.
        val mode = settings.settings.first()
        val rules = store.observeRules().first()
        paused = mode.privateMode || mode.automationsSuspended
        enabledRules = rules.filter { !paused && eligible(it) && AutomationEventPolicy.supports(it.trigger) }
        withContext(Dispatchers.Main.immediate) {
            receivers.forEach { runCatching { context.unregisterReceiver(it) } }; receivers.clear()
            networkCallback?.let { callback -> runCatching { context.getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(callback) } }
            networkCallback = null
            observer?.let { context.contentResolver.unregisterContentObserver(it) }; observer = null
            if (enabledRules.isNotEmpty()) registerObservers()
        }
        requestSample()
    }

    private fun registerObservers() {
        if (enabledRules.any { it.trigger is AutomationTrigger.BatteryBelow }) register(
            IntentFilter(Intent.ACTION_BATTERY_CHANGED), ContextCompat.RECEIVER_NOT_EXPORTED)
        if (enabledRules.any { it.trigger is AutomationTrigger.WifiConnected }) {
            val callback = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) { requestSample() }
                override fun onLost(network: Network) { requestSample() }
                override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) { requestSample() }
            }
            runCatching {
                context.getSystemService(ConnectivityManager::class.java).registerNetworkCallback(
                    NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build(), callback)
                networkCallback = callback
            }
        }
        if (enabledRules.any { it.trigger is AutomationTrigger.BluetoothConnected } && granted(Manifest.permission.BLUETOOTH_CONNECT)) {
            // These are protected Android broadcasts from the Bluetooth system process. Extras are ignored;
            // delivery only requests a fresh permission-checked profile query.
            val filter = IntentFilter().apply {
                addAction(BluetoothDevice.ACTION_ACL_CONNECTED); addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED)
                addAction(BluetoothAdapter.ACTION_STATE_CHANGED)
                addAction(BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED)
                addAction(BluetoothHeadset.ACTION_CONNECTION_STATE_CHANGED)
                addAction(BluetoothLeAudio.ACTION_LE_AUDIO_CONNECTION_STATE_CHANGED)
            }
            register(filter, ContextCompat.RECEIVER_EXPORTED)
        }
        val watched = mutableListOf<Uri>()
        if (enabledRules.any { it.trigger is AutomationTrigger.CalendarBefore } && granted(Manifest.permission.READ_CALENDAR))
            watched += CalendarContract.Events.CONTENT_URI
        enabledRules.mapNotNull { (it.trigger as? AutomationTrigger.DownloadedPdf)?.treeUri }.distinct().forEach { raw ->
            val tree = Uri.parse(raw)
            if (context.contentResolver.persistedUriPermissions.any { it.isReadPermission && it.uri == tree }) watched += tree
        }
        if (watched.isNotEmpty()) {
            val watcher = object : ContentObserver(Handler(Looper.getMainLooper())) {
                override fun onChange(selfChange: Boolean) { requestSample() }
            }
            watched.forEach { uri -> runCatching { context.contentResolver.registerContentObserver(uri, true, watcher) } }
            observer = watcher
        }
    }

    private fun register(filter: IntentFilter, flags: Int) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) { if (filter.hasAction(intent.action)) requestSample() }
        }
        runCatching { ContextCompat.registerReceiver(context, receiver, filter, flags); receivers += receiver }
    }

    suspend fun sampleAll() = withContext(Dispatchers.IO) {
        sampleMutex.withLock {
            val mode = settings.settings.first()
            if (mode.privateMode || mode.automationsSuspended) return@withLock
            val rules = store.observeRules().first().filter { eligible(it) && AutomationEventPolicy.supports(it.trigger) }
            for (rule in rules) {
                currentCoroutineContext().ensureActive()
                val current = store.getRule(rule.id) ?: continue
                if (!eligible(current) || !AutomationEventPolicy.supports(current.trigger)) continue
                val observed = source.sample(current) ?: continue
                observeAndQueue(current, observed.token)
            }
        }
    }

    private suspend fun observeAndQueue(rule: AutomationRule, token: String?) {
        val now = System.currentTimeMillis()
        val ref = store.observeEvent(rule.id, rule.instanceId, rule.revision, token, now)
        if (ref != null) AutomationScheduler.enqueue(context, ref)
        else {
            // Recover an edge checkpoint committed immediately before process death/queue failure.
            val current = store.getRule(rule.id) ?: return
            val cursor = current.eventCursor
            val at = cursor.pendingAtMs ?: return
            val key = cursor.pendingKey ?: return
            if (cursor.token != token) return
            if (now - at !in 0..AutomationSchedulePolicy.deliveryWindowMs(current.trigger)) return
            if (store.recentRuns(current.id, 1).firstOrNull()?.occurrenceKey == key) return
            val pending = AutomationWorkReference(current.id, current.instanceId, current.revision, at, key)
            if (AutomationEventPolicy.pendingMatches(current, pending)) AutomationScheduler.enqueue(context, pending)
        }
    }

    private fun eligible(rule: AutomationRule) = rule.enabled && rule.executionCount < rule.maxExecutions &&
        rule.expiresAtMs?.let { it > System.currentTimeMillis() } != false
    private fun granted(permission: String) = ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
}
