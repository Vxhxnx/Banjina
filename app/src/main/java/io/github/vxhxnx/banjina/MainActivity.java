package io.github.vxhxnx.banjina;

import android.Manifest;
import android.app.Activity;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.text.format.DateFormat;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;

public class MainActivity extends Activity {
    private TextView answer, status;
    private Button allow, test;

    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        int pad = (int) (24 * getResources().getDisplayMetrics().density);
        page.setPadding(pad, pad * 2, pad, pad);

        TextView title = text(page, "Banjina", 30);
        title.setPadding(0, 0, 0, pad / 2);
        text(page, getString(R.string.intro), 16).setPadding(0, 0, 0, pad);

        SharedPreferences prefs = LookService.prefs(this);
        Switch enabled = new Switch(this);
        enabled.setText(R.string.enabled);
        enabled.setTextSize(18);
        enabled.setChecked(prefs.getBoolean("enabled", true));
        enabled.setOnCheckedChangeListener((v, on) -> prefs.edit().putBoolean("enabled", on).apply());
        page.addView(enabled);

        allow = button(page, R.string.allow,
                v -> requestPermissions(new String[]{Manifest.permission.CAMERA}, 1));
        test = button(page, R.string.test, v -> {
            test.setEnabled(false);
            answer.setText(R.string.looking);
            new Looker(this).look(result -> {
                test.setEnabled(true);
                answer.setText(label(result));
            });
        });
        answer = text(page, "", 20);
        status = text(page, "", 14);
        status.setPadding(0, pad, 0, 0);

        ScrollView scroll = new ScrollView(this);
        scroll.setFitsSystemWindows(true);
        scroll.addView(page);
        setContentView(scroll);
    }

    @Override
    protected void onResume() {
        super.onResume();
        refresh();
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] permissions, int[] results) {
        refresh();
    }

    private void refresh() {
        boolean granted = checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED;
        allow.setVisibility(granted ? View.GONE : View.VISIBLE);
        test.setEnabled(granted);
        SharedPreferences prefs = LookService.prefs(this);
        long time = prefs.getLong("time", 0);
        status.setText(time == 0 ? getString(R.string.never)
                : getString(R.string.last, DateFormat.getTimeFormat(this).format(time),
                        getString(label(prefs.getInt("result", LookService.ERROR)))));
    }

    private static int label(int result) {
        if (result == LookService.FACE) return R.string.face;
        if (result == LookService.NO_FACE) return R.string.noface;
        if (result == LookService.DARK) return R.string.dark;
        return R.string.error;
    }

    private TextView text(LinearLayout page, String value, int size) {
        TextView view = new TextView(this);
        view.setText(value);
        view.setTextSize(size);
        page.addView(view);
        return view;
    }

    private Button button(LinearLayout page, int label, View.OnClickListener action) {
        Button view = new Button(this);
        view.setText(label);
        view.setOnClickListener(action);
        page.addView(view);
        return view;
    }
}
