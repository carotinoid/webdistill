package com.webdistill.client.ui

/**
 * Renders DocumentIR blocks into clean HTML using app-embedded CSS.
 * Zero static UI assets are transferred over the low-bandwidth network.
 */
object LocalHtmlRenderer {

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
            body { background:$bg; color:$fg; font-family:-apple-system,Roboto,sans-serif; line-height:1.65; margin:0; padding:14px; font-size:16px; }
            h1 { font-size:1.45em; margin-top:0; }
            h2 { font-size:1.22em; border-bottom:1px solid $border; padding-bottom:4px; }
            a { color:$accent; text-decoration:none; }
            pre { background:$card; border:1px solid $border; padding:10px; overflow-x:auto; border-radius:6px; font-size:13px; }
            blockquote { border-left:3px solid $accent; margin:10px 0; padding:4px 12px; opacity:0.9; }
            table { border-collapse:collapse; width:100%; margin:12px 0; font-size:14px; }
            td, th { border:1px solid $border; padding:6px 8px; text-align:left; }
            .wd-img-ph { background:$card; border:1px dashed $border; padding:14px; margin:10px 0; border-radius:8px; text-align:center; cursor:pointer; }
            .wd-btn { background:$accent; color:#fff; border:none; padding:9px 14px; border-radius:6px; margin:4px 4px 4px 0; font-size:14px; }
            .wd-input { width:100%; box-sizing:border-box; padding:9px; margin:6px 0; border:1px solid $border; border-radius:6px; background:$card; color:$fg; }
          </style>
          <script>
            function wdAct(actId, val) { AndroidBridge.onAction(actId, val || ''); }
            function wdImg(imgId) { AndroidBridge.onRequestImage(imgId); }
            function wdLink(url) { AndroidBridge.onNavigate(url); }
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
}
