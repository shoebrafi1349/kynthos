package app.kynthos.home;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/**
 * A game's Advanced page (round 57 SCREENS.advanced): the rare fixes. Program it starts, the Desktop shortcut, the
 * game's host app and whether it shows in my games, a note, and a red "Uninstall from the PC" button. The logic is
 * {@link GameAdvanced}'s, the same as the older game sheet uses.
 */
public class GameAdvancedActivity extends Activity {
    private static final String EXTRA_KEY = "game_key";
    private static final String EXTRA_TITLE = "title";
    private static final String EXTRA_HOST = "host_uuid";
    private static final int UNINSTALL_TEXT = android.graphics.Color.parseColor("#FFB3BD");

    private KynthosApi api;
    private KynthosApi.LibraryEntry game;
    private String hostApp;

    static Intent intent(Context c, String gameKey, String title, String hostUuid) {
        return new Intent(c, GameAdvancedActivity.class).putExtra(EXTRA_KEY, gameKey).putExtra(EXTRA_TITLE, title)
                .putExtra(EXTRA_HOST, hostUuid);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        PhoneTheme.ensure(this);
        KynthosConfig config = KynthosConfig.load(this);
        if (config == null) {
            finish();
            return;
        }
        api = new KynthosApi(config);
        game = new KynthosApi.LibraryEntry();
        game.game_key = getIntent().getStringExtra(EXTRA_KEY);
        game.title = getIntent().getStringExtra(EXTRA_TITLE);
        hostApp = KynthosText.cleanTitle(game.title == null ? "" : game.title);

        LinearLayout root = KynthosScreens.page(this);
        root.addView(header(), KynthosUi.matchWidth());
        ScrollView scroll = new ScrollView(this);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.addView(body(), new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(scroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        root.addView(KynthosScreens.navBar(this, 0), new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        setContentView(root);
    }

    /** .head.sub: the round back button on the left and the game's name. */
    private View header() {
        LinearLayout h = KynthosUi.row(this);
        h.setPadding(KynthosBlocks.cqw(this, 5), KynthosBlocks.cqw(this, 1), KynthosBlocks.cqw(this, 5), KynthosBlocks.cqw(this, 3));
        View back = KynthosBlocks.iconButton(this, KynthosBlocks.icon(this, KynthosBlocks.Icon.BACK, 4.6f, KynthosUi.TEXT), "Back", v -> finish());
        h.addView(back, new LinearLayout.LayoutParams(KynthosBlocks.cqw(this, 9.6f), KynthosBlocks.cqw(this, 9.6f)));
        TextView t = KynthosBlocks.text(this, KynthosText.cleanTitle(game.title == null ? "" : game.title), 5.6f, KynthosUi.TEXT, KynthosUi.Weight.SEMIBOLD);
        t.setSingleLine(true);
        t.setEllipsize(android.text.TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams tp = KynthosUi.grow();
        tp.setMarginStart(KynthosBlocks.cqw(this, 3));
        h.addView(t, tp);
        return h;
    }

    private View body() {
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(KynthosBlocks.cqw(this, 5), 0, KynthosBlocks.cqw(this, 5), KynthosBlocks.cqw(this, 6));
        LinearLayout rows = KynthosBlocks.rows(this);
        TextView program = KynthosBlocks.value(this, "change ›");
        program.setSingleLine(true);
        program.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
        program.setMaxWidth(KynthosBlocks.cqw(this, 52));
        KynthosBlocks.row(this, rows, "Program it starts", null, program)
                .setOnClickListener(v -> GameAdvanced.editExe(this, api, game, () -> showProgram(program)));
        showProgram(program);
        KynthosBlocks.row(this, rows, "Desktop shortcut", null, KynthosBlocks.value(this, "on the PC"))
                .setOnClickListener(v -> KynthosTasks.run(this, () -> api.makeShortcut(game.game_key),
                        path -> KynthosTasks.toast(this, "Start menu shortcut made" + (path.isEmpty() ? "" : ": " + path))));
        KynthosBlocks.row(this, rows, "Host app", null, KynthosBlocks.value(this, hostApp))
                .setOnClickListener(v -> KynthosTasks.toast(this, "Edit its entry in the streaming host on the PC"));
        KynthosBlocks.row(this, rows, "Hide from my games", null, KynthosBlocks.value(this, "›")).setOnClickListener(v -> confirmHide());
        body.addView(rows, KynthosUi.matchWidth());
        TextView para = KynthosBlocks.text(this, "These are the rare fixes: point Kynthos at a different program, make a shortcut, or open the game's entry in the streaming host on the PC.",
                3.4f, KynthosUi.MUTED, KynthosUi.Weight.REGULAR);
        para.setLineSpacing(0, 1.4f);
        LinearLayout.LayoutParams pp = KynthosUi.matchWidth();
        pp.topMargin = KynthosBlocks.cqw(this, 2);
        pp.bottomMargin = KynthosBlocks.cqw(this, 2);
        body.addView(para, pp);
        TextView uninstall = KynthosBlocks.button(this, "Uninstall from the PC", false);
        uninstall.setTextColor(UNINSTALL_TEXT);
        uninstall.setOnClickListener(v -> GameAdvanced.planUninstall(this, api, game, this::finish));
        LinearLayout.LayoutParams up = KynthosUi.matchWidth();
        up.topMargin = KynthosBlocks.cqw(this, 2.6f);
        body.addView(uninstall, up);
        return body;
    }

    /** The program path the PC reports for this game ("change ›" until it answers or when it has none). */
    private void showProgram(TextView value) {
        KynthosTasks.run(this, () -> api.gameOptions(game.game_key), options -> {
            String path = options == null ? null : options.program_path;
            if (path != null && !path.trim().isEmpty()) value.setText(path.trim());
        });
    }

    private void confirmHide() {
        KynthosBlocks.confirm(this, "Hide " + KynthosText.cleanTitle(game.title == null ? "" : game.title) + "?",
                "It leaves your games on the phone, the TV and widgets. Settings, Hidden games brings it back. Nothing is uninstalled.",
                "Keep it", "Hide",
                () -> KynthosTasks.run(this, () -> { api.hideGame(game.game_key); return null; }, r -> finish())).show();
    }
}
