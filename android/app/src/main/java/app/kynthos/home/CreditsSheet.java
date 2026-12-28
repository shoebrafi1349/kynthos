package app.kynthos.home;

import android.app.Activity;
import android.widget.LinearLayout;

/** "Licences and credits": who Kynthos is built on. The full list is THIRD-PARTY-NOTICES.md in the source. */
final class CreditsSheet {
    private CreditsSheet() {
    }

    private static final String[] PARAS = {
            "Kynthos is a changed version of Artemis by ClassicOldSong, which is itself based on Moonlight. "
                    + "It is free software under the GNU General Public License, version 3, and comes with no warranty.",
            "Streaming engine: moonlight-common-c (GPL-3.0), with ENet, Opus and OpenSSL.",
            "Libraries: AndroidX and Material Components, OkHttp, Gson, jmDNS, ZXing, MPAndroidChart and "
                    + "OpenCV (Apache 2.0), Bouncy Castle and SearchPreference (MIT style), "
                    + "ShieldControllerExtensions.",
            "Fonts (SIL Open Font License): Bai Jamjuree, Bebas Neue, Caveat, Fraunces, JetBrains Mono, Nunito, "
                    + "Outfit and Pixelify Sans."
    };

    static void open(Activity a) {
        LinearLayout body = new LinearLayout(a);
        com.google.android.material.bottomsheet.BottomSheetDialog d = KynthosBlocks.sheet(a, body);
        SetBlocks.sheetTitle(a, body, "Licences and credits");
        for (String text : PARAS) {
            body.addView(SetBlocks.para(a, text), KynthosUi.matchWidth());
        }
        d.show();
    }
}
