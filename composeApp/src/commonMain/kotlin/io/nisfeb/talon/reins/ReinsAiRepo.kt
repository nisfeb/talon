package io.nisfeb.talon.reins

import io.ktor.client.HttpClient
import io.nisfeb.talon.ai.AiProfile
import io.nisfeb.talon.ai.AiSettingsRepository
import io.nisfeb.talon.ai.ModelInfo
import io.nisfeb.talon.ai.REINS_PROVIDER
import io.nisfeb.talon.urbit.UrbitSession
import io.nisfeb.talon.util.Log
import io.nisfeb.talon.util.nowMs
import io.nisfeb.talon.util.runSuspendCatching
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableJob
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Discovery and inference routing repository for `%reins` on the active Urbit ship.
 *
 * Mirrors [io.nisfeb.talon.armillary.ArmillaryRepo]: probes `/~/scry/reins/dispatch.json`
 * and `/~/scry/reins/inventory*.json` over the owner's Eyre session, exposes
 * [availability] (`UNKNOWN` / `ABSENT` / `PRESENT` / `SIGNED_OUT`) and discovered
 * [models], keeps the `reins` provider row in [AiSettingsRepository] up to date when
 * enabled by the user, and constructs a [ReinsInferenceClient] for Eyre poke/SSE
 * inference turns.
 */
class ReinsAiRepo(
    private val http: HttpClient,
    private val scope: CoroutineScope,
    private val aiSettings: AiSettingsRepository? = null,
    private val sessionProvider: (() -> UrbitSession?)? = null,
    /** Optional channel factory override for unit tests without a live [UrbitSession]. */
    private val channelFactory: ReinsChannelFactory? = null,
    private val now: () -> Long = { nowMs() },
) {
    private val _availability = MutableStateFlow(ReinsAvailability.UNKNOWN)
    val availability: StateFlow<ReinsAvailability> = _availability.asStateFlow()

    private val _models = MutableStateFlow<List<ModelInfo>>(emptyList())
    val models: StateFlow<List<ModelInfo>> = _models.asStateFlow()

    private val _dispatch = MutableStateFlow<ReinsDispatch?>(null)
    val dispatch: StateFlow<ReinsDispatch?> = _dispatch.asStateFlow()

    private val _inventories = MutableStateFlow<Map<String, ReinsInventory>>(emptyMap())
    val inventories: StateFlow<Map<String, ReinsInventory>> = _inventories.asStateFlow()

    private val _heldHosts = MutableStateFlow<Set<String>>(emptySet())
    val heldHosts: StateFlow<Set<String>> = _heldHosts.asStateFlow()

    private val _deskProtocol = MutableStateFlow<Int?>(null)
    val deskProtocol: StateFlow<Int?> = _deskProtocol.asStateFlow()

    private val _refreshing = MutableStateFlow(false)
    val refreshing: StateFlow<Boolean> = _refreshing.asStateFlow()

    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error.asStateFlow()

    private var api: ReinsApi? = null
    private var shipUrl: String? = null
    private var ship: String? = null
    @kotlin.concurrent.Volatile private var resumedAtMs = 0L
    @kotlin.concurrent.Volatile private var generation = 0L
    private var attachJob: CompletableJob? = null
    private var refreshJob: Job? = null

    private val lock = Mutex()

    private fun launchRefresh(parent: CompletableJob) {
        refreshJob?.cancel()
        refreshJob = CoroutineScope(scope.coroutineContext + parent).launch { refresh() }
    }

    /** Attach to an authenticated ship and kick off an initial `%reins` probe. Idempotent unless [forceRefresh]. */
    fun attach(shipUrl: String, ship: String, forceRefresh: Boolean = false) {
        if (this.shipUrl == shipUrl && this.ship == ship) {
            if (forceRefresh) resumed(force = true)
            return
        }
        detach()
        generation++
        this.shipUrl = shipUrl
        this.ship = ship
        api = ReinsApi(http, shipUrl)
        resumedAtMs = now()
        val job = SupervisorJob(scope.coroutineContext[Job])
        attachJob = job
        launchRefresh(job)
    }

    fun detach() {
        generation++
        refreshJob?.cancel()
        refreshJob = null
        attachJob?.cancel()
        attachJob = null
        api = null
        shipUrl = null
        ship = null
        resumedAtMs = 0L
        _availability.value = ReinsAvailability.UNKNOWN
        _models.value = emptyList()
        _dispatch.value = null
        _inventories.value = emptyMap()
        _heldHosts.value = emptySet()
        _deskProtocol.value = null
        _refreshing.value = false
        _error.value = null
    }

    /** Re-probe `%reins` when returning to the foreground (rate-limited unless [force] is true). */
    fun resumed(force: Boolean = false) {
        val at = now()
        val parent = attachJob ?: return
        if (api == null || (!force && at - resumedAtMs < RESUME_GAP_MS)) return
        resumedAtMs = at
        launchRefresh(parent)
    }

    /**
     * Probe `%reins` dispatch and all reachable host inventories, updating
     * [availability], [models], and (if enabled) the `reins` provider row in
     * [aiSettings].
     *
     * Cancelled immediately if [detach] runs mid-flight so an old ship's probe
     * can never overwrite state after a ship switch.
     */
    suspend fun refresh(): Result<Unit> = lock.withLock {
        val gen = generation
        val a = api ?: return Result.failure(IllegalStateException("Not attached to a Groundwire node."))
        val ourShip = ship.orEmpty()
        val currentAttachJob = attachJob
        _refreshing.value = true
        try {
            try {
                coroutineScope {
                    val bodyJob = coroutineContext[Job]!!
                    val detachHandle = currentAttachJob?.invokeOnCompletion {
                        bodyJob.cancel(CancellationException("Detached from Groundwire node."))
                    }
                    try {
                        val probeResult = runSuspendCatching { a.probeDispatch() }
                        if (generation != gen) return@coroutineScope Result.failure(IllegalStateException("Detached from Groundwire node."))
                        val (avail, disp) = probeResult.getOrElse { err ->
                            _availability.value = ReinsAvailability.UNKNOWN
                            _error.value = err.message ?: "Could not reach your Groundwire node."
                            return@coroutineScope Result.failure(err)
                        }
                        _availability.value = avail

                        if (avail == ReinsAvailability.SIGNED_OUT) {
                            // Lapsed session cookie (401/403): preserve the user's Reins choice
                            // and surface a clear auth error instead of wiping the provider row.
                            _error.value = "Signed out of your Groundwire node. Sign in again to use %reins."
                            return@coroutineScope Result.failure(ReinsError.Refused(403, "signed out"))
                        }

                        _error.value = null
                        if (avail != ReinsAvailability.PRESENT || disp == null) {
                            // Do NOT wipe the shared `aiSettings` Reins provider row on 404:
                            // aiSettings is shared across ships, so switching to a secondary
                            // ship without `%reins` must preserve the user's choice for their
                            // primary ship while showing ABSENT for this ship.
                            _dispatch.value = null
                            _inventories.value = emptyMap()
                            _heldHosts.value = emptySet()
                            _deskProtocol.value = null
                            _models.value = emptyList()
                            return@coroutineScope Result.success(Unit)
                        }

                        // Best-effort scry of /devices.json for desk protocol version and per-host
                        // paused/draining states. Missing /devices.json degrades gracefully.
                        val devs = runSuspendCatching { a.devices() }
                            .onFailure { Log.i(TAG, "devices scry skipped: ${it.message}") }
                            .getOrNull()
                        if (generation != gen) return@coroutineScope Result.failure(IllegalStateException("Detached from Groundwire node."))
                        val proto = devs?.protocol
                        _deskProtocol.value = proto
                        val held = disp.heldHosts + devs?.heldHosts.orEmpty()
                        _heldHosts.value = held
                        _dispatch.value = disp

                        if (proto != null && proto < MIN_REINS_DESK_PROTOCOL) {
                            _inventories.value = emptyMap()
                            _models.value = emptyList()
                            val msg = "Your %reins desk (protocol $proto) is too old for Groundwire; " +
                                "update %reins to protocol $MIN_REINS_DESK_PROTOCOL or newer."
                            _error.value = msg
                            return@coroutineScope Result.failure(IllegalStateException(msg))
                        }

                        val orderedHosts = linkedMapOf<String, ReinsInventory>()

                        // Read local ship inventory first.
                        val localInv = runSuspendCatching { a.inventory(null) }
                            .onFailure { Log.i(TAG, "local inventory skipped: ${it.message}") }
                            .getOrNull()
                        if (generation != gen) return@coroutineScope Result.failure(IllegalStateException("Detached from Groundwire node."))

                        // Preserve dispatch.machines ranking order so preferred hosts come first.
                        for (machine in disp.machines) {
                            val host = machine.ship
                            if (host == ourShip && localInv != null) {
                                orderedHosts[host] = localInv
                            } else if (host !in orderedHosts) {
                                runSuspendCatching { a.inventory(host) }
                                    .onSuccess { inv -> if (inv != null) orderedHosts[host] = inv }
                                    .onFailure { Log.i(TAG, "inventory($host) skipped: ${it.message}") }
                                if (generation != gen) return@coroutineScope Result.failure(IllegalStateException("Detached from Groundwire node."))
                            }
                        }
                        // Include local ship if it wasn't in dispatch.machines (e.g. single-ship or older desk).
                        if (localInv != null && ourShip.isNotBlank() && ourShip !in orderedHosts) {
                            orderedHosts[ourShip] = localInv
                        }

                        val discovered = discoverReinsModels(orderedHosts, disp, heldHosts = held)
                        if (generation != gen) return@coroutineScope Result.failure(IllegalStateException("Detached from Groundwire node."))
                        _inventories.value = orderedHosts
                        _models.value = discovered
                        publishModels(discovered)
                        Result.success(Unit)
                    } finally {
                        detachHandle?.dispose()
                    }
                }
            } catch (c: CancellationException) {
                if (generation != gen && currentCoroutineContext().isActive) {
                    Result.failure(IllegalStateException("Detached from Groundwire node."))
                } else {
                    throw c
                }
            }
        } finally {
            if (generation == gen) _refreshing.value = false
        }
    }

    /**
     * Resolve which active host ship, harness agent, and model to target for a
     * Talon Reins [modelId] (e.g. `claude-code/claude-sonnet-5-5`).
     *
     * Paused and draining (`held`) hosts are skipped so starts are never routed
     * to a machine that will refuse them. `account` is intentionally omitted so
     * the target host's harness chooses its own default account rather than
     * failing with `unknown account` across machines with different account sets.
     */
    suspend fun resolveTarget(modelId: String): ReinsTarget {
        if (_dispatch.value == null && _inventories.value.isEmpty() && api != null) {
            refresh()
        }
        if (_availability.value == ReinsAvailability.ABSENT) {
            error("%reins is not installed on this Groundwire node.")
        }
        if (_availability.value == ReinsAvailability.SIGNED_OUT) {
            error("Signed out of your Groundwire node. Sign in again to use %reins.")
        }
        val proto = _deskProtocol.value
        if (proto != null && proto < MIN_REINS_DESK_PROTOCOL) {
            error(
                "Your %reins desk (protocol $proto) is too old for Groundwire; " +
                    "update %reins to protocol $MIN_REINS_DESK_PROTOCOL or newer.",
            )
        }
        val (agentId, model) = parseReinsModelRef(modelId)
        require(agentId in REINS_CHAT_AGENTS) {
            "Reins agent '$agentId' is not allowed for Groundwire chat."
        }
        val disp = _dispatch.value ?: ReinsDispatch()
        val invs = _inventories.value
        val held = _heldHosts.value + disp.heldHosts
        val activeInvs = invs.filterKeys { it !in held }

        val host = activeInvs.entries.firstOrNull { (_, inv) ->
            inv.isUp && inv.agents.any { it.id == agentId }
        }?.key
            ?: (if (agentId == "hermes") disp.hermes.firstOrNull { it.ship !in held }?.ship else null)
            ?: disp.defaults[""]?.takeIf { d ->
                (d.agent == agentId || d.agent.isBlank()) &&
                    d.host !in held &&
                    (invs.isEmpty() || invs[d.host]?.isUp == true)
            }?.host
            ?: activeInvs.entries.firstOrNull { (_, inv) -> inv.isUp }?.key
            ?: disp.machines.firstOrNull { m ->
                m.ship !in held && (invs.isEmpty() || invs[m.ship]?.isUp != false)
            }?.ship
            ?: ship?.takeIf { it.isNotBlank() && invs.isEmpty() && it !in held }
            ?: error("No active online Reins harness is available for $agentId.")

        return ReinsTarget(
            host = host,
            agentId = agentId,
            model = model,
            account = null,
        )
    }

    /**
     * Returns a [ReinsInferenceClient] bound to the active ship session, or null
     * if no ship is attached.
     */
    fun inferenceClient(): ReinsInferenceClient? {
        val currentShip = ship?.takeIf { it.isNotBlank() } ?: return null
        val factory = channelFactory
            ?: sessionProvider?.invoke()?.let { sess ->
                ReinsChannelFactory { UrbitReinsChannelTransport(sess.openChannel()) }
            }
            ?: return null
        return ReinsInferenceClient(
            ourShip = { currentShip },
            channelFactory = factory,
            targetResolver = ::resolveTarget,
        )
    }

    /** Number of active (non-held) fleet hosts whose Reins harness is currently up. */
    fun onlineHostCount(): Int = _inventories.value.entries.count { (host, inv) ->
        inv.isUp && host !in _heldHosts.value
    }

    /**
     * Update the `reins` provider row's discovered model list and base URL,
     * only if the user has already added/enabled Reins in their AI profile.
     */
    private fun publishModels(models: List<ModelInfo>) {
        val ai = aiSettings ?: return
        val profile: AiProfile = ai.state.value.savedProfile ?: return
        val row = profile.provider(REINS_PROVIDER) ?: return
        val base = shipUrl?.trim()?.trimEnd('/')?.ifBlank { null }
        val next = row.copy(baseUrl = base, models = models)
        val updated = profile.copy(providers = profile.providers.map { if (it.id == REINS_PROVIDER) next else it })
        if (updated != profile) ai.setProfile(updated)
    }

    companion object {
        private const val TAG = "ReinsAiRepo"
        const val RESUME_GAP_MS = 60_000L
    }
}
