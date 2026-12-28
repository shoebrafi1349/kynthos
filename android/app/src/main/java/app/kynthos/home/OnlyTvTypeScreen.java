package app.kynthos.home;

import android.app.Activity;
import android.text.InputFilter;
import android.text.InputType;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Type on TV (round 57 prototype): a paragraph, one box, and a full-width "Send to the TV" (type.text). */
final class OnlyTvTypeScreen implements OnlyTvScreen {
    private Activity a;
    private EditText input;

    @Override
    public View build(Activity activity, TvRemote tv) {
        a = activity;
        LinearLayout body = SubPage.body(a);
        TextView para = SubPage.para(a, "Whatever is focused on the TV (a search box in SmartTube, Netflix or Play Store) gets this text. Send replaces what is there.");
        LinearLayout.LayoutParams pp = SubPage.top(a, 2);
        pp.bottomMargin = KynthosBlocks.cqw(a, 2);
        body.addView(para, pp);
        input = new EditText(a);
        input.setHint("Type here");
        input.setHintTextColor(KynthosUi.MUTED);
        input.setTextColor(KynthosUi.TEXT);
        input.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, KynthosBlocks.cqw(a, 4f));
        input.setTypeface(KynthosUi.font(a, KynthosUi.Weight.MEDIUM));
        input.setSingleLine(true);
        input.setInputType(InputType.TYPE_CLASS_TEXT);
        input.setImeOptions(EditorInfo.IME_ACTION_SEND);
        input.setFilters(new InputFilter[]{new InputFilter.LengthFilter(TvEvent.MAX_TEXT_CHARS)});
        input.setBackground(KynthosBlocks.shape(KynthosBlocks.GLASS, KynthosBlocks.LINE, 3, a));
        input.setPadding(KynthosBlocks.cqw(a, 4), 0, KynthosBlocks.cqw(a, 4), 0);
        input.setOnEditorActionListener((v, action, e) -> {
            if (action != EditorInfo.IME_ACTION_SEND) return false;
            send();
            return true;
        });
        body.addView(input, new LinearLayout.LayoutParams(android.view.ViewGroup.LayoutParams.MATCH_PARENT, KynthosBlocks.cqw(a, 12)));
        TextView send = KynthosBlocks.button(a, "Send to the TV", true);
        send.setOnClickListener(v -> send());
        body.addView(send, SubPage.top(a, 2.6f));
        return body;
    }

    private void send() {
        String text = TvEvent.cleanText(input.getText().toString(), TvEvent.MAX_TEXT_CHARS);
        if (text.isEmpty()) {
            KynthosBlocks.toast(a, "Type something first");
            return;
        }
        TvEvents.send(a, TvEvent.TYPE_TEXT, TvEvent.textData(text),
                () -> KynthosBlocks.toast(a, "Sent to the TV"),
                problem -> KynthosBlocks.toast(a, problem));
    }
}
