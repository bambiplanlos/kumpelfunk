package de.kumpelfunk.app.data

import de.kumpelfunk.app.R
import de.kumpelfunk.core.content.Content

/** Die Sticker in der Reihenfolge der Auswahl. Der Name steht in verschickten Nachrichten und ändert sich nie. Die Bilder zeichnet tools/sticker-bilder.py. */
enum class Sticker(val picture: Int, val title: Int) {
    GLUECK_AUF(R.drawable.sticker_glueck_auf, R.string.sticker_glueck_auf),
    ALLES_KLAR(R.drawable.sticker_alles_klar, R.string.sticker_alles_klar),
    HAHA(R.drawable.sticker_haha, R.string.sticker_haha),
    FEIERABEND(R.drawable.sticker_feierabend, R.string.sticker_feierabend),
    GUTE_NACHT(R.drawable.sticker_gute_nacht, R.string.sticker_gute_nacht),
    HAB_DICH_LIEB(R.drawable.sticker_hab_dich_lieb, R.string.sticker_hab_dich_lieb),
    DANKE(R.drawable.sticker_danke, R.string.sticker_danke),
    OH_NEIN(R.drawable.sticker_oh_nein, R.string.sticker_oh_nein),
    HAE(R.drawable.sticker_hae, R.string.sticker_hae),
    GRRR(R.drawable.sticker_grrr, R.string.sticker_grrr),
    ALLES_GUTE(R.drawable.sticker_alles_gute, R.string.sticker_alles_gute),
    BESTE_KUMPELS(R.drawable.sticker_beste_kumpels, R.string.sticker_beste_kumpels),
    GUTEN_MORGEN(R.drawable.sticker_guten_morgen, R.string.sticker_guten_morgen),
    MAHLZEIT(R.drawable.sticker_mahlzeit, R.string.sticker_mahlzeit),
    PROST(R.drawable.sticker_prost, R.string.sticker_prost),
    UNTERWEGS(R.drawable.sticker_unterwegs, R.string.sticker_unterwegs),
    RUF_MICH_AN(R.drawable.sticker_ruf_mich_an, R.string.sticker_ruf_mich_an),
    WO_BIST_DU(R.drawable.sticker_wo_bist_du, R.string.sticker_wo_bist_du),
    KEINE_LUST(R.drawable.sticker_keine_lust, R.string.sticker_keine_lust),
    PSST(R.drawable.sticker_psst, R.string.sticker_psst),
    SUPER(R.drawable.sticker_super, R.string.sticker_super),
    TUT_MIR_LEID(R.drawable.sticker_tut_mir_leid, R.string.sticker_tut_mir_leid),
    WOCHENENDE(R.drawable.sticker_wochenende, R.string.sticker_wochenende),
    PIEP(R.drawable.sticker_piep, R.string.sticker_piep),
    INS_ALL(R.drawable.sticker_ins_all, R.string.sticker_ins_all),
    WAHNSINN(R.drawable.sticker_wahnsinn, R.string.sticker_wahnsinn),
    MONTAG(R.drawable.sticker_montag, R.string.sticker_montag),
    BIN_WEG(R.drawable.sticker_bin_weg, R.string.sticker_bin_weg),
    MAGISCH(R.drawable.sticker_magisch, R.string.sticker_magisch),
    FEUER_FREI(R.drawable.sticker_feuer_frei, R.string.sticker_feuer_frei),
    BUUUH(R.drawable.sticker_buuuh, R.string.sticker_buuuh),
    ZUR_STELLE(R.drawable.sticker_zur_stelle, R.string.sticker_zur_stelle),
    ;

    val id = name.lowercase(java.util.Locale.ROOT)
}

private val byId = Sticker.entries.associateBy { it.id }

/** null, wenn es keiner ist oder diese Version ihn noch nicht kennt. Dann bleibt es beim Text. */
fun stickerOf(content: Content.Text): Sticker? = if (content.meeting != null || content.poll != null) null else content.sticker?.let(byId::get)

const val RECENT_STICKERS = 4
private const val TAP_MILLIS = 1_000L

/** Damit ein doppeltes Tippen nicht zweimal sendet. */
class TapGuard(private val now: () -> Long) {
    private val last = mutableMapOf<Sticker, Long>()

    fun allows(sticker: Sticker): Boolean {
        val time = now()
        if (last[sticker]?.let { time - it < TAP_MILLIS } == true) return false
        last[sticker] = time
        return true
    }
}
