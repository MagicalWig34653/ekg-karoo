package ekg.core

/** 60 s aus der MIT-BIH-Datenbank in der Schleife (Herkunft und Lizenz: resources/ekg/QUELLE.md). */
class MitBihSource : SampleSource {
    companion object {
        const val ATTRIBUTION = "Aufnahme 100 der MIT-BIH Arrhythmia Database (PhysioNet), Lizenz ODC-By 1.0."
    }

    private val values: ShortArray = MitBihSource::class.java.getResourceAsStream("/ekg/mitbih-100.i16")!!.use { it.readBytes() }
        .let { b -> ShortArray(b.size / 2) { ((b[2 * it].toInt() and 0xFF) or (b[2 * it + 1].toInt() shl 8)).toShort() } }

    override val sampleRateHz = 130
    override var position = 0L
        private set

    override fun next(count: Int) = ShortArray(count) { values[((position + it) % values.size).toInt()] }.also { position += count }
    override fun skip(count: Int) { position += count }
}
