package com.neo.browser.engine

import java.io.InputStream

/** Optional host capability. The recipient owns the response until it is read or dismissed. */
interface EngineStreamDownloads {
    fun onStreamDownload(
        url: String,
        contentDisposition: String,
        mimeType: String,
        contentLength: Long,
        body: InputStream?
    )
}
