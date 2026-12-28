package app.kynthos.home;

import android.app.Activity;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.View;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.google.android.material.bottomsheet.BottomSheetDialog;

import java.util.List;
import java.util.function.Consumer;

/**
 * Daylight city picker sheet: search box calling {@code GET /pc/lights/cities?q=}
 * and sending {@code POST /pc/lights/daylight} when the user picks a city.
 */
final class LightsCitySheet {
    private static final long SEARCH_DEBOUNCE_MS = 220L;

    private LightsCitySheet() {}

    static void open(
            Activity a,
            KynthosApi api,
            LightsModels.Daylight current,
            Consumer<LightsModels.City> onPick) {
        LinearLayout sheetBody = new LinearLayout(a);
        BottomSheetDialog d = KynthosBlocks.sheet(a, sheetBody);
        SetBlocks.sheetTitle(a, sheetBody, "Daylight city");
        sheetBody.addView(KynthosBlocks.text(a,
                "Pick your nearest city so sunset and sunrise schedules match where you live.",
                3.2f, KynthosUi.MUTED, KynthosUi.Weight.REGULAR));

        EditText search = SetBlocks.typebox(a, "Search city or country");
        sheetBody.addView(search, SubPage.top(a, 2.5f));

        LinearLayout results = new LinearLayout(a);
        results.setOrientation(LinearLayout.VERTICAL);
        sheetBody.addView(results, SubPage.top(a, 2f));

        Handler handler = new Handler(Looper.getMainLooper());
        final int[] seq = {0};
        final Runnable[] pending = new Runnable[1];

        Runnable runSearch = () -> {
            final int id = ++seq[0];
            final String q = search.getText().toString();
            results.removeAllViews();
            results.addView(SetBlocks.para(a, "Searching..."), KynthosUi.matchWidth());
            KynthosTasks.runQuietWith(a, () -> LightsClient.searchCities(api, q), cities -> {
                if (id != seq[0] || !d.isShowing()) return;
                renderResults(a, results, cities, current, city -> {
                    d.dismiss();
                    onPick.accept(city);
                });
            }, err -> {
                if (id != seq[0] || !d.isShowing()) return;
                results.removeAllViews();
                results.addView(SetBlocks.para(a, KynthosTasks.failureText(err)), KynthosUi.matchWidth());
            });
        };

        search.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {}

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {}

            @Override
            public void afterTextChanged(Editable s) {
                if (pending[0] != null) handler.removeCallbacks(pending[0]);
                pending[0] = runSearch;
                handler.postDelayed(runSearch, SEARCH_DEBOUNCE_MS);
            }
        });

        d.setOnDismissListener(dialog -> {
            if (pending[0] != null) handler.removeCallbacks(pending[0]);
        });

        runSearch.run();
        d.show();
    }

    private static void renderResults(
            Activity a,
            LinearLayout results,
            List<LightsModels.City> cities,
            LightsModels.Daylight current,
            Consumer<LightsModels.City> onPick) {
        results.removeAllViews();
        if (cities == null || cities.isEmpty()) {
            results.addView(SetBlocks.para(a, "No matching cities found. Try another spelling."), KynthosUi.matchWidth());
            return;
        }
        LinearLayout rows = KynthosBlocks.rows(a);
        for (LightsModels.City city : cities) {
            if (city == null || city.id == null) continue;
            boolean picked = current != null && city.id.equals(current.city_id);
            String title = city.country != null && !city.country.isEmpty()
                    ? city.name + ", " + city.country
                    : city.name;
            TextView right = KynthosBlocks.value(a, picked ? "selected" : (city.tz == null ? "" : city.tz));
            LinearLayout row = KynthosBlocks.row(a, rows, title, null, right);
            row.setMinimumHeight(KynthosUi.dp(a, 48));
            row.setOnClickListener(v -> onPick.accept(city));
        }
        results.addView(rows, KynthosUi.matchWidth());
        KynthosMotion.pressAll(results);
    }
}
