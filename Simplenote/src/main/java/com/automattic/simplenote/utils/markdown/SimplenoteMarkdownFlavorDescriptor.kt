package com.automattic.simplenote.utils.markdown

import org.intellij.markdown.IElementType
import org.intellij.markdown.MarkdownElementTypes
import org.intellij.markdown.MarkdownTokenTypes
import org.intellij.markdown.ast.ASTNode
import org.intellij.markdown.ast.getTextInNode
import org.intellij.markdown.flavours.gfm.GFMElementTypes
import org.intellij.markdown.flavours.gfm.GFMFlavourDescriptor
import org.intellij.markdown.html.GeneratingProvider
import org.intellij.markdown.html.HtmlGenerator
import org.intellij.markdown.html.SimpleInlineTagProvider
import org.intellij.markdown.html.URI
import org.intellij.markdown.html.entities.EntityConverter
import org.intellij.markdown.parser.LinkMap

class SimplenoteMarkdownFlavorDescriptor : GFMFlavourDescriptor() {
    override fun createHtmlGeneratingProviders(
        linkMap: LinkMap,
        baseURI: URI?
    ): Map<IElementType, GeneratingProvider> {
        val escapedInlineHtmlProvider = object : GeneratingProvider {
            override fun processNode(
                visitor: HtmlGenerator.HtmlGeneratingVisitor,
                text: String,
                node: ASTNode
            ) {
                visitor.consumeHtml(escapeRawHtml(node.getTextInNode(text)))
            }
        }

        val escapedHtmlBlockProvider = object : GeneratingProvider {
            override fun processNode(
                visitor: HtmlGenerator.HtmlGeneratingVisitor,
                text: String,
                node: ASTNode
            ) {
                visitor.consumeTagOpen(node, "p")
                visitor.consumeHtml(escapeRawHtml(node.getTextInNode(text)))
                visitor.consumeTagClose("p")
            }
        }

        return super.createHtmlGeneratingProviders(linkMap, baseURI) + hashMapOf(
            GFMElementTypes.STRIKETHROUGH to object : SimpleInlineTagProvider("del", 2, -2) {},
            MarkdownElementTypes.HTML_BLOCK to escapedHtmlBlockProvider,
            MarkdownTokenTypes.HTML_BLOCK_CONTENT to escapedInlineHtmlProvider,
            MarkdownTokenTypes.HTML_TAG to escapedInlineHtmlProvider,
        )
    }

    private fun escapeRawHtml(raw: CharSequence): String {
        return EntityConverter.replaceEntities(
            raw,
            processEntities = false,
            processEscapes = false
        )
    }
}
