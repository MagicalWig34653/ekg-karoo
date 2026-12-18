package ekg.core

import java.io.File
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

actual typealias PlatformFile = File

actual fun PlatformFile.child(name: String): PlatformFile = File(this, name)
actual fun PlatformFile.sibling(suffix: String): PlatformFile = File(path + suffix)
actual val PlatformFile.fileName: String get() = name
actual val PlatformFile.pathString: String get() = path
actual val PlatformFile.isPlainFile: Boolean get() = isFile
actual val PlatformFile.isPresent: Boolean get() = exists()
actual val PlatformFile.sizeBytes: Long get() = length()
actual val PlatformFile.modifiedMs: Long get() = lastModified()
actual fun PlatformFile.readAll(): ByteArray = readBytes()
actual fun PlatformFile.writeAll(bytes: ByteArray) = writeBytes(bytes)
actual fun PlatformFile.makeDirs() { mkdirs() }
actual fun PlatformFile.entries(): List<PlatformFile> = listFiles()?.toList() ?: emptyList()
actual fun PlatformFile.remove(): Boolean = delete()
actual fun PlatformFile.moveTo(target: PlatformFile) {
    Files.move(toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
}

actual typealias IOException = java.io.IOException

internal actual class AppendFile actual constructor(file: PlatformFile) {
    private val raf = RandomAccessFile(file, "rw")
    actual fun truncate(length: Long) { raf.setLength(length); raf.fd.sync() }
    actual fun seekEnd() = raf.seek(raf.length())
    actual fun write(bytes: ByteArray) { raf.write(bytes); raf.fd.sync() }
    actual fun close() = raf.close()
}

internal actual fun sha256Hex(bytes: ByteArray): String =
    MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

internal actual fun <T> locked(lock: Any, block: () -> T): T = synchronized(lock, block)

internal actual fun mitbihBytes(): ByteArray =
    MitBihSource::class.java.getResourceAsStream("/ekg/mitbih-100.i16")!!.use { it.readBytes() }

actual typealias JvmSync = kotlin.jvm.Synchronized
