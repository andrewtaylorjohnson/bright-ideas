package com.andre.ideas.model

import kotlinx.serialization.Serializable

/**
 * A folder on the list of canvases. Folders can hold canvases and other folders; [parent] is
 * the folder it sits in (null: loose on the main list). Canvases say which folder they're in
 * themselves ([CanvasDoc.folder]).
 */
@Serializable
data class Folder(
    val id: String,
    val name: String,
    val parent: String? = null,
    val createdAt: Long = 0,
    /** When it was last renamed or moved (decides which side wins when both sides changed it). */
    val modifiedAt: Long = 0,
)

/** `canvases/folders.json`: every folder, in one small file beside the canvases. */
@Serializable
data class FolderFile(val folders: List<Folder> = emptyList())

/** Pure folder bookkeeping, shared by the phone and the desktop app. */
object Folders {
    const val FILE = "folders.json"
    const val DEFAULT_NAME = "New folder"

    /**
     * Folders made safe to show: a parent that no longer exists means the folder is loose, and a
     * loop (A in B in A, from moves on two sides before a sync) is broken by taking the folder
     * with the lowest id out to the main list. Both sides do the same, so they agree.
     */
    fun tidy(folders: List<Folder>): List<Folder> {
        val byId = LinkedHashMap<String, Folder>()
        folders.forEach { byId[it.id] = it }
        for (f in byId.values.toList()) {
            val p = f.parent
            if (p != null && (p == f.id || p !in byId)) byId[f.id] = f.copy(parent = null)
        }
        for (id in byId.keys.sorted()) {
            val seen = mutableSetOf(id)
            var at = byId.getValue(id).parent
            while (at != null) {
                if (!seen.add(at)) {
                    // a loop: [id] is in it if walking on comes back to it
                    if (at == id) byId[id] = byId.getValue(id).copy(parent = null)
                    break
                }
                at = byId[at]?.parent
            }
        }
        return byId.values.toList()
    }

    /** The folder a canvas shows in: its own, if that folder still exists, else the main list. */
    fun placeOf(folder: String?, folders: Collection<Folder>): String? =
        folder?.takeIf { f -> folders.any { it.id == f } }

    /** [ids] and every folder inside them, however deep. */
    fun subtree(folders: List<Folder>, ids: Collection<String>): Set<String> {
        val out = ids.toMutableSet()
        var grew = true
        while (grew) {
            grew = false
            for (f in folders) if (f.parent in out && out.add(f.id)) grew = true
        }
        return out
    }

    /** The folders from the main list down to [id] (empty for the main list itself). */
    fun pathTo(folders: List<Folder>, id: String?): List<Folder> {
        val byId = folders.associateBy { it.id }
        val path = ArrayList<Folder>()
        var at = id?.let(byId::get)
        while (at != null && path.none { it.id == at!!.id }) {
            path.add(0, at)
            at = at.parent?.let(byId::get)
        }
        return path
    }

    /** Whether [folderIds] can go into [target]: not into themselves or anything inside them. */
    fun canMoveInto(folders: List<Folder>, folderIds: Collection<String>, target: String?): Boolean =
        target == null || target !in subtree(folders, folderIds)

    /** Moves [ids] into [target] (null: the main list). Folders that can't go there stay put. */
    fun move(folders: List<Folder>, ids: Collection<String>, target: String?, now: Long): List<Folder> =
        folders.map { f ->
            if (f.id in ids && f.parent != target && (target == null || target !in subtree(folders, listOf(f.id)))) {
                f.copy(parent = target, modifiedAt = now)
            } else f
        }

    fun rename(folders: List<Folder>, id: String, name: String, now: Long): List<Folder> =
        folders.map { if (it.id == id) it.copy(name = name, modifiedAt = now) else it }

    /** The folders directly in [parent], by name. */
    fun children(folders: List<Folder>, parent: String?): List<Folder> =
        folders.filter { it.parent == parent }.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.name })

    /** What a folder holds, for its line on the list ("2 folders, 3 canvases", or "Empty"). */
    fun describe(folders: Int, canvases: Int): String {
        val parts = buildList {
            if (folders > 0) add("$folders folder${if (folders == 1) "" else "s"}")
            if (canvases > 0) add("$canvases canvas${if (canvases == 1) "" else "es"}")
        }
        return if (parts.isEmpty()) "Empty" else parts.joinToString(", ")
    }

    /**
     * Three-way merge of the phone's and the desktop's folders against [base] (as they were at
     * the last sync), folder by folder: a folder changed on one side takes that change; changed on
     * both, the more recently changed copy wins; deleted on one side and changed on the other, the
     * change wins; deleted on one side and untouched on the other, it goes. Folders that [keep]
     * names (ones that canvases still sit in) come back with their parents even if deleted.
     */
    fun merge(base: List<Folder>, phone: List<Folder>, desk: List<Folder>, keep: Set<String> = emptySet()): List<Folder> {
        val b = base.associateBy { it.id }
        val p = phone.associateBy { it.id }
        val d = desk.associateBy { it.id }
        val order = (desk.map { it.id } + phone.map { it.id }).distinct()
        val out = LinkedHashMap<String, Folder>()
        for (id in order) {
            val bf = b[id]; val pf = p[id]; val df = d[id]
            val pick = when {
                pf == df -> pf
                pf == bf -> df
                df == bf -> pf
                pf == null -> df
                df == null -> pf
                else -> if (pf.modifiedAt >= df.modifiedAt) pf else df
            }
            if (pick != null) out[id] = pick
        }
        // bring back folders still in use, and the folders they sit in
        var need = keep.filter { it !in out }
        while (need.isNotEmpty()) {
            val next = ArrayList<String>()
            for (id in need) {
                val f = p[id] ?: d[id] ?: b[id] ?: continue
                out[id] = f
                f.parent?.let { if (it !in out) next += it }
            }
            need = next
        }
        return tidy(out.values.toList())
    }
}
