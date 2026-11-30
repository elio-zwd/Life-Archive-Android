package com.elio.jianyu.skill.knowledge

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.nio.LongBuffer
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.FutureTask
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.math.sqrt

internal const val LOCAL_SKILL_ASSET_DIR = "skill_knowledge_local"
internal const val LOCAL_SKILL_MODEL_ID = "Xenova/bge-small-zh-v1.5@75c43b069aac4d136ba6bc1122f995fedcfd2781"
internal const val LOCAL_SKILL_MODEL_HASH = "b9837c19ce154ff0726d398ee77abbc03a7faf0476c6f93016c84e531be7ebb5"
internal const val LOCAL_SKILL_TOKENIZER_HASH = "48cea5d44424912a6fd1ea647bf4fe50b55ab8b1e5879c3275f80e339e8fae26"
internal const val LOCAL_SKILL_VECTOR_DIMENSION = 512
internal const val LOCAL_SKILL_QUERY_PREFIX = "为这个句子生成表示以用于检索相关文章："

/** 模型与会话只读，无需随见域数据库换代重载。推理超时由调用方取消。 */
internal class LocalSkillQueryEmbedder(assets: SkillKnowledgeAssetReader) : SkillKnowledgeQueryEmbedder {
    private val worker = ThreadPoolExecutor(
        1, 1, 20, TimeUnit.SECONDS, ArrayBlockingQueue(2),
        { task -> Thread(task, "jianyu-skill-embedding").apply { isDaemon = true } },
    ).apply { allowCoreThreadTimeOut(true) }
    private val tokenizer by lazy {
        val raw = assets.readBytes("$LOCAL_SKILL_ASSET_DIR/tokenizer.json")
        check(skillAssetSha256(raw) == LOCAL_SKILL_TOKENIZER_HASH) { "本地 tokenizer 校验失败" }
        SkillWordPieceTokenizer(raw.toString(Charsets.UTF_8))
    }
    private val environment by lazy { OrtEnvironment.getEnvironment() }
    private val session by lazy {
        val raw = assets.readBytes("$LOCAL_SKILL_ASSET_DIR/encoder.onnx")
        check(skillAssetSha256(raw) == LOCAL_SKILL_MODEL_HASH) { "本地模型校验失败" }
        OrtSession.SessionOptions().use { options ->
            options.setIntraOpNumThreads(4)
            options.setInterOpNumThreads(1)
            environment.createSession(raw, options)
        }
    }

    override suspend fun embed(
        sessionId: Long,
        currentUserInput: String,
        onAttemptStarted: suspend () -> Unit,
    ): FloatArray = suspendCancellableCoroutine { continuation ->
        val lock = Any()
        var activeRun: OrtSession.RunOptions? = null
        val task = FutureTask<Unit> {
            val result = runCatching {
                val ids = tokenizer.encode(LOCAL_SKILL_QUERY_PREFIX + currentUserInput.trim())
                val model = session
                OrtSession.RunOptions().use { run ->
                    synchronized(lock) {
                        if (!continuation.isActive) return@FutureTask
                        activeRun = run
                    }
                    try {
                        encode(model, ids, run)
                    } finally {
                        synchronized(lock) { activeRun = null }
                    }
                }
            }.recoverCatching { error ->
                if (error is LinkageError) throw IllegalStateException("本地推理库不可用", error)
                throw error
            }
            continuation.resumeWith(result)
        }
        continuation.invokeOnCancellation {
            synchronized(lock) { runCatching { activeRun?.setTerminate(true) } }
            task.cancel(false)
            worker.remove(task)
        }
        try {
            if (continuation.isActive) worker.execute(task)
        } catch (error: java.util.concurrent.RejectedExecutionException) {
            continuation.resumeWith(Result.failure(error))
        }
    }

    private fun encode(model: OrtSession, ids: LongArray, run: OrtSession.RunOptions): FloatArray {
        val shape = longArrayOf(1, ids.size.toLong())
        fun tensor(values: LongArray): OnnxTensor = OnnxTensor.createTensor(environment, LongBuffer.wrap(values), shape)
        return tensor(ids).use { tokens ->
            tensor(LongArray(ids.size) { 1L }).use { mask ->
                tensor(LongArray(ids.size)).use { types ->
                    val inputs = mapOf("input_ids" to tokens, "attention_mask" to mask, "token_type_ids" to types)
                    model.run(inputs, run).use { results ->
                        @Suppress("UNCHECKED_CAST")
                        val hidden = results[0].value as Array<Array<FloatArray>>
                        val cls = hidden.single().first()
                        val norm = sqrt(cls.sumOf { it.toDouble() * it })
                        check(cls.size == LOCAL_SKILL_VECTOR_DIMENSION && norm.isFinite() && norm > 0) {
                            "本地模型返回了无效向量"
                        }
                        FloatArray(cls.size) { (cls[it] / norm).toFloat() }
                    }
                }
            }
        }
    }
}

/** 与固定版本 BertNormalizer、BertPreTokenizer、WordPiece 及首尾标记保持一致。 */
internal class SkillWordPieceTokenizer(raw: String) {
    private val vocabulary = Json.parseToJsonElement(raw).jsonObject.getValue("model").jsonObject
        .getValue("vocab").jsonObject.mapValues { (_, value) -> value.jsonPrimitive.int.toLong() }
    private val special = listOf("[PAD]", "[UNK]", "[CLS]", "[SEP]", "[MASK]")

    fun encode(text: String): LongArray {
        val result = ArrayList<Long>(512)
        result.add(101L)
        val word = StringBuilder()
        fun flushWord() {
            if (word.isNotEmpty()) {
                val pieces = wordPieces(word.toString())
                result.addAll(pieces.take(511 - result.size))
                word.clear()
            }
        }
        var offset = 0
        while (offset < text.length && result.size < 511) {
            val specialToken = if (text[offset] == '[') special.firstOrNull { text.startsWith(it, offset) } else null
            if (specialToken != null) {
                flushWord()
                if (result.size < 511) result.add(vocabulary.getValue(specialToken))
                offset += specialToken.length
                continue
            }
            val point = text.codePointAt(offset)
            offset += Character.charCount(point)
            val type = Character.getType(point)
            when {
                point == 0x20 || point == 9 || point == 10 || point == 13 ||
                    type == Character.SPACE_SEPARATOR.toInt() -> flushWord()
                point == 0 || point == 0xfffd || type in controlTypes -> Unit
                isChinese(point) || isPunctuation(point, type) -> {
                    flushWord()
                    if (result.size < 511) result.add(vocabulary[String(Character.toChars(point))] ?: 100L)
                }
                else -> word.appendCodePoint(point)
            }
        }
        flushWord()
        result.add(102L)
        return result.toLongArray()
    }

    private fun wordPieces(word: String): List<Long> {
        val count = word.codePointCount(0, word.length)
        if (count > 100) return listOf(100L)
        val offsets = IntArray(count + 1) { word.offsetByCodePoints(0, it) }
        val pieces = ArrayList<Long>()
        var start = 0
        while (start < count) {
            var end = count
            var token: Long? = null
            while (end > start && token == null) {
                val value = word.substring(offsets[start], offsets[end])
                token = vocabulary[if (start == 0) value else "##$value"]
                if (token == null) end--
            }
            pieces.add(token ?: return listOf(100L))
            start = end
        }
        return pieces
    }

    private fun isChinese(value: Int): Boolean =
        value in 0x4e00..0x9fff || value in 0x3400..0x4dbf || value in 0x20000..0x2a6df ||
            value in 0x2a700..0x2b73f || value in 0x2b740..0x2b81f || value in 0x2b820..0x2ceaf ||
            value in 0xf900..0xfaff || value in 0x2f800..0x2fa1f

    private fun isPunctuation(value: Int, type: Int): Boolean =
        value in 33..47 || value in 58..64 || value in 91..96 || value in 123..126 || type in punctuationTypes

    private companion object {
        val controlTypes = setOf(Character.CONTROL.toInt(), Character.FORMAT.toInt(), Character.PRIVATE_USE.toInt(),
            Character.SURROGATE.toInt(), Character.UNASSIGNED.toInt())
        val punctuationTypes = setOf(
            Character.DASH_PUNCTUATION.toInt(), Character.START_PUNCTUATION.toInt(),
            Character.END_PUNCTUATION.toInt(), Character.CONNECTOR_PUNCTUATION.toInt(),
            Character.OTHER_PUNCTUATION.toInt(), Character.INITIAL_QUOTE_PUNCTUATION.toInt(),
            Character.FINAL_QUOTE_PUNCTUATION.toInt(),
        )
    }
}
