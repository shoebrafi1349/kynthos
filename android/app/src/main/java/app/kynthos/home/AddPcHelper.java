package app.kynthos.home;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;

/**
 * Coordinates adding a new PC without disturbing existing paired PCs or changing the in-use PC.
 */
final class AddPcHelper {
    static final String EXTRA_ADD_MODE = "app.kynthos.home.ADD_MODE";
    static final String EXTRA_RETURN_CLASS = "app.kynthos.home.RETURN_CLASS";

    private static volatile String pendingAddedToast;

    private AddPcHelper() {}

    static boolean isAddMode(Intent intent) {
        return intent != null && intent.getBooleanExtra(EXTRA_ADD_MODE, false);
    }

    static String returnClass(Intent intent) {
        if (intent == null) return KynthosActivity.class.getName();
        String cls = intent.getStringExtra(EXTRA_RETURN_CLASS);
        return cls == null || cls.isEmpty() ? KynthosActivity.class.getName() : cls;
    }

    /** Copies add-mode extras from {@code from} into {@code to}. */
    static Intent forward(Intent from, Intent to) {
        if (isAddMode(from)) {
            to.putExtra(EXTRA_ADD_MODE, true);
            to.putExtra(EXTRA_RETURN_CLASS, returnClass(from));
        }
        return to;
    }

    /** Marks {@code from} as launching an add-PC flow that returns to {@code caller}. */
    static Intent startAddIntent(Activity caller, Intent to) {
        to.putExtra(EXTRA_ADD_MODE, true);
        to.putExtra(EXTRA_RETURN_CLASS, caller.getClass().getName());
        return to;
    }

    /**
     * Adds a newly paired PC via {@link KynthosPcs#add} without forgetting any other PCs, and keeps the
     * previously in-use PC unchanged when one was already selected.
     */
    static KynthosPcs.Pc saveAddedPairing(Context c, KynthosConfig config) {
        // No temporary switch to the new PC and back: the in-use PC is never touched, so no listener fires.
        return KynthosPcs.addKeepingInUse(c, config.withSetupDone());
    }

    static void setPendingAddedToast(String pcName) {
        String name = pcName == null || pcName.trim().isEmpty() ? KynthosPcs.DEFAULT_NAME : pcName.trim();
        pendingAddedToast = PcsLogic.addedMessage(name);
    }

    static String consumePendingAddedToast() {
        String msg = pendingAddedToast;
        pendingAddedToast = null;
        return msg;
    }
}
