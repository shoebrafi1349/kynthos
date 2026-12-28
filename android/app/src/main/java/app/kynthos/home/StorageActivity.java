package app.kynthos.home;

import android.app.Activity;
import android.graphics.Color;
import android.os.Bundle;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Free up space (round 57 SCREENS.planner): a short intro, the games least recently played first with a tick switch
 * each (picks start ticked until the drive is back above its floor), and one button that uninstalls the ticked games.
 * Save backups are kept. Reached from the PC tab.
 */
public class StorageActivity extends Activity {
    /** The PC slot of the tab bar. */
    private static final int PC_SLOT = 3;
    private static final String DANGER_TEXT = "#FFB3BD";

    private KynthosApi api;
    private LinearLayout body;
    private KynthosApi.StoragePlan plan;
    private final Set<String> picked = new HashSet<>();

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        PhoneTheme.ensure(this);
        KynthosConfig config = KynthosConfig.load(this);
        api = config == null ? null : new KynthosApi(config);
        body = SubPage.body(this);
        setContentView(SubPage.wrap(this, "Free up space", body, PC_SLOT));
        load();
    }

    private void load() {
        if (api == null) {
            message("Pair Kynthos with your PC first.");
            return;
        }
        message("Adding up game sizes on the PC…");
        KynthosTasks.run(this, () -> {
            try {
                return api.storagePlan();
            } catch (java.io.IOException e) {
                return null;
            }
        }, p -> {
            plan = p;
            picked.clear();
            if (p != null && p.games != null) {
                for (KynthosApi.PlanGame g : p.games) if (g.picked) picked.add(g.game_key);
            }
            render();
        });
    }

    private void render() {
        body.removeAllViews();
        if (plan == null || plan.games == null) {
            message("The PC is out of reach.");
            return;
        }
        if (plan.games.isEmpty()) {
            message("No games installed through Kynthos.");
            return;
        }
        body.addView(SubPage.para(this, "Games you play least come first. Tick some to see how much space you get back; "
                + "Uninstall runs each game's own uninstaller on the PC."));
        for (KynthosApi.PlanDrive d : plan.drives) body.addView(driveLine(d), SubPage.top(this, 2));
        if (PhoneTheme.look() && !plan.games.isEmpty()) {
            LinearLayout card = KynthosBlocks.rows(this);
            for (KynthosApi.PlanGame g : plan.games) card.addView(gameRow(g), KynthosUi.matchWidth());
            body.addView(card, SubPage.top(this, 3));
        } else {
            for (KynthosApi.PlanGame g : plan.games) body.addView(gameRow(g), KynthosUi.matchWidth());
        }
        TextView action = KynthosBlocks.button(this, actionLabel(), false);
        action.setTextColor(Color.parseColor(DANGER_TEXT));
        action.setAlpha(picked.isEmpty() ? 0.4f : 1f);
        action.setOnClickListener(v -> {
            if (!picked.isEmpty()) confirm();
        });
        body.addView(action, SubPage.top(this, 2.6f));
    }

    /** "D: 232 GB free of 931 GB. Above the 50.0 GB floor." in the muted help style. */
    private View driveLine(KynthosApi.PlanDrive d) {
        boolean below = d.free_bytes < d.floor_bytes;
        long frees = pickedBytes(d.root);
        String line = frees > 0
                ? "Ticked games free " + KynthosText.bytes(frees) + " on " + d.root + "."
                : below ? "Below the " + KynthosText.bytes(d.floor_bytes) + " floor. Tick games to free space."
                : "Above the " + KynthosText.bytes(d.floor_bytes) + " floor.";
        TextView t = KynthosBlocks.text(this, d.root + " " + KynthosText.bytes(d.free_bytes) + " free of " + KynthosText.bytes(d.total_bytes)
                + ". " + line, 3.1f, below && frees == 0 ? KynthosUi.WARN : KynthosUi.MUTED, KynthosUi.Weight.MONO);
        return t;
    }

    /** .li: cover, name, a mono "size · last when" line, and the tick switch. */
    private View gameRow(KynthosApi.PlanGame g) {
        LinearLayout wrap = new LinearLayout(this);
        wrap.setOrientation(LinearLayout.VERTICAL);
        LinearLayout row = KynthosUi.row(this);
        row.setPadding(0, KynthosBlocks.cqw(this, 2.6f), 0, KynthosBlocks.cqw(this, 2.6f));
        ImageView cover = new ImageView(this);
        cover.setScaleType(ImageView.ScaleType.CENTER_CROP);
        cover.setBackgroundColor(Color.parseColor("#15111B"));
        PlayTiles.round(cover, this);
        int w = KynthosBlocks.cqw(this, 11);
        if (g.game_key != null) KynthosImages.load(this, api, KynthosApi.artPath(g.game_key, "portrait", w * 2), cover, w * 2);
        row.addView(cover, new LinearLayout.LayoutParams(w, KynthosBlocks.cqw(this, 15)));
        LinearLayout words = new LinearLayout(this);
        words.setOrientation(LinearLayout.VERTICAL);
        words.addView(KynthosBlocks.text(this, g.title, 3.8f, KynthosUi.TEXT, KynthosUi.Weight.SEMIBOLD));
        String when = g.last_played == null ? "not played yet" : "last " + Widgets.when(g.last_played);
        words.addView(KynthosBlocks.text(this, g.refused != null ? g.refused : KynthosText.bytes(g.size_bytes) + " · " + when, 3f,
                KynthosUi.MUTED, KynthosUi.Weight.MONO));
        LinearLayout.LayoutParams wp = KynthosUi.grow();
        wp.setMarginStart(KynthosBlocks.cqw(this, 3));
        row.addView(words, wp);
        if (g.refused == null && g.folder != null) {
            row.addView(KynthosBlocks.toggle(this, picked.contains(g.game_key), on -> {
                if (on) picked.add(g.game_key);
                else picked.remove(g.game_key);
                render();
            }));
        }
        wrap.addView(row, KynthosUi.matchWidth());
        View line = new View(this);
        line.setBackgroundColor(KynthosBlocks.LINE);
        wrap.addView(line, new LinearLayout.LayoutParams(android.view.ViewGroup.LayoutParams.MATCH_PARENT, 1));
        return wrap;
    }

    private long pickedBytes(String drive) {
        long sum = 0;
        for (KynthosApi.PlanGame g : plan.games) {
            if (picked.contains(g.game_key) && (drive == null || drive.equals(g.drive))) sum += g.size_bytes;
        }
        return sum;
    }

    private String actionLabel() {
        return picked.isEmpty() ? "Uninstall the ticked games" : "Uninstall the ticked games · free " + KynthosText.bytes(pickedBytes(null));
    }

    private void confirm() {
        int n = picked.size();
        KynthosBlocks.confirm(this, "Uninstall " + n + (n == 1 ? " game?" : " games?"),
                "Frees " + KynthosText.bytes(pickedBytes(null)) + ". Their folders are deleted on the PC. Save backups stay.",
                "Cancel", "Uninstall", this::uninstallPicks).show();
    }

    /** One at a time, so a refusal stops nothing else; then the plan is read again. */
    private void uninstallPicks() {
        List<KynthosApi.PlanGame> games = plan.games;
        KynthosTasks.run(this, () -> {
            StringBuilder failed = new StringBuilder();
            for (KynthosApi.PlanGame g : games) {
                if (!picked.contains(g.game_key)) continue;
                try {
                    api.uninstall(g.game_key, g.folder, false);
                } catch (java.io.IOException e) {
                    failed.append(failed.length() == 0 ? "" : ", ").append(g.title);
                }
            }
            return failed.toString();
        }, failed -> {
            if (!failed.isEmpty()) KynthosTasks.toast(this, "Not uninstalled: " + failed);
            load();
        });
    }

    private void message(String text) {
        body.removeAllViews();
        body.addView(SubPage.para(this, text), SubPage.top(this, 4));
    }
}
