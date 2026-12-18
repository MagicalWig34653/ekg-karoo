package ekg.core

import java.io.File

/** Hilfsprogramm für CrashTest: schreibt endlos, bis der Elternprozess es hart beendet. */
fun main(args: Array<String>) {
    val (path, readyPath, seed) = args
    val rec = Recorder(JournalWriter.create(File(path), 130, 0))
    val sim = EcgSimulator(seed.toLong())
    var idx = 0L
    var blocks = 0
    while (true) {
        val chunk = sim.next(130) // eine Sekunde, wie ein Gurt-Paket
        rec.feed(idx, chunk)
        idx += chunk.size
        if (idx % 650 == 0L) blocks++
        Thread.sleep(1)
        if (blocks == 6 && !File(readyPath).exists()) File(readyPath).writeText("ok")
    }
}
