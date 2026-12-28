package app.kynthos.home;

import android.app.Activity;
import android.text.InputFilter;
import android.text.InputType;
import android.view.View;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Message on TV (round-23, frame 6B): a short line shows on the TV for 20 seconds over whatever is playing. */
final class OnlyTvMessageScreen implements OnlyTvScreen {
    private static final String[] QUICK = {"Dinner is ready", "Come here please", "Call me"};

    private Activity a;
    private EditText input;
    private TextView status;

    @Override
    public View build(Activity activity, TvRemote tv) {
        a = activity;
        LinearLayout body = new LinearLayout(a);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(dp(14), dp(12), dp(14), dp(20));
        body.addView(OnlyTvScreens.note(a, "Type a short message, or tap one below. It shows on the TV for a few seconds."));
        input = new EditText(a);
        input.setHint("Type a message");
        input.setHintTextColor(KynthosUi.MUTED);
        input.setTextColor(KynthosUi.TEXT);
        input.setTextSize(15);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        input.setFilters(new InputFilter[]{new InputFilter.LengthFilter(TvEvent.MAX_TEXT_CHARS)});
        input.setBackground(KynthosUi.rounded(KynthosUi.SURFACE, KynthosUi.BORDER, 12, a));
        input.setPadding(dp(12), dp(12), dp(12), dp(12));
        body.addView(input, top(12));
        for (String q : QUICK) {
            TextView b = KynthosUi.button(a, q, KynthosUi.Kind.OUTLINE);
            b.setOnClickListener(v -> send(q));
            body.addView(b, top(8));
        }
        TextView show = KynthosUi.button(a, "Show on TV", KynthosUi.Kind.PRIMARY);
        show.setOnClickListener(v -> send(input.getText().toString()));
        body.addView(show, top(14));
        status = OnlyTvScreens.note(a, "");
        body.addView(status, top(8));
        return body;
    }

    private void send(String raw) {
        String text = TvEvent.cleanText(raw, TvEvent.MAX_TEXT_CHARS);
        if (text.isEmpty()) {
            KynthosTasks.toast(a, "Type a message first.");
            return;
        }
        status.setText("Sending...");
        TvEvents.send(a, TvEvent.MESSAGE_SHOW, TvEvent.textData(text),
                () -> status.setText("Shown on " + TvRemotes.TV_NAME + "."),
                problem -> status.setText(problem));
    }

    private LinearLayout.LayoutParams top(int dp) {
        LinearLayout.LayoutParams lp = KynthosUi.matchWidth();
        lp.topMargin = dp(dp);
        return lp;
    }

    private int dp(int v) {
        return KynthosUi.dp(a, v);
    }
}
