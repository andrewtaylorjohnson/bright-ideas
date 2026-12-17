package com.andre.ideas.web.platform

import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid

/*
 * Browser stand-ins for the few java.* classes the shared code uses (see copyShared in
 * build.gradle.kts). Files are virtual: [MemoryFiles] keeps them in memory, and the web's
 * storage (WebStore) takes media files from there into the browser's own storage.
 */

object UUID {
    @OptIn(ExperimentalUuidApi::class)
    fun randomUUID(): String = Uuid.random().toString()
}

/** The virtual files written through [File] (recordings in progress, and finished clips until stored). */
object MemoryFiles {
    val files = LinkedHashMap<String, ByteArray>()

    /** Called when a file is finished (closed or renamed into place), and when one is deleted (bytes null). */
    var onChange: (path: String, bytes: ByteArray?) -> Unit = { _, _ -> }
}

class File(val path: String) {
    constructor(dir: File, name: String) : this(dir.path.trimEnd('/') + "/" + name)
    constructor(dir: String, name: String) : this(dir.trimEnd('/') + "/" + name)

    val name: String get() = path.substringAfterLast('/')
    val parentFile: File? get() = path.substringBeforeLast('/', "").takeIf { it.isNotEmpty() }?.let(::File)

    fun exists() = path in MemoryFiles.files
    val isFile get() = exists()

    fun delete(): Boolean {
        val had = MemoryFiles.files.remove(path) != null
        MemoryFiles.onChange(path, null)
        return had
    }

    fun readBytes(): ByteArray = MemoryFiles.files[path] ?: throw IllegalStateException("no file $path")

    fun writeBytes(bytes: ByteArray) {
        MemoryFiles.files[path] = bytes
        MemoryFiles.onChange(path, bytes)
    }

    fun renameTo(to: File): Boolean {
        val bytes = MemoryFiles.files.remove(path) ?: return false
        MemoryFiles.files[to.path] = bytes
        MemoryFiles.onChange(to.path, bytes)
        return true
    }

    fun mkdirs() = true

    fun outputStream(): OutputStream = FileOutputStream(this)
    fun inputStream(): InputStream = InputStream(readBytes())

    override fun toString() = path
    override fun equals(other: Any?) = other is File && other.path == path
    override fun hashCode() = path.hashCode()
}

abstract class OutputStream : AutoCloseable {
    abstract fun write(b: ByteArray, off: Int, len: Int)
    fun write(b: ByteArray) = write(b, 0, b.size)
    override fun close() {}
}

/** Grows a buffer, and stores it as the file's bytes when closed. */
private class FileOutputStream(private val file: File) : OutputStream() {
    private var buf = ByteArray(64 * 1024)
    private var size = 0

    override fun write(b: ByteArray, off: Int, len: Int) {
        if (size + len > buf.size) buf = buf.copyOf(maxOf(buf.size * 2, size + len))
        b.copyInto(buf, size, off, off + len)
        size += len
    }

    override fun close() {
        MemoryFiles.files[file.path] = buf.copyOf(size)
    }
}

class BufferedOutputStream(private val out: OutputStream, @Suppress("UNUSED_PARAMETER") size: Int = 0) : OutputStream() {
    override fun write(b: ByteArray, off: Int, len: Int) = out.write(b, off, len)
    override fun close() = out.close()
}

class InputStream(private val bytes: ByteArray) : AutoCloseable {
    fun copyTo(out: OutputStream, @Suppress("UNUSED_PARAMETER") bufferSize: Int = 0): Long {
        out.write(bytes, 0, bytes.size)
        return bytes.size.toLong()
    }

    override fun close() {}
}
