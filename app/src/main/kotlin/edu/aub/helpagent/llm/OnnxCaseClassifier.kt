package edu.aub.helpagent.llm

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.util.Log
import edu.aub.helpagent.core.guidance.CaseClassifier
import edu.aub.helpagent.core.guidance.WordPieceTokenizer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.float
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.nio.LongBuffer
import kotlin.math.exp

/**
 * The decision model on the phone: assets/decision/model.int8.onnx (trained by ml/train.py), its vocab.txt and
 * meta.json (case ids and calibration temperature). Runs offline on the CPU in tens of milliseconds.
 */
class OnnxCaseClassifier(context: Context) : CaseClassifier {
    private val env = OrtEnvironment.getEnvironment()
    private val session: OrtSession
    private val tokenizer: WordPieceTokenizer
    private val cases: List<String>
    private val temperature: Float
    /** Multi-label output (newer models): one yes/no per case, with a lower line for the urgent ones. */
    private val multiCases: List<String>
    private val multiLine: Float
    private val urgentLine: Float
    private val urgent: Set<String>

    init {
        val assets = context.assets
        val meta = Json.parseToJsonElement(assets.open("decision/meta.json").bufferedReader().readText()).jsonObject
        cases = meta.getValue("cases").jsonArray.map { it.jsonPrimitive.content }
        temperature = meta.getValue("case_temperature").jsonPrimitive.float
        multiCases = meta["multi_cases"]?.jsonArray?.map { it.jsonPrimitive.content } ?: emptyList()
        multiLine = meta["multi_threshold"]?.jsonPrimitive?.content?.toFloatOrNull() ?: 0.5f
        urgentLine = meta["multi_urgent_threshold"]?.jsonPrimitive?.content?.toFloatOrNull() ?: 0.3f
        urgent = meta["urgent"]?.jsonArray?.map { it.jsonPrimitive.content }?.toSet()
            // the cases marked urgent in ml/data/cases (the 0.3 line was tuned with these)
            ?: setOf("allergic_reaction", "asthma", "chest_pain", "choking", "diabetic", "drowning", "eye_injury", "heat_illness",
                "heavy_bleeding", "not_breathing", "poisoning", "seizure", "stroke", "unresponsive")
        val maxLen = meta["max_len"]?.jsonPrimitive?.content?.toIntOrNull() ?: 128
        tokenizer = WordPieceTokenizer(assets.open("decision/vocab.txt").bufferedReader().readLines(), maxLen)
        session = env.createSession(assets.open("decision/model.int8.onnx").readBytes(), OrtSession.SessionOptions())
    }

    private var lastText: String? = null
    private var last: Pair<List<Pair<String, Float>>, List<Pair<String, Float>>> = emptyList<Pair<String, Float>>() to emptyList()

    override fun classify(text: String) = run(text).first

    override fun several(text: String) = run(text).second

    @Synchronized
    private fun run(text: String): Pair<List<Pair<String, Float>>, List<Pair<String, Float>>> {
        if (text == lastText) return last
        val started = System.nanoTime()
        val ids = tokenizer.encode(text).map { it.toLong() }.toLongArray()
        val shape = longArrayOf(1, ids.size.toLong())
        OnnxTensor.createTensor(env, LongBuffer.wrap(ids), shape).use { inputIds ->
            OnnxTensor.createTensor(env, LongBuffer.wrap(LongArray(ids.size) { 1L }), shape).use { mask ->
                session.run(mapOf("input_ids" to inputIds, "attention_mask" to mask)).use { out ->
                    @Suppress("UNCHECKED_CAST")
                    val logits = (out.get("case_logits").get().value as Array<FloatArray>)[0]
                    val scaled = logits.map { it / temperature }
                    val max = scaled.max()
                    val e = scaled.map { exp((it - max).toDouble()) }
                    val sum = e.sum()
                    val ranked = cases.indices.map { cases[it] to (e[it] / sum).toFloat() }.sortedByDescending { it.second }
                    @Suppress("UNCHECKED_CAST")
                    val multi = if (multiCases.isEmpty()) emptyList() else out.get("multi_logits").map { m ->
                        val z = (m.value as Array<FloatArray>)[0]
                        multiCases.indices.map { multiCases[it] to (1 / (1 + exp(-z[it].toDouble()))).toFloat() }
                            .filter { (c, p) -> p >= if (c in urgent) urgentLine else multiLine }.sortedByDescending { it.second }
                    }.orElse(emptyList())
                    Log.d("HelpAgentModel", "%.0f ms %s -> %s multi %s".format((System.nanoTime() - started) / 1e6, text.take(80), ranked.take(3), multi))
                    last = ranked to multi; lastText = text
                    return last
                }
            }
        }
    }
}
