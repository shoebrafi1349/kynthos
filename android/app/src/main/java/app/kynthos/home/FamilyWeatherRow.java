package app.kynthos.home;

import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.Calendar;

/**
 * The Family home's weather line (round 53): no backgrounds and little text. A thermometer and
 * "33°/18°"; "UV 8" and "AQI 168", each followed by a state mark (none when okay, an amber "!" for caution, a red
 * triangle when high); and an umbrella with "Rain 6 pm" only when rain is likely later today. Sizes are the
 * page's at scale 1.
 */
final class FamilyWeatherRow {
    private static final float TEXT = 1.9f;
    private static final float ICON = 2.4f;
    private static final float MARK = 1.9f;
    private static final float GAP = 3.2f;
    private static final int RAIN = 0xFF7FB4FF;

    private final TvUi ui;
    private LinearLayout row;

    FamilyWeatherRow(TvUi ui) {
        this.ui = ui;
    }

    View build() {
        row = new LinearLayout(ui.a());
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setVisibility(View.GONE);
        return row;
    }

    /** Draws today's values; hides the line when nothing is known yet. */
    void show(FamilyWeather.Today t) {
        if (row == null) return;
        row.removeAllViews();
        if (t == null) {
            row.setVisibility(View.GONE);
            return;
        }
        row.setVisibility(View.VISIBLE);
        LinearLayout temp = group();
        temp.addView(icon(FamilyIcon.Kind.THERMOMETER, TvUi.TEXT), iconLp());
        temp.addView(value(WeatherLogic.highLow(t.high, t.low)), gapLp(0.8f));
        add(temp);
        if (t.uv >= 0) add(reading("UV", t.uv, WeatherLogic.uvMark(t.uv)));
        if (t.aqi >= 0) add(reading("AQI", t.aqi, WeatherLogic.aqiMark(t.aqi)));
        int nowHour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY);
        int rainAt = WeatherLogic.rainHour(t.rainChance, nowHour);
        if (rainAt >= 0) {
            LinearLayout rain = group();
            rain.addView(icon(FamilyIcon.Kind.UMBRELLA, RAIN), iconLp());
            rain.addView(label("Rain"), gapLp(0.8f));
            rain.addView(value(WeatherLogic.rainWhen(rainAt, nowHour)), gapLp(0.6f));
            add(rain);
        }
    }

    private void add(View group) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        if (row.getChildCount() > 0) lp.leftMargin = ui.cq(GAP);
        row.addView(group, lp);
    }

    private LinearLayout reading(String name, int value, WeatherLogic.Mark mark) {
        LinearLayout g = group();
        g.addView(label(name));
        g.addView(value(String.valueOf(value)), gapLp(0.6f));
        View m = mark(mark);
        if (m != null) {
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ui.cq(mark == WeatherLogic.Mark.HIGH ? 2.1f : MARK),
                    ui.cq(mark == WeatherLogic.Mark.HIGH ? 2.1f : MARK));
            lp.leftMargin = ui.cq(0.8f);
            g.addView(m, lp);
        }
        return g;
    }

    private View mark(WeatherLogic.Mark m) {
        if (m == WeatherLogic.Mark.HIGH) return new FamilyIcon(ui.a(), FamilyIcon.Kind.WARNING);
        if (m != WeatherLogic.Mark.CAUTION) return null;
        TextView t = ui.text("!", 1.3f, TvUi.DARK_TEXT, KynthosUi.Weight.BOLD, 1);
        t.setGravity(Gravity.CENTER);
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.OVAL);
        d.setColor(TvUi.WARN);
        t.setBackground(d);
        return t;
    }

    private LinearLayout group() {
        LinearLayout g = new LinearLayout(ui.a());
        g.setOrientation(LinearLayout.HORIZONTAL);
        g.setGravity(Gravity.CENTER_VERTICAL);
        return g;
    }

    private FamilyIcon icon(FamilyIcon.Kind kind, int color) {
        FamilyIcon i = new FamilyIcon(ui.a(), kind);
        i.setColor(color);
        i.setAlpha(kind == FamilyIcon.Kind.UMBRELLA ? 1f : 0.85f);
        return i;
    }

    private LinearLayout.LayoutParams iconLp() {
        return new LinearLayout.LayoutParams(ui.cq(ICON), ui.cq(ICON));
    }

    private LinearLayout.LayoutParams gapLp(float cq) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.leftMargin = ui.cq(cq);
        return lp;
    }

    private TextView value(String s) {
        TextView t = ui.text(s, TEXT, Color.WHITE, KynthosUi.Weight.SEMIBOLD, 1);
        shadow(t);
        return t;
    }

    private TextView label(String s) {
        TextView t = ui.text(s, TEXT, (TvUi.TEXT & 0x00FFFFFF) | (184 << 24), KynthosUi.Weight.MEDIUM, 1);
        shadow(t);
        return t;
    }

    private void shadow(TextView t) {
        t.setShadowLayer(ui.cq(0.8f), 0, ui.cq(0.1f), Color.argb(153, 0, 0, 0));
    }
}
