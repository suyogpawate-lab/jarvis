package com.example.rag

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Xml
import com.example.voice.MirageVisionEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import org.xmlpull.v1.XmlPullParser
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.util.Locale
import java.util.zip.Inflater
import java.util.zip.ZipInputStream
import kotlin.math.ln

data class RagDocument(
    val id: Long,
    val name: String,
    val mimeType: String,
    val chunkCount: Int,
    val charCount: Int,
    val addedAtMs: Long
)

data class RagSearchHit(
    val documentId: Long,
    val documentName: String,
    val chunkNo: Int,
    val content: String,
    val score: Double
)

data class RagIngestResult(
    val status: String,
    val documentName: String,
    val chunkCount: Int,
    val message: String
)

/**
 * 100% standalone native Android port of JARVIS `knowledge_hub/app.py` Local RAG engine
 * (ZERO Termux, ZERO Flask, ZERO external storage permissions).
 *
 * Features:
 *  - On-device SQLite document + chunk store with SHA-256 deduplication
 *  - Exact 1200-char / 150-char overlap chunking (`split_chunks`)
 *  - Native parsers for TXT, MD, CSV, JSON, code files, DOCX (`word/document.xml`), and PDF streams
 *  - True BM25 + exact-phrase hybrid ranking over all local chunks
 *  - Automatic RAG grounding context injection for JARVIS chat, voice, bubble, and WhatsApp replies
 */
class LocalRagKnowledgeHub(
    private val context: Context,
    private val mirageVision: MirageVisionEngine? = null
) {

    private val dbHelper = KnowledgeDbHelper(context.applicationContext)
    private val _documents = MutableStateFlow<List<RagDocument>>(emptyList())
    val documentsFlow: StateFlow<List<RagDocument>> = _documents.asStateFlow()

    init {
        refreshDocumentsSync()
    }

    fun currentDocuments(): List<RagDocument> = _documents.value

    suspend fun refreshDocuments() = withContext(Dispatchers.IO) {
        refreshDocumentsSync()
    }

    private fun refreshDocumentsSync() {
        val list = mutableListOf<RagDocument>()
        val db = dbHelper.readableDatabase
        db.rawQuery(
            """
            SELECT d.id, d.name, d.mime_type, d.char_count, d.added_at, COUNT(c.id) AS chunk_cnt
            FROM documents d
            LEFT JOIN chunks c ON c.document_id = d.id
            GROUP BY d.id
            ORDER BY d.id DESC
            """.trimIndent(),
            null
        ).use { cursor ->
            while (cursor.moveToNext()) {
                list.add(
                    RagDocument(
                        id = cursor.getLong(0),
                        name = cursor.getString(1),
                        mimeType = cursor.getString(2) ?: "text/plain",
                        charCount = cursor.getInt(3),
                        addedAtMs = cursor.getLong(4),
                        chunkCount = cursor.getInt(5)
                    )
                )
            }
        }
        _documents.value = list
    }

    /**
     * Imports a file selected via Android's zero-permission Document Picker (`OpenDocument`).
     */
    suspend fun importDocumentUri(uri: Uri): Result<RagIngestResult> = withContext(Dispatchers.IO) {
        runCatching {
            val resolver = context.contentResolver
            val displayName = resolveDisplayName(uri)
            val mimeType = resolver.getType(uri) ?: "application/octet-stream"
            val rawBytes = resolver.openInputStream(uri)?.use { input ->
                val out = ByteArrayOutputStream()
                val buf = ByteArray(16 * 1024)
                var total = 0
                while (true) {
                    val read = input.read(buf)
                    if (read <= 0) break
                    total += read
                    if (total > MAX_FILE_BYTES) {
                        error("File exceeds 20 MB Local RAG import limit.")
                    }
                    out.write(buf, 0, read)
                }
                out.toByteArray()
            } ?: error("Could not read selected file.")

            val ext = displayName.substringAfterLast('.', "").lowercase(Locale.US)
            val extracted = extractTextFromBytes(rawBytes, ext, mimeType)
            if (extracted.isBlank()) {
                error("No searchable text could be extracted from $displayName.")
            }

            indexTextInternal(
                name = displayName,
                mimeType = mimeType,
                text = extracted,
                rawDigestSource = rawBytes
            )
        }
    }

    /**
     * Adds a quick text note or pasted knowledge snippet directly into Local RAG.
     */
    suspend fun addNote(title: String, body: String): Result<RagIngestResult> = withContext(Dispatchers.IO) {
        runCatching {
            val cleanTitle = title.trim().ifEmpty { "Note ${System.currentTimeMillis() % 10000}" }
            val cleanBody = body.trim()
            require(cleanBody.isNotEmpty()) { "Note content cannot be empty." }
            val finalName = if (cleanTitle.contains('.')) cleanTitle else "$cleanTitle.md"
            indexTextInternal(
                name = finalName,
                mimeType = "text/markdown",
                text = cleanBody,
                rawDigestSource = "$finalName\n$cleanBody".toByteArray(Charsets.UTF_8)
            )
        }
    }

    suspend fun deleteDocument(documentId: Long) = withContext(Dispatchers.IO) {
        val db = dbHelper.writableDatabase
        db.beginTransaction()
        try {
            db.delete("chunks", "document_id = ?", arrayOf(documentId.toString()))
            db.delete("documents", "id = ?", arrayOf(documentId.toString()))
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        refreshDocumentsSync()
    }

    /**
     * Searches all indexed chunks using BM25 + exact-phrase hybrid ranking.
     */
    suspend fun search(query: String, limit: Int = 6): List<RagSearchHit> = withContext(Dispatchers.IO) {
        searchSync(query, limit)
    }

    /**
     * Formats top matching Local RAG excerpts for automatic injection into JARVIS / WhatsApp AI prompts.
     */
    suspend fun buildRagPromptContext(query: String, maxHits: Int = 4): String = withContext(Dispatchers.IO) {
        val hits = searchSync(query, maxHits)
        if (hits.isEmpty()) return@withContext ""
        buildString {
            append("Relevant excerpts from the user's on-device Local RAG Knowledge Hub:\n")
            hits.forEach { hit ->
                val snippet = if (hit.content.length > 650) hit.content.take(650) + "…" else hit.content
                append("- [${hit.documentName} #${hit.chunkNo + 1}]: ").append(snippet).append('\n')
            }
        }.trim()
    }

    private fun indexTextInternal(
        name: String,
        mimeType: String,
        text: String,
        rawDigestSource: ByteArray
    ): RagIngestResult {
        val digest = sha256Hex(rawDigestSource)
        val db = dbHelper.writableDatabase

        db.rawQuery("SELECT id, name FROM documents WHERE digest = ?", arrayOf(digest)).use { c ->
            if (c.moveToFirst()) {
                val existingName = c.getString(1)
                return RagIngestResult(
                    status = "already_exists",
                    documentName = existingName,
                    chunkCount = 0,
                    message = "\"$existingName\" is already indexed in Local RAG."
                )
            }
        }

        val chunks = splitChunks(text, size = 1200, overlap = 150)
        if (chunks.isEmpty()) {
            error("Document produced 0 searchable chunks.")
        }

        db.beginTransaction()
        try {
            val docValues = ContentValues().apply {
                put("name", name.take(160))
                put("digest", digest)
                put("mime_type", mimeType)
                put("char_count", text.length)
                put("added_at", System.currentTimeMillis())
            }
            val docId = db.insertOrThrow("documents", null, docValues)
            chunks.forEachIndexed { idx, part ->
                val cv = ContentValues().apply {
                    put("document_id", docId)
                    put("chunk_no", idx)
                    put("content", part)
                }
                db.insertOrThrow("chunks", null, cv)
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }

        refreshDocumentsSync()
        return RagIngestResult(
            status = "indexed",
            documentName = name,
            chunkCount = chunks.size,
            message = "Indexed \"$name\" (${chunks.size} chunks) into Local RAG."
        )
    }

    private fun searchSync(query: String, limit: Int): List<RagSearchHit> {
        val cleanQuery = query.trim().lowercase(Locale.US)
        if (cleanQuery.length < 2) return emptyList()

        val rawTerms = tokenize(cleanQuery)
        val terms = rawTerms.filter { it.length >= 2 && it !in STOP_WORDS }.ifEmpty { rawTerms }
        if (terms.isEmpty()) return emptyList()

        data class RawChunk(
            val docId: Long,
            val docName: String,
            val chunkNo: Int,
            val content: String,
            val lowerContent: String,
            val tokens: List<String>,
            val termFreqs: Map<String, Int>
        )

        val allChunks = mutableListOf<RawChunk>()
        val db = dbHelper.readableDatabase
        db.rawQuery(
            """
            SELECT c.document_id, d.name, c.chunk_no, c.content
            FROM chunks c
            JOIN documents d ON d.id = c.document_id
            """.trimIndent(),
            null
        ).use { cursor ->
            while (cursor.moveToNext()) {
                val content = cursor.getString(3)
                val lower = content.lowercase(Locale.US)
                val toks = tokenize(lower)
                val tf = HashMap<String, Int>(toks.size)
                toks.forEach { t -> tf[t] = (tf[t] ?: 0) + 1 }
                allChunks.add(
                    RawChunk(
                        docId = cursor.getLong(0),
                        docName = cursor.getString(1),
                        chunkNo = cursor.getInt(2),
                        content = content,
                        lowerContent = lower,
                        tokens = toks,
                        termFreqs = tf
                    )
                )
            }
        }
        if (allChunks.isEmpty()) return emptyList()

        val n = allChunks.size.toDouble()
        val avgLen = allChunks.sumOf { it.tokens.size }.toDouble().coerceAtLeast(1.0) / n

        // Document frequency per query term (including prefix/filename match)
        val df = HashMap<String, Int>()
        terms.distinct().forEach { term ->
            var count = 0
            allChunks.forEach { ch ->
                if ((ch.termFreqs[term] ?: 0) > 0 || ch.docName.lowercase(Locale.US).contains(term)) {
                    count++
                }
            }
            df[term] = count
        }

        val k1 = 1.5
        val b = 0.75
        val scored = mutableListOf<RagSearchHit>()

        allChunks.forEach { ch ->
            var score = 0.0
            var matchedUnique = 0
            val dl = ch.tokens.size.toDouble().coerceAtLeast(1.0)
            val lowerName = ch.docName.lowercase(Locale.US)

            terms.distinct().forEach { term ->
                val exactTf = ch.termFreqs[term] ?: 0
                val partialTf = if (exactTf == 0 && term.length >= 4 && ch.lowerContent.contains(term)) 1 else 0
                val tfVal = (exactTf + partialTf * 0.5)
                if (tfVal > 0.0) {
                    matchedUnique++
                    val docFreq = (df[term] ?: 0).toDouble()
                    val idf = ln(((n - docFreq + 0.5) / (docFreq + 0.5)) + 1.0)
                    score += idf * ((tfVal * (k1 + 1.0)) / (tfVal + k1 * (1.0 - b + b * (dl / avgLen))))
                }
                if (lowerName.contains(term)) {
                    score += 1.2
                    if (tfVal == 0.0) matchedUnique++
                }
            }

            if (matchedUnique > 0) {
                // Exact phrase bonus
                if (cleanQuery.length >= 4 && ch.lowerContent.contains(cleanQuery)) {
                    score += 3.0
                }
                // Multi-term coverage boost
                val coverage = matchedUnique.toDouble() / terms.distinct().size.toDouble()
                score *= (0.65 + 0.35 * coverage)

                if (score >= 0.45) {
                    scored.add(
                        RagSearchHit(
                            documentId = ch.docId,
                            documentName = ch.docName,
                            chunkNo = ch.chunkNo,
                            content = ch.content,
                            score = score
                        )
                    )
                }
            }
        }

        return scored
            .sortedByDescending { it.score }
            .take(limit.coerceIn(1, 12))
    }

    private fun resolveDisplayName(uri: Uri): String {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) {
                val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (idx >= 0) {
                    val found = c.getString(idx)
                    if (!found.isNullOrBlank()) return found
                }
            }
        }
        return uri.lastPathSegment?.substringAfterLast('/')?.ifBlank { "document.txt" } ?: "document.txt"
    }

    private suspend fun extractTextFromBytes(bytes: ByteArray, ext: String, mimeType: String): String {
        return when {
            ext == "docx" || mimeType.contains("wordprocessingml", ignoreCase = true) ->
                extractDocxText(bytes)
            ext == "pdf" || mimeType.equals("application/pdf", ignoreCase = true) -> {
                // OCRia handles document text/layout; Mirage adds page-level visual semantics.
                // Both run locally and sequentially, sharing the single app Mirage worker.
                val ocrText = runCatching { OcriaNanoParser.parse(context, bytes) }
                    .getOrDefault("")
                    .ifBlank { extractPdfText(bytes) }
                val visualText = describePdfWithMirage(bytes)
                listOf(ocrText, visualText).filter { it.isNotBlank() }.joinToString("\n\n")
            }
            ext in setOf("jpg", "jpeg", "png", "webp", "bmp", "gif") || mimeType.startsWith("image/") -> {
                val ocrText = runCatching { OcriaNanoParser.parse(context, bytes) }.getOrDefault("")
                val visualText = describeImageWithMirage(bytes, "Imported image")
                listOf(ocrText, visualText).filter { it.isNotBlank() }.joinToString("\n\n")
            }
            else ->
                String(bytes, Charsets.UTF_8)
                    .replace("\u0000", " ")
                    .trim()
        }
    }

    /**
     * Runs Mirage on up to eight PDF pages, one at a time, keeping bitmap memory bounded.
     * OCRia remains responsible for document OCR and table/layout extraction.
     */
    private suspend fun describePdfWithMirage(bytes: ByteArray): String {
        if (mirageVision == null) return ""
        val tempPdf = File(context.cacheDir, "jarvis-rag-${System.nanoTime()}.pdf")
        return try {
            tempPdf.writeBytes(bytes)
            ParcelFileDescriptor.open(tempPdf, ParcelFileDescriptor.MODE_READ_ONLY).use { descriptor ->
                PdfRenderer(descriptor).use { renderer ->
                    val pageDescriptions = ArrayList<String>()
                    val pageLimit = minOf(renderer.pageCount, 8)
                    for (index in 0 until pageLimit) {
                        val page = renderer.openPage(index)
                        try {
                            val scale = minOf(1.0, 1024.0 / maxOf(page.width, page.height).toDouble())
                            val width = (page.width * scale).toInt().coerceAtLeast(1)
                            val height = (page.height * scale).toInt().coerceAtLeast(1)
                            val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                            try {
                                page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                                val output = ByteArrayOutputStream()
                                bitmap.compress(Bitmap.CompressFormat.JPEG, 82, output)
                                val description = describeImageWithMirage(output.toByteArray(), "PDF page ${index + 1}")
                                if (description.isNotBlank()) pageDescriptions.add(description)
                            } finally {
                                bitmap.recycle()
                            }
                        } finally {
                            page.close()
                        }
                    }
                    pageDescriptions.joinToString("\n\n")
                }
            }
        } catch (_: Exception) {
            // Keep document OCR/native extraction usable when a PDF page cannot be rendered.
            ""
        } finally {
            tempPdf.delete()
        }
    }

    private suspend fun describeImageWithMirage(bytes: ByteArray, label: String): String {
        val engine = mirageVision ?: return ""
        val result = engine.analyze(bytes).getOrNull() ?: return ""
        val keys = listOf("reasoning", "scene", "objects", "regions", "text", "relations", "events")
        val sections = keys.mapNotNull { key ->
            val value = result.opt(key) ?: return@mapNotNull null
            if (value == org.json.JSONObject.NULL || value.toString() in setOf("[]", "{}", "")) null
            else "${key.uppercase(Locale.US)}: ${value.toString().take(2800)}"
        }
        if (sections.isEmpty()) return ""
        return "[MIRAGE VISUAL ANALYSIS — ${label}]\n" + sections.joinToString("\n")
    }

    /**
     * Exact native Android port of `knowledge_hub/app.py` DOCX XML extraction (`word/document.xml`).
     */
    private fun extractDocxText(bytes: ByteArray): String {
        ZipInputStream(ByteArrayInputStream(bytes)).use { zis ->
            while (true) {
                val entry = zis.nextEntry ?: break
                if (entry.name == "word/document.xml") {
                    val xmlBytes = zis.readBytes()
                    val parser = Xml.newPullParser()
                    parser.setInput(ByteArrayInputStream(xmlBytes), "UTF-8")
                    val out = StringBuilder()
                    var event = parser.eventType
                    var insideText = false
                    while (event != XmlPullParser.END_DOCUMENT) {
                        when (event) {
                            XmlPullParser.START_TAG -> {
                                val local = parser.name.substringAfter(':')
                                if (local == "t") insideText = true
                            }
                            XmlPullParser.TEXT -> {
                                if (insideText) out.append(parser.text)
                            }
                            XmlPullParser.END_TAG -> {
                                val local = parser.name.substringAfter(':')
                                if (local == "t") insideText = false
                                if (local == "p") out.append('\n')
                            }
                        }
                        event = parser.next()
                    }
                    return out.toString().trim()
                }
            }
        }
        return ""
    }

    /**
     * Pure-Kotlin lightweight PDF text extractor supporting uncompressed & FlateDecode content streams
     * (`Tj`, `TJ`, literal parentheses strings) without adding heavy multi-MB third-party jars.
     */
    private fun extractPdfText(bytes: ByteArray): String {
        val rawLatin = String(bytes, Charsets.ISO_8859_1)
        val out = StringBuilder()

        // 1. Decompress FlateDecode streams and extract PDF text operators
        val streamRegex = Regex("""stream\r?\n(.*?)\r?\nendstream""", setOf(RegexOption.DOT_MATCHES_ALL))
        for (m in streamRegex.findAll(rawLatin)) {
            val streamStr = m.groupValues[1]
            val streamBytes = streamStr.toByteArray(Charsets.ISO_8859_1)
            val decoded = tryInflate(streamBytes) ?: streamBytes
            val content = String(decoded, Charsets.ISO_8859_1)
            if (content.contains("BT") && (content.contains("Tj") || content.contains("TJ"))) {
                extractPdfOperators(content, out)
            }
        }

        // 2. Fallback: direct text operators outside compressed streams
        if (out.length < 30) {
            extractPdfOperators(rawLatin, out)
        }

        return out.toString()
            .replace(Regex("""[ \t]{2,}"""), " ")
            .replace(Regex("""\n{3,}"""), "\n\n")
            .trim()
    }

    private fun tryInflate(input: ByteArray): ByteArray? {
        return runCatching {
            val inflater = Inflater()
            inflater.setInput(input)
            val out = ByteArrayOutputStream()
            val buf = ByteArray(8192)
            while (!inflater.finished()) {
                val count = inflater.inflate(buf)
                if (count <= 0) {
                    if (inflater.needsInput() || inflater.needsDictionary()) break
                } else {
                    out.write(buf, 0, count)
                    if (out.size() > 8 * 1024 * 1024) break
                }
            }
            inflater.end()
            out.toByteArray().takeIf { it.isNotEmpty() }
        }.getOrNull()
    }

    private fun extractPdfOperators(stream: String, out: StringBuilder) {
        val btRegex = Regex("""BT(.*?)ET""", setOf(RegexOption.DOT_MATCHES_ALL))
        val literalRegex = Regex("""\(([^()\\]*(?:\\.[^()\\]*)*)\)""")
        for (bt in btRegex.findAll(stream)) {
            val block = bt.groupValues[1]
            var appendedAny = false
            for (lit in literalRegex.findAll(block)) {
                val unescaped = lit.groupValues[1]
                    .replace("\\n", "\n")
                    .replace("\\r", "\r")
                    .replace("\\t", "\t")
                    .replace("\\(", "(")
                    .replace("\\)", ")")
                    .replace("\\\\", "\\")
                val printable = unescaped.filter { it == '\n' || it == '\t' || it.code in 32..126 }
                if (printable.isNotBlank()) {
                    out.append(printable)
                    appendedAny = true
                }
            }
            if (appendedAny) out.append('\n')
        }
    }

    private fun splitChunks(text: String, size: Int = 1200, overlap: Int = 150): List<String> {
        val normalized = text.replace(Regex("""\s+"""), " ").trim()
        if (normalized.isEmpty()) return emptyList()
        val chunks = mutableListOf<String>()
        var start = 0
        while (start < normalized.length) {
            val end = (start + size).coerceAtMost(normalized.length)
            val part = normalized.substring(start, end).trim()
            if (part.isNotEmpty()) chunks.add(part)
            if (end >= normalized.length) break
            start = (start + size - overlap).coerceAtLeast(start + 1)
        }
        return chunks
    }

    private fun tokenize(text: String): List<String> =
        TOKEN_REGEX.findAll(text).map { it.value }.toList()

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private class KnowledgeDbHelper(context: Context) :
        SQLiteOpenHelper(context, "jarvis_knowledge_hub.db", null, 1) {

        override fun onCreate(db: SQLiteDatabase) {
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS documents (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    name TEXT NOT NULL,
                    digest TEXT UNIQUE NOT NULL,
                    mime_type TEXT,
                    char_count INTEGER NOT NULL DEFAULT 0,
                    added_at INTEGER NOT NULL
                )
                """.trimIndent()
            )
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS chunks (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    document_id INTEGER NOT NULL,
                    chunk_no INTEGER NOT NULL,
                    content TEXT NOT NULL,
                    FOREIGN KEY(document_id) REFERENCES documents(id) ON DELETE CASCADE
                )
                """.trimIndent()
            )
            db.execSQL("CREATE INDEX IF NOT EXISTS idx_chunks_doc_id ON chunks(document_id)")
        }

        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
    }

    companion object {
        private const val MAX_FILE_BYTES = 20 * 1024 * 1024
        private val TOKEN_REGEX = Regex("""[a-z0-9]+""")

        // Matches _STOP in suyogpawate-lab/jarvis knowledge_hub/app.py
        private val STOP_WORDS = setOf(
            "the", "and", "for", "you", "your", "can", "could", "would", "please",
            "send", "share", "give", "get", "have", "has", "that", "this", "with",
            "from", "pic", "photo", "photos", "picture", "pictures", "image",
            "images", "file", "files", "doc", "document", "documents", "copy",
            "bhej", "bhejo", "mujhe", "hai", "kya", "tum", "aap", "what", "about",
            "tell", "show", "find", "search", "look", "into"
        )
    }
}
