package app.kynthos.home;

/**
 * Switch for private-only extras: they exist only in builds where {@code BuildConfig.PRIVATE_EXTRAS} is true. A public
 * build (gradle property {@code -Pkynthos.public=true}) leaves them out. There is no setting for it. The Supabase away
 * relay that first used this was retired on 2026-11-30; the switch is kept for the next private extras.
 */
final class PrivateExtras {
    private PrivateExtras() {}

    static boolean enabled() {
        return app.kynthos.stream.BuildConfig.PRIVATE_EXTRAS;
    }
}
