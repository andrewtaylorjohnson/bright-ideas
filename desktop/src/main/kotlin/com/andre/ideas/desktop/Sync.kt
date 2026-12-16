package com.andre.ideas.desktop

import com.andre.ideas.model.CanvasDoc
import com.andre.ideas.model.CanvasMeta
import com.andre.ideas.model.Folder
import com.andre.ideas.model.FolderFile
import com.andre.ideas.model.Folders
import com.andre.ideas.model.mediaFiles

/** What a sync did, for the status line. */
data class SyncReport(
    val fromPhone: Int = 0,
    val toPhone: Int = 0,
    val merged: Int = 0,
    val deletedHere: Int = 0,
    val deletedOnPhone: Int = 0,
    val foldersChanged: Boolean = false,
    val problems: List<String> = emptyList(),
) {
    fun summary(): String {
        val parts = buildList {
            if (fromPhone > 0) add("$fromPhone from the phone")
            if (toPhone > 0) add("$toPhone to the phone")
            if (merged > 0) add("$merged merged")
            if (deletedHere > 0) add("$deletedHere deleted here")
            if (deletedOnPhone > 0) add("$deletedOnPhone deleted on the phone")
            if (foldersChanged) add("folders updated")
        }
        val main = if (parts.isEmpty()) "Already up to date" else parts.joinToString(", ").replaceFirstChar { it.uppercase() }
        return if (problems.isEmpty()) main else "$main. ${problems.size} couldn't sync: ${problems.first()}"
    }
}

/**
 * Brings the phone and this computer to the same canvases. Each canvas is merged on its own (see
 * [Merge]); pictures are copied to whichever side is missing them. Canvases are written to the
 * phone picture files first, then canvas.json, then meta.json (what the phone's list reads).
 */
class Sync(private val library: Library, private val phone: PhoneFiles, private val clock: () -> Long = System::currentTimeMillis) {

    fun run(progress: (String) -> Unit = {}): SyncReport {
        library.awaitSaves()
        library.syncingWith(phone.tool)
        progress("Looking at the phone's canvases…")
        val files = phone.list()
        val phoneIds = files.filter { it.endsWith("/${Library.DOC}") && it.count { c -> c == '/' } == 1 }
            .mapTo(mutableSetOf()) { it.substringBefore('/') }
        val phoneImages = files.filter { it.count { c -> c == '/' } == 2 && it.split('/')[1] == "images" }
            .groupBy({ it.substringBefore('/') }, { it.substringAfterLast('/') })
            .mapValues { it.value.toMutableSet() }

        var report = SyncReport()
        val ids = (phoneIds + library.ids() + library.baseIds()).sorted()
        ids.forEachIndexed { n, id ->
            progress("Syncing ${n + 1} of ${ids.size}…")
            report = try {
                syncOne(id, id in phoneIds, phoneImages[id] ?: mutableSetOf(), report)
            } catch (e: PhoneException) {
                throw e
            } catch (e: Exception) {
                report.copy(problems = report.problems + "${library.meta(id)?.title ?: id}: ${e.message ?: e.javaClass.simpleName}")
            }
        }
        progress("Syncing folders…")
        return syncFolders(Folders.FILE in files, report)
    }

    /**
     * Merges the folders (see [Folders.merge]) once the canvases are done, so a folder that a
     * canvas on either side still sits in is never lost.
     */
    private fun syncFolders(onPhone: Boolean, r: SyncReport): SyncReport {
        val phoneFolders: List<Folder> = if (onPhone) {
            Library.json.decodeFromString<FolderFile>(String(phone.read(Folders.FILE))).folders
        } else emptyList()
        val deskFolders = library.folders()
        val inUse = library.list().mapNotNullTo(mutableSetOf()) { it.folder }
        val merged = Folders.merge(library.folderBase(), phoneFolders, deskFolders, inUse)
        var changed = false
        if (merged.toSet() != phoneFolders.toSet()) {
            phone.write(Folders.FILE, Library.json.encodeToString(FolderFile.serializer(), FolderFile(merged)).toByteArray())
            changed = true
        }
        if (merged.toSet() != deskFolders.toSet()) {
            library.writeFolders(merged)
            changed = true
        }
        library.saveFolderBase(merged)
        return if (changed) r.copy(foldersChanged = true) else r
    }

    private fun syncOne(id: String, onPhone: Boolean, phoneImages: MutableSet<String>, r: SyncReport): SyncReport {
        val phoneDoc = if (onPhone) Library.json.decodeFromString<CanvasDoc>(String(phone.read("$id/${Library.DOC}"))) else null
        val phoneMeta = if (onPhone) runCatching {
            Library.json.decodeFromString<CanvasMeta>(String(phone.read("$id/${Library.META}")))
        }.getOrNull() else null
        val deskDoc = library.load(id)
        val deskMeta = library.meta(id)
        val base = library.loadBase(id)

        val phoneSide = phoneDoc?.let { Side(it, phoneMeta?.modifiedAt ?: 0L) }
        val deskSide = deskDoc?.let { Side(it, deskMeta?.modifiedAt ?: 0L) }
        val result = Merge.plan(base, phoneSide, deskSide)

        if (result == null) {
            var out = r
            if (phoneDoc != null) { phone.delete(id); out = out.copy(deletedOnPhone = out.deletedOnPhone + 1) }
            if (deskDoc != null) { library.delete(id); out = out.copy(deletedHere = out.deletedHere + 1) }
            library.deleteBase(id)
            return out
        }

        val now = clock()
        val sameAsPhone = Merge.sameContent(result, phoneDoc)
        val sameAsDesk = Merge.sameContent(result, deskDoc)
        val createdAt = listOfNotNull(phoneMeta?.createdAt, deskMeta?.createdAt).minOrNull() ?: now
        // a side that ends up with the other side's canvas takes that side's date too
        val modifiedAt = when {
            sameAsPhone && phoneMeta != null -> phoneMeta.modifiedAt
            sameAsDesk && deskMeta != null -> deskMeta.modifiedAt
            else -> now
        }
        val meta = CanvasMeta(id, result.title, createdAt, modifiedAt, result.folder)

        // pictures and audio clips first, so a canvas never arrives before the files it uses
        val pictures = mediaFiles(result.elements)
        for (name in pictures) {
            val here = library.imageFile(id, name)
            if (!here.isFile && name in phoneImages) {
                here.parentFile.mkdirs()
                here.writeBytes(phone.read("$id/images/$name"))
            }
        }
        for (name in pictures) {
            val here = library.imageFile(id, name)
            if (name !in phoneImages && here.isFile) {
                phone.write("$id/images/$name", here.readBytes())
                phoneImages += name
            }
        }

        if (!sameAsPhone) {
            // the phone keeps its own pan and zoom
            val forPhone = result.copy(
                viewX = phoneDoc?.viewX ?: result.viewX,
                viewY = phoneDoc?.viewY ?: result.viewY,
                viewScale = phoneDoc?.viewScale ?: result.viewScale,
            )
            phone.write("$id/${Library.DOC}", Library.json.encodeToString(CanvasDoc.serializer(), forPhone).toByteArray())
            phone.write("$id/${Library.META}", Library.json.encodeToString(CanvasMeta.serializer(), meta).toByteArray())
        }
        if (!sameAsDesk) {
            val forDesk = if (deskDoc != null) result.copy(viewX = deskDoc.viewX, viewY = deskDoc.viewY, viewScale = deskDoc.viewScale)
            else result.copy(viewX = phoneDoc?.viewX ?: 0f, viewY = phoneDoc?.viewY ?: 0f, viewScale = phoneDoc?.viewScale ?: 1f)
            library.write(forDesk, meta)
        }
        library.saveBase(result)

        return when {
            sameAsPhone && sameAsDesk -> r
            sameAsDesk -> r.copy(toPhone = r.toPhone + 1)
            sameAsPhone -> r.copy(fromPhone = r.fromPhone + 1)
            else -> r.copy(merged = r.merged + 1)
        }
    }
}
