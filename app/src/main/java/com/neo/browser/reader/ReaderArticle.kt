package com.neo.browser.reader

import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

internal data class ReaderLink(val start: Int, val end: Int, val url: String)
internal data class ReaderBlock(
    val kind: String, val text: String, val links: List<ReaderLink>, val image: String?
)
internal data class ReaderArticle(
    val url: String, val title: String, val byline: String, val published: String,
    val site: String, val blocks: List<ReaderBlock>
)

internal data class ArticleMetrics(val textLen: Int, val imgCount: Int, val readable: Boolean) {
    val isLongForm: Boolean get() = textLen > 1000 || (textLen >= 200 && imgCount <= 3)
}

/** Platform-neutral decoding for Gecko's JSON strings and WebView's JS result. */
internal object ArticleDecoder {
    private val kinds = setOf("paragraph", "heading", "quote", "code", "list", "caption", "image")
    private val inlineImage = Regex("^data:image/(?:jpeg|png|webp|gif);base64,", RegexOption.IGNORE_CASE)

    private fun json(raw: String?): JsonObject? {
        if (raw.isNullOrBlank() || raw.length > 1_500_000) return null
        return runCatching { JsonParser.parseString(raw).asJsonObject }.getOrNull()
    }

    private fun JsonObject.string(key: String) = get(key)
        ?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString.orEmpty()

    private fun JsonObject.array(key: String): Sequence<JsonElement> =
        get(key)?.takeIf { it.isJsonArray }?.asJsonArray?.asSequence() ?: emptySequence()

    fun metrics(raw: String?): ArticleMetrics? {
        val data = json(raw) ?: return null
        val length = data["textLen"]?.toString()?.toIntOrNull() ?: return null
        val images = data["imgCount"]?.toString()?.toIntOrNull() ?: return null
        if (length < 0 || images < 0) return null
        return ArticleMetrics(length, images, data["readable"]?.toString() == "true")
    }

    fun article(raw: String?, url: String, title: String): ReaderArticle? {
        val data = json(raw) ?: return null
        val source = url.toHttpUrlOrNull() ?: return null
        val blocks = data.array("blocks").filter { it.isJsonObject }.mapNotNull { item ->
            val block = item.asJsonObject
            val kind = block.string("kind").takeIf { it in kinds } ?: return@mapNotNull null
            val text = block.string("text")
            if (kind == "image") {
                val image = block.string("image")
                if (image.length > 960_000 || !inlineImage.containsMatchIn(image)) return@mapNotNull null
                return@mapNotNull ReaderBlock(kind, text, emptyList(), image)
            }
            if (text.isBlank()) return@mapNotNull null
            val links = block.array("links").filter { it.isJsonObject }.mapNotNull link@ { it ->
                val link = it.asJsonObject
                val start = link["start"]?.toString()?.toIntOrNull() ?: return@link null
                val end = link["end"]?.toString()?.toIntOrNull() ?: return@link null
                if (start < 0 || start >= end || end > text.length) return@link null
                val target = link.string("url").toHttpUrlOrNull() ?: return@link null
                ReaderLink(start, end, target.toString())
            }.toList()
            ReaderBlock(kind, text, links, null)
        }.toList()
        if (blocks.none { it.kind != "image" && it.text.isNotBlank() }) return null
        return ReaderArticle(
            url, data.string("title").trim().ifBlank { title.ifBlank { source.host } }.take(512),
            data.string("byline").trim().take(256), data.string("published").trim().take(80),
            data.string("site").trim().take(128), blocks
        )
    }
}
