package com.irlovitt.shifttv

/** One row on Home. [maxTiles] of 0 means show every tile. */
data class RowConfig(
    val id: String,
    val visible: Boolean = true,
    val title: String? = null,
    val maxTiles: Int = 0,
)

/** A profile's Home screen: row order and settings, pinned items, and the featured banner. */
data class HomeLayout(
    val rows: List<RowConfig> = DEFAULT_ROWS,
    val pinned: List<String> = emptyList(),
    val bannerOn: Boolean = true,
)

/** Rows Shift TV knows about. Each profile orders, hides, renames and sizes them for itself. */
val ROW_TITLES = linkedMapOf(
    "pinned" to "Pinned",
    "apps" to "Your apps",
    "continue" to "Continue",
    "servers" to "Continue watching on your servers",
    "recent" to "Recently added",
)

/** What each row holds, for the Home editor. */
val ROW_ABOUT = mapOf(
    "continue" to "What this profile was watching, playing or listening to",
    "servers" to "One row per connected Plex, Jellyfin or Emby server",
    "recent" to "New in your libraries",
)

val DEFAULT_ROWS = ROW_TITLES.keys.map { RowConfig(it) }

private val TILE_STEPS = listOf(0, 6, 12, 20)

fun RowConfig.displayTitle(): String = title ?: ROW_TITLES[id] ?: id

fun RowConfig.tilesLabel(): String = if (maxTiles == 0) "all tiles" else "$maxTiles tiles"

/** Adds rows Shift learned about since the layout was saved and drops ones it no longer has. */
fun HomeLayout.normalized(): HomeLayout {
    val known = rows.filter { it.id in ROW_TITLES }
    val missing = ROW_TITLES.keys.filter { id -> known.none { it.id == id } }.map { RowConfig(it) }
    return copy(rows = known + missing)
}

fun HomeLayout.moveRow(id: String, delta: Int): HomeLayout {
    val from = rows.indexOfFirst { it.id == id }
    if (from < 0) return this
    val to = (from + delta).coerceIn(0, rows.lastIndex)
    if (to == from) return this
    val list = rows.toMutableList()
    val row = list.removeAt(from)
    list.add(to, row)
    return copy(rows = list)
}

fun HomeLayout.updateRow(id: String, change: (RowConfig) -> RowConfig): HomeLayout =
    copy(rows = rows.map { if (it.id == id) change(it) else it })

fun HomeLayout.toggleRow(id: String): HomeLayout = updateRow(id) { it.copy(visible = !it.visible) }

fun HomeLayout.renameRow(id: String, name: String): HomeLayout =
    updateRow(id) { it.copy(title = name.trim().ifEmpty { null }) }

fun HomeLayout.cycleTiles(id: String): HomeLayout = updateRow(id) { row ->
    val next = TILE_STEPS[(TILE_STEPS.indexOf(row.maxTiles).coerceAtLeast(0) + 1) % TILE_STEPS.size]
    row.copy(maxTiles = next)
}

fun HomeLayout.isPinned(entryId: String): Boolean = entryId in pinned

fun HomeLayout.pin(entryId: String): HomeLayout =
    if (entryId in pinned) this else copy(pinned = pinned + entryId)

fun HomeLayout.unpin(entryId: String): HomeLayout = copy(pinned = pinned - entryId)

fun HomeLayout.movePinned(entryId: String, delta: Int): HomeLayout {
    val from = pinned.indexOf(entryId)
    if (from < 0) return this
    val to = (from + delta).coerceIn(0, pinned.lastIndex)
    if (to == from) return this
    val list = pinned.toMutableList()
    list.removeAt(from)
    list.add(to, entryId)
    return copy(pinned = list)
}

/** Resolves pinned ids to tiles; apps inside folders can still be pinned, hidden apps can't. */
fun resolvePinned(layout: HomeLayout, apps: List<TvApp>, entries: List<HomeEntry>, arrangement: Arrangement): List<HomeEntry> {
    val byPackage = apps.associateBy { it.packageName }
    val folders = entries.filterIsInstance<FolderEntry>().associateBy { it.id }
    return layout.pinned.mapNotNull { id ->
        when {
            id.startsWith("app:") -> byPackage[id.removePrefix("app:")]
                ?.takeIf { it.packageName !in arrangement.hidden }
                ?.let { AppEntry(it) }
            id.startsWith("folder:") -> folders[id]
            else -> null
        }
    }
}
