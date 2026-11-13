package edu.aub.helpagent.core.agent

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File

/** One line per agent step (section 6 logging). */
@Serializable
data class StepRecord(
    val ts: Long,
    val incidentId: String,
    val event: String,
    val step: Int,
    val promptChars: Int,
    val output: String,
    val parse: String,
    val validation: String,
    val tool: String? = null,
    val toolOk: Boolean? = null,
    val llmLatencyMs: Long,
    val toolLatencyMs: Long = 0,
    val llm: String,
)

interface StepLogger {
    fun log(record: StepRecord)
}

object NoopStepLogger : StepLogger {
    override fun log(record: StepRecord) {}
}

class MemoryStepLogger : StepLogger {
    val records = mutableListOf<StepRecord>()
    override fun log(record: StepRecord) { records += record }
}

/** Appends JSONL to a file. Used by the app (files dir) and by the scenario runner. */
class JsonlStepLogger(private val file: File, private val mirror: StepLogger? = null) : StepLogger {
    private val json = Json { encodeDefaults = true }
    override fun log(record: StepRecord) {
        file.parentFile?.mkdirs()
        file.appendText(json.encodeToString(record) + "\n")
        mirror?.log(record)
    }
}
