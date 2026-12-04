package edu.aub.helpagent.core.eval

import edu.aub.helpagent.core.agent.AgentLoop
import edu.aub.helpagent.core.agent.LlmClient
import edu.aub.helpagent.core.agent.MemoryStepLogger
import edu.aub.helpagent.core.agent.PromptBuilder
import edu.aub.helpagent.core.agent.StepLogger
import edu.aub.helpagent.core.baseline.RuleBasedController
import edu.aub.helpagent.core.coordinator.Controller
import edu.aub.helpagent.core.coordinator.IncidentCoordinator
import edu.aub.helpagent.core.data.AppConfig
import edu.aub.helpagent.core.data.ConfigLoader
import edu.aub.helpagent.core.data.Settings
import edu.aub.helpagent.core.events.Event
import edu.aub.helpagent.core.policy.PolicyEngine
import edu.aub.helpagent.core.ports.Clock
import edu.aub.helpagent.core.ports.CounterIdGenerator
import edu.aub.helpagent.core.ports.DialResult
import edu.aub.helpagent.core.ports.Dialer
import edu.aub.helpagent.core.ports.HelperHub
import edu.aub.helpagent.core.ports.IdGenerator
import edu.aub.helpagent.core.ports.HelperSessionStart
import edu.aub.helpagent.core.ports.InMemoryPersistence
import edu.aub.helpagent.core.ports.LocationFix
import edu.aub.helpagent.core.ports.LocationProvider
import edu.aub.helpagent.core.ports.Persistence
import edu.aub.helpagent.core.ports.Scheduler
import edu.aub.helpagent.core.ports.SignalMonitor
import edu.aub.helpagent.core.ports.Speaker
import edu.aub.helpagent.core.store.IncidentStore
import edu.aub.helpagent.core.tools.ActionValidator
import edu.aub.helpagent.core.tools.ToolContext
import edu.aub.helpagent.core.tools.ToolExecutor
import edu.aub.helpagent.core.tools.ToolRegistry

/**
 * Fake implementations of every port. Used by the JVM unit tests and by the scenario runner
 * (so they live in main, not test).
 */

class FakeClock(var nowMs: Long = 1_700_000_000_000L) : Clock {
    override fun now(): Long = nowMs
    fun advance(ms: Long) { nowMs += ms }
}

class FakeLocationProvider(var fix: LocationFix? = null) : LocationProvider {
    var calls = 0
    override suspend fun currentFix(): LocationFix? { calls++; return fix }
}

class FakeDialer(var fail: String? = null) : Dialer {
    val dialed = mutableListOf<String>()
    override fun dial(number: String): DialResult {
        dialed += number
        return fail?.let { DialResult.Failed(it) } ?: DialResult.Initiated
    }
}

class FakeSpeaker : Speaker {
    val spoken = mutableListOf<String>()
    /** Each stop() is recorded as the number of sentences spoken before it, so a test can see what it cut. */
    val stops = mutableListOf<Int>()
    override fun speak(text: String) { spoken += text }
    override fun stop() { stops += spoken.size }
    val last: String? get() = spoken.lastOrNull()
}

class FakeSignal(var available: Boolean = true) : SignalMonitor {
    override fun cellularAvailable() = available
}

/** Records scheduled items; tests fire them manually by submitting events. */
class FakeScheduler : Scheduler {
    var retry: Pair<Long, String?>? = null
    val timers = linkedMapOf<String, Long>()
    var cancelRetryCalls = 0
    override fun scheduleRetry(dueAtMillis: Long, contactId: String?) { retry = dueAtMillis to contactId }
    override fun cancelRetry() { retry = null; cancelRetryCalls++ }
    override fun scheduleTimer(timerId: String, endsAtMillis: Long) { timers[timerId] = endsAtMillis }
    override fun cancelTimer(timerId: String) { timers.remove(timerId) }
    override fun cancelAll() { retry = null; timers.clear() }
}

class FakeHelperHub(var available: Boolean = true) : HelperHub {
    var running = false
    val assignments = mutableListOf<Triple<String, String?, String?>>()
    var wanted = 0
    override fun isRunning() = running
    override fun start(): HelperSessionStart? = if (!available) null else { running = true; HelperSessionStart("HelpAgent-1234", "pass1234", "http://192.168.43.1:8080/") }
    override fun stop() { running = false }
    override fun pushAssignment(helperId: String, taskId: String?, taskTitle: String?) { assignments += Triple(helperId, taskId, taskTitle) }
    override fun announceWanted(n: Int) { wanted = n }
}

val TEST_SETTINGS = Settings(testNumbers = mapOf("test1" to "+96170000001", "test2" to "+96170000002", "test3" to "+96170000003"), explainFirst = false)

/** Everything wired together on fakes. `llm == null` -> baseline B. */
class Harness(
    val config: AppConfig = ConfigLoader.fromResources(TEST_SETTINGS),
    val persistence: Persistence = InMemoryPersistence(),
    val llm: LlmClient? = edu.aub.helpagent.core.agent.FakeLlmClient(),
    val clock: FakeClock = FakeClock(),
    extraLogger: StepLogger? = null,
    /** Lets a test run the coordinator with a specific controller (e.g. the guided agent the app uses). */
    controllerFactory: ((Harness) -> Controller)? = null,
    val ids: IdGenerator = CounterIdGenerator(),
) {
    val speaker = FakeSpeaker()
    val location = FakeLocationProvider()
    val dialer = FakeDialer()
    val signal = FakeSignal()
    val scheduler = FakeScheduler()
    val helperHub = FakeHelperHub()
    val store = IncidentStore(persistence, clock, ids)
    val policy = PolicyEngine(config)
    val registryAndSession = ToolRegistry.standard(config, speaker)
    val registry = registryAndSession.first
    val handover = registryAndSession.second
    val ctx = ToolContext(store, config, policy, clock, ids, location, dialer, speaker, signal, scheduler, helperHub)
    val validator = ActionValidator(registry)
    val executor = ToolExecutor(registry, validator, ctx)
    val stepLogger = MemoryStepLogger()
    val prompts = PromptBuilder(config, registry)
    val controller: Controller = controllerFactory?.invoke(this) ?: llm?.let {
        val logger: StepLogger = if (extraLogger != null) object : StepLogger {
            override fun log(record: edu.aub.helpagent.core.agent.StepRecord) { stepLogger.log(record); extraLogger.log(record) }
        } else stepLogger
        AgentLoop(it, prompts, executor, ctx, logger, config.policy.maxAgentStepsPerEvent)
    } ?: RuleBasedController(ctx, executor)
    val coordinator = IncidentCoordinator(ctx, executor, handover, { controller })

    val fakeLlm: edu.aub.helpagent.core.agent.FakeLlmClient get() = llm as edu.aub.helpagent.core.agent.FakeLlmClient
    val state get() = store.current

    suspend fun send(e: Event) = coordinator.process(e)
    suspend fun start() = send(Event.Start())
}
