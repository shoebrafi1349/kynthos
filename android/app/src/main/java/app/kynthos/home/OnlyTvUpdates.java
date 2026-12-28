package app.kynthos.home;

/**
 * App updates while Only TV is on: a card on her home when a new version is ready, and "Updates" in
 * the ⋮ menu. The build comes from the same place as always; the words never say where. Failures
 * stay quiet: a 401 here must not send her to a pairing screen (there is none in this mode).
 */
final class OnlyTvUpdates {
    static final String UP_TO_DATE = "Kynthos is up to date.";
    static final String NOT_READY = "Could not check for updates right now.";

    private OnlyTvUpdates() {}

    /** The newest build, or null when there is none, none is waiting or the check failed. */
    private static void newest(android.app.Activity a, KynthosApi api, KynthosTasks.Done<KynthosApi.KynthosLatest> done) {
        KynthosTasks.runQuiet(a, () -> {
            try {
                KynthosApi.KynthosLatest latest = api.kynthosLatest(KynthosUpdate.abi());
                return KynthosUpdate.isNewer(a, latest) ? latest : null;
            } catch (Exception e) {
                return null;
            }
        }, done, null);
    }

    /** The ⋮ menu's Updates row: install a waiting version, or say there is none. */
    static void checkNow(android.app.Activity a) {
        KynthosConfig config = KynthosConfig.load(a);
        if (config == null) {
            KynthosTasks.toast(a, NOT_READY);
            return;
        }
        KynthosApi api = new KynthosApi(config);
        newest(a, api, latest -> {
            if (latest != null) KynthosUpdate.updateNow(a, api, latest);
            else KynthosTasks.toast(a, UP_TO_DATE);
        });
    }

    /** The home screen's card: hands over the waiting version; does nothing when there is none or the switch is off. */
    static void loadForCard(android.app.Activity a, KynthosTasks.Done<KynthosApi.KynthosLatest> found) {
        KynthosConfig config = KynthosConfig.load(a);
        if (config == null || !OnlyTv.wantsUpdateNotice(a)) return;
        newest(a, new KynthosApi(config), latest -> {
            if (latest != null) found.accept(latest);
        });
    }

    static void install(android.app.Activity a, KynthosApi.KynthosLatest latest) {
        KynthosConfig config = KynthosConfig.load(a);
        if (config != null) KynthosUpdate.updateNow(a, new KynthosApi(config), latest);
    }
}
