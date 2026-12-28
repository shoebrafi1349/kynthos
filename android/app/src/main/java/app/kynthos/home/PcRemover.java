package app.kynthos.home;

import android.app.Activity;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.os.IBinder;
import android.widget.LinearLayout;
import android.widget.TextView;

import app.kynthos.stream.AppView;
import app.kynthos.stream.R;
import app.kynthos.stream.computers.ComputerDatabaseManager;
import app.kynthos.stream.computers.ComputerManagerService;
import app.kynthos.stream.grid.assets.DiskAssetLoader;
import app.kynthos.stream.nvstream.http.ComputerDetails;
import app.kynthos.stream.utils.ShortcutHelper;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * Removes a saved PC from Kynthos settings and cleans up the matching the stream engine streaming host
 * entry (ComputerManagerService / ComputerDatabaseManager, cached box art, hidden games prefs,
 * and launcher shortcuts), reusing the same host removal steps as {@link app.kynthos.stream.PcView}.
 */
final class PcRemover {
    private static final String LAUNCH_PREFS = "kynthos_launch";
    private static final String KEY_HOST_PAIRED_PREFIX = "host_paired_";
    private static final int SERVICE_WAIT_SECONDS = 5;

    private PcRemover() {}

    /** Adds the danger-styled "Remove this PC" row to a PC action sheet. */
    static void addRemoveRow(Activity a, LinearLayout rows, Runnable onClick) {
        LinearLayout removeRow = KynthosBlocks.row(a, rows, a.getString(R.string.kynthos_remove_pc_action),
                null, KynthosBlocks.value(a, "›"));
        if (removeRow.getChildAt(0) instanceof LinearLayout) {
            LinearLayout left = (LinearLayout) removeRow.getChildAt(0);
            if (left.getChildAt(0) instanceof TextView) {
                ((TextView) left.getChildAt(0)).setTextColor(KynthosUi.DANGER);
            }
        }
        removeRow.setOnClickListener(v -> {
            if (onClick != null) onClick.run();
        });
    }

    /** Shows the plain-word confirmation sheet and removes the paired Kynthos PC plus its saved host. */
    static void confirmRemovePc(Activity a, KynthosPcs.Pc pc, Runnable onRemoved) {
        if (pc == null) return;
        String name = displayName(pc.name);
        KynthosBlocks.confirm(a,
                a.getString(R.string.kynthos_remove_pc_title),
                a.getString(R.string.kynthos_remove_pc_message, name),
                a.getString(R.string.kynthos_remove_pc_keep),
                a.getString(R.string.kynthos_remove_pc_confirm),
                () -> removePc(a, pc, onRemoved)).show();
    }

    /** Shows the plain-word confirmation sheet and removes an unlinked saved streaming host. */
    static void confirmRemoveHost(Activity a, ComputerDetails details, Runnable onRemoved) {
        if (details == null) return;
        String name = displayName(details.name);
        KynthosBlocks.confirm(a,
                a.getString(R.string.kynthos_remove_pc_title),
                a.getString(R.string.kynthos_remove_pc_message, name),
                a.getString(R.string.kynthos_remove_pc_keep),
                a.getString(R.string.kynthos_remove_pc_confirm),
                () -> removeHost(a, details, onRemoved)).show();
    }

    /** Removes a paired Kynthos PC and its saved streaming host entry. */
    static void removePc(Activity a, KynthosPcs.Pc pc, Runnable onDone) {
        if (a == null || pc == null) return;
        final String hostUuid = PollTargets.savedUuid(a, pc.id);
        final KynthosConfig pcConfig = KynthosConfig.loadForPc(a, pc.id);
        final Set<String> otherClaimedUuids = new HashSet<>();
        for (KynthosPcs.Pc other : KynthosPcs.list(a)) {
            if (other != null && !pc.id.equals(other.id)) {
                String uuid = PollTargets.savedUuid(a, other.id);
                if (uuid != null && !uuid.isEmpty()) {
                    otherClaimedUuids.add(uuid);
                }
            }
        }
        final String deletedReason = a.getString(R.string.scut_deleted_pc);
        a.getSharedPreferences(LAUNCH_PREFS, Context.MODE_PRIVATE)
                .edit()
                .remove(KEY_HOST_PAIRED_PREFIX + pc.id)
                .apply();
        KynthosPcs.forget(a, pc.id);

        new Thread(() -> {
            removeMatchingHostBlocking(a, hostUuid, pc.name, pcConfig, otherClaimedUuids, deletedReason);
            a.runOnUiThread(() -> {
                if (!a.isFinishing() && !a.isDestroyed() && onDone != null) {
                    onDone.run();
                }
            });
        }, "kynthos-remove-pc").start();
    }

    /** Removes a saved streaming host entry directly. */
    static void removeHost(Activity a, ComputerDetails details, Runnable onDone) {
        if (a == null || details == null) return;
        final String deletedReason = a.getString(R.string.scut_deleted_pc);
        new Thread(() -> {
            removeComputerBlocking(a, details, deletedReason);
            a.runOnUiThread(() -> {
                if (!a.isFinishing() && !a.isDestroyed() && onDone != null) {
                    onDone.run();
                }
            });
        }, "kynthos-remove-host").start();
    }

    static String displayName(String raw) {
        if (raw == null || raw.trim().isEmpty()) {
            return KynthosPcs.DEFAULT_NAME;
        }
        return raw.trim();
    }

    private static void removeMatchingHostBlocking(
            Activity a,
            String hostUuid,
            String pcName,
            KynthosConfig pcConfig,
            Set<String> otherClaimedUuids,
            String deletedReason) {
        Context app = a.getApplicationContext();
        withComputerManager(app, binder -> {
            ComputerDetails target = findMatchingHost(app, binder, hostUuid, pcName, pcConfig, otherClaimedUuids);
            if (target != null && target.uuid != null && !target.uuid.isEmpty()) {
                cleanupHost(app, a, binder, target, deletedReason);
            }
        });
    }

    private static void removeComputerBlocking(Activity a, ComputerDetails details, String deletedReason) {
        if (details.uuid == null || details.uuid.isEmpty()) return;
        Context app = a.getApplicationContext();
        withComputerManager(app, binder -> {
            ComputerDetails live = binder != null ? binder.getComputer(details.uuid) : null;
            cleanupHost(app, a, binder, live != null ? live : details, deletedReason);
        });
    }

    private interface BinderUser {
        void use(ComputerManagerService.ComputerManagerBinder binder);
    }

    private static void withComputerManager(Context app, BinderUser user) {
        final ComputerManagerService.ComputerManagerBinder[] holder = new ComputerManagerService.ComputerManagerBinder[1];
        final CountDownLatch bound = new CountDownLatch(1);
        ServiceConnection connection = new ServiceConnection() {
            @Override
            public void onServiceConnected(ComponentName name, IBinder binder) {
                holder[0] = (ComputerManagerService.ComputerManagerBinder) binder;
                bound.countDown();
            }

            @Override
            public void onServiceDisconnected(ComponentName name) {
                holder[0] = null;
            }
        };
        boolean didBind = false;
        try {
            didBind = app.bindService(new Intent(app, ComputerManagerService.class), connection, Context.BIND_AUTO_CREATE);
            if (didBind && bound.await(SERVICE_WAIT_SECONDS, TimeUnit.SECONDS) && holder[0] != null) {
                holder[0].waitForReady();
                user.use(holder[0]);
                return;
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            if (didBind) {
                try {
                    holder[0] = null;
                    app.unbindService(connection);
                } catch (RuntimeException ignored) {
                    // Already unbound.
                }
            }
        }
        user.use(null);
    }

    private static ComputerDetails findMatchingHost(
            Context app,
            ComputerManagerService.ComputerManagerBinder binder,
            String hostUuid,
            String pcName,
            KynthosConfig pcConfig,
            Set<String> otherClaimedUuids) {
        if (hostUuid != null && !hostUuid.isEmpty()) {
            ComputerDetails known = binder != null ? binder.getComputer(hostUuid) : null;
            if (known != null) return known;
            ComputerDatabaseManager db = new ComputerDatabaseManager(app);
            try {
                ComputerDetails fromDb = db.getComputerByUUID(hostUuid);
                if (fromDb != null) return fromDb;
            } finally {
                db.close();
            }
            ComputerDetails synthetic = new ComputerDetails();
            synthetic.uuid = hostUuid;
            synthetic.name = pcName;
            return synthetic;
        }

        ComputerDatabaseManager db = new ComputerDatabaseManager(app);
        List<ComputerDetails> all;
        try {
            all = db.getAllComputers();
        } finally {
            db.close();
        }
        for (ComputerDetails c : all) {
            if (c == null || c.uuid == null || c.uuid.isEmpty()) continue;
            if (otherClaimedUuids.contains(c.uuid)) continue;
            if (matchesConfigAddress(c, pcConfig)) {
                ComputerDetails live = binder != null ? binder.getComputer(c.uuid) : null;
                return live != null ? live : c;
            }
        }
        if (pcName != null && !pcName.trim().isEmpty() && !KynthosPcs.DEFAULT_NAME.equals(pcName.trim())) {
            for (ComputerDetails c : all) {
                if (c == null || c.uuid == null || c.uuid.isEmpty()) continue;
                if (otherClaimedUuids.contains(c.uuid)) continue;
                if (pcName.trim().equalsIgnoreCase(c.name == null ? "" : c.name.trim())) {
                    ComputerDetails live = binder != null ? binder.getComputer(c.uuid) : null;
                    return live != null ? live : c;
                }
            }
        }
        return null;
    }

    private static boolean matchesConfigAddress(ComputerDetails c, KynthosConfig cfg) {
        if (cfg == null) return false;
        return addressEquals(c.localAddress, cfg.host)
                || addressEquals(c.remoteAddress, cfg.host)
                || addressEquals(c.manualAddress, cfg.host)
                || addressEquals(c.ipv6Address, cfg.host)
                || (!cfg.altHost.isEmpty() && (addressEquals(c.localAddress, cfg.altHost)
                || addressEquals(c.remoteAddress, cfg.altHost)
                || addressEquals(c.manualAddress, cfg.altHost)
                || addressEquals(c.ipv6Address, cfg.altHost)));
    }

    private static boolean addressEquals(ComputerDetails.AddressTuple tuple, String host) {
        return tuple != null && tuple.address != null && host != null && !host.isEmpty()
                && tuple.address.equalsIgnoreCase(host);
    }

    private static void cleanupHost(
            Context app,
            Activity a,
            ComputerManagerService.ComputerManagerBinder binder,
            ComputerDetails target,
            String deletedReason) {
        if (binder != null) {
            binder.removeComputer(target);
        } else {
            ComputerDatabaseManager db = new ComputerDatabaseManager(app);
            try {
                db.deleteComputer(target);
            } finally {
                db.close();
            }
        }
        new DiskAssetLoader(app).deleteAssetsForComputer(target.uuid);
        app.getSharedPreferences(AppView.HIDDEN_APPS_PREF_FILENAME, Context.MODE_PRIVATE)
                .edit()
                .remove(target.uuid)
                .apply();
        a.runOnUiThread(() -> {
            if (!a.isDestroyed()) {
                new ShortcutHelper(a).disableComputerShortcut(target, deletedReason);
            }
        });
    }
}
