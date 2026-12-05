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

    init {
        val assets = context.assets
        val meta = Json.parseToJsonElement(assets.open("decision/meta.json").bufferedReader().readText()).jsonObject
        cases = meta.getValue("cases").jsonArray.map { it.jsonPrimitive.content }
        temperature = meta.getValue("case_temperature").jsonPrimitive.float
        val maxLen = meta["max_len"]?.jsonPrimitive?.content?.toIntOrNull() ?: 128
        tokenizer = WordPieceTokenizer(assets.open("decision/vocab.txt").bufferedReader().readLines(), maxLen)
        session = env.createSession(assets.open("decision/model.int8.onnx").readBytes(), OrtSession.SessionOptions())
    }

    @Synchronized
    override fun classify(text: String): List<Pair<String, Float>> {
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
                    Log.d("HelpAgentModel", "%.0f ms %s -> %s".format((System.nanoTime() - started) / 1e6, text.take(80), ranked.take(3)))
                    return ranked
                }
            }
        }
    }
}
