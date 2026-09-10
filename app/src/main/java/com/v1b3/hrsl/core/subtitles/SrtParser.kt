package com.v1b3.hrsl.core.subtitles

data class SubtitleCue(
    val startMs: Long,
    val endMs: Long,
    val text: String
)

object SrtParser {
    /**
     * Parses an SRT or VTT string into a chronological list of SubtitleCues.
     */
    fun parse(content: String): List<SubtitleCue> {
        val cues = mutableListOf<SubtitleCue>()
        val lines = content.replace("\r\n", "\n").replace("\r", "\n").lines()
        var i = 0
        while (i < lines.size) {
            val line = lines[i].trim()
            if (line.contains("-->")) {
                val parts = line.split("-->")
                if (parts.size == 2) {
                    val startMs = parseTimestamp(parts[0].trim())
                    val endMs = parseTimestamp(parts[1].trim().split(" ")[0].trim())
                    val textLines = mutableListOf<String>()
                    i++
                    while (i < lines.size && lines[i].trim().isNotBlank()) {
                        textLines.add(lines[i].trim())
                        i++
                    }
                    if (startMs >= 0 && endMs > startMs) {
                        val cleanText = textLines.joinToString("\n")
                            .replace(Regex("<[^>]*>"), "") // strip formatting tags like <i>
                            .replace(Regex("\\{[^}]*\\}"), "") // strip ASS/SSA style tags
                            .trim()
                        if (cleanText.isNotBlank()) {
                            cues.add(SubtitleCue(startMs, endMs, cleanText))
                        }
                    }
                }
            }
            i++
        }
        return cues.sortedBy { it.startMs }
    }

    private fun parseTimestamp(raw: String): Long {
        return try {
            val clean = raw.replace(',', '.')
            val parts = clean.split(":")
            when (parts.size) {
                3 -> {
                    val hours = parts[0].toLong()
                    val minutes = parts[1].toLong()
                    val secParts = parts[2].split(".")
                    val seconds = secParts[0].toLong()
                    val ms = if (secParts.size > 1) secParts[1].padEnd(3, '0').take(3).toLong() else 0L
                    (hours * 3600 + minutes * 60 + seconds) * 1000 + ms
                }
                2 -> {
                    val minutes = parts[0].toLong()
                    val secParts = parts[1].split(".")
                    val seconds = secParts[0].toLong()
                    val ms = if (secParts.size > 1) secParts[1].padEnd(3, '0').take(3).toLong() else 0L
                    (minutes * 60 + seconds) * 1000 + ms
                }
                else -> -1L
            }
        } catch (_: Throwable) {
            -1L
        }
    }
}
