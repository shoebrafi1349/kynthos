package app.kynthos.home;

import android.content.Context;

import java.util.ArrayList;
import java.util.List;

/** Keeps the addresses a pairing learned (the pairing answer, else the link's eps list) for the new PC only. */
final class PairSave {
    private PairSave() {}

    static void rememberEndpoints(Context c, KynthosConfig saved, KynthosApi.PairPoll poll, List<Endpoint> linkEndpoints) {
        List<Endpoint> eps = poll == null ? new ArrayList<Endpoint>() : Endpoint.fromRaw(poll.endpoints);
        if (eps.isEmpty() && linkEndpoints != null) eps = linkEndpoints;
        String answered = poll == null ? "" : (poll.pc_id != null ? poll.pc_id : "");
        String kind = poll == null ? "" : poll.kind;
        if (eps.isEmpty() && (kind == null || kind.isEmpty())) return;
        EndpointStore.remember(c, KynthosPcs.localIdFor(saved), saved.hostId, answered, eps, kind, null);
    }
}
