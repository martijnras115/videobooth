package nl.videobooth.booth

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.core.content.ContextCompat
import com.hoho.android.usbserial.driver.CdcAcmSerialDriver
import com.hoho.android.usbserial.driver.UsbSerialPort
import com.hoho.android.usbserial.driver.UsbSerialProber
import com.hoho.android.usbserial.util.SerialInputOutputManager
import java.util.concurrent.Executors

/** Alle meldingen komen binnen op de main thread. */
interface ArduinoListener {
    fun onArduinoLine(line: String)
    fun onArduinoConnection(connected: Boolean, info: String)
}

interface ArduinoLink {
    val connected: Boolean
    val info: String
    fun start()
    fun send(cmd: String)
    fun reconnect()
    fun close()
}

/** Echte Arduino via USB serieel (115200 baud, één regel per commando). */
class UsbArduino(
    private val ctx: Context,
    private val listener: ArduinoListener,
) : ArduinoLink, SerialInputOutputManager.Listener {

    companion object {
        const val ACTION_USB_PERMISSION = "nl.videobooth.booth.USB_PERMISSION"
    }

    private val usb = ctx.getSystemService(Context.USB_SERVICE) as UsbManager
    private val main = Handler(Looper.getMainLooper())
    private val executor = Executors.newSingleThreadExecutor()
    private var port: UsbSerialPort? = null
    private var io: SerialInputOutputManager? = null
    private val rx = StringBuilder()
    private var registered = false

    override var connected = false
        private set
    override var info = "Geen Arduino gevonden"
        private set

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            when (i.action) {
                ACTION_USB_PERMISSION -> {
                    if (i.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)) connect()
                    else report(false, "USB toestemming geweigerd")
                }
                UsbManager.ACTION_USB_DEVICE_ATTACHED -> connect()
                UsbManager.ACTION_USB_DEVICE_DETACHED -> {
                    disconnect()
                    report(false, "Arduino losgekoppeld")
                }
            }
        }
    }

    override fun start() {
        if (!registered) {
            val f = IntentFilter().apply {
                addAction(ACTION_USB_PERMISSION)
                addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
                addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
            }
            ContextCompat.registerReceiver(ctx, receiver, f, ContextCompat.RECEIVER_EXPORTED)
            registered = true
        }
        connect()
    }

    private fun findDevice(): UsbDevice? =
        usb.deviceList.values.firstOrNull { it.vendorId == 0x2341 || it.vendorId == 0x303A }
            ?: usb.deviceList.values.firstOrNull { UsbSerialProber.getDefaultProber().probeDevice(it) != null }

    private fun connect() {
        if (port != null) return
        val device = findDevice()
        if (device == null) { report(false, "Geen Arduino gevonden"); return }
        if (!usb.hasPermission(device)) {
            report(false, "Wacht op USB toestemming")
            val flags = if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
            val pi = PendingIntent.getBroadcast(
                ctx, 0, Intent(ACTION_USB_PERMISSION).setPackage(ctx.packageName), flags)
            usb.requestPermission(device, pi)
            return
        }
        try {
            val driver = UsbSerialProber.getDefaultProber().probeDevice(device) ?: CdcAcmSerialDriver(device)
            val conn = usb.openDevice(device) ?: throw IllegalStateException("kan USB niet openen")
            val p = driver.ports[0]
            p.open(conn)
            p.setParameters(115200, 8, UsbSerialPort.STOPBITS_1, UsbSerialPort.PARITY_NONE)
            try { p.dtr = true; p.rts = true } catch (_: Exception) { }
            port = p
            io = SerialInputOutputManager(p, this).also { it.start() }
            report(true, "Arduino verbonden (${device.productName ?: "USB"})")
        } catch (e: Exception) {
            disconnect()
            report(false, "Verbinden mislukt: ${e.message}")
        }
    }

    private fun disconnect() {
        io?.stop(); io = null
        try { port?.close() } catch (_: Exception) { }
        port = null
        synchronized(rx) { rx.setLength(0) }
    }

    private fun report(c: Boolean, text: String) {
        main.post {
            val changed = c != connected || text != info
            connected = c
            info = text
            if (changed) listener.onArduinoConnection(c, text)
        }
    }

    override fun send(cmd: String) {
        val p = port ?: return
        executor.execute {
            try { p.write("$cmd\n".toByteArray(), 500) } catch (_: Exception) { }
        }
    }

    override fun reconnect() { disconnect(); connect() }

    override fun close() {
        disconnect()
        if (registered) { try { ctx.unregisterReceiver(receiver) } catch (_: Exception) { }; registered = false }
        executor.shutdown()
    }

    override fun onNewData(data: ByteArray) {
        val lines = ArrayList<String>()
        synchronized(rx) {
            rx.append(String(data))
            while (true) {
                val i = rx.indexOf("\n")
                if (i < 0) break
                val line = rx.substring(0, i).trim()
                rx.delete(0, i + 1)
                if (line.isNotEmpty()) lines.add(line)
            }
            if (rx.length > 1000) rx.setLength(0)
        }
        if (lines.isNotEmpty()) main.post { lines.forEach { listener.onArduinoLine(it) } }
    }

    override fun onRunError(e: Exception) {
        main.post { disconnect() }
        report(false, "Verbinding met Arduino verbroken")
    }
}

/** Nep-Arduino om de app zonder camera te kunnen proberen. */
class DemoArduino(private val listener: ArduinoListener) : ArduinoLink {
    private val main = Handler(Looper.getMainLooper())
    private var recording = false
    override val connected = true
    override val info = "Demo zonder Arduino (er wordt niets opgenomen)"

    override fun start() { main.post { listener.onArduinoConnection(true, info) } }

    private fun reply(delay: Long, vararg lines: String) {
        main.postDelayed({ lines.forEach { listener.onArduinoLine(it) } }, delay)
    }

    override fun send(cmd: String) {
        when (cmd.trim().uppercase()) {
            "HB", "PING" -> reply(20, "PONG")
            "START" -> if (recording) reply(20, "OK ALREADY_RECORDING", "EVT RECORDING") else {
                recording = true
                reply(20, "OK STARTING"); reply(900, "EVT TALLY_ON", "EVT RECORDING")
            }
            "STOP" -> if (!recording) reply(20, "OK NOT_RECORDING", "EVT STOPPED") else {
                recording = false
                reply(20, "OK STOPPING"); reply(1600, "EVT TALLY_OFF", "EVT STOPPED")
            }
            "STATUS" -> reply(20, "STATUS state=${if (recording) "RECORDING" else "IDLE"} demo=1")
            else -> reply(20, "OK ${cmd.trim().uppercase()}")
        }
    }

    override fun reconnect() = start()
    override fun close() { main.removeCallbacksAndMessages(null) }
}
