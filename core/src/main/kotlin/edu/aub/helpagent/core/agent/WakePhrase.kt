package edu.aub.helpagent.core.agent

/**
 * The spoken phrase that starts an incident without opening the app: "Help me, agent".
 * Only those three words, in that order, count; the rest of the sentence is ignored. A false
 * start is harmless (nobody is called until the user describes what happened) but it should
 * still be rare, so near misses such as "help me with the agent" do not count.
 */
object WakePhrase {
    const val PHRASE = "Help me, agent"

    private val AGENT = setOf("agent", "agents")

    fun matches(heard: String): Boolean {
        val w = heard.lowercase().replace(Regex("[^a-z']+"), " ").trim().split(' ').filter { it.isNotEmpty() }
        return (0..w.size - 3).any { i -> w[i] == "help" && w[i + 1] == "me" && w[i + 2] in AGENT }
    }
}
