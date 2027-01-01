package com.idmdownloader.app

import java.net.URI

object HlsParser {

    data class HlsVariant(
        val height: Int,
        val bandwidth: Long,
        val url: String,
        val resolutionLabel: String
    )

    fun parseMasterPlaylist(content: String, baseUrl: String): List<HlsVariant> {
        val lines = content.lines().map { it.trim() }
        val variants = mutableListOf<HlsVariant>()

        var i = 0
        while (i < lines.size) {
            val line = lines[i]
            if (line.startsWith("#EXT-X-STREAM-INF:")) {
                val attrs = line.substringAfter("#EXT-X-STREAM-INF:")
                val bandwidth = Regex("BANDWIDTH=(\\d+)").find(attrs)?.groupValues?.get(1)?.toLongOrNull() ?: 0L
                val resolutionMatch = Regex("RESOLUTION=(\\d+)x(\\d+)").find(attrs)
                val height = resolutionMatch?.groupValues?.get(2)?.toIntOrNull() ?: 0

                if (i + 1 < lines.size && lines[i + 1].isNotBlank() && !lines[i + 1].startsWith("#")) {
                    val rawUrl = lines[i + 1]
                    val resolved = resolveUrl(baseUrl, rawUrl)
                    val label = when {
                        height > 0 -> "${height}p"
                        bandwidth > 0 -> "${(bandwidth / 1000)} kbps"
                        else -> "Stream"
                    }
                    variants.add(HlsVariant(height, bandwidth, resolved, label))
                }
            }
            i++
        }

        // Filter up to 1080p and sort ascending (minimum to 1080p)
        val filtered = variants.filter { it.height == 0 || it.height <= 1080 }
            .distinctBy { if (it.height > 0) "${it.height}p" else it.url }
            .sortedWith(compareBy({ it.height }, { it.bandwidth }))

        return filtered
    }

    fun parseMediaSegments(content: String, baseUrl: String): List<String> {
        val segments = mutableListOf<String>()
        for (rawLine in content.lines()) {
            val line = rawLine.trim()
            if (line.isNotEmpty() && !line.startsWith("#")) {
                segments.add(resolveUrl(baseUrl, line))
            }
        }
        return segments
    }

    fun resolveUrl(baseUrl: String, relative: String): String {
        return try {
            URI(baseUrl).resolve(relative).toString()
        } catch (_: Exception) {
            relative
        }
    }
}
