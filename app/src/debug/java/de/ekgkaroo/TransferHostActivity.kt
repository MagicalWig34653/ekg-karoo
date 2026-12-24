package de.ekgkaroo

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Bundle
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import ekg.transfer.LocalNet
import ekg.transfer.QrCode
import ekg.transfer.TransferEvent
import java.net.Inet4Address
import java.net.InetAddress

/**
 * Debug only: the pages for pairing do not exist yet. This one shows the QR code of the real transfer and what happens, to
 * try the emulator and an iPhone simulator together: `am start -n de.ekgkaroo/.TransferHostActivity`, for one recording
 * `--es id <id>`.
 */
class TransferHostActivity : Activity() {
    private val app get() = application as App
    private lateinit var line: TextView

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val page = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Color.WHITE); setPadding(20, 20, 20, 20) }
        page.addView(TextView(this).apply { text = "Testseite · nur Emulator"; setTextColor(Color.GRAY) })
        val image = ImageView(this)
        page.addView(image, LinearLayout.LayoutParams(-1, 440))
        line = TextView(this).apply { setTextColor(Color.BLACK); textSize = 14f }
        page.addView(line)
        setContentView(page)
        app.prefs.noticeAccepted = true
        app.transfer.onEvent = { e -> runOnUiThread { line.append(describe(e) + "\n") } }
        val shown: (QrCode?) -> Unit = { qr -> runOnUiThread { if (qr == null) line.append("kein WLAN\n") else image.setImageBitmap(bitmap(qr.text())) } }
        // `--ez tunnel true`: reached with `adb forward` on 127.0.0.1 instead of over the Wi-Fi
        if (intent.getBooleanExtra("tunnel", false)) app.transfer.testNet = LocalNet(InetAddress.getByName("127.0.0.1") as Inet4Address, 8)
        val id = intent.getStringExtra("id")
        image.postDelayed({
            if (isFinishing) return@postDelayed
            app.transfer.appOpen(true) // now the page before this one has closed it for itself
            if (id == null) app.transfer.showPairing(shown) else app.transfer.showOne(id, shown)
        }, 1000)
    }

    /** Before the next page opens the transfer for itself. */
    override fun onPause() {
        app.transfer.onEvent = null
        app.transfer.appOpen(false)
        app.transfer.testNet = null
        finish()
        super.onPause()
    }

    private fun describe(e: TransferEvent) = when (e) {
        is TransferEvent.Connected -> if (e.pairedNow) "gekoppelt mit ${e.name}" else "verbunden mit ${e.name}"
        is TransferEvent.Progress -> "${e.id}: ${e.sent * 100 / e.size} %"
        is TransferEvent.Received -> "${e.id}: angekommen und geprüft"
        is TransferEvent.Unpaired -> "Kopplung aufgehoben"
        is TransferEvent.Closed -> "geschlossen: ${e.reason}"
    }

    private fun bitmap(text: String): Bitmap {
        val m = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 440, 440, mapOf(EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M))
        return Bitmap.createBitmap(m.width, m.height, Bitmap.Config.RGB_565).apply {
            for (y in 0 until height) for (x in 0 until width) setPixel(x, y, if (m[x, y]) Color.BLACK else Color.WHITE)
        }
    }
}
