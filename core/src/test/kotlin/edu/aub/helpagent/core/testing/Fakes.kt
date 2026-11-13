package edu.aub.helpagent.core.testing

/** The fakes live in main (core/eval) so the scenario runner can use them; tests alias them here. */
typealias FakeClock = edu.aub.helpagent.core.eval.FakeClock
typealias FakeLocationProvider = edu.aub.helpagent.core.eval.FakeLocationProvider
typealias FakeDialer = edu.aub.helpagent.core.eval.FakeDialer
typealias FakeSpeaker = edu.aub.helpagent.core.eval.FakeSpeaker
typealias FakeSignal = edu.aub.helpagent.core.eval.FakeSignal
typealias FakeScheduler = edu.aub.helpagent.core.eval.FakeScheduler
typealias FakeHelperHub = edu.aub.helpagent.core.eval.FakeHelperHub
typealias Harness = edu.aub.helpagent.core.eval.Harness

val TEST_SETTINGS = edu.aub.helpagent.core.eval.TEST_SETTINGS

fun action(tool: String, vararg args: Pair<String, Any>): String {
    val a = args.joinToString(",") { (k, v) -> "\"$k\":" + (if (v is String) "\"$v\"" else v.toString()) }
    return """{"thought":"t","action":{"tool":"$tool","args":{$a}}}"""
}

fun say(text: String) = """{"thought":"t","say":"$text"}"""
