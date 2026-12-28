package com.neo.browser.engine

/** Optional tab capability. Returns an article probe or full article as JSON, or null on failure. */
interface EngineArticleReader {
    fun readArticle(extract: Boolean, callback: (String?) -> Unit)
}
