package edu.aub.helpagent.platform

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import edu.aub.helpagent.core.data.ConfigJson
import edu.aub.helpagent.core.model.ContactAttempt
import edu.aub.helpagent.core.model.Helper
import edu.aub.helpagent.core.model.IncidentState
import edu.aub.helpagent.core.model.Observation
import edu.aub.helpagent.core.model.Task
import edu.aub.helpagent.core.ports.Persistence
import kotlinx.serialization.builtins.ListSerializer

/**
 * Incident store on SQLite. The full state is written as one JSON row (the source of truth for
 * restore) plus normalised tables (observations, tasks, contact_attempts, helpers) that mirror it
 * for inspection with `adb shell sqlite3` and for the final report. Every save is one transaction.
 */
class SqlitePersistence(context: Context) : Persistence {

    private val helper = object : SQLiteOpenHelper(context, "incident.db", null, 1) {
        override fun onCreate(db: SQLiteDatabase) {
            db.execSQL("CREATE TABLE incident (id TEXT PRIMARY KEY, json TEXT NOT NULL, updated_at INTEGER NOT NULL)")
            db.execSQL("CREATE TABLE observations (id TEXT PRIMARY KEY, incident_id TEXT, ts INTEGER, source TEXT, field TEXT, value TEXT, text TEXT, confirmed INTEGER)")
            db.execSQL("CREATE TABLE tasks (id TEXT PRIMARY KEY, incident_id TEXT, title TEXT, assignee TEXT, status TEXT, updated_at INTEGER, source TEXT)")
            db.execSQL("CREATE TABLE contact_attempts (id TEXT PRIMARY KEY, incident_id TEXT, contact_id TEXT, started_at INTEGER, result TEXT, eta_min INTEGER)")
            db.execSQL("CREATE TABLE helpers (id TEXT PRIMARY KEY, incident_id TEXT, name TEXT, joined_at INTEGER, last_heartbeat INTEGER, status TEXT)")
        }
        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {}
    }

    private val serializer = IncidentState.serializer()

    override fun load(): IncidentState? {
        helper.readableDatabase.rawQuery("SELECT json FROM incident ORDER BY updated_at DESC LIMIT 1", null).use { c ->
            if (!c.moveToFirst()) return null
            return runCatching { ConfigJson.json.decodeFromString(serializer, c.getString(0)) }.getOrNull()
        }
    }

    override fun save(state: IncidentState) {
        val db = helper.writableDatabase
        db.beginTransaction()
        try {
            db.insertWithOnConflict("incident", null, ContentValues().apply {
                put("id", state.incidentId); put("json", ConfigJson.json.encodeToString(serializer, state)); put("updated_at", System.currentTimeMillis())
            }, SQLiteDatabase.CONFLICT_REPLACE)
            mirror(db, state)
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    private fun mirror(db: SQLiteDatabase, s: IncidentState) {
        val inc = s.incidentId
        db.delete("observations", "incident_id=?", arrayOf(inc))
        for (o: Observation in s.observations) db.insert("observations", null, ContentValues().apply {
            put("id", o.id); put("incident_id", inc); put("ts", o.timestamp); put("source", o.source.name)
            put("field", o.field); put("value", o.value); put("text", o.text); put("confirmed", if (o.confirmed) 1 else 0)
        })
        db.delete("tasks", "incident_id=?", arrayOf(inc))
        for (t: Task in s.tasks) db.insert("tasks", null, ContentValues().apply {
            put("id", t.id); put("incident_id", inc); put("title", t.title); put("assignee", t.assignee)
            put("status", t.status.name); put("updated_at", t.updatedAt); put("source", t.source)
        })
        db.delete("contact_attempts", "incident_id=?", arrayOf(inc))
        for (a: ContactAttempt in s.contactAttempts) db.insert("contact_attempts", null, ContentValues().apply {
            put("id", a.id); put("incident_id", inc); put("contact_id", a.contactId); put("started_at", a.startedAt)
            put("result", a.result.name); put("eta_min", a.etaMin)
        })
        db.delete("helpers", "incident_id=?", arrayOf(inc))
        for (h: Helper in s.helpers) db.insert("helpers", null, ContentValues().apply {
            put("id", h.id); put("incident_id", inc); put("name", h.name); put("joined_at", h.joinedAt)
            put("last_heartbeat", h.lastHeartbeat); put("status", h.status.name)
        })
    }

    override fun clear() {
        val db = helper.writableDatabase
        for (t in listOf("incident", "observations", "tasks", "contact_attempts", "helpers")) db.delete(t, null, null)
    }
}
