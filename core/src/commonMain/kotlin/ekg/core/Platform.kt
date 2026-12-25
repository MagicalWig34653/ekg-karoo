package ekg.core

/** Datei oder Ordner; auf der JVM und auf Android schlicht `java.io.File`, auf dem iPhone ein Pfad. */
expect class PlatformFile

expect fun PlatformFile.child(name: String): PlatformFile
/** Datei neben dieser, mit angehängter Endung (`a.journal` + `.strap`). */
expect fun PlatformFile.sibling(suffix: String): PlatformFile
expect val PlatformFile.fileName: String
expect val PlatformFile.pathString: String
expect val PlatformFile.isPlainFile: Boolean
expect val PlatformFile.isPresent: Boolean
expect val PlatformFile.sizeBytes: Long
expect val PlatformFile.modifiedMs: Long
expect fun PlatformFile.readAll(): ByteArray
expect fun PlatformFile.writeAll(bytes: ByteArray)
expect fun PlatformFile.makeDirs()
expect fun PlatformFile.entries(): List<PlatformFile>
/** true, wenn jetzt weg. */
expect fun PlatformFile.remove(): Boolean
/** Umbenennen, ein vorhandenes Ziel wird ersetzt; wirft [IOException]. */
expect fun PlatformFile.moveTo(target: PlatformFile)

/** Fehler beim Lesen oder Schreiben. */
expect open class IOException(message: String?) : Exception

/** Offene Datei zum Anhängen; jeder [write] ist ein Schreibaufruf und danach auf dem Speicher. */
internal expect class AppendFile(file: PlatformFile) {
    fun truncate(length: Long)
    fun seekEnd()
    fun write(bytes: ByteArray)
    fun close()
}

internal expect fun sha256Hex(bytes: ByteArray): String

/** A lock, reentrant. On the iPhone one for all: the list is read beside the main thread. */
internal expect fun <T> locked(lock: Any, block: () -> T): T

/** Bytes der MIT-BIH-Beispielaufnahme (Herkunft: QUELLE.md). */
internal expect fun mitbihBytes(): ByteArray

/** `@Synchronized` on the JVM; no effect on the iPhone (the engine lives on the main thread there). */
@OptIn(ExperimentalMultiplatform::class)
@OptionalExpectation
@Target(AnnotationTarget.FUNCTION, AnnotationTarget.PROPERTY_GETTER)
expect annotation class JvmSync()
