package com.irlovitt.shifttv

/** A media file: its name without extension, where it is, and the folder (or album) it's in. */
data class Track(val title: String, val uri: String, val album: String)

/** A movie file and the name and year read from its file name. */
data class Movie(val file: Track, val name: String, val year: String?)

/** One episode file, with the show, season and episode read from its name. */
data class Episode(val file: Track, val show: String, val season: Int, val number: Int, val title: String?)

/** A show found in your files, with its episodes in order. */
data class LocalShow(val name: String, val episodes: List<Episode>) {
    val seasons: Map<Int, List<Episode>> get() = episodes.groupBy { it.season }.toList().sortedBy { it.first }.toMap()
}

/**
 * Reading names from file names, the same on every platform:
 * "The.Matrix.1999.1080p.mkv" → The Matrix (1999); "The.Office.S02E05.Halloween.mkv" → The Office, S2 E5;
 * "Super Mario World (USA) [!]" → Super Mario World.
 */
object MediaNames {
    private val movieJunk = Regex("(?i)\\b(2160p|1080p|720p|480p|4k|uhd|hdr10?|dv|bluray|blu-ray|brrip|bdrip|web-?dl|webrip|hdtv|dvdrip|x264|x265|h\\.?264|h\\.?265|hevc|aac|ac3|dts|atmos|remux|proper|repack|extended|unrated|imax|yts|rarbg)\\b.*$")
    private val sxe = Regex("(?i)(?:^|[ ._\\-\\[(])s(\\d{1,2})[ ._\\-]?e(\\d{1,3})")
    private val nx = Regex("(?i)(?:^|[ ._\\-\\[(])(\\d{1,2})x(\\d{2,3})(?:[ ._\\-\\])]|$)")
    private val seasonFolder = Regex("(?i)^(season|series|s)[ ._\\-]?(\\d{1,2})$")
    private val showJunk = Regex("(?i)\\b(2160p|1080p|720p|480p|4k|hdr|web-?dl|webrip|hdtv|bluray|x264|x265|hevc|h\\.?26[45]|aac|ac3|ddp?5\\.1|amzn|nf|dsnp|hulu|proper|repack)\\b.*$")

    fun movie(t: Track): Movie {
        var n = t.title.replace('.', ' ').replace('_', ' ')
        val year = Regex("[(\\[ ]((19|20)\\d{2})[)\\] ]?").find(" $n ")?.groupValues?.get(1)
        if (year != null) n = n.substringBefore(year).trim().trimEnd('(', '[', '-').trim()
        n = n.replace(movieJunk, "").replace(Regex("\\s+"), " ").trim()
        return Movie(t, n.ifEmpty { t.title }, year)
    }

    fun isEpisode(name: String) = sxe.containsMatchIn(name) || nx.containsMatchIn(name)

    private fun clean(s: String) = s.replace('.', ' ').replace('_', ' ').replace(showJunk, "")
        .replace(Regex("\\s+"), " ").trim().trim('-', ' ', '(', '[').trim()

    fun episode(t: Track): Episode? {
        val m = sxe.find(t.title) ?: nx.find(t.title) ?: return null
        val season = m.groupValues[1].toInt()
        val number = m.groupValues[2].toInt()
        var show = clean(t.title.substring(0, m.range.first + 1).trimEnd())
        // "Season 2/S02E05.mkv": take the show from the folder (the album holds the folder name).
        if (show.isEmpty()) show = t.album.takeUnless { seasonFolder.matches(it) }?.let(::clean).orEmpty()
        if (show.isEmpty()) show = "Unknown show"
        show = show.replace(Regex("\\s*\\((19|20)\\d{2}\\)$"), "").replace(Regex("\\s+(19|20)\\d{2}$"), "")
        val title = clean(t.title.substring(m.range.last + 1)).ifBlank { null }
        return Episode(t, show, season, number, title)
    }

    fun shows(eps: List<Episode>): List<LocalShow> = eps.groupBy { it.show.lowercase() }
        .map { (_, list) -> LocalShow(list.first().show, list.distinctBy { it.file.uri }.sortedWith(compareBy({ it.season }, { it.number }))) }
        .sortedBy { it.name.lowercase() }

    fun episodeLabel(e: Episode) = "S${e.season} E${e.number}" + (e.title?.let { " · $it" } ?: "")

    /** Game titles: drops region and dump tags. */
    fun cleanTitle(base: String): String =
        base.replace(Regex("\\s*[\\[(][^\\])]*[\\])]"), "").replace('_', ' ').trim().ifEmpty { base }
}
