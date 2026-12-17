package com.webdistill.client.ui

import com.webdistill.client.codec.DocumentIr

/**
 * Renders DocumentIR blocks into clean HTML using app-embedded CSS.
 * Zero static UI assets are transferred over the low-bandwidth network.
 */
object LocalHtmlRenderer {

    private const val BLOCK_H1 = 1
    private const val BLOCK_H2 = 2
    private const val BLOCK_H3 = 3
    private const val BLOCK_P = 4
    private const val BLOCK_LI = 5
    private const val BLOCK_QUOTE = 6
    private const val BLOCK_CODE = 7
    private const val BLOCK_TABLE = 8
    private const val BLOCK_LINK = 9
    private const val BLOCK_IMG = 10
    private const val BLOCK_FORM_INPUT = 11
    private const val BLOCK_BUTTON = 12
    private const val BLOCK_HR = 13

    fun renderDocument(doc: DocumentIr, darkMode: Boolean = false): String {
        val sb = StringBuilder()
        val firstIsH1 = doc.blocks.firstOrNull()?.getOrNull(0)?.let { (it as? Number)?.toInt() == BLOCK_H1 } == true
        if (doc.title.isNotBlank() && !firstIsH1) {
            sb.append("<h1>").append(escapeHtml(doc.title)).append("</h1>\n")
        }

        if (doc.blocks.isEmpty()) {
            sb.append("<p>표시할 본문 콘텐츠가 없습니다.</p>\n")
        } else {
            for (blk in doc.blocks) {
                val btype = (blk.getOrNull(0) as? Number)?.toInt() ?: continue
                when (btype) {
                    BLOCK_H1 -> {
                        val t = blk.getOrNull(1)?.toString().orEmpty()
                        if (t.isNotBlank()) sb.append("<h1>").append(escapeHtml(t)).append("</h1>\n")
                    }
                    BLOCK_H2 -> {
                        val t = blk.getOrNull(1)?.toString().orEmpty()
                        if (t.isNotBlank()) sb.append("<h2>").append(escapeHtml(t)).append("</h2>\n")
                    }
                    BLOCK_H3 -> {
                        val t = blk.getOrNull(1)?.toString().orEmpty()
                        if (t.isNotBlank()) sb.append("<h3>").append(escapeHtml(t)).append("</h3>\n")
                    }
                    BLOCK_P -> {
                        val t = blk.getOrNull(1)?.toString().orEmpty()
                        if (t.isNotBlank()) sb.append("<p>").append(escapeHtml(t)).append("</p>\n")
                    }
                    BLOCK_LI -> {
                        val t = blk.getOrNull(1)?.toString().orEmpty()
                        if (t.isNotBlank()) sb.append("<div class=\"wd-li\">• ").append(escapeHtml(t)).append("</div>\n")
                    }
                    BLOCK_QUOTE -> {
                        val t = blk.getOrNull(1)?.toString().orEmpty()
                        if (t.isNotBlank()) sb.append("<blockquote>").append(escapeHtml(t)).append("</blockquote>\n")
                    }
                    BLOCK_CODE -> {
                        val t = blk.getOrNull(1)?.toString().orEmpty()
                        if (t.isNotBlank()) sb.append("<pre><code>").append(escapeHtml(t)).append("</code></pre>\n")
                    }
                    BLOCK_TABLE -> {
                        val rows = blk.getOrNull(1) as? List<*> ?: continue
                        sb.append("<table>\n")
                        for ((rowIdx, rowObj) in rows.withIndex()) {
                            val cells = rowObj as? List<*> ?: continue
                            val tag = if (rowIdx == 0) "th" else "td"
                            sb.append("<tr>")
                            for (cell in cells) {
                                sb.append("<$tag>").append(escapeHtml(cell?.toString().orEmpty())).append("</$tag>")
                            }
                            sb.append("</tr>\n")
                        }
                        sb.append("</table>\n")
                    }
                    BLOCK_LINK -> {
                        val urlIdx = (blk.getOrNull(1) as? Number)?.toInt() ?: -1
                        val suffix = blk.getOrNull(2)?.toString().orEmpty()
                        val label = blk.getOrNull(3)?.toString().orEmpty()
                        val fullUrl = if (urlIdx in doc.urlTable.indices) doc.urlTable[urlIdx] + suffix else suffix
                        if (fullUrl.isNotBlank() && label.isNotBlank()) {
                            sb.append("<div class=\"wd-link\"><a href=\"#\" onclick=\"wdLink('")
                                .append(escapeJs(fullUrl))
                                .append("');return false;\">")
                                .append(escapeHtml(label))
                                .append("</a></div>\n")
                        }
                    }
                    BLOCK_IMG -> {
                        val imgId = (blk.getOrNull(1) as? Number)?.toInt() ?: continue
                        val w = (blk.getOrNull(2) as? Number)?.toInt() ?: 0
                        val h = (blk.getOrNull(3) as? Number)?.toInt() ?: 0
                        val alt = blk.getOrNull(4)?.toString().orEmpty().ifBlank { "이미지" }
                        sb.append(renderImgPlaceholder(imgId, w, h, alt)).append("\n")
                    }
                    BLOCK_FORM_INPUT -> {
                        val actId = (blk.getOrNull(1) as? Number)?.toInt() ?: continue
                        val rawType = blk.getOrNull(2)?.toString().orEmpty().ifBlank { "text" }
                        val safeType = when (rawType.lowercase()) {
                            "password", "email", "search", "number", "tel", "url" -> rawType.lowercase()
                            else -> "text"
                        }
                        val placeholder = blk.getOrNull(3)?.toString().orEmpty()
                        val value = blk.getOrNull(4)?.toString().orEmpty()
                        sb.append("<div class=\"wd-form-row\">")
                            .append("<input id=\"wd-in-$actId\" class=\"wd-input\" type=\"$safeType\" placeholder=\"")
                            .append(escapeHtml(placeholder))
                            .append("\" value=\"")
                            .append(escapeHtml(value))
                            .append("\" onkeydown=\"if(event.key==='Enter'){wdAct($actId, this.value);}\" />")
                            .append("<button class=\"wd-btn\" onclick=\"wdAct($actId, document.getElementById('wd-in-$actId').value)\">전송</button>")
                            .append("</div>\n")
                    }
                    BLOCK_BUTTON -> {
                        val actId = (blk.getOrNull(1) as? Number)?.toInt() ?: continue
                        val label = blk.getOrNull(2)?.toString().orEmpty().ifBlank { "실행" }
                        sb.append("<button class=\"wd-btn\" onclick=\"wdAct($actId, '')\">")
                            .append(escapeHtml(label))
                            .append("</button>\n")
                    }
                    BLOCK_HR -> {
                        sb.append("<hr />\n")
                    }
                }
            }
        }

        if (!doc.nextUrl.isNullOrBlank()) {
            sb.append("<div class=\"wd-next\"><button class=\"wd-btn\" onclick=\"wdLink('")
                .append(escapeJs(doc.nextUrl))
                .append("')\">다음 페이지 →</button></div>\n")
        }

        return wrapDocument(
            title = doc.title.ifBlank { doc.baseUrl.ifBlank { "WebDistill" } },
            bodyHtml = sb.toString(),
            darkMode = darkMode
        )
    }

    fun wrapDocument(title: String, bodyHtml: String, darkMode: Boolean = false): String {
        val bg = if (darkMode) "#121212" else "#FAFAFA"
        val fg = if (darkMode) "#E8E8E8" else "#1E1E1E"
        val card = if (darkMode) "#1E1E1E" else "#FFFFFF"
        val accent = if (darkMode) "#8AB4F8" else "#1A73E8"
        val border = if (darkMode) "#333333" else "#E0E0E0"

        return """
        <!doctype html>
        <html lang="ko">
        <head>
          <meta charset="utf-8" />
          <meta name="viewport" content="width=device-width,initial-scale=1" />
          <title>${escapeHtml(title)}</title>
          <style>
            body { background:$bg; color:$fg; font-family:-apple-system,Roboto,sans-serif; line-height:1.65; margin:0; padding:14px 14px 80px 14px; font-size:16px; word-break:break-word; }
            h1 { font-size:1.45em; margin-top:0; }
            h2 { font-size:1.22em; border-bottom:1px solid $border; padding-bottom:4px; }
            h3 { font-size:1.08em; margin-bottom:6px; }
            a { color:$accent; text-decoration:none; }
            pre { background:$card; border:1px solid $border; padding:10px; overflow-x:auto; border-radius:6px; font-size:13px; }
            blockquote { border-left:3px solid $accent; margin:10px 0; padding:4px 12px; opacity:0.9; }
            table { border-collapse:collapse; width:100%; margin:12px 0; font-size:14px; }
            td, th { border:1px solid $border; padding:6px 8px; text-align:left; }
            hr { border:none; border-top:1px solid $border; margin:16px 0; }
            .wd-li { margin:4px 0 4px 10px; }
            .wd-link { margin:6px 0; }
            .wd-form-row { display:flex; gap:6px; align-items:center; margin:6px 0; }
            .wd-img-ph { background:$card; border:1px dashed $border; padding:14px; margin:10px 0; border-radius:8px; text-align:center; cursor:pointer; }
            .wd-img-loaded { max-width:100%; height:auto; border-radius:6px; display:block; margin:8px auto; }
            .wd-btn { background:$accent; color:#fff; border:none; padding:9px 14px; border-radius:6px; margin:4px 4px 4px 0; font-size:14px; }
            .wd-input { flex:1; width:100%; box-sizing:border-box; padding:9px; margin:6px 0; border:1px solid $border; border-radius:6px; background:$card; color:$fg; }
            .wd-next { margin-top:20px; text-align:center; }
          </style>
          <script>
            function wdAct(actId, val) { AndroidBridge.onAction(actId, val || ''); }
            function wdImg(imgId) {
              var el = document.getElementById('wd-img-' + imgId);
              if (el) el.innerText = '이미지 로딩 중...';
              AndroidBridge.onRequestImage(imgId);
            }
            function wdLink(url) { AndroidBridge.onNavigate(url); }
            function wdSetImg(imgId, dataUrl) {
              var el = document.getElementById('wd-img-' + imgId);
              if (el) {
                el.outerHTML = '<img id="wd-img-' + imgId + '" class="wd-img-loaded" src="' + dataUrl + '" />';
              }
            }
          </script>
        </head>
        <body>
          $bodyHtml
        </body>
        </html>
        """.trimIndent()
    }

    fun renderImgPlaceholder(imgId: Int, w: Int, h: Int, alt: String): String {
        return """<div id="wd-img-$imgId" class="wd-img-ph" onclick="wdImg($imgId)">[이미지 탭하여 로드: ${escapeHtml(alt)} (${w}x${h})]</div>"""
    }

    fun escapeHtml(s: String): String = s
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")
        .replace("'", "&#39;")

    private fun escapeJs(s: String): String = s
        .replace("\\", "\\\\")
        .replace("'", "\\'")
        .replace("\"", "\\\"")
        .replace("\n", "\\n")
        .replace("\r", "")
}
