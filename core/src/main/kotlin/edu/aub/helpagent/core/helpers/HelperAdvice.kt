package edu.aub.helpagent.core.helpers

import edu.aub.helpagent.core.data.AppConfig
import edu.aub.helpagent.core.model.Helper
import edu.aub.helpagent.core.model.HelperStatus
import edu.aub.helpagent.core.model.IncidentPhase
import edu.aub.helpagent.core.model.IncidentState
import edu.aub.helpagent.core.model.Task
import edu.aub.helpagent.core.model.TaskStatus

/**
 * When a bystander could help. Some jobs are meant for someone other than the user (cards marked
 * "forHelpers", e.g. going to the street to guide the responders); the user stays with the person.
 * Deterministic, from the record only.
 */
object HelperAdvice {
    /** The first job for a helper that nobody has taken yet, or null. */
    fun waitingTask(s: IncidentState, config: AppConfig): Task? {
        if (s.phase != IncidentPhase.ACTIVE) return null
        val helperCards = config.cards.cards.filter { it.forHelpers }.map { it.id }.toSet()
        val gone = s.helpers.filter { it.status == HelperStatus.LEFT }.map { it.id }.toSet()
        return s.tasks.firstOrNull { t ->
            t.cardId in helperCards && t.status != TaskStatus.DONE &&
                // "Find phone signal" no longer applies once the signal is back.
                !(t.cardId == "no_signal" && s.signalAvailable) &&
                (t.assignee == null || t.assignee == "user" || t.assignee in gone)
        }
    }

    /** A helper who joined, has not left, and has no unfinished job. */
    fun freeHelper(s: IncidentState): Helper? {
        val busy = s.tasks.filter { it.status != TaskStatus.DONE }.mapNotNull { it.assignee }.toSet()
        return s.helpers.firstOrNull { it.status != HelperStatus.LEFT && it.id !in busy }
    }

    fun job(task: Task): String = task.title.replaceFirstChar { it.lowercase() }
}
