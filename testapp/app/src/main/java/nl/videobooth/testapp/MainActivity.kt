package nl.videobooth.testapp

import android.app.Activity
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Color
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.hoho.android.usbserial.driver.CdcAcmSerialDriver
import com.hoho.android.usbserial.driver.UsbSerialPort
import com.hoho.android.usbserial.driver.UsbSerialProber
import com.hoho.android.usbserial.util.SerialInputOutputManager
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/**
 * Testapp voor de videobooth: praat via USB met de Arduino (booth_controller)
 * en laat zien of de tablet tegelijk laadt.
 */
class MainActivity : Activity(), SerialInputOutputManager.Listener {

    companion object {
        private const val ACTION_USB_PERMISSION = "nl.videobooth.testapp.USB_PERMISSION"
    }

    private lateinit var usbManager: UsbManager
    private lateinit var usbStatus: TextView
    private lateinit var batteryStatus: TextView
    private lateinit var logView: TextView
    private lateinit var logScroll: ScrollView
    private lateinit var heartbeatButton: Button

    private val handler = Handler(Looper.getMainLooper())
    private val executor = Executors.newSingleThreadExecutor()
    private var port: UsbSerialPort? = null
    private var ioManager: SerialInputOutputManager? = null
    private val rxBuffer = StringBuilder()
    private var heartbeat = false
    private val timeFmt = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)

    // ---------------- lifecycle ----------------

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        usbManager = getSystemService(Context.USB_SERVICE) as UsbManager
        setContentView(buildUi())

        val usbFilter = IntentFilter().apply {
            addAction(ACTION_USB_PERMISSION)
            addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
        }
        ContextCompat.registerReceiver(this, usbReceiver, usbFilter, ContextCompat.RECEIVER_EXPORTED)
        ContextCompat.registerReceiver(
            this, batteryReceiver,
            IntentFilter(Intent.ACTION_BATTERY_CHANGED), ContextCompat.RECEIVER_EXPORTED
        )
        handler.post(batteryTick)
        log("App gestart")
        connect()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.action == UsbManager.ACTION_USB_DEVICE_ATTACHED) {
            log("USB apparaat aangesloten")
            connect()
        }
    }

    override fun onDestroy() {
        heartbeat = false
        handler.removeCallbacksAndMessages(null)
        unregisterReceiver(usbReceiver)
        unregisterReceiver(batteryReceiver)
        disconnect()
        executor.shutdown()
        super.onDestroy()
    }

    // ---------------- UI ----------------

    private fun buildUi(): LinearLayout {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(24, 24, 24, 24)
            setBackgroundColor(Color.rgb(20, 20, 20))
        }
        usbStatus = label(22f)
        batteryStatus = label(18f)
        root.addView(usbStatus)
        root.addView(batteryStatus)

        val row1 = row()
        row1.addView(cmdButton("START", Color.rgb(30, 140, 60)))
        row1.addView(cmdButton("STOP", Color.rgb(170, 40, 40)))
        row1.addView(cmdButton("STATUS"))
        row1.addView(cmdButton("PING"))
        root.addView(row1)

        val row2 = row()
        row2.addView(cmdButton("CAL"))
        row2.addView(cmdButton("RAW ON"))
        row2.addView(cmdButton("RAW OFF"))
        row2.addView(cmdButton("PRESS"))
        root.addView(row2)

        val row3 = row()
        row3.addView(cmdButton("SET WATCHDOG 10"))
        row3.addView(cmdButton("SET WATCHDOG 0"))
        heartbeatButton = button("Heartbeat: uit") { toggleHeartbeat() }
        row3.addView(heartbeatButton)
        row3.addView(button("Opnieuw verbinden") { disconnect(); connect() })
        root.addView(row3)

        logView = label(14f).apply { typeface = android.graphics.Typeface.MONOSPACE }
        logScroll = ScrollView(this).apply { addView(logView) }
        root.addView(logScroll, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        return root
    }

    private fun label(size: Float) = TextView(this).apply {
        textSize = size
        setTextColor(Color.WHITE)
        setPadding(0, 8, 0, 8)
    }

    private fun row() = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }

    private fun button(text: String, onClick: () -> Unit) = Button(this).apply {
        this.text = text
        isAllCaps = false
        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        setOnClickListener { onClick() }
    }

    private fun cmdButton(cmd: String, color: Int? = null) = button(cmd) { send(cmd) }.apply {
        if (color != null) { setBackgroundColor(color); setTextColor(Color.WHITE) }
    }

    private fun log(msg: String) {
        val line = "${timeFmt.format(Date())}  $msg\n"
        runOnUiThread {
            logView.append(line)
            if (logView.length() > 60000) logView.text = logView.text.subSequence(30000, logView.length())
            logScroll.post { logScroll.fullScroll(ScrollView.FOCUS_DOWN) }
        }
    }

    // ---------------- USB ----------------

    private fun findDevice(): UsbDevice? =
        usbManager.deviceList.values.firstOrNull { it.vendorId == 0x2341 || it.vendorId == 0x303A }
            ?: usbManager.deviceList.values.firstOrNull()

    private fun connect() {
        if (port != null) return
        val device = findDevice()
        if (device == null) {
            setUsbStatus("Geen Arduino gevonden", Color.rgb(230, 160, 40))
            return
        }
        if (!usbManager.hasPermission(device)) {
            setUsbStatus("Toestemming vragen voor USB...", Color.rgb(230, 160, 40))
            val flags = if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
            val pi = PendingIntent.getBroadcast(
                this, 0, Intent(ACTION_USB_PERMISSION).setPackage(packageName), flags)
            usbManager.requestPermission(device, pi)
            return
        }
        try {
            val driver = UsbSerialProber.getDefaultProber().probeDevice(device)
                ?: CdcAcmSerialDriver(device)
            val connection = usbManager.openDevice(device)
                ?: throw IllegalStateException("openDevice gaf null")
            val p = driver.ports[0]
            p.open(connection)
            p.setParameters(115200, 8, UsbSerialPort.STOPBITS_1, UsbSerialPort.PARITY_NONE)
            try { p.dtr = true; p.rts = true } catch (_: Exception) { }
            port = p
            ioManager = SerialInputOutputManager(p, this).also { it.start() }
            setUsbStatus("Verbonden: ${device.productName ?: "USB"} (VID %04X PID %04X)"
                .format(device.vendorId, device.productId), Color.rgb(80, 200, 120))
            log("Verbonden met ${device.deviceName}")
            handler.postDelayed({ send("STATUS") }, 800)
        } catch (e: Exception) {
            setUsbStatus("Verbinden mislukt: ${e.message}", Color.rgb(230, 80, 80))
            log("FOUT bij verbinden: $e")
            disconnect()
        }
    }

    private fun disconnect() {
        ioManager?.stop(); ioManager = null
        try { port?.close() } catch (_: Exception) { }
        port = null
    }

    private fun setUsbStatus(text: String, color: Int) = runOnUiThread {
        usbStatus.text = text
        usbStatus.setTextColor(color)
    }

    private fun send(cmd: String, quiet: Boolean = false) {
        val p = port
        if (p == null) { log("Niet verbonden, kan '$cmd' niet sturen"); return }
        if (!quiet) log(">> $cmd")
        executor.execute {
            try { p.write("$cmd\n".toByteArray(), 500) }
            catch (e: Exception) { log("FOUT bij sturen: $e") }
        }
    }

    override fun onNewData(data: ByteArray) {
        synchronized(rxBuffer) {
            rxBuffer.append(String(data))
            while (true) {
                val i = rxBuffer.indexOf("\n")
                if (i < 0) break
                val line = rxBuffer.substring(0, i).trim()
                rxBuffer.delete(0, i + 1)
                if (line.isNotEmpty() && !(heartbeat && line == "PONG")) log("<< $line")
            }
        }
    }

    override fun onRunError(e: Exception) {
        log("Verbinding verbroken: ${e.message}")
        setUsbStatus("Verbinding verbroken", Color.rgb(230, 80, 80))
        runOnUiThread { disconnect() }
    }

    private val usbReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                ACTION_USB_PERMISSION -> {
                    val granted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)
                    log(if (granted) "USB toestemming gekregen" else "USB toestemming geweigerd")
                    if (granted) connect()
                }
                UsbManager.ACTION_USB_DEVICE_DETACHED -> {
                    log("USB apparaat losgekoppeld")
                    disconnect()
                    setUsbStatus("Geen Arduino gevonden", Color.rgb(230, 160, 40))
                }
            }
        }
    }

    // ---------------- heartbeat ----------------

    private val heartbeatTick = object : Runnable {
        override fun run() {
            if (!heartbeat) return
            send("HB", quiet = true)
            handler.postDelayed(this, 3000)
        }
    }

    private fun toggleHeartbeat() {
        heartbeat = !heartbeat
        heartbeatButton.text = if (heartbeat) "Heartbeat: aan" else "Heartbeat: uit"
        log(if (heartbeat) "Heartbeat aan (elke 3 s)" else "Heartbeat uit")
        if (heartbeat) handler.post(heartbeatTick)
    }

    // ---------------- batterij ----------------

    private var lastBatteryIntent: Intent? = null

    private val batteryReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            lastBatteryIntent = intent
            updateBattery()
        }
    }

    private val batteryTick = object : Runnable {
        override fun run() {
            updateBattery()
            handler.postDelayed(this, 2000)
        }
    }

    private fun updateBattery() {
        val i = lastBatteryIntent ?: return
        val level = i.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = i.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
        val pct = if (level >= 0) level * 100 / scale else -1
        val status = i.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
        val plugged = when (i.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0)) {
            BatteryManager.BATTERY_PLUGGED_AC -> "lader"
            BatteryManager.BATTERY_PLUGGED_USB -> "USB"
            BatteryManager.BATTERY_PLUGGED_WIRELESS -> "draadloos"
            0 -> "geen stroom"
            else -> "anders"
        }
        val bm = getSystemService(Context.BATTERY_SERVICE) as BatteryManager
        val currentMa = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW) / 1000
        val charging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
            status == BatteryManager.BATTERY_STATUS_FULL
        val text = "Accu $pct%  |  stroom: $plugged  |  " +
            (if (charging) "LAADT" else "laadt NIET") + "  |  $currentMa mA"
        batteryStatus.text = text
        batteryStatus.setTextColor(if (charging) Color.rgb(80, 200, 120) else Color.rgb(230, 80, 80))
    }
}
