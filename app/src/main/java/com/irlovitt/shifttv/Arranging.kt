package com.irlovitt.shifttv

/** A tile on Home or in the Apps grid: a single app or a folder of apps. */
sealed interface HomeEntry {
    val id: String
}

data class AppEntry(val app: TvApp) : HomeEntry {
    override val id: String get() = "app:" + app.packageName
}

data class FolderEntry(val folder: Folder, val apps: List<TvApp>) : HomeEntry {
    override val id: String get() = "folder:" + folder.id
}

/** Applies a layout to the installed apps. New apps go at the end; uninstalled ones drop out. */
fun arrange(apps: List<TvApp>, a: Arrangement): List<HomeEntry> {
    val byPackage = apps.associateBy { it.packageName }
    val inFolders = a.folders.flatMap { it.packages }.toSet()
    val available = LinkedHashMap<String, HomeEntry>()
    for (app in apps) {
        if (app.packageName !in a.hidden && app.packageName !in inFolders) {
            available["app:" + app.packageName] = AppEntry(app)
        }
    }
    for (f in a.folders) {
        val folderApps = f.packages.mapNotNull { byPackage[it] }.filter { it.packageName !in a.hidden }
        available["folder:" + f.id] = FolderEntry(f, folderApps)
    }
    val result = ArrayList<HomeEntry>()
    for (id in a.order) available.remove(id)?.let { result += it }
    result += available.values
    return result
}

fun Arrangement.moved(entries: List<HomeEntry>, id: String, delta: Int): Arrangement {
    val ids = entries.map { it.id }.toMutableList()
    val from = ids.indexOf(id)
    if (from < 0) return this
    val to = (from + delta).coerceIn(0, ids.lastIndex)
    if (to == from) return this
    ids.removeAt(from)
    ids.add(to, id)
    return copy(order = ids)
}

fun Arrangement.hide(pkg: String): Arrangement =
    copy(hidden = hidden + pkg).withoutInFolders(pkg)

fun Arrangement.unhide(pkg: String): Arrangement = copy(hidden = hidden - pkg)

/** Adds an app to a folder, or to a new folder that takes the app's place when [folderId] is null. */
fun Arrangement.addToFolder(entries: List<HomeEntry>, pkg: String, folderId: String?): Arrangement {
    val base = withoutInFolders(pkg)
    if (folderId != null) {
        return base.copy(folders = base.folders.map { if (it.id == folderId) it.copy(packages = it.packages + pkg) else it })
    }
    val folder = Folder(Store.newId(), "Folder ${folders.size + 1}", listOf(pkg))
    val currentOrder = entries.map { it.id }
    val order = currentOrder.map { if (it == "app:$pkg") "folder:" + folder.id else it }
        .let { if ("folder:" + folder.id in it) it else it + ("folder:" + folder.id) }
    return base.copy(folders = base.folders + folder, order = order)
}

fun Arrangement.removeFromFolder(pkg: String): Arrangement = withoutInFolders(pkg)

fun Arrangement.renameFolder(folderId: String, name: String): Arrangement =
    copy(folders = folders.map { if (it.id == folderId) it.copy(name = name.ifBlank { it.name }) else it })

fun Arrangement.deleteFolder(folderId: String): Arrangement =
    copy(folders = folders.filterNot { it.id == folderId }, order = order - ("folder:$folderId"))

private fun Arrangement.withoutInFolders(pkg: String): Arrangement {
    val updated = folders.map { it.copy(packages = it.packages - pkg) }
    val emptied = updated.filter { it.packages.isEmpty() }.map { "folder:" + it.id }.toSet()
    return copy(folders = updated.filter { it.packages.isNotEmpty() }, order = order.filterNot { it in emptied })
}
