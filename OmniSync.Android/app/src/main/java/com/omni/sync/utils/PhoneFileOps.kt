package com.omni.sync.utils

import android.system.Os
import android.system.OsConstants
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/**
 * File work for the phone tab of the Files screen. Blocking: call it off the main thread.
 *
 * Nothing is ever overwritten: a taken name becomes "name (2)". If copying, zipping or extracting
 * stops halfway, the unfinished result is removed. [Step] is called with the bytes just handled
 * and may throw to cancel. Error messages are meant for the user; never log them, they hold names.
 */
object PhoneFileOps {
    fun interface Step { fun add(bytes: Long) }

    private fun linkMode(file: File): Int? = runCatching { Os.lstat(file.path).st_mode }.getOrNull()

    /** Links are never followed, or deleting a folder could delete files somewhere else. */
    fun isLink(file: File): Boolean = linkMode(file)?.let { OsConstants.S_ISLNK(it) } == true

    private fun isRealFolder(file: File) = file.isDirectory && !isLink(file)

    private fun children(folder: File): Array<File> =
        folder.listFiles() ?: throw IOException("Android doesn't allow opening ${folder.name}")

    /** Visits [file] and everything below it, skipping folders that can't be opened. */
    fun walk(file: File, visit: (File) -> Unit) {
        visit(file)
        if (isRealFolder(file)) file.listFiles()?.forEach { walk(it, visit) }
    }

    fun sizeOf(file: File, step: Step): Long {
        var total = 0L
        walk(file) { step.add(0); if (!it.isDirectory) total += it.length() }
        return total
    }

    /** A name in [folder] that isn't taken yet, based on [name]. */
    fun freeName(folder: File, name: String, isFolder: Boolean): File {
        val dot = if (isFolder) -1 else name.lastIndexOf('.')
        val base = if (dot > 0) name.substring(0, dot) else name
        val extension = if (dot > 0) name.substring(dot) else ""
        var target = File(folder, name)
        var number = 2
        while (linkMode(target) != null) target = File(folder, "$base (${number++})$extension")
        return target
    }

    private fun requireOutside(source: File, folder: File) {
        val from = source.canonicalPath
        val to = folder.canonicalPath
        if (source.isDirectory && (to == from || to.startsWith("$from/")))
            throw IOException("${source.name} can't be placed inside itself")
    }

    /** Runs [write] for a new [target] and removes whatever it left behind when it fails. */
    private fun creating(target: File, write: () -> Unit) {
        try { write() } catch (e: Throwable) {
            runCatching { delete(target) {} }
            throw e
        }
    }

    fun copy(source: File, folder: File, step: Step) {
        requireOutside(source, folder)
        val needed = sizeOf(source, step)
        if (needed > folder.usableSpace) throw IOException("Not enough free space for ${source.name}")
        val target = freeName(folder, source.name, source.isDirectory)
        creating(target) { copyTo(source, target, step) }
    }

    private fun copyTo(source: File, target: File, step: Step) {
        if (isLink(source)) throw IOException("${source.name} is a link and can't be copied")
        if (source.isDirectory) {
            if (!target.mkdir()) throw IOException("Couldn't create ${target.name}")
            children(source).forEach { copyTo(it, File(target, it.name), step) }
        } else {
            source.inputStream().use { input -> target.outputStream().use { pump(input, it, step) } }
        }
        target.setLastModified(source.lastModified())
    }

    /** Renames when possible. Between storages it copies first and only then deletes the original. */
    fun move(source: File, folder: File, step: Step) {
        requireOutside(source, folder)
        if (source.parentFile?.canonicalPath == folder.canonicalPath) return
        if (source.renameTo(freeName(folder, source.name, source.isDirectory))) return
        copy(source, folder, step)
        delete(source, step)
    }

    fun delete(file: File, step: Step) {
        step.add(0)
        if (isRealFolder(file)) children(file).forEach { delete(it, step) }
        if (!file.delete() && linkMode(file) != null) throw IOException("Couldn't delete ${file.name}")
    }

    fun rename(file: File, name: String) {
        val target = File(file.parentFile, name)
        // Shared storage ignores case, so "a" -> "A" looks taken although it is the same file.
        if (!name.equals(file.name, ignoreCase = true) && linkMode(target) != null)
            throw IOException("$name already exists")
        if (!file.renameTo(target)) throw IOException("Couldn't rename ${file.name}")
    }

    fun zip(sources: List<File>, target: File, step: Step) = creating(target) {
        ZipOutputStream(target.outputStream().buffered()).use { zip ->
            fun add(file: File, path: String) {
                step.add(0)
                if (isLink(file)) throw IOException("${file.name} is a link and can't be zipped")
                val entry = ZipEntry(if (file.isDirectory) "$path/" else path)
                entry.time = file.lastModified()
                zip.putNextEntry(entry)
                if (!file.isDirectory) file.inputStream().use { pump(it, zip, step) }
                zip.closeEntry()
                if (file.isDirectory) children(file).forEach { add(it, "$path/${it.name}") }
            }
            sources.forEach { add(it, it.name) }
        }
    }

    /** Extracts into the new folder [target]. */
    fun unzip(archive: File, target: File, step: Step) = creating(target) {
        if (!target.mkdir()) throw IOException("Couldn't create ${target.name}")
        val inside = target.canonicalPath + "/"
        ZipFile(archive).use { zip ->
            for (entry in zip.entries()) {
                step.add(0)
                val file = File(target, entry.name)
                // An entry such as "../../x" would land outside the new folder.
                if (!(file.canonicalPath + "/").startsWith(inside)) throw IOException("The zip contains an unsafe path")
                if (entry.isDirectory) { file.mkdirs(); continue }
                file.parentFile?.mkdirs()
                zip.getInputStream(entry).use { input -> file.outputStream().use { pump(input, it, step) } }
                if (entry.time > 0) file.setLastModified(entry.time)
            }
        }
    }

    private fun pump(input: InputStream, output: OutputStream, step: Step) {
        val buffer = ByteArray(256 * 1024)
        while (true) {
            val read = input.read(buffer)
            if (read < 0) return
            output.write(buffer, 0, read)
            step.add(read.toLong())
        }
    }
}
