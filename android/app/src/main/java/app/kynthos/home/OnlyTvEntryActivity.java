package app.kynthos.home;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.ScrollView;

/**
 * One page for every Only TV entry: the "‹ Title" header of the real app and, under it, the body of
 * an {@link OnlyTvScreen} (Remote, TV apps, Ask, Draw, Photos, Message on TV, Type on TV).
 * No bottom bar: there is nothing else to go to.
 */
public class OnlyTvEntryActivity extends Activity {
    private static final String EXTRA_ENTRY = "app.kynthos.home.ONLY_TV_ENTRY";

    private OnlyTvScreen screen;

    static Intent intent(Context c, OnlyTvRules.Entry entry) {
        return new Intent(c, OnlyTvEntryActivity.class).putExtra(EXTRA_ENTRY, entry.key);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        PhoneTheme.ensure(this);
        OnlyTvRules.Entry entry = OnlyTvRules.Entry.fromKey(getIntent().getStringExtra(EXTRA_ENTRY));
        if (entry == null) {
            finish();
            return;
        }
        screen = OnlyTvScreens.create(entry);
        View body = screen.build(this, TvRemotes.get(this));
        setContentView(SubPage.wrap(this, entry.title, body, !OnlyTv.isOn(this)));
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (screen != null) screen.onActivityResult(requestCode, resultCode, data);
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (screen != null) screen.onPermissionResult(requestCode, permissions, grantResults);
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (screen != null) screen.onPause();
    }
}
