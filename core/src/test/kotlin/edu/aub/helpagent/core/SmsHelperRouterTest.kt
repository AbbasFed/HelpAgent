package edu.aub.helpagent.core

import edu.aub.helpagent.core.data.ConfigLoader
import edu.aub.helpagent.core.eval.TEST_SETTINGS
import edu.aub.helpagent.core.events.Event
import edu.aub.helpagent.core.helpers.SmsHelperProtocol
import edu.aub.helpagent.core.helpers.SmsHelperRouter
import edu.aub.helpagent.core.helpers.SmsHelperRouter.Action
import edu.aub.helpagent.core.model.Helper
import edu.aub.helpagent.core.model.HelperSessionInfo
import edu.aub.helpagent.core.model.HelperStatus
import edu.aub.helpagent.core.model.IncidentPhase
import edu.aub.helpagent.core.model.IncidentState
import edu.aub.helpagent.core.model.Task
import edu.aub.helpagent.core.model.TaskStatus
import edu.aub.helpagent.core.store.IncidentCodec
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** What happens to each incoming text message. Pure: the incident record in, actions out. */
class SmsHelperRouterTest {
    private val policy = ConfigLoader.fromResources(TEST_SETTINGS).policy
    private val rami = "+96171000001"
    private val ramiId = SmsHelperProtocol.helperId(rami)

    // Starting state: an incident with the helper session open (the code is on the screen).
    private val session = HelperSessionInfo("sms", "", "sms:+96176000000", 0L, 1)
    private var state = IncidentState("inc-1", 0L, helperSession = session)
    private val router = SmsHelperRouter({ state }, { policy })

    private fun joined(vararg tasks: Task) {
        state = state.copy(helpers = listOf(Helper(ramiId, "Rami", 0, 0, HelperStatus.ACTIVE)), tasks = tasks.toList())
    }

    private fun task(id: String, assignee: String?, status: TaskStatus = TaskStatus.PENDING) = Task(id, "Bring the first-aid kit", assignee, status, 0, "assign")
    private fun sends(actions: List<Action>) = actions.filterIsInstance<Action.Send>()
    private fun events(actions: List<Action>) = actions.filterIsInstance<Action.Submit>().map { it.event }

    @Test
    fun `texts from people who did not join are ignored and never answered`() {
        for (body in listOf("1", "2", "hello", "STOP", "Your parcel is waiting")) {
            assertTrue(router.onIncoming("+96170111222", body).isEmpty(), "acted on '$body' from a stranger")
        }
    }

    @Test
    fun `JOIN welcomes a new helper once and reports the join`() {
        val first = router.onIncoming("+961 71 000 001", "JOIN Rami")
        assertEquals(listOf(Event.HelperJoined(ramiId, "Rami")), events(first))
        assertEquals(listOf(Action.Send(rami, SmsHelperProtocol.welcome())), sends(first))
        joined()
        val again = router.onIncoming(rami, "join")
        assertTrue(sends(again).isEmpty(), "welcome sent twice")
        assertEquals(1, events(again).size)
    }

    @Test
    fun `a JOIN without a name gets a neutral name, not the full phone number`() {
        val e = events(router.onIncoming(rami, "JOIN")).single() as Event.HelperJoined
        assertEquals("Helper 0001", e.name)
    }

    @Test
    fun `a reply only ever updates that helper's own open task`() {
        joined(task("t-other", "sms:+96171000002"), task("t-mine", ramiId))
        val a = router.onIncoming(rami, "2")
        assertEquals(listOf(Event.HelperUpdate(ramiId, "t-mine", TaskStatus.DONE)), events(a))
        assertEquals(listOf(SmsHelperProtocol.ack(TaskStatus.DONE)), sends(a).map { it.text })
    }

    @Test
    fun `a reply with no open task changes nothing and says so`() {
        joined(task("t-done", ramiId, TaskStatus.DONE))
        val a = router.onIncoming(rami, "1")
        assertTrue(events(a).isEmpty(), "a finished task was reopened by a late reply")
        assertEquals(listOf(SmsHelperRouter.NO_TASK), sends(a).map { it.text })
    }

    @Test
    fun `after leaving, a helper's texts are ignored`() {
        joined(task("t-mine", ramiId))
        assertEquals(listOf(Event.HelperLeft(ramiId)), events(router.onIncoming(rami, "0")))
        state = state.copy(helpers = state.helpers.map { it.copy(status = HelperStatus.LEFT) })
        assertTrue(router.onIncoming(rami, "2").isEmpty())
    }

    @Test
    fun `emergency numbers and short codes are never helpers and never texted`() {
        for (n in listOf("112", "140", "911", "1234", "+961112")) {
            assertTrue(router.onIncoming(n, "JOIN").isEmpty(), "treated $n as a helper")
            assertNull(router.assignment(SmsHelperProtocol.helperId(n), "t1", "Bring water"))
        }
    }

    @Test
    fun `nothing is acted on after the incident is handed over`() {
        joined(task("t-mine", ramiId))
        state = state.copy(phase = IncidentPhase.HANDED_OVER)
        assertTrue(router.onIncoming(rami, "2").isEmpty())
        assertTrue(router.onIncoming("+96170111222", "JOIN").isEmpty())
    }

    @Test
    fun `with no helper session open, no text is acted on or answered, even from a helper who joined`() {
        joined(task("t-mine", ramiId))
        state = state.copy(helperSession = null)
        for (body in listOf("JOIN", "JOIN Rami", "1", "2", "0", "hello")) {
            assertTrue(router.onIncoming(rami, body).isEmpty(), "acted on '$body' with the helper session closed")
            assertTrue(router.onIncoming("+96170111222", body).isEmpty())
        }
    }

    @Test
    fun `after the app restarts, a helper's reply still reaches the right task`() {
        joined(task("t-mine", ramiId))
        // The app is closed and reopened: only the saved record is left; a brand new router reads it.
        val reloaded = IncidentCodec.decode(IncidentCodec.encode(state))!!
        val fresh = SmsHelperRouter({ reloaded }, { policy })
        assertEquals(listOf(Event.HelperUpdate(ramiId, "t-mine", TaskStatus.DONE)), events(fresh.onIncoming("0096171000001", "done")))
    }

    @Test
    fun `an assignment text carries only the task title, and only to helpers who joined by text`() {
        val send = router.assignment(ramiId, "t1", "Bring the first-aid kit")!!
        assertEquals(rami, send.number)
        assertEquals(SmsHelperProtocol.task("Bring the first-aid kit"), send.text)
        assertNull(router.assignment("h-3", "t1", "Bring the first-aid kit"), "a Wi-Fi helper got a text")
        assertNull(router.assignment(ramiId, null, null))
    }
}
