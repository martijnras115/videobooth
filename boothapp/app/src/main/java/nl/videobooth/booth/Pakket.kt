package nl.videobooth.booth

import android.content.Context
import android.os.Build
import android.os.Environment
import java.io.File

/**
 * Een vragenpakket per klant: een map met pakket.txt en (optioneel) audio.
 *
 * pakket.txt, één regel per instelling:
 *   naam: MEO jubileum
 *   toestemming: Ik vind het goed dat deze opname wordt gebruikt voor het jubileum.
 *   vraag: Welk moment met je collega's vergeet je nooit meer?
 *   vraag: ...
 * Audio (mp3, m4a, wav of ogg) met dezelfde naam als het onderdeel:
 *   intro.mp3, vraag1.mp3, vraag2.mp3, ..., nogklaar.mp3, afsluiting.mp3
 * Ontbreekt een audiobestand, dan leest de tablet de tekst zelf voor.
 */
data class Pakket(
    val id: String,
    val dir: File?,
    val naam: String,
    val welkomTitel: String,
    val welkomTekst: String,
    val toestemming: String,
    val duur: String,
    val intro: String,
    val afsluiting: String,
    val afsluitingTitel: String,
    val nogKlaar: String,
    val vragen: List<String>,
) {
    fun audio(key: String): File? {
        val d = dir ?: return null
        for (ext in listOf("mp3", "m4a", "wav", "ogg", "aac")) {
            val f = File(d, "$key.$ext")
            if (f.isFile && f.length() > 0) return f
        }
        return null
    }

    companion object {
        const val STANDAARD_INTRO = "Laten we beginnen. Ga goed zitten. Je mag in de camera kijken, " +
            "maar ook zeker naar elkaar. Doe wat voor jou natuurlijk voelt. Klaar? Daar komt de eerste vraag."
        const val STANDAARD_AFSLUITING = "Dat was de laatste vraag. Heel erg bedankt dat je hebt meegedaan! " +
            "Je mag de booth nu weer verlaten."
        const val STANDAARD_NOG_KLAAR = "Ben je klaar met je antwoord? Tik dan op volgende vraag."

        fun parse(id: String, dir: File?, text: String): Pakket {
            val vragen = ArrayList<String>()
            val kv = HashMap<String, String>()
            text.lines().forEach { raw ->
                val line = raw.trim()
                if (line.isEmpty() || line.startsWith("#")) return@forEach
                val i = line.indexOf(':')
                if (i <= 0) return@forEach
                val key = line.substring(0, i).trim().lowercase()
                val value = line.substring(i + 1).trim()
                if (key == "vraag") { if (value.isNotEmpty()) vragen.add(value) } else kv[key] = value
            }
            val n = vragen.size
            return Pakket(
                id = id,
                dir = dir,
                naam = kv["naam"] ?: id,
                welkomTitel = (kv["welkom"] ?: "Welkom.\\nVertel het ons.").replace("\\n", "\n"),
                welkomTekst = (kv["uitleg"] ?: "Je krijgt {aantal} korte vragen te horen. Antwoord zoals het voor jou voelt, alleen of samen.")
                    .replace("{aantal}", n.toString()),
                toestemming = kv["toestemming"] ?: "",
                duur = kv["duur"] ?: "Duurt ongeveer ${maxOf(2, n)} minuten",
                intro = kv["intro"] ?: STANDAARD_INTRO,
                afsluiting = kv["afsluiting"] ?: STANDAARD_AFSLUITING,
                afsluitingTitel = kv["bedankt"] ?: "Heel erg bedankt!",
                nogKlaar = kv["nogklaar"] ?: STANDAARD_NOG_KLAAR,
                vragen = vragen,
            )
        }
    }
}

object Opslag {
    /** Hoofdmap op de tablet: Documents/Videobooth (of de eigen app-map als er geen toegang is). */
    fun root(ctx: Context): File {
        val shared = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS), "Videobooth")
        if (heeftToegang()) { shared.mkdirs(); if (shared.canWrite()) return shared }
        return (ctx.getExternalFilesDir(null) ?: ctx.filesDir).also { it.mkdirs() }
    }

    fun heeftToegang(): Boolean =
        if (Build.VERSION.SDK_INT >= 30) Environment.isExternalStorageManager() else true

    fun pakkettenMap(ctx: Context) = File(root(ctx), "pakketten").also { it.mkdirs() }
    fun logMap(ctx: Context) = File(root(ctx), "logboek").also { it.mkdirs() }

    /** Ingebouwde demo; de voice-over (stem Gewaardeerd, Artlist) wordt naar de app-map gekopieerd. */
    fun demo(ctx: Context): Pakket {
        val d = File(ctx.filesDir, "demo").also { it.mkdirs() }
        kopieerAssets(ctx, d)
        return Pakket.parse("demo", d, ctx.assets.open("demo/pakket.txt").bufferedReader().readText())
    }

    private fun kopieerAssets(ctx: Context, naar: File, overslaan: Set<String> = emptySet()) {
        try {
            ctx.assets.list("demo")?.filter { it !in overslaan }?.forEach { naam ->
                val f = File(naar, naam)
                val fd = try { ctx.assets.openFd("demo/$naam") } catch (_: Exception) { null }
                val size = fd?.length ?: -1L
                fd?.close()
                if (!f.isFile || (size >= 0 && f.length() != size)) {
                    ctx.assets.open("demo/$naam").use { inp -> f.outputStream().use { inp.copyTo(it) } }
                }
            }
        } catch (_: Exception) { }
    }

    /** Alle pakketten: eerst de ingebouwde demo, dan de mappen op de tablet. */
    fun pakketten(ctx: Context): List<Pakket> {
        val list = arrayListOf(demo(ctx))
        val map = pakkettenMap(ctx)
        zetVoorbeeldKlaar(ctx, map)
        map.listFiles()?.filter { it.isDirectory }?.sortedBy { it.name.lowercase() }?.forEach { d ->
            val f = File(d, "pakket.txt")
            if (f.isFile) {
                try {
                    val p = Pakket.parse(d.name, d, f.readText())
                    if (p.vragen.isNotEmpty()) list.add(p)
                } catch (_: Exception) { }
            }
        }
        return list
    }

    fun vind(ctx: Context, id: String): Pakket = pakketten(ctx).firstOrNull { it.id == id } ?: demo(ctx)

    /** Zet één keer een voorbeeldmap neer, zodat je ziet hoe een pakket eruitziet. */
    private fun zetVoorbeeldKlaar(ctx: Context, map: File) {
        val voorbeeld = File(map, "voorbeeld")
        if (voorbeeld.exists()) return
        try {
            voorbeeld.mkdirs()
            kopieerAssets(ctx, voorbeeld, setOf("LEESMIJ.txt"))
            ctx.assets.open("demo/LEESMIJ.txt").use { inp ->
                File(map, "LEESMIJ.txt").outputStream().use { inp.copyTo(it) }
            }
        } catch (_: Exception) { }
    }
}
