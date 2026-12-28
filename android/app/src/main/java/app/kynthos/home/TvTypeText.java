package app.kynthos.home;

import android.accessibilityservice.AccessibilityService;
import android.os.Bundle;
import android.util.Log;
import android.view.accessibility.AccessibilityNodeInfo;

/**
 * Types text a phone sent into the text box that has the cursor in the app on screen
 * (ACTION_SET_TEXT on the input-focused node). The box's text is replaced by the sent text. Needs
 * canRetrieveWindowContent in kynthos_home_key_service.xml. Only the focused box is touched and nothing
 * else on screen is read; the typed text is never logged.
 */
final class TvTypeText {
    private static final String TAG = "TvType";

    private TvTypeText() {}

    /** True when a focused editable box took the text; false when there was none (or it refused). */
    static boolean apply(AccessibilityService service, String text) {
        AccessibilityNodeInfo root = null;
        AccessibilityNodeInfo field = null;
        try {
            root = service.getRootInActiveWindow();
            if (root == null) return false;
            field = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT);
            if (field == null || !field.isEditable()) return false;
            Bundle args = new Bundle();
            args.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text);
            return field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args);
        } catch (RuntimeException e) {
            Log.w(TAG, "typing failed: " + e.getClass().getSimpleName());
            return false;
        } finally {
            if (field != null) field.recycle();
            if (root != null) root.recycle();
        }
    }
}
