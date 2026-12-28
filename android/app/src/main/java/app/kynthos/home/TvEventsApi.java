package app.kynthos.home;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * The TV's two calls on the PC's event channel, built on KynthosApi's public {@code cover(relativeUrl)}
 * (an authorised GET through the same route, pinning and token handling as every other call). The
 * client is created with the normal 180 s read time, so a 20 s long poll is never cut short.
 * Blocking: call from a background thread. Never logs what comes back.
 */
final class TvEventsApi implements TvPhotos.Source {
    private final KynthosApi api;

    TvEventsApi(KynthosConfig config) {
        this.api = new KynthosApi(config);
    }

    /**
     * Holds up to 20 s for events after the cursor of the PC; the
     * cursor moves. A 429 comes as KynthosApi.ApiException with status 429.
     */
    List<TvEventsLogic.Event> poll(TvCursors cursors) throws IOException {
        return api.tvEvents(cursors);
    }

    /** One slideshow picture, or null when it is gone or over the size cap. */
    @Override
    public byte[] photo(long id) throws IOException {
        try {
            byte[] bytes = api.cover("/api/v1/tv/event/photo/" + id);
            return bytes.length > TvEventsLogic.PHOTO_MAX_BYTES ? null : bytes;
        } catch (KynthosApi.ApiException e) {
            if (e.status == 404 || e.status == 410) return null;
            throw e;
        }
    }
}
