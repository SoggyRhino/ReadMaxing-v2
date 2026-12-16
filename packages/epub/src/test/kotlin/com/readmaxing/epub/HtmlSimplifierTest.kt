package com.readmaxing.epub

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class HtmlSimplifierTest {

    @Test
    fun `unwraps nested containers and emits hardcoded shell with linear chunks`() {
        val input = """
            <?xml version="1.0" encoding="utf-8"?>
            <html>
              <head>
                <title>Chapter 1</title>
                <style>div > p { color: red; }</style>
              </head>
              <body class="calibre">
                <div class="chapter">
                  <div class="header">
                    <h1 class="title">Chapter 1: <span class="sub">Beginning</span></h1>
                  </div>
                  <div class="body">
                    <p class="first"><span class="drop">O</span>nce upon a time...</p>
                    <p>Second <b>paragraph</b> with <a href="note.xhtml" class="lnk">link</a>.</p>
                    <div class="img-wrap"><img src="images/scene.png" alt="Scene" class="fit"/></div>
                  </div>
                </div>
              </body>
            </html>
        """.trimIndent()

        val result = HtmlSimplifier.simplify(input)

        assertEquals(
            "<html><head></head><body>" +
                "<h1>Chapter 1: Beginning</h1>" +
                "<p>Once upon a time...</p>" +
                "<p>Second <b>paragraph</b> with <a href=\"note.xhtml\">link</a>.</p>" +
                "<img src=\"images/scene.png\" alt=\"Scene\">" +
                "</body></html>",
            result,
        )
    }

    @Test
    fun `preserves sequential lists and nested sublists`() {
        val input = """
            <div>
              <ul>
                <li><span>First</span></li>
                <li><p>Second</p><ol start="3"><li>Sub A</li><li>Sub B</li></ol></li>
              </ul>
            </div>
        """.trimIndent()

        val result = HtmlSimplifier.simplify(input)

        assertEquals(
            "<html><head></head><body>" +
                "<ul><li>First</li><li>Second<ol start=\"3\"><li>Sub A</li><li>Sub B</li></ol></li></ul>" +
                "</body></html>",
            result,
        )
    }

    @Test
    fun `preserves tables as atomic chunks and simplifies cell wrappers`() {
        val input = """
            <div class="outer">
              <table>
                <thead><tr><th><span class="h">Name</span></th><th>Role</th></tr></thead>
                <tbody><tr><td><div><p>Alice</p></div></td><td colspan="2">Hero</td></tr></tbody>
              </table>
            </div>
        """.trimIndent()

        val result = HtmlSimplifier.simplify(input)

        assertEquals(
            "<html><head></head><body>" +
                "<table><thead><tr><th>Name</th><th>Role</th></tr></thead>" +
                "<tbody><tr><td>Alice</td><td colspan=\"2\">Hero</td></tr></tbody></table>" +
                "</body></html>",
            result,
        )
    }

    @Test
    fun `wraps loose inline text in paragraphs without splitting transparent spans`() {
        val input = """
            <div>
              <span>Hello</span> <span><b>world</b></span>
              <p>Explicit paragraph</p>
              Trailing <em>note</em>
            </div>
        """.trimIndent()

        val result = HtmlSimplifier.simplify(input)

        assertEquals(
            "<html><head></head><body>" +
                "<p>Hello <b>world</b></p>" +
                "<p>Explicit paragraph</p>" +
                "<p>Trailing <em>note</em></p>" +
                "</body></html>",
            result,
        )
    }

    @Test
    fun `drops scripts styles comments and empty paragraphs while converting svg cover images`() {
        val input = """
            <html>
              <body>
                <!-- comment -->
                <script>alert(1)</script>
                <p>   </p>
                <svg xmlns="http://www.w3.org/2000/svg" xmlns:xlink="http://www.w3.org/1999/xlink">
                  <image width="600" height="800" xlink:href="cover.jpg"/>
                </svg>
                <hr class="sep">
                <blockquote><div><p>Quoted line</p></div></blockquote>
              </body>
            </html>
        """.trimIndent()

        val result = HtmlSimplifier.simplify(input)

        assertEquals(
            "<html><head></head><body>" +
                "<img src=\"cover.jpg\">" +
                "<hr>" +
                "<blockquote><p>Quoted line</p></blockquote>" +
                "</body></html>",
            result,
        )
    }

    @Test
    fun `returns empty string for blank input`() {
        assertEquals("", HtmlSimplifier.simplify(""))
        assertEquals("", HtmlSimplifier.simplify("   \n\t  "))
    }

    @Test
    fun `handles XHTML self-closing tags without swallowing subsequent content`() {
        val input = """
            <?xml version="1.0" encoding="utf-8"?>
            <html xmlns="http://www.w3.org/1999/xhtml">
              <head>
                <script src="app.js"/>
              </head>
              <body>
                <a id="ch1"/>
                <div class="spacer"/>
                <p>Visible paragraph</p>
              </body>
            </html>
        """.trimIndent()

        val result = HtmlSimplifier.simplify(input)

        assertEquals(
            "<html><head></head><body><p>Visible paragraph</p></body></html>",
            result,
        )
    }

    @Test
    fun `preserves whitespace inside pre with nested code tags`() {
        val input = "<pre><code>  fun main() {\n      println(\"hi\")\n  }</code></pre>"

        val result = HtmlSimplifier.simplify(input)

        assertEquals(
            "<html><head></head><body><pre><code>  fun main() {\n      println(\"hi\")\n  }</code></pre></body></html>",
            result,
        )
    }

    @Test
    fun `collapses whitespace in list items, unwraps bare anchors, and avoids double spaces across spans`() {
        val input = """
            <div>
              <p><span>Hello </span><span> world</span> and <a id="target">anchored text</a></p>
              <ul>
                <li>
                  Item    one
                </li>
              </ul>
            </div>
        """.trimIndent()

        val result = HtmlSimplifier.simplify(input)

        assertEquals(
            "<html><head></head><body>" +
                "<p>Hello world and anchored text</p>" +
                "<ul><li>Item one</li></ul>" +
                "</body></html>",
            result,
        )
    }
}
