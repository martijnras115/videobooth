package nl.videobooth.booth

import android.content.Context
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Logboek per dag als CSV (puntkomma), bedoeld om clips in de montage te koppelen.
 * Kolommen: datum;tijd;sessie;sec_in_opname;gebeurtenis;details
 */
class Logboek(private val ctx: Context) {
    private val dag = SimpleDateFormat("yyyy-MM-dd", Locale.US)
    private val tijd = SimpleDateFormat("HH:mm:ss", Locale.US)
    val recent = ArrayDeque<String>()
    var sessie = ""
    var opnameStart = 0L

    fun file(): File = File(Opslag.logMap(ctx), "${dag.format(Date())}.csv")

    fun add(gebeurtenis: String, details: String = "") {
        val now = Date()
        val sec = if (opnameStart > 0) "%.1f".format(Locale.US, (now.time - opnameStart) / 1000.0) else ""
        val line = listOf(dag.format(now), tijd.format(now), sessie, sec, gebeurtenis,
            details.replace(";", ",").replace("\n", " ")).joinToString(";")
        recent.addLast(line)
        while (recent.size > 200) recent.removeFirst()
        try {
            val f = file()
            if (!f.exists()) f.writeText("datum;tijd;sessie;sec_in_opname;gebeurtenis;details\n")
            f.appendText(line + "\n")
        } catch (_: Exception) { }
    }
}
