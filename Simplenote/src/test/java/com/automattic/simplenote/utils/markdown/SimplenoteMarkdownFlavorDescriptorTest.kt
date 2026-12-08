package com.automattic.simplenote.utils.markdown

import org.intellij.markdown.flavours.commonmark.CommonMarkFlavourDescriptor
import org.intellij.markdown.flavours.gfm.GFMFlavourDescriptor
import org.intellij.markdown.html.HtmlGenerator
import org.intellij.markdown.parser.MarkdownParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SimplenoteMarkdownFlavorDescriptorTest {
    @Test
    fun `strikethrough renders as del instead of the GFM user-del span`() {
        val source = "before ~~gone~~ after"

        val simplenoteHtml = render(SimplenoteMarkdownFlavorDescriptor(), source)
        val gfmHtml = render(GFMFlavourDescriptor(), source)

        assertTrue(simplenoteHtml.contains("<del>gone</del>"))
        assertFalse(simplenoteHtml.contains("user-del"))
        assertTrue(gfmHtml.contains("""<span class="user-del">gone</span>"""))
    }

    @Test
    fun `markup without strikethrough renders exactly as it does with GFM`() {
        val source = "# Heading\n\n| A | B |\n| --- | --- |\n| 1 | 2 |\n\n- [x] done\n- [ ] todo\n"

        val simplenoteHtml = render(SimplenoteMarkdownFlavorDescriptor(), source)
        val gfmHtml = render(GFMFlavourDescriptor(), source)

        assertTrue(simplenoteHtml.contains("<h1>Heading</h1>"))
        assertTrue(simplenoteHtml.contains("<table>"))
        assertEquals(gfmHtml, simplenoteHtml)
    }

    @Test
    fun `strikethrough is the only provider that differs from GFM`() {
        val source = "Before ~~gone~~ and **bold**."

        val gfmHtml = render(GFMFlavourDescriptor(), source)
        val simplenoteHtml = render(SimplenoteMarkdownFlavorDescriptor(), source)

        assertEquals(
            gfmHtml.replace("""<span class="user-del">gone</span>""", "<del>gone</del>"),
            simplenoteHtml
        )
    }

    private fun render(flavour: CommonMarkFlavourDescriptor, source: String): String {
        val tree = MarkdownParser(flavour).buildMarkdownTreeFromString(source)
        return HtmlGenerator(source, tree, flavour).generateHtml()
    }
}
