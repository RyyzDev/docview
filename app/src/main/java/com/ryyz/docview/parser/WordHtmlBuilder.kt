package com.ryyz.docview.parser

/**
 * Wraps sanitized Word HTML body content in a static, JS-free page-accurate HTML shell.
 * Supports authentic page width/margins and instant light/dark paper styling.
 */
object WordHtmlBuilder {
    const val ASSET_HOST = "docview.local"
    const val MEDIA_PREFIX = "https://$ASSET_HOST/media/"

    fun wrapPage(
        bodyHtml: String,
        pageWidthPt: Float,
        pageHeightPt: Float,
        marginTopPt: Float,
        marginRightPt: Float,
        marginBottomPt: Float,
        marginLeftPt: Float,
        darkPaper: Boolean
    ): String {
        val w = pageWidthPt.coerceIn(200f, 1800f)
        val h = pageHeightPt.coerceIn(200f, 2400f)
        val mt = marginTopPt.coerceIn(0f, 200f)
        val mr = marginRightPt.coerceIn(0f, 200f)
        val mb = marginBottomPt.coerceIn(0f, 200f)
        val ml = marginLeftPt.coerceIn(0f, 200f)

        val outerBg = if (darkPaper) "#121518" else "#E6E9ED"
        val paperBg = if (darkPaper) "#1E2328" else "#FFFFFF"
        val textCol = if (darkPaper) "#E6EBF0" else "#111418"
        val borderCol = if (darkPaper) "#4C5661" else "#8A94A0"
        val linkCol = if (darkPaper) "#76BDF0" else "#1A5694"
        val shadow = if (darkPaper) "0 2px 10px rgba(0,0,0,0.45)" else "0 2px 10px rgba(0,0,0,0.16)"
        val hfCol = if (darkPaper) "#9CA6B0" else "#5C6670"

        return """<!DOCTYPE html>
<html>
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=${w.toInt()}, initial-scale=0.5, minimum-scale=0.25, maximum-scale=5.0, user-scalable=yes">
<style>
  * { box-sizing: border-box; }
  html, body {
    margin: 0;
    padding: 0;
    background: $outerBg;
    color: $textCol;
    font-family: "Times New Roman", Georgia, serif;
    font-size: 11pt;
    line-height: 1.25;
    -webkit-text-size-adjust: none;
  }
  .dv-shell {
    padding: 14pt 0 28pt 0;
    width: ${w + 24f}pt;
    margin: 0 auto;
  }
  .dv-page {
    width: ${w}pt;
    min-height: ${h}pt;
    margin: 0 auto;
    padding: ${mt}pt ${mr}pt ${mb}pt ${ml}pt;
    background: $paperBg;
    box-shadow: $shadow;
    word-wrap: break-word;
    overflow-wrap: break-word;
  }
  .dv-header, .dv-footer {
    color: $hfCol;
    font-size: 9pt;
    margin: 0 0 10pt 0;
  }
  .dv-footer {
    margin: 14pt 0 0 0;
    border-top: 0.5pt solid $borderCol;
    padding-top: 6pt;
  }
  p { margin: 0 0 6pt 0; }
  h1 { font-size: 18pt; margin: 12pt 0 6pt 0; }
  h2 { font-size: 15pt; margin: 10pt 0 5pt 0; }
  h3 { font-size: 13pt; margin: 8pt 0 4pt 0; }
  h4, h5, h6 { font-size: 11.5pt; margin: 6pt 0 3pt 0; }
  ul, ol { margin: 0 0 6pt 0; padding-left: 22pt; }
  li { margin-bottom: 2pt; }
  table {
    border-collapse: collapse;
    max-width: 100%;
    margin: 6pt 0 10pt 0;
    table-layout: auto;
  }
  td, th {
    border: 0.5pt solid $borderCol;
    padding: 3pt 5pt;
    vertical-align: top;
    word-wrap: break-word;
  }
  table.dv-noborder td, table.dv-noborder th {
    border: none;
  }
  img {
    max-width: 100%;
    height: auto;
    vertical-align: middle;
  }
  a { color: $linkCol; }
  .dv-page-break {
    border-top: 1pt dashed $borderCol;
    margin: 16pt 0;
  }
  @media print {
    html, body { background: #FFFFFF !important; color: #000000 !important; }
    .dv-shell { width: auto; padding: 0; }
    .dv-page {
      width: auto;
      min-height: 0;
      padding: 0;
      box-shadow: none;
      background: #FFFFFF !important;
      color: #000000 !important;
    }
    .dv-page-break { border: none; page-break-after: always; margin: 0; }
  }
</style>
</head>
<body>
<div class="dv-shell"><div class="dv-page">
$bodyHtml
</div></div>
</body>
</html>"""
    }
}
