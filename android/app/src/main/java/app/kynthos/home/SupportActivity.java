package app.kynthos.home;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.telephony.TelephonyManager;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.Locale;
import java.util.TimeZone;

/**
 * Settings, "Support Kynthos" (round-135-support.html): UPI for India and GitHub Sponsors for everywhere. The phone
 * opens the payment app or the browser; the TV shows two codes to scan. Payment never happens inside Kynthos, and
 * Kynthos cannot see whether it went through, so it never claims that it did.
 */
public class SupportActivity extends Activity {
    private static final String KEY_WENT_TO_PAY = "wentToPay";
    private boolean wentToPay;

    static void open(Activity a) {
        a.startActivity(new Intent(a, SupportActivity.class));
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        wentToPay = savedInstanceState != null && savedInstanceState.getBoolean(KEY_WENT_TO_PAY);
        if (KynthosTv.isTv(this)) showTv();
        else PhoneTheme.ensure(this);
    }

    @Override
    protected void onResume() {
        super.onResume();
        // Drawn on every return: a UPI app may have been installed, or the person is back from paying.
        if (!KynthosTv.isTv(this)) showPhone();
    }

    @Override
    protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putBoolean(KEY_WENT_TO_PAY, wentToPay);
    }

    private boolean inIndia() {
        TelephonyManager t = (TelephonyManager) getSystemService(Context.TELEPHONY_SERVICE);
        return Support.inIndia(t == null ? null : t.getSimCountryIso(), Locale.getDefault().getCountry(), TimeZone.getDefault().getID());
    }

    // ---------------------------------------------------------------- phone

    private void showPhone() {
        LinearLayout body = SetBlocks.body(this);
        if (wentToPay) {
            LinearLayout thanks = card("Thank you", PhoneTheme.look() ? PhoneTheme.current().night[3] : KynthosUi.SURFACE);
            thanks.addView(para("Your UPI app shows whether the payment went through. Kynthos cannot see it."), SubPage.top(this, 1.5f));
            body.addView(thanks, SubPage.top(this, 3.6f));
        }
        body.addView(para(Support.FREE), SubPage.top(this, 3.6f));
        boolean india = inIndia();
        View first = india ? upiCard(true) : githubCard(true);
        View second = india ? githubCard(false) : upiCard(false);
        android.content.res.Configuration c = getResources().getConfiguration();
        if (c.screenWidthDp >= 700) {
            LinearLayout both = KynthosUi.row(this);
            both.setGravity(Gravity.TOP);
            both.addView(first, KynthosUi.grow());
            LinearLayout.LayoutParams sp = KynthosUi.grow();
            sp.setMarginStart(KynthosBlocks.cqw(this, 3.6f));
            both.addView(second, sp);
            body.addView(both, SubPage.top(this, 3.6f));
        } else {
            body.addView(first, SubPage.top(this, 3.6f));
            body.addView(second, SubPage.top(this, 3.6f));
        }
        SetBlocks.show(this, "Support Kynthos", body);
    }

    private LinearLayout card(String title, int fill) {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setBackground(KynthosUi.cardShape(fill, KynthosBlocks.cqw(this, 4.4f)));
        int p = KynthosBlocks.cqw(this, 4);
        l.setPadding(p, p, p, p);
        l.addView(KynthosBlocks.text(this, title, 4.4f, KynthosUi.TEXT, KynthosUi.Weight.SEMIBOLD));
        return l;
    }

    private TextView para(String text) {
        return SubPage.para(this, text);
    }

    private View upiCard(boolean primary) {
        LinearLayout card = card("From India", KynthosUi.SURFACE);
        boolean hasApp = !getPackageManager().queryIntentActivities(upi(), 0).isEmpty();
        if (hasApp) {
            card.addView(para("Straight from your bank with any UPI app."), SubPage.top(this, 2));
            TextView pay = KynthosBlocks.button(this, "Pay with UPI", primary);
            pay.setOnClickListener(v -> pay());
            TextView code = KynthosBlocks.button(this, "Show the code", false);
            code.setOnClickListener(v -> showCode());
            card.addView(SubPage.split(this, pay, code), SubPage.top(this, 3));
        } else {
            card.addView(para("There is no UPI app on this phone. Scan this code with another phone, or copy the ID."), SubPage.top(this, 2));
            card.addView(code(Support.UPI_LINK, "UPI code", KynthosBlocks.cqw(this, 46)), codeAt(Gravity.START));
        }
        card.addView(para(Support.UPI_HOW), SubPage.top(this, 3));
        LinearLayout rows = KynthosBlocks.rows(this);
        TextView copy = KynthosBlocks.button(this, "Copy", false);
        copy.setOnClickListener(v -> copyId());
        KynthosBlocks.row(this, rows, "UPI ID", Support.UPI_ID, copy);
        card.addView(rows, SubPage.top(this, 1));
        return card;
    }

    private View githubCard(boolean primary) {
        LinearLayout card = card("From anywhere", KynthosUi.SURFACE);
        card.addView(para(Support.GITHUB_HOW), SubPage.top(this, 2));
        TextView open = KynthosBlocks.button(this, "Open GitHub Sponsors", primary);
        open.setOnClickListener(v -> openGithub());
        LinearLayout.LayoutParams lp = KynthosUi.wrap();
        lp.topMargin = KynthosBlocks.cqw(this, 3);
        card.addView(open, lp);
        return card;
    }

    private static Intent upi() {
        return new Intent(Intent.ACTION_VIEW, Uri.parse(Support.UPI_LINK));
    }

    /** Android's own list of UPI apps, so the person picks the one they use. */
    private void pay() {
        try {
            startActivity(Intent.createChooser(upi(), "Pay with"));
            wentToPay = true;
        } catch (ActivityNotFoundException e) {
            KynthosTasks.toast(this, "No UPI app opened. Use the code instead.");
        }
    }

    private void openGithub() {
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(Support.GITHUB_LINK)));
        } catch (ActivityNotFoundException e) {
            KynthosTasks.toast(this, "There is no browser on this phone");
        }
    }

    private void copyId() {
        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm == null) return;
        cm.setPrimaryClip(ClipData.newPlainText("UPI ID", Support.UPI_ID));
        KynthosTasks.toast(this, "UPI ID copied");
    }

    private void showCode() {
        LinearLayout body = new LinearLayout(this);
        com.google.android.material.bottomsheet.BottomSheetDialog d = KynthosBlocks.sheet(this, body);
        SetBlocks.sheetTitle(this, body, "Scan to pay with UPI");
        body.addView(code(Support.UPI_LINK, "UPI code", KynthosBlocks.cqw(this, 58)), codeAt(Gravity.CENTER_HORIZONTAL));
        TextView id = KynthosBlocks.text(this, Support.UPI_ID, 3.8f, KynthosUi.TEXT, KynthosUi.Weight.REGULAR);
        id.setGravity(Gravity.CENTER_HORIZONTAL);
        body.addView(id, SubPage.top(this, 3));
        TextView how = para(Support.UPI_HOW);
        how.setGravity(Gravity.CENTER_HORIZONTAL);
        body.addView(how, SubPage.top(this, 2));
        TextView close = KynthosBlocks.button(this, "Close", false);
        close.setOnClickListener(v -> d.dismiss());
        body.addView(close, SubPage.top(this, 4));
        d.show();
    }

    private LinearLayout.LayoutParams codeAt(int gravity) {
        LinearLayout.LayoutParams lp = KynthosUi.wrap();
        lp.gravity = gravity;
        lp.topMargin = KynthosBlocks.cqw(this, 3);
        return lp;
    }

    /** A code on white with a quiet edge around it: cameras need the light border. */
    private View code(String text, String description, int sizePx) {
        ImageView v = new ImageView(this);
        int edge = Math.round(sizePx * 0.05f);
        Bitmap b = KynthosTv.qr(text, sizePx - 2 * edge);
        if (b != null) v.setImageBitmap(b);
        GradientDrawable white = new GradientDrawable();
        white.setColor(Color.WHITE);
        white.setCornerRadius(sizePx * 0.06f);
        v.setBackground(white);
        v.setPadding(edge, edge, edge, edge);
        v.setContentDescription(description);
        return v;
    }

    // ---------------------------------------------------------------- TV

    private void showTv() {
        TvUi ui = new TvUi(this);
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(TvUi.PAGE);
        root.setClipChildren(false);
        View strip = new View(this);
        strip.setBackground(new KynthosScene.Strip(TvUi.PAIR, KynthosScene.Time.DUSK, 0));
        root.addView(strip, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ui.cq(10.2f)));

        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setClipChildren(false);
        page.setClipToPadding(false);
        page.setPadding(ui.cq(5), ui.cq(6), ui.cq(5), 0);
        page.addView(ui.text("Support Kynthos", 2.9f, TvUi.TEXT, KynthosUi.Weight.BOLD, 1));
        page.addView(ui.text(Support.FREE, 1.46f, TvUi.TEXT, KynthosUi.Weight.REGULAR, 2), tvTop(ui, 6));

        View upi = tvCard(ui, Support.UPI_LINK, "From India", "Scan with any UPI app.", "You type the amount on your phone.");
        View github = tvCard(ui, Support.GITHUB_LINK, "From anywhere", "Scan with your phone's camera.", "GitHub Sponsors: by card, once or every month.");
        boolean india = inIndia();
        LinearLayout cards = new LinearLayout(this);
        cards.addView(india ? upi : github, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        LinearLayout.LayoutParams right = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        right.setMarginStart(ui.cq(2));
        cards.addView(india ? github : upi, right);
        page.addView(cards, tvTop(ui, 2));

        TextView done = ui.button("Done");
        done.setOnClickListener(v -> finish());
        LinearLayout.LayoutParams dp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        dp.topMargin = ui.cq(2);
        page.addView(done, dp);
        root.addView(page, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        FrameLayout.LayoutParams hp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM | Gravity.START);
        hp.setMargins(ui.cq(5), 0, 0, ui.cq(1.8f));
        root.addView(ui.text("OK or Back returns to Settings", 1.17f, TvUi.MUTED, KynthosUi.Weight.REGULAR, 1), hp);
        setContentView(root);
        done.requestFocus();
    }

    private LinearLayout.LayoutParams tvTop(TvUi ui, float cq) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = ui.cq(cq);
        return lp;
    }

    private View tvCard(TvUi ui, String link, String title, String line, String small) {
        LinearLayout card = new LinearLayout(this);
        card.setGravity(Gravity.CENTER_VERTICAL);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(TvUi.SURFACE);
        bg.setCornerRadius(ui.cq(1.75f));
        card.setBackground(bg);
        int p = ui.cq(1.9f);
        card.setPadding(p, p, p, p);
        int size = ui.cq(15.3f);
        card.addView(code(link, title + ": " + line, size), new LinearLayout.LayoutParams(size, size));
        LinearLayout words = new LinearLayout(this);
        words.setOrientation(LinearLayout.VERTICAL);
        words.addView(ui.text(title, 1.82f, TvUi.TEXT, KynthosUi.Weight.SEMIBOLD, 1));
        words.addView(ui.text(line, 1.46f, TvUi.TEXT, KynthosUi.Weight.REGULAR, 2), tvTop(ui, 0.9f));
        words.addView(ui.text(small, 1.46f, TvUi.MUTED, KynthosUi.Weight.REGULAR, 3), tvTop(ui, 0.9f));
        LinearLayout.LayoutParams wp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        wp.setMarginStart(ui.cq(2));
        card.addView(words, wp);
        return card;
    }
}
