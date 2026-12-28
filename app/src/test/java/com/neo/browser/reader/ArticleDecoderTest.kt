package com.neo.browser.reader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ArticleDecoderTest {
    private val url = "https://news.example.test/articles/123"

    @Test fun preservesChineseMetadataAndBlockOrder() {
        val raw = """{
            "title":"  城市里的鸟  ","byline":" 林晓 ","published":"2026-06-01","site":"自然笔记",
            "blocks":[
                {"kind":"heading","text":"清晨"},
                {"kind":"paragraph","text":"窗外有两只麻雀。"},
                {"kind":"quote","text":"啾啾！"}
            ]
        }"""
        val article = requireNotNull(ArticleDecoder.article(raw, url, "标签标题"))
        assertEquals(url, article.url)
        assertEquals("城市里的鸟", article.title)
        assertEquals("林晓", article.byline)
        assertEquals("2026-06-01", article.published)
        assertEquals("自然笔记", article.site)
        assertEquals(listOf("heading", "paragraph", "quote"), article.blocks.map { it.kind })
        assertEquals("窗外有两只麻雀。", article.blocks[1].text)
    }

    @Test fun keepsValidUtf16LinksAndDropsBadRangesAndNonWebTargets() {
        val raw = """{"blocks":[{"kind":"paragraph","text":"📖原文","links":[
            {"start":-1,"end":2,"url":"$url"},
            {"start":0,"end":5,"url":"$url"},
            {"start":3,"end":3,"url":"$url"},
            {"start":3,"end":2,"url":"$url"},
            {"start":0,"end":2,"url":"file:///book.txt"},
            {"start":2,"end":4,"url":"$url"}
        ]}]}"""
        val block = requireNotNull(ArticleDecoder.article(raw, url, "")).blocks.single()
        assertEquals(listOf(ReaderLink(2, 4, url)), block.links)
        val link = block.links.single()
        assertEquals("原文", block.text.substring(link.start, link.end))
    }

    @Test fun ignoresBlankOrImageOnlyPagesAndMalformedResponses() {
        val samples = listOf(
            null, " ", "{", "[]", """{"blocks":[]}""",
            """{"blocks":[{"kind":"paragraph","text":"   "},{"kind":"menu","text":"导航"}]}""",
            """{"blocks":[{"kind":"image","text":"图片","image":"data:image/png;base64,AA=="}]}"""
        )
        for (sample in samples) assertNull(ArticleDecoder.article(sample, url, "标签标题"))
    }

    @Test fun usesPageTitleThenHostAndRequiresAWebPage() {
        val raw = """{"title":" ","blocks":[{"kind":"paragraph","text":"正文"}]}"""
        assertEquals("标签标题", ArticleDecoder.article(raw, url, "标签标题")?.title)
        assertEquals("news.example.test", ArticleDecoder.article(raw, url, "")?.title)
        assertNull(ArticleDecoder.article(raw, "about:blank", ""))
    }

    @Test fun onlyKeepsInlineImagesInArticle() {
        val image = "data:image/jpeg;base64,AA=="
        val raw = """{"blocks":[
            {"kind":"paragraph","text":"正文"},
            {"kind":"image","text":"example","image":"$url/photo.jpg"},
            {"kind":"image","image":"$image"}
        ]}"""
        val article = requireNotNull(ArticleDecoder.article(raw, url, ""))
        assertEquals(listOf("paragraph", "image"), article.blocks.map { it.kind })
        assertEquals(listOf(image), article.blocks.mapNotNull { it.image })
    }

    @Test fun longFormThresholdsAreIndependentOfReaderEligibility() {
        fun metrics(length: Int, images: Int, readable: Boolean = false) = requireNotNull(
            ArticleDecoder.metrics("""{"textLen":$length,"imgCount":$images,"readable":$readable}""")
        )
        val short = metrics(199, 3, readable = true)
        assertTrue(short.readable)
        assertFalse(short.isLongForm)
        val normal = metrics(200, 3)
        assertFalse(normal.readable)
        assertTrue(normal.isLongForm)
        assertFalse(metrics(200, 4).isLongForm)
        assertFalse(metrics(1000, 4).isLongForm)
        assertTrue(metrics(1001, 4).isLongForm)
    }

    @Test fun rejectsMissingOrInvalidMetrics() {
        assertNull(ArticleDecoder.metrics(null))
        assertNull(ArticleDecoder.metrics("""{"textLen":210}"""))
        assertNull(ArticleDecoder.metrics("""{"textLen":-1,"imgCount":0}"""))
        assertNull(ArticleDecoder.metrics("""{"textLen":210,"imgCount":-1}"""))
        assertNull(ArticleDecoder.metrics("""{"textLen":true,"imgCount":0}"""))
    }
}
