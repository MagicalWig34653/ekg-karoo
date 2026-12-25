@file:OptIn(ExperimentalForeignApi::class)

package ekg.core

import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.UByteVar
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.convert
import kotlinx.cinterop.get
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.plus
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.toKString
import kotlinx.cinterop.usePinned
import platform.CoreCrypto.CC_SHA256
import platform.CoreCrypto.CC_SHA256_DIGEST_LENGTH
import platform.Foundation.NSBundle
import platform.Foundation.NSFileManager
import platform.Foundation.NSRecursiveLock
import platform.posix.O_CREAT
import platform.posix.O_RDONLY
import platform.posix.O_RDWR
import platform.posix.O_TRUNC
import platform.posix.O_WRONLY
import platform.posix.SEEK_END
import platform.posix.S_IFDIR
import platform.posix.S_IFMT
import platform.posix.S_IFREG
import platform.posix.close
import platform.posix.errno
import platform.posix.fsync
import platform.posix.ftruncate
import platform.posix.lseek
import platform.posix.mkdir
import platform.posix.open
import platform.posix.read
import platform.posix.remove
import platform.posix.rename
import platform.posix.stat
import platform.posix.strerror
import platform.posix.write

actual class PlatformFile(val path: String) {
    override fun toString() = path
}

actual fun PlatformFile.child(name: String) = PlatformFile("$path/$name")
actual fun PlatformFile.sibling(suffix: String) = PlatformFile(path + suffix)
actual val PlatformFile.fileName: String get() = path.substringAfterLast('/')
actual val PlatformFile.pathString: String get() = path

private class Info(val mode: Int, val size: Long, val modifiedMs: Long)

private fun info(path: String): Info? = memScoped {
    val s = alloc<stat>()
    if (stat(path, s.ptr) != 0) return null
    Info(s.st_mode.toInt(), s.st_size, s.st_mtimespec.tv_sec * 1000 + s.st_mtimespec.tv_nsec / 1_000_000)
}

actual val PlatformFile.isPlainFile: Boolean get() = info(path)?.let { it.mode and S_IFMT.toInt() == S_IFREG.toInt() } ?: false
actual val PlatformFile.isPresent: Boolean get() = info(path) != null
actual val PlatformFile.sizeBytes: Long get() = info(path)?.size ?: 0
actual val PlatformFile.modifiedMs: Long get() = info(path)?.modifiedMs ?: 0

private fun fail(what: String): Nothing = throw IOException("$what: ${strerror(errno)?.toKString()}")

private fun openFd(path: String, flags: Int): Int {
    val fd = open(path, flags, 0x1A4) // rw-r--r--
    if (fd < 0) fail("Öffnen $path")
    return fd
}

private fun writeFully(fd: Int, bytes: ByteArray) {
    if (bytes.isEmpty()) return
    bytes.usePinned { p ->
        var done = 0
        while (done < bytes.size) {
            val n = write(fd, p.addressOf(done), (bytes.size - done).convert())
            if (n <= 0) fail("Schreiben")
            done += n.toInt()
        }
    }
}

actual fun PlatformFile.readAll(): ByteArray {
    val size = info(path)?.size ?: fail("Lesen $path")
    val out = ByteArray(size.toInt())
    val fd = openFd(path, O_RDONLY)
    try {
        if (out.isNotEmpty()) out.usePinned { p ->
            var done = 0
            while (done < out.size) {
                val n = read(fd, p.addressOf(done), (out.size - done).convert())
                if (n <= 0) fail("Lesen $path")
                done += n.toInt()
            }
        }
    } finally { close(fd) }
    return out
}

actual fun PlatformFile.writeAll(bytes: ByteArray) {
    val fd = openFd(path, O_WRONLY or O_CREAT or O_TRUNC)
    try { writeFully(fd, bytes) } finally { close(fd) }
}

actual fun PlatformFile.makeDirs() {
    var p = ""
    for (part in path.split('/')) {
        p = if (p.isEmpty() && !path.startsWith("/")) part else "$p/$part"
        if (part.isNotEmpty() && info(p) == null) mkdir(p, 0x1ED.convert()) // rwxr-xr-x
    }
}

actual fun PlatformFile.entries(): List<PlatformFile> =
    NSFileManager.defaultManager.contentsOfDirectoryAtPath(path, null)?.map { child(it as String) } ?: emptyList()

actual fun PlatformFile.remove(): Boolean = remove(path) == 0

actual fun PlatformFile.moveTo(target: PlatformFile) {
    if (rename(path, target.path) != 0) fail("Umbenennen nach ${target.path}")
}

actual open class IOException actual constructor(message: String?) : Exception(message)

internal actual class AppendFile actual constructor(file: PlatformFile) {
    private val fd = openFd(file.path, O_RDWR or O_CREAT)
    private fun sync() { if (fsync(fd) != 0) fail("Sichern") }
    actual fun truncate(length: Long) { if (ftruncate(fd, length) != 0) fail("Kürzen"); sync() }
    actual fun seekEnd() { if (lseek(fd, 0, SEEK_END) < 0) fail("Suchen") }
    actual fun write(bytes: ByteArray) { writeFully(fd, bytes); sync() }
    actual fun close() { close(fd) }
}

internal actual fun sha256Hex(bytes: ByteArray): String = memScoped {
    val out = allocArray<UByteVar>(CC_SHA256_DIGEST_LENGTH)
    if (bytes.isEmpty()) CC_SHA256(null, 0u, out) else bytes.usePinned { CC_SHA256(it.addressOf(0), bytes.size.convert(), out) }
    (0 until CC_SHA256_DIGEST_LENGTH).joinToString("") { out[it].toString(16).padStart(2, '0') }
}

private val sharedLock = NSRecursiveLock()

internal actual fun <T> locked(lock: Any, block: () -> T): T {
    sharedLock.lock()
    try { return block() } finally { sharedLock.unlock() }
}

internal actual fun mitbihBytes(): ByteArray {
    val path = NSBundle.mainBundle.pathForResource("mitbih-100", "i16") ?: throw IOException("mitbih-100.i16 fehlt in der App")
    return PlatformFile(path).readAll()
}
