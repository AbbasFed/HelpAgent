package edu.aub.helpagent.core.data

import java.io.File

/**
 * The editable data files live in core/src/main/resources/data/ so the app, the JVM tests and the
 * scenario runner all read the same copies. The app may override settings (allow-list, mode).
 */
object ConfigLoader {
    const val DIRECTORY = "data/directory.json"
    const val LANDMARKS = "data/landmarks.json"
    const val CARDS = "data/cards.json"
    const val POLICY = "data/policy.json"
    const val SETTINGS = "data/settings.json"

    fun resource(path: String): String =
        ConfigLoader::class.java.classLoader.getResourceAsStream(path)?.bufferedReader()?.readText()
            ?: error("missing resource $path")

    fun fromResources(settingsOverride: Settings? = null): AppConfig {
        val cfg = ConfigJson.parseConfig(resource(DIRECTORY), resource(LANDMARKS), resource(CARDS), resource(POLICY), resource(SETTINGS))
        return if (settingsOverride != null) cfg.copy(settings = settingsOverride) else cfg
    }

    fun fromDirectory(dir: File, settingsOverride: Settings? = null): AppConfig {
        fun read(n: String) = File(dir, n).readText()
        val cfg = ConfigJson.parseConfig(read("directory.json"), read("landmarks.json"), read("cards.json"), read("policy.json"), read("settings.json"))
        return if (settingsOverride != null) cfg.copy(settings = settingsOverride) else cfg
    }
}
