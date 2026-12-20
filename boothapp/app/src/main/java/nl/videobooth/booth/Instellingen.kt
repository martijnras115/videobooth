package nl.videobooth.booth

import android.content.Context

class Instellingen(ctx: Context) {
    private val p = ctx.getSharedPreferences("booth", Context.MODE_PRIVATE)

    var pin: String
        get() = p.getString("pin", "1234") ?: "1234"
        set(v) = p.edit().putString("pin", v).apply()
    var pakket: String
        get() = p.getString("pakket", "demo") ?: "demo"
        set(v) = p.edit().putString("pakket", v).apply()
    var demo: Boolean
        get() = p.getBoolean("demo", false)
        set(v) = p.edit().putBoolean("demo", v).apply()
    var kiosk: Boolean
        get() = p.getBoolean("kiosk", true)
        set(v) = p.edit().putBoolean("kiosk", v).apply()
    var startcheck: Boolean
        get() = p.getBoolean("startcheck", true)
        set(v) = p.edit().putBoolean("startcheck", v).apply()
    /** Seconden zonder aanraking na een vraag, dan vraagt de stem of ze klaar zijn. */
    var stilteSec: Int
        get() = p.getInt("stilte", 150)
        set(v) = p.edit().putInt("stilte", v).apply()
    /** Seconden na "ben je klaar?" voordat de afsluiting volgt. */
    var nogKlaarSec: Int
        get() = p.getInt("nogklaar", 30)
        set(v) = p.edit().putInt("nogklaar", v).apply()
    var maxSessieMin: Int
        get() = p.getInt("maxsessie", 20)
        set(v) = p.edit().putInt("maxsessie", v).apply()
    var aftelSec: Int
        get() = p.getInt("aftel", 10)
        set(v) = p.edit().putInt("aftel", v).apply()
    /** Aftellen (3, 2, 1) na Volgende vraag, zodat mensen weer goed gaan zitten. */
    var zitSec: Int
        get() = p.getInt("zit", 3)
        set(v) = p.edit().putInt("zit", v).apply()
    /** Volume in procenten van het maximum. */
    var volume: Int
        get() = p.getInt("volume", 80)
        set(v) = p.edit().putInt("volume", v).apply()
}
