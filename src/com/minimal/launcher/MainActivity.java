package com.minimal.launcher;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Color;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.AlarmClock;
import android.provider.Settings;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.GestureDetector;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextClock;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * A minimal, text-only home screen. It asks for no permissions, has no network
 * code, and stores only two lists in private app storage: pinned and hidden apps.
 */
public class MainActivity extends Activity {

    private static final int MAX_PINNED = 8;
    private static final String KEY_PINNED = "pinned";
    private static final String KEY_HIDDEN = "hidden";

    private static final class App {
        final String label;
        final ComponentName component;

        App(String label, ComponentName component) {
            this.label = label;
            this.component = component;
        }

        String key() {
            return component.flattenToString();
        }
    }

    private SharedPreferences prefs;
    private final List<App> allApps = new ArrayList<>();
    private final List<App> shownApps = new ArrayList<>();

    private LinearLayout home;
    private LinearLayout homeApps;
    private LinearLayout drawer;
    private EditText search;
    private AppAdapter adapter;
    private GestureDetector gestures;
    private boolean launching;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        prefs = getSharedPreferences("launcher", MODE_PRIVATE);

        if (Build.VERSION.SDK_INT >= 30) {
            getWindow().setDecorFitsSystemWindows(false);
        } else {
            getWindow().getDecorView().setSystemUiVisibility(
                    View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                            | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                            | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
        }

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            int l, t, r, b;
            if (Build.VERSION.SDK_INT >= 30) {
                android.graphics.Insets i = insets.getInsets(
                        WindowInsets.Type.systemBars() | WindowInsets.Type.ime()
                                | WindowInsets.Type.displayCutout());
                l = i.left; t = i.top; r = i.right; b = i.bottom;
            } else {
                l = insets.getSystemWindowInsetLeft();
                t = insets.getSystemWindowInsetTop();
                r = insets.getSystemWindowInsetRight();
                b = insets.getSystemWindowInsetBottom();
            }
            v.setPadding(l, t, r, b);
            return insets;
        });

        home = buildHome();
        drawer = buildDrawer();
        root.addView(home, new FrameLayout.LayoutParams(-1, -1));
        root.addView(drawer, new FrameLayout.LayoutParams(-1, -1));
        drawer.setVisibility(View.GONE);
        setContentView(root);

        gestures = new GestureDetector(this, new GestureDetector.SimpleOnGestureListener() {
            @Override
            public boolean onFling(MotionEvent e1, MotionEvent e2, float vx, float vy) {
                if (e1 == null || e2 == null) return false;
                float dy = e2.getY() - e1.getY();
                float dx = e2.getX() - e1.getX();
                if (Math.abs(dy) > Math.abs(dx) && Math.abs(dy) > dp(60)) {
                    if (dy < 0 && home.getVisibility() == View.VISIBLE) {
                        showDrawer();
                        return true;
                    }
                    if (dy > 0 && drawer.getVisibility() == View.VISIBLE
                            && !search.hasFocus() && isListAtTop()) {
                        showHome();
                        return true;
                    }
                }
                return false;
            }
        });

        if (Build.VERSION.SDK_INT >= 33) {
            getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                    android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT,
                    this::showHome);
        }

        loadApps();
        renderHome();
    }

    // ---------- Layout ----------

    private LinearLayout buildHome() {
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setPadding(dp(32), dp(48), dp(32), dp(32));
        layout.setLongClickable(true);
        layout.setOnLongClickListener(v -> {
            showHomeMenu();
            return true;
        });

        TextClock clock = new TextClock(this);
        clock.setFormat12Hour("h:mm");
        clock.setFormat24Hour("HH:mm");
        styleText(clock, 64, Typeface.create("sans-serif-thin", Typeface.NORMAL));
        clock.setOnClickListener(v -> safeStart(new Intent(AlarmClock.ACTION_SHOW_ALARMS)));
        layout.addView(clock);

        TextClock date = new TextClock(this);
        date.setFormat12Hour("EEEE, d MMMM");
        date.setFormat24Hour("EEEE, d MMMM");
        styleText(date, 16, Typeface.create("sans-serif-light", Typeface.NORMAL));
        date.setTextColor(0xB3FFFFFF);
        layout.addView(date);

        View spacer = new View(this);
        layout.addView(spacer, new LinearLayout.LayoutParams(-1, 0, 1f));

        homeApps = new LinearLayout(this);
        homeApps.setOrientation(LinearLayout.VERTICAL);
        layout.addView(homeApps, new LinearLayout.LayoutParams(-1, -2));

        View spacer2 = new View(this);
        layout.addView(spacer2, new LinearLayout.LayoutParams(-1, 0, 1f));
        return layout;
    }

    private LinearLayout buildDrawer() {
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setBackgroundColor(Color.BLACK);
        layout.setPadding(dp(32), dp(24), dp(32), 0);

        search = new EditText(this);
        search.setHint("search");
        search.setHintTextColor(0x66FFFFFF);
        search.setTextColor(Color.WHITE);
        search.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20);
        search.setSingleLine(true);
        search.setBackgroundColor(Color.TRANSPARENT);
        search.setPadding(0, dp(12), 0, dp(12));
        search.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        search.setImeOptions(EditorInfo.IME_ACTION_GO | EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        search.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void afterTextChanged(Editable s) {
                filter(s.toString());
                if (s.length() > 0 && shownApps.size() == 1) {
                    launch(shownApps.get(0));
                }
            }
        });
        search.setOnEditorActionListener((v, actionId, event) -> {
            if (!shownApps.isEmpty()) launch(shownApps.get(0));
            return true;
        });
        layout.addView(search, new LinearLayout.LayoutParams(-1, -2));

        ListView list = new ListView(this);
        list.setDivider(null);
        list.setSelector(android.R.color.transparent);
        list.setVerticalScrollBarEnabled(false);
        list.setOverScrollMode(View.OVER_SCROLL_NEVER);
        adapter = new AppAdapter();
        list.setAdapter(adapter);
        list.setOnItemClickListener((p, v, pos, id) -> launch(shownApps.get(pos)));
        list.setOnItemLongClickListener((p, v, pos, id) -> {
            showAppMenu(shownApps.get(pos));
            return true;
        });
        list.setOnScrollListener(new android.widget.AbsListView.OnScrollListener() {
            @Override public void onScrollStateChanged(android.widget.AbsListView v, int state) {
                if (state != SCROLL_STATE_IDLE) hideKeyboard();
            }
            @Override public void onScroll(android.widget.AbsListView v, int f, int c, int t) {}
        });
        list.setTag("list");
        layout.addView(list, new LinearLayout.LayoutParams(-1, 0, 1f));
        return layout;
    }

    private final class AppAdapter extends BaseAdapter {
        @Override public int getCount() { return shownApps.size(); }
        @Override public Object getItem(int i) { return shownApps.get(i); }
        @Override public long getItemId(int i) { return i; }

        @Override
        public View getView(int i, View convert, ViewGroup parent) {
            TextView tv = convert instanceof TextView ? (TextView) convert : new TextView(MainActivity.this);
            styleText(tv, 20, Typeface.create("sans-serif-light", Typeface.NORMAL));
            tv.setPadding(0, dp(12), 0, dp(12));
            tv.setText(shownApps.get(i).label);
            return tv;
        }
    }

    // ---------- Screens ----------

    private void showDrawer() {
        filter("");
        search.setText("");
        home.setVisibility(View.GONE);
        drawer.setVisibility(View.VISIBLE);
        search.requestFocus();
        search.postDelayed(() -> {
            InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
            if (imm != null) imm.showSoftInput(search, InputMethodManager.SHOW_IMPLICIT);
        }, 120);
    }

    private void showHome() {
        hideKeyboard();
        search.setText("");
        search.clearFocus();
        drawer.setVisibility(View.GONE);
        home.setVisibility(View.VISIBLE);
        renderHome();
    }

    private void hideKeyboard() {
        InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm != null) imm.hideSoftInputFromWindow(search.getWindowToken(), 0);
    }

    private boolean isListAtTop() {
        ListView list = drawer.findViewWithTag("list");
        if (list == null || list.getChildCount() == 0) return true;
        return list.getFirstVisiblePosition() == 0 && list.getChildAt(0).getTop() >= 0;
    }

    @Override
    public boolean dispatchTouchEvent(MotionEvent ev) {
        if (gestures != null) gestures.onTouchEvent(ev);
        return super.dispatchTouchEvent(ev);
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        // Home button pressed while the launcher is already open.
        showHome();
    }

    @Override
    protected void onResume() {
        super.onResume();
        launching = false;
        loadApps();
        if (drawer.getVisibility() == View.VISIBLE) filter(search.getText().toString());
        else renderHome();
    }

    @Override
    protected void onStop() {
        super.onStop();
        showHome();
    }

    @SuppressWarnings("deprecation")
    @Override
    public void onBackPressed() {
        // Only used below Android 13; a home screen has nowhere to go back to.
        showHome();
    }

    // ---------- Apps ----------

    private void loadApps() {
        PackageManager pm = getPackageManager();
        Intent i = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
        List<ResolveInfo> infos = pm.queryIntentActivities(i, 0);
        allApps.clear();
        for (ResolveInfo ri : infos) {
            if (ri.activityInfo == null) continue;
            if (getPackageName().equals(ri.activityInfo.packageName)) continue;
            CharSequence label = ri.loadLabel(pm);
            allApps.add(new App(label == null ? ri.activityInfo.packageName : label.toString().trim(),
                    new ComponentName(ri.activityInfo.packageName, ri.activityInfo.name)));
        }
        Collections.sort(allApps, (a, b) -> a.label.compareToIgnoreCase(b.label));
    }

    private void filter(String query) {
        String q = query.trim().toLowerCase(Locale.ROOT);
        Set<String> hidden = hidden();
        shownApps.clear();
        for (App a : allApps) {
            if (hidden.contains(a.key())) continue;
            if (q.isEmpty() || a.label.toLowerCase(Locale.ROOT).contains(q)) shownApps.add(a);
        }
        adapter.notifyDataSetChanged();
    }

    private void launch(App app) {
        if (launching) return;
        launching = true;
        Intent i = new Intent(Intent.ACTION_MAIN)
                .addCategory(Intent.CATEGORY_LAUNCHER)
                .setComponent(app.component)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
        try {
            startActivity(i);
        } catch (Exception e) {
            launching = false;
            Toast.makeText(this, "Can't open " + app.label, Toast.LENGTH_SHORT).show();
        }
    }

    private App find(String key) {
        for (App a : allApps) if (a.key().equals(key)) return a;
        return null;
    }

    // ---------- Home ----------

    private void renderHome() {
        homeApps.removeAllViews();
        List<String> pinned = pinned();
        boolean pruned = false;
        for (String key : new ArrayList<>(pinned)) {
            App a = find(key);
            if (a == null) {
                pinned.remove(key);
                pruned = true;
                continue;
            }
            TextView tv = new TextView(this);
            styleText(tv, 26, Typeface.create("sans-serif-light", Typeface.NORMAL));
            tv.setPadding(0, dp(10), 0, dp(10));
            tv.setText(a.label);
            tv.setOnClickListener(v -> launch(a));
            tv.setOnLongClickListener(v -> {
                showPinnedMenu(a);
                return true;
            });
            homeApps.addView(tv);
        }
        if (pruned && !allApps.isEmpty()) savePinned(pinned);

        if (homeApps.getChildCount() == 0) {
            TextView hint = new TextView(this);
            styleText(hint, 16, Typeface.create("sans-serif-light", Typeface.NORMAL));
            hint.setTextColor(0x66FFFFFF);
            hint.setText("swipe up for apps\nlong-press an app to pin it here");
            homeApps.addView(hint);
        }
    }

    // ---------- Menus ----------

    private AlertDialog.Builder dialog() {
        return new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert);
    }

    private void showAppMenu(App app) {
        boolean isPinned = pinned().contains(app.key());
        String[] items = {isPinned ? "Remove from home" : "Add to home", "Hide", "App info"};
        dialog().setTitle(app.label).setItems(items, (d, which) -> {
            if (which == 0) togglePin(app);
            else if (which == 1) hide(app);
            else openAppInfo(app);
        }).show();
    }

    private void showPinnedMenu(App app) {
        String[] items = {"Move up", "Move down", "Remove from home", "App info"};
        dialog().setTitle(app.label).setItems(items, (d, which) -> {
            if (which == 0) move(app, -1);
            else if (which == 1) move(app, 1);
            else if (which == 2) togglePin(app);
            else openAppInfo(app);
        }).show();
    }

    private void showHomeMenu() {
        String[] items = {"Hidden apps", "Choose default home app"};
        dialog().setItems(items, (d, which) -> {
            if (which == 0) showHiddenApps();
            else safeStart(new Intent(Settings.ACTION_HOME_SETTINGS));
        }).show();
    }

    private void showHiddenApps() {
        List<App> list = new ArrayList<>();
        Set<String> hidden = hidden();
        for (App a : allApps) if (hidden.contains(a.key())) list.add(a);
        if (list.isEmpty()) {
            Toast.makeText(this, "No hidden apps", Toast.LENGTH_SHORT).show();
            return;
        }
        String[] labels = new String[list.size()];
        for (int i = 0; i < labels.length; i++) labels[i] = list.get(i).label;
        dialog().setTitle("Tap to unhide").setItems(labels, (d, which) -> {
            Set<String> h = hidden();
            h.remove(list.get(which).key());
            prefs.edit().putStringSet(KEY_HIDDEN, h).apply();
            renderHome();
        }).show();
    }

    private void togglePin(App app) {
        List<String> pinned = pinned();
        if (pinned.remove(app.key())) {
            savePinned(pinned);
        } else if (pinned.size() >= MAX_PINNED) {
            Toast.makeText(this, "Home holds " + MAX_PINNED + " apps", Toast.LENGTH_SHORT).show();
            return;
        } else {
            pinned.add(app.key());
            savePinned(pinned);
        }
        renderHome();
    }

    private void move(App app, int delta) {
        List<String> pinned = pinned();
        int i = pinned.indexOf(app.key());
        int j = i + delta;
        if (i < 0 || j < 0 || j >= pinned.size()) return;
        Collections.swap(pinned, i, j);
        savePinned(pinned);
        renderHome();
    }

    private void hide(App app) {
        Set<String> h = hidden();
        h.add(app.key());
        prefs.edit().putStringSet(KEY_HIDDEN, h).apply();
        List<String> pinned = pinned();
        if (pinned.remove(app.key())) savePinned(pinned);
        filter(search.getText().toString());
        renderHome();
    }

    private void openAppInfo(App app) {
        safeStart(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.fromParts("package", app.component.getPackageName(), null)));
    }

    private void safeStart(Intent i) {
        try {
            startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (ActivityNotFoundException e) {
            Toast.makeText(this, "Not available on this phone", Toast.LENGTH_SHORT).show();
        }
    }

    // ---------- Storage ----------

    private List<String> pinned() {
        String raw = prefs.getString(KEY_PINNED, "");
        List<String> out = new ArrayList<>();
        if (raw.isEmpty()) return out;
        out.addAll(Arrays.asList(raw.split("\n")));
        return out;
    }

    private void savePinned(List<String> list) {
        prefs.edit().putString(KEY_PINNED, String.join("\n", list)).apply();
    }

    private Set<String> hidden() {
        return new HashSet<>(prefs.getStringSet(KEY_HIDDEN, Collections.emptySet()));
    }

    // ---------- Helpers ----------

    private void styleText(TextView tv, int sp, Typeface tf) {
        tv.setTextColor(Color.WHITE);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        tv.setTypeface(tf);
        tv.setGravity(Gravity.START);
        tv.setIncludeFontPadding(false);
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
