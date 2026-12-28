package app.kynthos.home;

import android.app.Activity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.ScrollView;

/**
 * The TV tab of the round 57 phone shell (the PC tab is {@link PcTab}): "On the TV now", the pad and its keys,
 * Open on the TV, Send to the TV, TV tools, and the Type button floating over it. Everything that was a separate
 * list of tool rows now lives in those cards; Family wall opens from the Screensaver settings.
 */
final class TabPanels {
    private static final float BOTTOM_CQW = 20f;

    private TabPanels() {}

    /** TV tab: everything that talks to the TV. */
    static View tv(Activity a, KynthosApi api) {
        LinearLayout body = new LinearLayout(a);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(KynthosBlocks.cqw(a, 5), 0, KynthosBlocks.cqw(a, 5), KynthosBlocks.cqw(a, BOTTOM_CQW));
        TvRemote tv = TvRemotes.get(a);
        WideColumns columns = new WideColumns(a);
        body.addView(columns, KynthosUi.matchWidth());
        columns.first.addView(new OnlyTvRemoteScreen(true).build(a, tv), KynthosUi.matchWidth());
        columns.second.addView(TvTab.appsRow(a, tv), KynthosUi.matchWidth());
        columns.second.addView(TvTab.sendCards(a), KynthosUi.matchWidth());
        // Round 66: "On the TV now" sits below Send to the TV, above TV tools, and carries the TV input switch.
        columns.second.addView(TvTab.nowCard(a, tv), KynthosUi.matchWidth());
        columns.second.addView(TvTab.tools(a), KynthosUi.matchWidth());
        return TvTab.withTypeButton(a, scroll(a, body));
    }

    private static ScrollView scroll(Activity a, View body) {
        ScrollView s = new ScrollView(a);
        s.setBackgroundColor(android.graphics.Color.TRANSPARENT);
        s.setVerticalScrollBarEnabled(false);
        s.addView(body, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        s.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        return s;
    }
}
