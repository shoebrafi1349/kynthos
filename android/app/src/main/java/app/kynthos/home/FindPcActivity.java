package app.kynthos.home;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.view.View;

import java.util.ArrayList;
import java.util.List;

/**
 * "Find your PC" (round-12-first-run.html, screens 6 and 7a): the first screen of a new install.
 * Lists the Kynthos PCs on the same Wi-Fi as they appear, with "I can't see my PC" always one
 * press away. The phone and the TV share this class; SetupView draws each in its own look.
 */
public class FindPcActivity extends Activity {
    private SetupView view;
    private Discovery discovery;
    private List<KynthosPcInfo> pcs = new ArrayList<>();
    private boolean movedToHelp;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        view = new SetupView(this);
        discovery = new Discovery(this, list -> {
            // Every answer on the Wi-Fi lands here, several a second: only a real change redraws the page.
            boolean same = rows(list).equals(rows(pcs));
            pcs = list;
            if (!same) render();
        });
        render();
    }

    @Override
    protected void onStart() {
        super.onStart();
        discovery.start();
    }

    @Override
    protected void onStop() {
        super.onStop();
        discovery.stop();
    }

    private static List<String> rows(List<KynthosPcInfo> list) {
        List<String> out = new ArrayList<>();
        for (KynthosPcInfo pc : list) out.add(pc.hostId + "|" + pc.name + "|" + pc.ip + "|" + pc.port + "|" + pc.fp);
        return out;
    }

    private void render() {
        // A PC that turns up must not pull the remote's selection away from where it was.
        View had = getCurrentFocus();
        Object keep = had == null ? null : had.getTag();
        View kept = null;
        view.clear();
        view.title("Find your PC");
        view.desc(view.tv
                ? "Make sure Kynthos is open on your PC and both are on the same Wi-Fi. Pick your PC with the remote."
                : "Open Kynthos on your PC first. Then pick it below. Your phone and PC need to be on the same Wi-Fi.");
        for (KynthosPcInfo pc : pcs) {
            View row = view.choice(pc.name, subtitle(pc), () -> choose(pc));
            row.setTag(pc.hostId + "|" + pc.ip);
            if (row.getTag().equals(keep)) kept = row;
        }
        view.waitRow(pcs.isEmpty() ? "Looking for your PC..." : "Looking for more...");
        View help = view.button("I can't see my PC", false, () -> startActivity(
                AddPcHelper.forward(getIntent(), new Intent(this, CantFindActivity.class))));
        help.setTag("help");
        // On the first draw only this button exists, so it is kept only when a PC was there to choose instead.
        if ("help".equals(keep) && movedToHelp) kept = help;
        movedToHelp = !pcs.isEmpty();
        view.hints("OK", "select", "Back", "go back");
        if (kept != null) kept.requestFocus();
        else view.focusFirst();
    }

    /** The line under a PC's name. Two PCs with one name show their addresses, so a look-alike is visible. */
    private String subtitle(KynthosPcInfo pc) {
        int same = 0;
        for (KynthosPcInfo other : pcs) {
            if (other.name.equals(pc.name)) same++;
        }
        if (same > 1) return "Windows PC · " + pc.ip;
        return view.tv ? "Windows PC" : "Windows PC · on this Wi-Fi";
    }

    private void choose(KynthosPcInfo pc) {
        startActivity(AddPcHelper.forward(getIntent(), new Intent(this, CodeEntryActivity.class)
                .putExtra(CodeEntryActivity.EXTRA_HOST, pc.ip)
                .putExtra(CodeEntryActivity.EXTRA_PORT, pc.port)
                .putExtra(CodeEntryActivity.EXTRA_ID, pc.hostId)
                .putExtra(CodeEntryActivity.EXTRA_NAME, pc.name)
                .putExtra(CodeEntryActivity.EXTRA_FP, pc.fp)));
    }
}
