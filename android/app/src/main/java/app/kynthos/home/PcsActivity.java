package app.kynthos.home;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.google.android.material.bottomsheet.BottomSheetDialog;
import app.kynthos.stream.R;
import app.kynthos.stream.computers.ComputerDatabaseManager;
import app.kynthos.stream.nvstream.http.ComputerDetails;

import java.util.ArrayList;
import java.util.List;

/**
 * Settings, PCs and pairing (round 57 prototype, SCREENS.pairing): the paired PCs, "Add a PC" and one line of help.
 * Each saved PC can be removed via a plain-word confirmation sheet; any unlinked streaming hosts and the the stream engine
 * PC list stay one row away under "More details".
 */
public class PcsActivity extends Activity {
    private static String pendingToast;
    private boolean skipFirstResume;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        PhoneTheme.ensure(this);
        render();
        skipFirstResume = true;
        if (pendingToast != null) {
            String msg = pendingToast;
            pendingToast = null;
            KynthosTasks.toast(this, msg);
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (skipFirstResume) {
            skipFirstResume = false;
            return;
        }
        render();
    }

    private void render() {
        LinearLayout body = SetBlocks.body(this);
        List<KynthosPcs.Pc> pcs = KynthosPcs.list(this);
        String inUseId = KynthosPcs.inUseId(this);
        LinearLayout rows = KynthosBlocks.rows(this);
        if (!pcs.isEmpty()) {
            for (KynthosPcs.Pc pc : pcs) {
                String name = PcRemover.displayName(pc.name);
                String status = pc.id.equals(inUseId) && KynthosWake.onHomeNetwork(this)
                        ? "paired, home Wi-Fi" : "paired";
                LinearLayout row = KynthosBlocks.row(this, rows, name, null,
                        KynthosBlocks.value(this, SetBlocks.chevron(status)));
                row.setOnClickListener(v -> openPcSheet(pc));
            }
        } else {
            KynthosBlocks.row(this, rows, "No PC yet", null, KynthosBlocks.value(this, "add one below"));
        }
        body.addView(rows, KynthosUi.matchWidth());
        TextView add = KynthosBlocks.button(this, "＋ Add a PC", false);
        add.setOnClickListener(v -> startActivity(new Intent(this, FindPcActivity.class)));
        body.addView(add, SubPage.top(this, 2.6f));
        body.addView(SetBlocks.para(this, "Add a PC finds it on your Wi-Fi, or scans the QR code the PC app shows."), KynthosUi.matchWidth());
        // The prototype ends at the caption; the Classic PC list waits behind one row.
        LinearLayout extra = SetBlocks.more(this, body, "More details");
        LinearLayout host = SetBlocks.group(this, extra, "Streaming host");
        LinearLayout extraHostsBox = new LinearLayout(this);
        extraHostsBox.setOrientation(LinearLayout.VERTICAL);
        extraHostsBox.setVisibility(View.GONE);
        host.addView(extraHostsBox, KynthosUi.matchWidth());
        SetBlocks.nav(this, host, "Classic PC list", "", () -> startActivity(new Intent(this, app.kynthos.stream.PcView.class)));
        loadUnlinkedHosts(extraHostsBox);
        SetBlocks.show(this, "PCs and pairing", body);
    }

    private void openPcSheet(KynthosPcs.Pc pc) {
        LinearLayout sheetBody = new LinearLayout(this);
        BottomSheetDialog d = KynthosBlocks.sheet(this, sheetBody);
        SetBlocks.sheetTitle(this, sheetBody, PcRemover.displayName(pc.name));
        LinearLayout rows = KynthosBlocks.rows(this);
        PcRemover.addRemoveRow(this, rows, () -> {
            d.dismiss();
            PcRemover.confirmRemovePc(this, pc, () -> {
                pendingToast = getString(R.string.kynthos_remove_pc_done, PcRemover.displayName(pc.name));
                recreate();
            });
        });
        sheetBody.addView(rows, KynthosUi.matchWidth());
        KynthosMotion.pressAll(rows);
        d.show();
    }

    private void openHostSheet(ComputerDetails details) {
        LinearLayout sheetBody = new LinearLayout(this);
        BottomSheetDialog d = KynthosBlocks.sheet(this, sheetBody);
        SetBlocks.sheetTitle(this, sheetBody, PcRemover.displayName(details.name));
        LinearLayout rows = KynthosBlocks.rows(this);
        PcRemover.addRemoveRow(this, rows, () -> {
            d.dismiss();
            PcRemover.confirmRemoveHost(this, details, () -> {
                pendingToast = getString(R.string.kynthos_remove_pc_done, PcRemover.displayName(details.name));
                recreate();
            });
        });
        sheetBody.addView(rows, KynthosUi.matchWidth());
        KynthosMotion.pressAll(rows);
        d.show();
    }

    private void loadUnlinkedHosts(LinearLayout container) {
        KynthosTasks.runQuiet(this, () -> {
            List<ComputerDetails> unlinked = new ArrayList<>();
            ComputerDatabaseManager db = new ComputerDatabaseManager(getApplicationContext());
            try {
                for (ComputerDetails c : db.getAllComputers()) {
                    if (c == null || c.uuid == null || c.uuid.isEmpty()) continue;
                    if (PollTargets.pcIdFor(getApplicationContext(), c.uuid) == null) {
                        unlinked.add(c);
                    }
                }
            } finally {
                db.close();
            }
            return unlinked;
        }, list -> {
            if (list == null || list.isEmpty() || isFinishing() || isDestroyed()) return;
            container.removeAllViews();
            for (ComputerDetails details : list) {
                LinearLayout row = KynthosBlocks.row(this, container, PcRemover.displayName(details.name),
                        null, KynthosBlocks.value(this, SetBlocks.chevron("saved host")));
                row.setOnClickListener(v -> openHostSheet(details));
            }
            container.setVisibility(View.VISIBLE);
            KynthosMotion.pressAll(container);
        }, null);
    }
}
