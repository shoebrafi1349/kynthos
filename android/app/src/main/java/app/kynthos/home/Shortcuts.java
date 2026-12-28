package app.kynthos.home;

import android.app.Activity;
import android.content.Intent;

import androidx.core.content.pm.ShortcutInfoCompat;
import androidx.core.content.pm.ShortcutManagerCompat;
import androidx.core.graphics.drawable.IconCompat;

import app.kynthos.stream.R;

import java.util.ArrayList;
import java.util.List;

/**
 * Long-press shortcuts on Kynthos's launcher icon: the last game played (in its
 * saved shape), Downloads and the PC tab. Refreshed whenever Home loads.
 */
final class Shortcuts {
    private Shortcuts() {}

    static void publish(Activity activity, String hostUuid, KynthosApi.LibraryEntry lastPlayed) {
        try {
            List<ShortcutInfoCompat> list = new ArrayList<>();
            IconCompat icon = IconCompat.createWithResource(activity, R.drawable.ic_kynthos_tile);
            if (lastPlayed != null && hostUuid != null && !hostUuid.isEmpty()) {
                Intent play = KynthosLaunch.intent(activity, hostUuid, lastPlayed.apollo_uuid, lastPlayed.title, lastPlayed.orientation)
                        .setAction(Intent.ACTION_VIEW);
                list.add(new ShortcutInfoCompat.Builder(activity, "kynthos-continue")
                        .setShortLabel(shorten(KynthosLaunch.shownName(lastPlayed)))
                        .setLongLabel("Continue " + KynthosLaunch.shownName(lastPlayed))
                        .setIcon(icon)
                        .setIntent(play)
                        .build());
            }
            list.add(tab(activity, "kynthos-pc", "PC controls", 4, icon));
            ShortcutManagerCompat.setDynamicShortcuts(activity, list);
        } catch (Exception ignored) {
            // Shortcuts are a convenience; a launcher without them is fine.
        }
    }

    private static ShortcutInfoCompat tab(Activity activity, String id, String label, int tab, IconCompat icon) {
        Intent open = new Intent(activity, ShortcutActivity.class)
                .setAction(Intent.ACTION_VIEW)
                .putExtra(KynthosActivity.EXTRA_TAB, tab);
        return new ShortcutInfoCompat.Builder(activity, id).setShortLabel(label).setIcon(icon).setIntent(open).build();
    }

    private static String shorten(String title) {
        String t = KynthosText.cleanTitle(title);
        return t.length() > 24 ? t.substring(0, 23) + "…" : t;
    }
}
