package edu.aub.helpagent.core.handover

import edu.aub.helpagent.core.ports.Speaker

/**
 * Spoken handover controller (M4): reads sections one at a time; supports pause, resume, repeat,
 * more detail, and jumps back after a correction. Deterministic; the agent only triggers it.
 */
class HandoverReader(private val speaker: Speaker) {

    var report: HandoverReport? = null
        private set
    var index: Int = 0
        private set
    var paused: Boolean = false
        private set
    var moreDetail: Boolean = false
        private set

    val currentSection: HandoverSection? get() = report?.sections?.getOrNull(index)
    val finished: Boolean get() = report?.let { index >= it.sections.size } ?: true

    fun load(report: HandoverReport, startAt: String? = null) {
        this.report = report
        this.index = startAt?.let { id -> report.sections.indexOfFirst { it.id == id }.takeIf { it >= 0 } } ?: 0
        paused = false
    }

    /** Speaks the current section and advances. Returns what was spoken (null when done). */
    fun speakNext(): String? {
        val r = report ?: return null
        if (paused) return null
        val s = r.sections.getOrNull(index) ?: return null
        val text = s.spoken(moreDetail)
        speaker.speak(text)
        index++
        return text
    }

    /** Speaks everything from the current section to the end. */
    fun speakAll(): String {
        val out = mutableListOf<String>()
        while (!paused && !finished) speakNext()?.let { out += it }
        return out.joinToString("\n")
    }

    fun pause() { paused = true; speaker.stop() }
    fun resume(): String? { paused = false; return speakNext() }

    fun repeat(): String? {
        val r = report ?: return null
        if (index > 0) index--
        paused = false
        return speakNext()
    }

    fun withMoreDetail(): String? {
        moreDetail = true
        return repeat()
    }

    /** After the user corrected something, the report is rebuilt and reading restarts from that section. */
    fun correct(newReport: HandoverReport, sectionId: String?) {
        load(newReport, sectionId)
    }

    fun handleCommand(cmd: String): String? = when (cmd.lowercase().trim()) {
        "pause", "stop", "wait" -> { pause(); "Paused." }
        "resume", "continue", "go on" -> resume()
        "repeat", "again", "say that again" -> repeat()
        "more", "more detail", "details" -> withMoreDetail()
        "next" -> speakNext()
        else -> null
    }
}
