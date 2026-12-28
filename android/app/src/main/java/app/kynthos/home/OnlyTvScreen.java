package app.kynthos.home;

import android.app.Activity;
import android.view.View;

/**
 * The body of one Only TV entry (Remote, TV apps, Ask, Draw, Photos, Message on TV, Type on TV, Wallpaper).
 * OnlyTvEntryActivity supplies the page, the "‹ Title" header and the back button; a screen
 * supplies what goes under the header. Ask, Draw, Photos, Message and Type on TV are placeholders
 * (OnlyTvAskScreen and the like) until their features are built.
 */
interface OnlyTvScreen {
    /** The view under the header. Runs on the main thread. */
    View build(Activity a, TvRemote tv);

    /** The page is leaving the screen: stop anything running. */
    default void onPause() {
    }

    /** The answer of a permission the screen asked for. */
    default void onPermissionResult(int requestCode, String[] permissions, int[] grantResults) {
    }

    /** The answer of a screen the page opened for a result (the voice prompt, the photo picker). */
    default void onActivityResult(int requestCode, int resultCode, android.content.Intent data) {
    }
}
