package com.commute.busboard;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.NotificationManager;
import android.appwidget.AppWidgetManager;
import android.content.ComponentName;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.graphics.drawable.StateListDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.InputFilter;
import android.text.SpannableString;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.text.style.RelativeSizeSpan;
import android.text.format.DateFormat;
import android.text.format.DateUtils;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import com.commute.busboard.FavoritesStore.Favorite;
import com.commute.busboard.TransitSource.Arrival;
import com.commute.busboard.TransitSource.Departure;
import com.commute.busboard.TransitSource.DepartureGroup;
import com.commute.busboard.TransitSource.OperatingWindow;
import com.commute.busboard.TransitSource.Route;
import com.commute.busboard.TransitSource.Stop;
import com.commute.busboard.TransitSource.StopRoute;
import com.commute.busboard.TransitSource.Timetable;
import com.commute.busboard.TransitSource.Vehicle;
import com.commute.busboard.TransitSources.Provider;
import com.commute.busboard.TransitSources.Match;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.text.Collator;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.Future;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class MainActivity extends Activity {
    // Trackr's Material color roles, tuned for the native View layout.
    private static final int BACKGROUND = 0xfff5f6f8;
    private static final int SURFACE = 0xffffffff;
    private static final int TEXT = 0xff15181d;
    private static final int MUTED = 0xff555f6d;
    private static final int BLUE = 0xff1f5fd6;
    private static final int INK_BLUE = 0xff0a2a6b;
    private static final int TINT = 0xffe3ebff;
    private static final int BORDER = 0xffe2e6ee;
    private static final int QUIET = 0xffedf0f4;
    private static final int GO = 0xff087643;
    private static final int GO_TINT = 0xffddf5e7;
    private static final int WARN = 0xff8f5106;
    private static final int WARN_TINT = 0xffffefd6;
    private static final Pattern ETA_VALUE = Pattern.compile("^(\\d{1,3})\\s*(分钟|站)$");
    private static final long REFRESH_INTERVAL = 30_000L;
    private static final int MATCH = ViewGroup.LayoutParams.MATCH_PARENT;
    private static final int WRAP = ViewGroup.LayoutParams.WRAP_CONTENT;
    private static final int LOCATION_PERMISSION = 1;
    private static final int NOTIFICATION_PERMISSION = 2;

    private final Handler main = new Handler(Looper.getMainLooper());
    private final ThreadPoolExecutor network = new ThreadPoolExecutor(3, 3, 30, TimeUnit.SECONDS,
            new LinkedBlockingQueue<>());
    private final Map<Favorite, Card> cards = new LinkedHashMap<>();
    private final List<Future<?>> homeJobs = new ArrayList<>();
    private final Runnable poll = this::refresh;
    private FavoritesStore store;
    private TransitSources sources;
    private NearbyLocation locator;
    private List<Favorite> favorites;
    private boolean foreground, home, dirty;
    private int refreshVersion, pending, queryVersion;
    private Future<?> queryJob;
    private Button refreshButton;
    private Runnable back;
    private Runnable stationPoll;
    private RoutePage routePage;
    private Runnable pendingLocation;
    private Favorite pendingReminder;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        network.allowCoreThreadTimeOut(true);
        store = new FavoritesStore(getSharedPreferences("busboard", MODE_PRIVATE));
        sources = new TransitSources(this);
        locator = new NearbyLocation(this);
        favorites = store.load();
        showHome();
        // setContentView creates the decor on devices that defer it until the first page.
        // The theme supplies system bar icon appearance before the window attaches.
        if (Build.VERSION.SDK_INT >= 30) getWindow().setDecorFitsSystemWindows(false);
        openFromIntent(getIntent());
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        openFromIntent(intent);
    }

    private void openFromIntent(Intent intent) {
        String key = intent.getStringExtra("favorite");
        if (key != null) {
            for (Favorite favorite : favorites) {
                if (favorite.key().equals(key)) {
                    showRoute(favorite.source, favorite.city, favorite.route, favorite.stop, this::showHome);
                    return;
                }
            }
        }
        String reminder = intent.getStringExtra("reminder");
        if (reminder != null) {
            try {
                Favorite target = Favorite.fromJson(new JSONObject(reminder));
                showRoute(target.source, target.city, target.route, target.stop, this::showHome);
            } catch (JSONException e) {
                android.util.Log.w("BusBoard", "Invalid reminder target", e);
            }
        }
    }

    @Override protected void onStart() {
        super.onStart();
        foreground = true;
        refresh();
        if (routePage != null) routePage.refresh();
        if (stationPoll != null) stationPoll.run();
    }

    @Override protected void onStop() {
        foreground = false;
        stopRefresh();
        locator.cancel();
        if (stationPoll != null) main.removeCallbacks(stationPoll);
        if (routePage != null) routePage.stopPolling();
        super.onStop();
    }

    @Override protected void onDestroy() {
        cancelQuery();
        network.shutdownNow();
        main.removeCallbacksAndMessages(null);
        super.onDestroy();
    }

    @SuppressWarnings("deprecation")
    @Override public void onBackPressed() {
        if (back == null) super.onBackPressed();
        else {
            hideKeyboard();
            back.run();
        }
    }

    private void showHome() {
        LinearLayout page = setPage(true, null);
        LinearLayout bar = horizontal();
        page.addView(bar, new LinearLayout.LayoutParams(MATCH, WRAP));
        ImageView mark = icon(R.drawable.ui_bus, SURFACE);
        mark.setPadding(dp(8), dp(8), dp(8), dp(8));
        mark.setBackground(shape(BLUE, 0, 13));
        bar.addView(mark, new LinearLayout.LayoutParams(dp(40), dp(40)));
        LinearLayout.LayoutParams name = new LinearLayout.LayoutParams(0, WRAP, 1);
        name.setMarginStart(dp(11));
        bar.addView(label("候车", 25, TEXT, true), name);
        Provider provider = store.source();
        String city = store.city(provider);
        Button cityPicker = button(city, false, () -> showCities(provider, this::showHome, this::showHome));
        setButtonIcon(cityPicker, R.drawable.ui_arrow_drop_down, true);
        bar.addView(cityPicker);

        LinearLayout search = horizontal();
        search.setPadding(dp(15), dp(12), dp(13), dp(12));
        search.setMinimumHeight(dp(56));
        search.setBackground(ripple(SURFACE, BORDER, 16));
        search.addView(icon(R.drawable.ui_search, BLUE), new LinearLayout.LayoutParams(dp(22), dp(22)));
        LinearLayout.LayoutParams hint = new LinearLayout.LayoutParams(0, WRAP, 1);
        hint.setMarginStart(dp(11));
        search.addView(label("搜索线路或公交站", 16, MUTED, false), hint);
        search.addView(icon(R.drawable.ui_chevron_right, MUTED), new LinearLayout.LayoutParams(dp(20), dp(20)));
        search.setFocusable(true);
        search.setOnClickListener(view -> showSearch(provider, city, "", false));
        add(page, search, 14);

        Button nearby = button("附近站点", false, () -> showNearby(provider, city));
        nearby.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        nearby.setPaddingRelative(dp(17), 0, dp(13), 0);
        setButtonIcon(nearby, R.drawable.ui_my_location, false);
        nearby.setCompoundDrawablePadding(dp(13));
        add(page, nearby, 8);

        LinearLayout section = horizontal();
        section.setMinimumHeight(dp(48));
        add(page, section, 12);
        section.addView(label("我的收藏", 21, TEXT, true), new LinearLayout.LayoutParams(0, WRAP, 1));
        addAction(section, button("添加小组件", false, this::showWidgetOptions), false);

        if (favorites.isEmpty()) {
            LinearLayout empty = horizontal();
            empty.setPadding(dp(17), dp(18), dp(17), dp(18));
            empty.setBackground(panel(SURFACE, BORDER));
            ImageView star = icon(R.drawable.ui_star, BLUE);
            star.setPadding(dp(10), dp(10), dp(10), dp(10));
            star.setBackground(shape(TINT, 0, 16));
            empty.addView(star, new LinearLayout.LayoutParams(dp(44), dp(44)));
            LinearLayout text = vertical();
            LinearLayout.LayoutParams message = new LinearLayout.LayoutParams(0, WRAP, 1);
            message.setMarginStart(dp(13));
            empty.addView(text, message);
            text.addView(label("还没有收藏", 17, TEXT, true));
            add(text, label("在线路详情选好上车站后，点「收藏」。", 14, MUTED, false), 4);
            add(page, empty, 5);
            return;
        }

        refreshButton = button("刷新", false, this::refresh);
        addAction(section, refreshButton, false);
        add(page, label("长按收藏可换站、取消收藏或设置小组件", 12, MUTED, false), 2);

        ScrollView scroll = new ScrollView(this);
        scroll.setClipToPadding(false);
        scroll.setPadding(0, 0, 0, dp(12));
        scroll.setVerticalScrollBarEnabled(false);
        page.addView(scroll, new LinearLayout.LayoutParams(MATCH, 0, 1));
        LinearLayout list = vertical();
        scroll.addView(list);
        for (Favorite favorite : favorites) {
            Card card = new Card(favorite);
            cards.put(favorite, card);
            add(list, card.view, 8);
            render(card, "查询于", false);
        }
        refresh();
    }

    private void refresh() {
        main.removeCallbacks(poll);
        if (!home || !foreground || favorites.isEmpty() || pending > 0) return;
        int version = ++refreshVersion;
        pending = favorites.size();
        refreshButton.setEnabled(false);
        refreshButton.setText("刷新中…");
        for (Favorite favorite : favorites) {
            Card card = cards.get(favorite);
            render(card, "查询于", false);
            homeJobs.add(network.submit(() -> {
                Arrival arrival = null;
                try {
                    arrival = sources.get(favorite.source).arrival(favorite.city, favorite.route, favorite.stop);
                } catch (IOException | JSONException e) {
                    android.util.Log.w("BusBoard", "Arrival query failed", e);
                }
                Arrival result = arrival;
                main.post(() -> finishRefresh(version, card, result));
            }));
        }
    }

    private void finishRefresh(int version, Card card, Arrival result) {
        if (version != refreshVersion) return;
        card.live = result != null;
        if (result != null) {
            card.favorite.snapshot = result;
            card.favorite.updatedAt = System.currentTimeMillis();
            dirty = true;
        }
        render(card, result == null ? "更新失败 · 查询于" : "查询于", result == null);
        if (--pending == 0) {
            homeJobs.clear();
            saveSnapshots();
            refreshButton.setText("刷新");
            refreshButton.setEnabled(true);
            main.postDelayed(poll, REFRESH_INTERVAL);
        }
    }

    private void stopRefresh() {
        ++refreshVersion;
        pending = 0;
        main.removeCallbacks(poll);
        for (Future<?> job : homeJobs) job.cancel(true);
        homeJobs.clear();
        network.purge();
        saveSnapshots();
    }

    private void saveSnapshots() {
        if (dirty) {
            store.save(favorites);
            ArrivalWidget.render(this);
            dirty = false;
        }
    }

    private void render(Card card, String status, boolean failed) {
        Favorite favorite = card.favorite;
        Arrival arrival = favorite.snapshot;
        if (arrival == null) {
            card.arrival.setText(failed ? "更新失败" : "正在查询…");
            card.arrival.setTextColor(MUTED);
            card.detail.setVisibility(View.GONE);
            card.next.setVisibility(View.GONE);
            card.time.setVisibility(View.GONE);
            return;
        }
        setPrediction(card.arrival, arrival, favorite.updatedAt, card.live, 23, 15);
        String[] lines = arrival.detail.split("\n", 2);
        card.detail.setText(lines[0]);
        card.detail.setVisibility(arrival.detail.isEmpty() ? View.GONE : View.VISIBLE);
        card.next.setVisibility(lines.length > 1 ? View.VISIBLE : View.GONE);
        if (lines.length > 1) card.next.setText(lines[1]);
        card.time.setVisibility(View.VISIBLE);
        Date updated = new Date(favorite.updatedAt);
        String time = DateFormat.getTimeFormat(this).format(updated);
        if (!DateUtils.isToday(favorite.updatedAt)) {
            time = DateFormat.getDateFormat(this).format(updated) + " " + time;
        }
        card.time.setText(favorite.city + " · " + status + " " + time);
    }

    private void showWidgetOptions() {
        String manualSteps = "返回手机桌面，长按空白处或双指捏合，打开「组件」或「小组件」，找到「候车」并添加。";
        AlertDialog.Builder options = new AlertDialog.Builder(this).setTitle("添加小组件")
                .setMessage(manualSteps)
                .setNegativeButton("关闭", null);
        AppWidgetManager manager = AppWidgetManager.getInstance(this);
        if (Build.VERSION.SDK_INT < 26 || !manager.isRequestPinAppWidgetSupported()) {
            options.show();
            return;
        }

        AlertDialog dialog = options.setPositiveButton("系统添加", null).show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
            if (!manager.requestPinAppWidget(new ComponentName(this, ArrivalWidget.class), null, null)) {
                dialog.setMessage("系统未能打开添加窗口，请手动添加。\n\n" + manualSteps);
            }
        });
    }

    private void showCities(Provider provider, Runnable returnTo, Runnable selected) {
        LinearLayout page = setPage(false, returnTo);
        title(page, "选择城市", null, null);
        LinearLayout row = horizontal();
        add(page, row, 12);
        EditText field = field(row, "搜索城市名", "");
        Choices choices = new Choices(page);
        List<String> cities = sources.cities(provider);
        Collections.sort(cities, Collator.getInstance(Locale.SIMPLIFIED_CHINESE));
        cities.remove(provider.defaultCity);
        cities.add(0, provider.defaultCity);
        Runnable filter = () -> {
            String term = TransitSource.searchKey(field.getText().toString());
            List<Choice> rows = new ArrayList<>();
            for (String city : cities) {
                if (!TransitSource.searchKey(city).contains(term)) continue;
                rows.add(new Choice(city, city.equals(store.city(provider)) ? "当前城市" : "", () -> {
                    hideKeyboard();
                    store.saveCity(provider, city);
                    selected.run();
                }));
            }
            choices.show("未找到这个城市", rows);
        };
        filter.run();
        field.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) { }
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) { filter.run(); }
            @Override public void afterTextChanged(Editable text) { }
        });
    }

    private void showSearch(Provider provider, String city, String previous, boolean stations) {
        LinearLayout page = setPage(false, this::showHome);
        title(page, "搜索", null, null);
        add(page, label(city, 15, MUTED, false), 4);
        LinearLayout tabs = horizontal();
        tabs.setPadding(dp(4), dp(3), dp(4), dp(3));
        tabs.setBackground(shape(QUIET, 0, 20));
        add(page, tabs, 13);
        LinearLayout row = horizontal();
        add(page, row, 12);
        EditText field = field(row, stations ? "公交站名，如 高新区" : "线路名或编号，如 1路", previous);
        addAction(tabs, searchTab("线路", !stations, () -> showSearch(provider, city, field.getText().toString(), false)), true);
        addAction(tabs, searchTab("站点", stations, () -> showSearch(provider, city, field.getText().toString(), true)), true);
        Choices choices = new Choices(page);
        Runnable search = () -> {
            String keyword = field.getText().toString().trim();
            if (keyword.isEmpty()) {
                cancelQuery();
                choices.show(stations ? "请输入公交站名" : "请输入线路名或编号", Collections.emptyList());
                return;
            }
            hideKeyboard();
            Runnable returnTo = choices.returnHere(page);
            query(choices, "正在搜索…", stations ? "没有找到站点" : "没有找到线路", () -> {
                List<Choice> rows = new ArrayList<>();
                if (stations) {
                    for (Match<Stop> match : sources.searchStops(provider, city, keyword)) {
                        rows.add(Choice.place(match.value.name, "",
                                () -> showStation(match.source, match.city, match.value, returnTo)));
                    }
                } else {
                    for (Match<Route> match : sources.searchRoutes(provider, city, keyword)) {
                        Route route = match.value;
                        rows.add(Choice.line(route.name, route.heading(), "",
                                () -> showRoute(match.source, match.city, route, null, returnTo)));
                    }
                }
                return rows;
            });
        };
        choices.retry = search;
        addAction(row, button("搜索", true, search), false);
        field.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        field.setOnEditorActionListener((view, id, event) -> {
            if (id == EditorInfo.IME_ACTION_SEARCH || (event != null && event.getKeyCode() == KeyEvent.KEYCODE_ENTER)) {
                if (event == null || event.getAction() == KeyEvent.ACTION_UP) search.run();
                return true;
            }
            return false;
        });
        if (!previous.isEmpty()) search.run();
        else {
            field.requestFocus();
            field.post(() -> {
                if (field.hasFocus()) getSystemService(InputMethodManager.class)
                        .showSoftInput(field, InputMethodManager.SHOW_IMPLICIT);
            });
        }
    }

    private void showNearby(Provider provider, String city) {
        LinearLayout page = setPage(false, this::showHome);
        title(page, "附近站点", "重新定位", () -> showNearby(provider, city));
        add(page, label(city, 15, MUTED, false), 5);
        Choices choices = new Choices(page);
        Runnable returnTo = choices.returnHere(page);
        Runnable locate = () -> {
            choices.show("正在定位…", Collections.emptyList());
            locator.locate(location -> {
                if (location == null) {
                    choices.show("定位失败。请打开系统定位，再试一次。", Collections.emptyList());
                    return;
                }
                query(choices, "正在查找附近站点…", "当前城市附近没有站点", () -> {
                    List<Choice> rows = new ArrayList<>();
                    for (Match<Stop> match : sources.nearby(provider, city, location.getLatitude(), location.getLongitude())) {
                        Stop stop = match.value;
                        String distance = stop.meters < 0 ? "" : stop.meters + " 米";
                        rows.add(Choice.place(stop.name, distance,
                                () -> showStation(match.source, match.city, stop, returnTo)));
                    }
                    return rows;
                });
            });
        };
        choices.retry = locate;
        if (NearbyLocation.allowed(this)) locate.run();
        else {
            choices.show("允许定位后可查找附近站点。", Collections.emptyList());
            pendingLocation = locate;
            requestPermissions(new String[]{Manifest.permission.ACCESS_COARSE_LOCATION,
                    Manifest.permission.ACCESS_FINE_LOCATION}, LOCATION_PERMISSION);
        }
    }

    private void showStation(Provider provider, String city, Stop stop, Runnable returnTo) {
        LinearLayout page = setPage(false, returnTo);
        Button refresh = title(page, stop.name, "刷新", () -> { });
        String context = city;
        if (stop.meters >= 0) context += " · 距你 " + stop.meters + " 米";
        add(page, label(context, 14, MUTED, false), 5);
        Choices choices = new Choices(page);
        Runnable restore = choices.returnHere(page);
        Runnable load = () -> query(choices, "正在查询途经线路…", "暂无途经线路", () -> {
            List<Choice> rows = new ArrayList<>();
            for (StopRoute line : sources.get(provider).stopRoutes(city, stop)) {
                rows.add(Choice.line(line.route.name, line.route.heading(), line.preview.isEmpty() ? "暂无到站预报" : line.preview,
                        () -> showRoute(provider, city, line.route, line.stop, () -> {
                            restore.run();
                            stationPoll = choices.retry;
                            stationPoll.run();
                        })));
            }
            // The provider changes the order as vehicles arrive. Keep directions together across refreshes.
            Collections.sort(rows, (a, b) -> {
                int byLength = Integer.compare(a.routeName.length(), b.routeName.length());
                if (byLength != 0) return byLength;
                int byLine = a.routeName.compareTo(b.routeName);
                return byLine != 0 ? byLine : a.title.compareTo(b.title);
            });
            return rows;
        }, true);
        choices.retry = load;
        stationPoll = load;
        refresh.setOnClickListener(view -> choices.retry());
        choices.retry();
    }

    private void showRoute(Provider provider, String city, Route route, Stop selected, Runnable returnTo) {
        showRoute(provider, city, route, selected, null, returnTo);
    }

    private void showRoute(Provider provider, String city, Route route, Stop selected, String previousStop, Runnable returnTo) {
        LinearLayout page = setPage(false, returnTo);
        routePage = new RoutePage(page, provider, city, route, selected, previousStop);
        routePage.load();
    }

    private Favorite findFavorite(Favorite target) {
        for (Favorite item : favorites) if (item.key().equals(target.key())) return item;
        return null;
    }

    private void changeFavorites() {
        store.save(favorites);
        ArrivalWidget.updated(this);
    }

    private void manage(Favorite favorite) {
        new AlertDialog.Builder(this).setTitle(favorite.route.name + " · " + favorite.stop.name)
                .setItems(new String[]{"更换上车站点", "设为小组件站点", "取消收藏"}, (dialog, which) -> {
                    if (which == 0) replaceStop(favorite);
                    else if (which == 1) pinFavorite(favorite);
                    else {
                        stopRefresh();
                        favorites.remove(favorite);
                        changeFavorites();
                        showHome();
                    }
                }).show();
    }

    private void replaceStop(Favorite favorite) {
        LinearLayout page = setPage(false, this::showHome);
        title(page, "更换上车站点", null, null);
        Choices choices = new Choices(page);
        choices.retry = () -> query(choices, "正在加载站点…", "该方向暂无站点", () -> {
            List<Choice> rows = new ArrayList<>();
            for (Stop stop : sources.get(favorite.source).stops(favorite.city, favorite.route)) {
                rows.add(new Choice(stop.name, "第 " + stop.order + " 站", () -> {
                    Favorite replacement = new Favorite(favorite.source, favorite.city, favorite.route, stop);
                    if (findFavorite(replacement) == null) {
                        favorites.set(favorites.indexOf(favorite), replacement);
                        changeFavorites();
                    }
                    showHome();
                }));
            }
            return rows;
        });
        choices.retry();
    }

    private void pinFavorite(Favorite favorite) {
        store.setWidgetFavorite(favorite);
        ArrivalWidget.updated(this);
        Toast.makeText(this, "已设为小组件站点", Toast.LENGTH_SHORT).show();
    }

    private void remind(Favorite target) {
        if (ArrivalReminder.isTracking(target.key())) {
            stopService(new Intent(this, ArrivalReminder.class));
            Toast.makeText(this, "已取消提醒", Toast.LENGTH_SHORT).show();
            if (routePage != null) routePage.updateActions();
            return;
        }
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            pendingReminder = target;
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, NOTIFICATION_PERMISSION);
            return;
        }
        startReminder(target);
    }

    private void startReminder(Favorite target) {
        NotificationManager notifications = getSystemService(NotificationManager.class);
        if (Build.VERSION.SDK_INT >= 24 && !notifications.areNotificationsEnabled()) {
            Toast.makeText(this, "请在系统设置中开启候车通知", Toast.LENGTH_LONG).show();
            return;
        }
        try {
            Intent intent = new Intent(this, ArrivalReminder.class)
                    .putExtra("target", target.toJson().toString());
            if (Build.VERSION.SDK_INT >= 26) startForegroundService(intent);
            else startService(intent);
            Toast.makeText(this, "已开启提醒 · 预计到站前约 2 分钟通知", Toast.LENGTH_SHORT).show();
            if (routePage != null) main.postDelayed(() -> {
                if (routePage != null) routePage.updateActions();
            }, 300);
        } catch (JSONException e) {
            android.util.Log.w("BusBoard", "Cannot start reminder", e);
        }
    }

    @Override public void onRequestPermissionsResult(int code, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(code, permissions, results);
        if (code == LOCATION_PERMISSION) {
            Runnable work = pendingLocation;
            pendingLocation = null;
            if (work != null && NearbyLocation.allowed(this)) work.run();
            else Toast.makeText(this, "未开启位置权限，可按站名查询", Toast.LENGTH_SHORT).show();
        } else if (code == NOTIFICATION_PERMISSION) {
            Favorite target = pendingReminder;
            pendingReminder = null;
            if (target != null && Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                    == android.content.pm.PackageManager.PERMISSION_GRANTED) startReminder(target);
            else Toast.makeText(this, "未开启通知权限", Toast.LENGTH_SHORT).show();
        }
    }

    private interface LoadChoices {
        List<Choice> load() throws IOException, JSONException;
    }

    private void query(Choices choices, String loading, String empty, LoadChoices action) {
        query(choices, loading, empty, action, false);
    }

    private void query(Choices choices, String loading, String empty, LoadChoices action, boolean keepRows) {
        cancelQuery();
        int version = queryVersion;
        if (stationPoll != null) main.removeCallbacks(stationPoll);
        if (!keepRows || choices.rows.isEmpty()) choices.show(loading, Collections.emptyList());
        queryJob = network.submit(() -> {
            try {
                List<Choice> result = action.load();
                main.post(() -> {
                    if (version != queryVersion) return;
                    choices.show(empty, result);
                    scheduleStationPoll();
                });
            } catch (IOException | JSONException e) {
                android.util.Log.w("BusBoard", "Selection query failed", e);
                main.post(() -> {
                    if (version != queryVersion) return;
                    if (keepRows && !choices.rows.isEmpty()) choices.markStale();
                    else choices.showError();
                    scheduleStationPoll();
                });
            }
        });
    }

    private void scheduleStationPoll() {
        if (foreground && stationPoll != null) {
            main.removeCallbacks(stationPoll);
            main.postDelayed(stationPoll, REFRESH_INTERVAL);
        }
    }

    private void cancelQuery() {
        ++queryVersion;
        if (queryJob != null) {
            queryJob.cancel(true);
            queryJob = null;
            network.purge();
        }
    }

    private void leavePage() {
        cancelQuery();
        stopRefresh();
        locator.cancel();
        pendingLocation = null;
        if (stationPoll != null) main.removeCallbacks(stationPoll);
        stationPoll = null;
        if (routePage != null) {
            routePage.close();
            routePage = null;
        }
        cards.clear();
    }

    private LinearLayout setPage(boolean isHome, Runnable backAction) {
        leavePage();
        home = isHome;
        back = backAction;
        LinearLayout root = vertical();
        root.setBackgroundColor(BACKGROUND);
        if (Build.VERSION.SDK_INT >= 30) {
            root.setOnApplyWindowInsetsListener((view, insets) -> {
                android.graphics.Insets bars = insets.getInsets(WindowInsets.Type.systemBars()
                        | WindowInsets.Type.displayCutout() | WindowInsets.Type.ime());
                view.setPadding(bars.left, bars.top, bars.right, bars.bottom);
                return WindowInsets.CONSUMED;
            });
        }
        LinearLayout page = vertical();
        page.setPadding(dp(16), dp(8), dp(16), 0);
        page.setFocusableInTouchMode(true);
        root.addView(page, new LinearLayout.LayoutParams(MATCH, MATCH));
        setContentView(root);
        page.requestFocus();
        return page;
    }

    private Button title(LinearLayout page, String text, String action, Runnable onAction) {
        LinearLayout bar = horizontal();
        bar.setMinimumHeight(dp(48));
        page.addView(bar);
        ImageView goBack = icon(R.drawable.ui_back, TEXT);
        goBack.setPadding(dp(11), dp(11), dp(11), dp(11));
        goBack.setBackground(ripple(QUIET, 0, 24));
        goBack.setContentDescription("返回");
        goBack.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_YES);
        goBack.setFocusable(true);
        goBack.setOnClickListener(view -> onBackPressed());
        LinearLayout.LayoutParams backParams = new LinearLayout.LayoutParams(dp(48), dp(48));
        backParams.setMarginEnd(dp(12));
        bar.addView(goBack, backParams);
        bar.addView(label(text, 25, TEXT, true), new LinearLayout.LayoutParams(0, WRAP, 1));
        if (action == null) return null;
        Button actionButton = button(action, false, onAction);
        bar.addView(actionButton);
        return actionButton;
    }

    private EditText field(LinearLayout row, String hint, String value) {
        EditText field = new EditText(this);
        field.setSingleLine();
        field.setTextSize(16);
        field.setTextColor(TEXT);
        field.setHintTextColor(MUTED);
        field.setHint(hint);
        field.setFilters(new InputFilter[]{new InputFilter.LengthFilter(60)});
        field.setPaddingRelative(dp(13), dp(9), dp(13), dp(9));
        field.setBackground(shape(SURFACE, BORDER, 20));
        Drawable searchIcon = getDrawable(R.drawable.ui_search).mutate();
        searchIcon.setTint(MUTED);
        field.setCompoundDrawablesRelativeWithIntrinsicBounds(searchIcon, null, null, null);
        field.setCompoundDrawablePadding(dp(8));
        field.setText(value);
        field.setMinHeight(dp(48));
        row.addView(field, new LinearLayout.LayoutParams(0, WRAP, 1));
        return field;
    }

    private void hideKeyboard() {
        View focused = getCurrentFocus();
        if (focused != null) getSystemService(InputMethodManager.class)
                .hideSoftInputFromWindow(focused.getWindowToken(), 0);
    }

    private final class Card {
        boolean live;
        final Favorite favorite;
        final LinearLayout view;
        final TextView arrival, detail, next, time;

        Card(Favorite favorite) {
            this.favorite = favorite;
            view = vertical();
            view.setPadding(dp(14), dp(10), dp(14), dp(10));
            view.setBackground(ripple(SURFACE, BORDER, 16));
            view.setFocusable(true);
            view.setOnClickListener(row -> showRoute(favorite.source, favorite.city, favorite.route,
                    favorite.stop, MainActivity.this::showHome));
            view.setOnLongClickListener(row -> { manage(favorite); return true; });
            LinearLayout headline = horizontal();
            headline.addView(badge(favorite.route.name));
            addAction(headline, label(favorite.stop.name, 16, TEXT, true), true);
            arrival = label("", 23, TEXT, true);
            arrival.setMaxWidth(dp(120));
            arrival.setGravity(Gravity.END);
            addAction(headline, arrival, false);
            view.addView(headline);
            LinearLayout info = horizontal();
            info.addView(label(favorite.route.heading(), 14, MUTED, false), new LinearLayout.LayoutParams(0, WRAP, 1));
            detail = label("", 13, MUTED, false);
            detail.setMaxWidth(dp(160));
            detail.setGravity(Gravity.END);
            addAction(info, detail, false);
            add(view, info, 4);
            next = label("", 13, MUTED, false);
            add(view, next, 3);
            time = label("", 12, MUTED, false);
            add(view, time, 4);
        }
    }

    private final class RoutePage {
        final Provider provider;
        final String city;
        final Route route;
        final String previousStop;
        final TextView station, eta, details, updated, stopCount;
        final Button save, reminder, positions, reverse, reload;
        final LinearLayout actions;
        final Choices choices;
        final Runnable poll = this::refresh;
        List<Stop> stops = Collections.emptyList();
        Stop selected;
        Arrival lastArrival;
        long lastUpdated;
        Future<?> stopsJob, arrivalJob, reverseJob;
        boolean live;
        int revision;

        RoutePage(LinearLayout page, Provider provider, String city, Route route, Stop selected, String previousStop) {
            this.provider = provider;
            this.city = city;
            this.route = route;
            this.selected = selected;
            this.previousStop = previousStop;
            reload = title(page, route.name, "刷新", this::refresh);
            String direction = route.from.isEmpty() ? route.heading() : route.from + " → " + route.to;
            LinearLayout directionRow = horizontal();
            directionRow.addView(label(direction, 15, MUTED, false), new LinearLayout.LayoutParams(0, WRAP, 1));
            reverse = button("换向", false, this::reverse);
            addAction(directionRow, reverse, false);
            add(page, directionRow, 4);

            LinearLayout summary = vertical();
            summary.setPadding(dp(14), dp(9), dp(14), dp(9));
            summary.setBackground(panel(SURFACE, BORDER));
            add(page, summary, 6);
            LinearLayout stationHeader = horizontal();
            station = label(selected == null ? "请在下方选择上车站" : selected.name, 17, TEXT, true);
            stationHeader.addView(station, new LinearLayout.LayoutParams(0, WRAP, 1));
            eta = label("", 18, MUTED, true);
            eta.setGravity(Gravity.END);
            eta.setMaxWidth(dp(148));
            addAction(stationHeader, eta, false);
            summary.addView(stationHeader);
            details = label("", 15, MUTED, false);
            details.setVisibility(View.GONE);
            add(summary, details, 4);
            updated = label(city, 12, MUTED, false);
            add(summary, updated, 3);

            actions = horizontal();
            add(page, actions, 6);
            save = button("收藏", false, this::toggleFavorite);
            reminder = button("到站提醒", true, () -> { if (selected != null) remind(target()); });
            positions = button("车辆位置", false, this::showVehicles);
            setButtonIcon(save, R.drawable.ui_star, false);
            addAction(actions, save, true);
            addAction(actions, reminder, true);
            addAction(actions, positions, true);
            LinearLayout stopsHeader = horizontal();
            stopCount = label("站序", 16, TEXT, true);
            stopsHeader.addView(stopCount, new LinearLayout.LayoutParams(0, WRAP, 1));
            addAction(stopsHeader, button("发车时刻表", false, () -> showTimetable(direction)), false);
            add(page, stopsHeader, 4);

            choices = new Choices(page, true);
            choices.retry = this::load;
            updateActions();
        }

        void load() {
            choices.show("正在加载站点…", Collections.emptyList());
            if (stopsJob != null) stopsJob.cancel(true);
            stopsJob = network.submit(() -> {
                try {
                    List<Stop> result = sources.get(provider).stops(city, route);
                    main.post(() -> {
                        if (routePage != this) return;
                        stops = result;
                        stopCount.setText(result.isEmpty() ? "站序" : "站序 · " + result.size() + " 站");
                        Stop match = selected;
                        if (match == null && previousStop != null) {
                            match = Stop.uniqueNamed(previousStop, stops);
                        } else if (selected != null) {
                            for (Stop candidate : stops) {
                                if (candidate.order == selected.order) {
                                    match = candidate;
                                    break;
                                }
                            }
                        }
                        if (match == null) {
                            station.setText(stops.isEmpty() ? "该方向暂无站点" : "请在下方选择上车站");
                            renderStops();
                        } else {
                            select(match);
                            choices.scrollToStop(stops.get(Math.max(0, stops.indexOf(match) - 2)).order);
                        }
                    });
                } catch (IOException | JSONException e) {
                    android.util.Log.w("BusBoard", "Route stops failed", e);
                    main.post(() -> {
                        if (routePage != this) return;
                        choices.showError();
                        if (selected == null) station.setText("站点加载失败");
                        else select(selected);
                    });
                }
            });
        }

        void reverse() {
            reverse.setEnabled(false);
            reverse.setText("查询中…");
            Runnable returnTo = back;
            reverseJob = network.submit(() -> {
                List<Route> matches = null;
                try {
                    matches = route.reverseCandidates(sources.get(provider).routes(city, route.name));
                } catch (IOException | JSONException e) {
                    android.util.Log.w("BusBoard", "Reverse direction query failed", e);
                }
                List<Route> result = matches;
                main.post(() -> {
                    if (routePage != this) return;
                    reverse.setEnabled(true);
                    reverse.setText("换向");
                    if (result == null || result.isEmpty()) {
                        String message = result == null ? "换向查询失败，请重试。" : "未找到该线路的反向线路。";
                        Toast.makeText(MainActivity.this, message, Toast.LENGTH_SHORT).show();
                        return;
                    }
                    String stopName = selected == null ? "" : selected.name;
                    if (result.size() == 1) {
                        showRoute(provider, city, result.get(0), null, stopName, returnTo);
                    } else {
                        String[] headings = new String[result.size()];
                        for (int i = 0; i < headings.length; i++) {
                            Route option = result.get(i);
                            headings[i] = option.from.isEmpty() ? option.heading() : option.from + " → " + option.to;
                        }
                        new AlertDialog.Builder(MainActivity.this).setTitle("选择反向线路")
                                .setItems(headings, (dialog, index) ->
                                        showRoute(provider, city, result.get(index), null, stopName, returnTo))
                                .setNegativeButton("取消", null).show();
                    }
                });
            });
        }

        void select(Stop stop) {
            stopPolling();
            selected = stop;
            Favorite cached = findFavorite(target());
            lastArrival = cached == null ? null : cached.snapshot;
            lastUpdated = cached == null ? 0 : cached.updatedAt;
            live = false;
            station.setText("上车站 · " + stop.name);
            renderArrival(lastArrival == null ? "正在查询…" : "查询于");
            updateActions();
            renderStops();
            refresh();
        }

        void refresh() {
            if (!foreground || selected == null || (arrivalJob != null && !arrivalJob.isDone())) return;
            if (live && Arrival.expired(lastUpdated, System.currentTimeMillis())) {
                live = false;
                renderArrival("查询于");
                updateActions();
                renderStops();
            }
            main.removeCallbacks(poll);
            int version = ++revision;
            Stop stop = selected;
            arrivalJob = network.submit(() -> {
                Arrival arrival = null;
                try {
                    arrival = sources.get(provider).arrival(city, route, stop);
                } catch (IOException | JSONException e) {
                    android.util.Log.w("BusBoard", "Route arrival failed", e);
                }
                Arrival result = arrival;
                main.post(() -> {
                    if (routePage != this || version != revision) return;
                    live = result != null;
                    long time = System.currentTimeMillis();
                    if (result != null) {
                        lastArrival = result;
                        lastUpdated = time;
                        Favorite saved = findFavorite(target());
                        if (saved != null) {
                            saved.snapshot = result;
                            saved.updatedAt = time;
                            store.save(favorites);
                            ArrivalWidget.render(MainActivity.this);
                        }
                    }
                    renderArrival(result == null ? (lastArrival == null ? "刷新失败" : "刷新失败 · 查询于") : "查询于");
                    updateActions();
                    if (!stops.isEmpty()) renderStops();
                    if (foreground) main.postDelayed(poll, REFRESH_INTERVAL);
                });
            });
        }

        void stopPolling() {
            ++revision;
            main.removeCallbacks(poll);
            if (arrivalJob != null) arrivalJob.cancel(true);
            arrivalJob = null;
        }

        void close() {
            stopPolling();
            if (stopsJob != null) stopsJob.cancel(true);
            if (reverseJob != null) reverseJob.cancel(true);
        }

        void renderArrival(String status) {
            if (lastArrival == null) setEta(eta, status, false, 30, 16);
            else setPrediction(eta, lastArrival, lastUpdated, live, 30, 17);
            String detail = lastArrival == null ? "" : lastArrival.detail;
            details.setText(detail);
            details.setVisibility(detail.isEmpty() ? View.GONE : View.VISIBLE);
            String stamp = "";
            if (lastUpdated > 0) {
                Date date = new Date(lastUpdated);
                stamp = " " + (DateUtils.isToday(lastUpdated) ? "" : DateFormat.getDateFormat(MainActivity.this).format(date) + " ")
                        + DateFormat.getTimeFormat(MainActivity.this).format(date);
            }
            updated.setText(lastArrival == null ? city : city + " · " + status + stamp);
        }

        void renderStops() {
            List<Choice> rows = new ArrayList<>();
            VehicleTimeline timeline = new VehicleTimeline(stops,
                    live && lastArrival != null ? lastArrival.vehicles : Collections.emptyList());
            for (int i = 0; i < stops.size(); i++) {
                Stop stop = stops.get(i);
                boolean active = selected != null && stop.order == selected.order;
                VehicleTimeline.Position position = timeline.at(stop.order);
                if (position.inbound > 0) {
                    rows.add(Choice.segment(stop.order, position.inbound, this::showVehicles));
                }
                String subtitle = active ? "在此上车" : "";
                if (position.inbound > 0) subtitle = TransitSource.combine(subtitle, "下一站");
                if (position.parked > 0) subtitle = TransitSource.combine(subtitle, position.parked + " 辆已到站");
                boolean hasVehicle = position.inbound > 0 || position.parked > 0;
                int color = hasVehicle ? GO : selected != null && stop.order < selected.order ? MUTED : BLUE;
                rows.add(Choice.stop(stop.name, subtitle, stop.order, active, color,
                        i == 0, i == stops.size() - 1, () -> {
                            select(stop);
                            choices.revealStop(stop.order);
                        }));
            }
            choices.show("该方向暂无站点", rows);
        }

        void updateActions() {
            boolean hasStop = selected != null;
            Favorite saved = hasStop ? findFavorite(target()) : null;
            actions.setVisibility(hasStop ? View.VISIBLE : View.GONE);
            reload.setEnabled(hasStop);
            positions.setEnabled(live && lastArrival != null);
            save.setText(saved == null ? "收藏" : "已收藏");
            save.setContentDescription(saved == null ? "收藏本站" : "已收藏，打开收藏设置");
            setButtonIcon(save, saved == null ? R.drawable.ui_star : R.drawable.ui_star_filled, false);
            reminder.setText(hasStop && ArrivalReminder.isTracking(target().key()) ? "取消提醒" : "到站提醒");
            int count = !live || lastArrival == null ? 0 : lastArrival.vehicles.size();
            positions.setText(count == 0 ? "车辆位置" : "车辆位置 " + count);
        }

        Favorite target() { return new Favorite(provider, city, route, selected); }

        void toggleFavorite() {
            if (selected == null) return;
            Favorite target = target();
            Favorite saved = findFavorite(target);
            if (saved == null) {
                target.snapshot = lastArrival;
                target.updatedAt = lastUpdated;
                favorites.add(0, target);
                changeFavorites();
                updateActions();
                Toast.makeText(MainActivity.this, "已收藏 " + selected.name, Toast.LENGTH_SHORT).show();
                return;
            }
            new AlertDialog.Builder(MainActivity.this).setTitle(saved.stop.name)
                    .setItems(new String[]{"设为小组件站点", "取消收藏"}, (dialog, item) -> {
                        if (item == 0) pinFavorite(saved);
                        else {
                            favorites.remove(saved);
                            changeFavorites();
                            updateActions();
                        }
                    }).show();
        }

        void showVehicles() {
            if (lastArrival == null) return;
            List<String> lines = new ArrayList<>();
            VehicleTimeline timeline = new VehicleTimeline(stops, lastArrival.vehicles);
            for (Vehicle vehicle : lastArrival.vehicles) {
                VehicleTimeline.Position position = timeline.at(vehicle.order);
                String name = position == null ? vehicle.stopName : position.stop.name;
                String place;
                if (name.isEmpty()) place = "位置未匹配到站点";
                else if (vehicle.arrived) place = "已到站 · " + name;
                else if (position != null && position.previous != null) place = position.previous.name + " → " + name;
                else place = "下一站 · " + name;
                if (!vehicle.id.isEmpty()) place = vehicle.id + " · " + place;
                lines.add(place);
            }
            String message = lines.isEmpty() ? "暂无车辆位置" : TextUtils.join("\n\n", lines);
            new AlertDialog.Builder(MainActivity.this).setTitle("车辆位置").setMessage(message)
                    .setPositiveButton("关闭", null).show();
        }

        void showTimetable(String direction) {
            ScrollView scroll = new ScrollView(MainActivity.this);
            scroll.setBackgroundColor(BACKGROUND);
            LinearLayout content = vertical();
            content.setPadding(dp(16), dp(12), dp(16), dp(16));
            scroll.addView(content);
            LinearLayout heading = timetableCard(TINT, 0);
            heading.addView(label(direction, 17, INK_BLUE, true));
            add(heading, label("始发站发车", 13, INK_BLUE, false), 4);
            content.addView(heading);
            LinearLayout results = vertical();
            add(content, results, 10);
            results.addView(label("正在查询…", 14, MUTED, false));
            AlertDialog dialog = new AlertDialog.Builder(MainActivity.this).setTitle(route.name + " · 发车时刻表")
                    .setView(scroll)
                    .setPositiveButton("关闭", null)
                    .setNeutralButton("重试", (view, which) -> showTimetable(direction))
                    .show();
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setVisibility(View.GONE);
            Future<?> work = network.submit(() -> {
                Timetable timetable = null;
                try {
                    timetable = sources.get(provider).timetable(city, route);
                } catch (IOException | JSONException e) {
                    android.util.Log.w("BusBoard", "Timetable query failed", e);
                }
                Timetable result = timetable;
                main.post(() -> {
                    if (routePage != this || !dialog.isShowing()) return;
                    results.removeAllViews();
                    if (result == null) results.addView(label("时刻表查询失败，请重试。", 14, WARN, true));
                    else renderTimetable(results, result);
                    if (result == null || result.kind == Timetable.Kind.UNAVAILABLE) {
                        dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setVisibility(View.VISIBLE);
                    }
                });
            });
            dialog.setOnDismissListener(view -> work.cancel(true));
        }

        void renderTimetable(LinearLayout content, Timetable timetable) {
            if (timetable.windows.size() == 1) {
                OperatingWindow hours = timetable.windows.get(0);
                LinearLayout times = horizontal();
                if (!hours.first.isEmpty()) addAction(times, timetableTime("首班", hours.first, TINT, INK_BLUE), true);
                if (!hours.last.isEmpty()) addAction(times, timetableTime("末班", hours.last, TINT, INK_BLUE), true);
                if (times.getChildCount() > 0) content.addView(times);
            } else if (!timetable.windows.isEmpty()) {
                LinearLayout windows = timetableCard(SURFACE, BORDER);
                windows.addView(label("运营时段", 14, INK_BLUE, true));
                for (OperatingWindow hours : timetable.windows) {
                    add(windows, label((hours.first.isEmpty() ? "—" : hours.first) + " 至 "
                            + (hours.last.isEmpty() ? "—" : hours.last), 16, TEXT, true), 5);
                }
                content.addView(windows);
            }
            if (!timetable.next.isEmpty()) {
                add(content, timetableTime("下一班预计发车", timetable.next, GO_TINT, GO), 8);
            }
            String notice;
            switch (timetable.kind) {
                case PLANNED: notice = "计划发车时间，可能临时调整。"; break;
                case PREDICTED: notice = "以下为预计发车时间，仅供参考。"; break;
                case HISTORICAL: notice = "以下为历史发车时间，仅供参考。"; break;
                case INTERVAL: notice = "此方向按间隔运营，暂无逐班时刻。"; break;
                case UNAVAILABLE: notice = "逐班时刻查询失败，请重试。"; break;
                default: notice = "此方向暂无逐班发车时刻。";
            }
            boolean warning = timetable.kind == Timetable.Kind.HISTORICAL || timetable.kind == Timetable.Kind.UNAVAILABLE;
            LinearLayout noteCard = timetableCard(warning ? WARN_TINT : QUIET, 0);
            noteCard.addView(label(notice, 14, warning ? WARN : MUTED, false));
            add(content, noteCard, 8);
            TextView sample = label("", 15, TEXT, true);
            int cellWidth = (int) Math.ceil(sample.getPaint().measureText("00:00")) + dp(18);
            int columns = Math.max(1, Math.min(5, (content.getWidth() - dp(28)) / cellWidth));
            for (DepartureGroup group : timetable.groups) {
                LinearLayout groupCard = timetableCard(SURFACE, BORDER);
                if (!group.title.isEmpty()) groupCard.addView(label(group.title, 15, INK_BLUE, true));
                if (group.headwayMinutes > 0) {
                    add(groupCard, label("约 " + group.headwayMinutes + " 分钟一班", 14, MUTED, false), 4);
                }
                LinearLayout times = null;
                for (Departure trip : group.departures) {
                    String note = trip.note;
                    if (trip.cancelled && !note.contains("停发") && !note.contains("取消")) {
                        note = TransitSource.combine("停发", note);
                    }
                    TextView time = label(trip.time, 15, TEXT, true);
                    time.setFontFeatureSettings("tnum");
                    time.setGravity(Gravity.CENTER);
                    time.setPadding(0, dp(6), 0, dp(6));
                    if (note.isEmpty()) {
                        if (times == null || times.getChildCount() == columns) {
                            times = horizontal();
                            times.setWeightSum(columns);
                            add(groupCard, times, 4);
                        }
                        addAction(times, time, true);
                        continue;
                    }
                    times = null;
                    LinearLayout row = horizontal();
                    if (trip.cancelled) {
                        time.setPaintFlags(time.getPaintFlags() | Paint.STRIKE_THRU_TEXT_FLAG);
                        time.setTextColor(WARN);
                        time.setBackground(shape(WARN_TINT, 0, 10));
                    }
                    row.addView(time, new LinearLayout.LayoutParams(cellWidth, WRAP));
                    addAction(row, label(note, 14, trip.cancelled ? WARN : MUTED, false), true);
                    add(groupCard, row, 4);
                }
                add(content, groupCard, 8);
            }
        }

        LinearLayout timetableCard(int color, int border) {
            LinearLayout card = vertical();
            card.setPadding(dp(14), dp(10), dp(14), dp(10));
            card.setBackground(panel(color, border));
            return card;
        }

        LinearLayout timetableTime(String name, String time, int background, int color) {
            LinearLayout card = timetableCard(background, 0);
            card.addView(label(name, 13, color, true));
            TextView value = label(time, 25, color, true);
            value.setFontFeatureSettings("tnum");
            add(card, value, 2);
            return card;
        }
    }

    private static final class Choice {
        final String title, subtitle;
        final Runnable select;
        String routeName = "", eta = "";
        int order, lineColor;
        boolean active, first, last, place, segment;

        Choice(String title, String subtitle, Runnable select) {
            this.title = title;
            this.subtitle = subtitle;
            this.select = select;
        }

        static Choice place(String title, String subtitle, Runnable select) {
            Choice item = new Choice(title, subtitle, select);
            item.place = true;
            return item;
        }

        static Choice line(String routeName, String heading, String eta, Runnable select) {
            Choice item = new Choice(heading, "", select);
            item.routeName = routeName;
            item.eta = eta;
            return item;
        }

        static Choice segment(int nextOrder, int vehicleCount, Runnable select) {
            Choice item = new Choice(vehicleCount + " 辆在途", "", select);
            item.order = nextOrder;
            item.lineColor = GO;
            item.segment = true;
            return item;
        }

        static Choice stop(String title, String subtitle, int order, boolean active, int color,
                           boolean first, boolean last, Runnable select) {
            Choice item = new Choice(title, subtitle, select);
            item.order = order;
            item.active = active;
            item.lineColor = color;
            item.first = first;
            item.last = last;
            return item;
        }
    }

    private final class Choices extends BaseAdapter {
        final ListView list = new ListView(MainActivity.this);
        final TextView status = label("", 16, MUTED, false);
        final Button retryButton = button("重试", false, () -> retry());
        final boolean timeline;
        List<Choice> rows = Collections.emptyList();
        Runnable retry;
        boolean stale;
        int firstRow, rowOffset;

        Choices(LinearLayout page) {
            this(page, false);
        }

        Choices(LinearLayout page, boolean timeline) {
            this.timeline = timeline;
            add(page, status, 16);
            add(page, retryButton, 4);
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(MATCH, 0, 1);
            params.topMargin = dp(timeline ? 5 : 12);
            page.addView(list, params);
            list.setAdapter(this);
            list.setDivider(new android.graphics.drawable.ColorDrawable(BACKGROUND));
            list.setDividerHeight(dp(timeline ? 0 : 2));
            list.setPadding(0, 0, 0, dp(10));
            list.setClipToPadding(false);
            list.setOnItemClickListener((parent, view, index, id) -> {
                firstRow = list.getFirstVisiblePosition();
                rowOffset = list.getChildAt(0).getTop();
                rows.get(index).select.run();
            });
            show("", Collections.emptyList());
        }

        Runnable returnHere(LinearLayout page) {
            View root = (View) page.getParent();
            Runnable parent = back;
            return () -> {
                leavePage();
                back = parent;
                setContentView(root);
                page.requestFocus();
                list.setSelectionFromTop(firstRow, rowOffset);
            };
        }

        void markStale() {
            stale = true;
            status.setText("刷新失败，以下为旧预报");
            status.setTextColor(WARN);
            status.setVisibility(View.VISIBLE);
            notifyDataSetChanged();
        }

        void show(String emptyText, List<Choice> result) {
            stale = false;
            status.setTextColor(MUTED);
            boolean retainScroll = !rows.isEmpty() && !result.isEmpty();
            int anchor = 0, offset = 0;
            View firstVisible = list.getChildAt(0);
            if (timeline && retainScroll && firstVisible != null) {
                int index = list.getFirstVisiblePosition();
                if (index < rows.size()) anchor = (int) getItemId(index);
                offset = firstVisible.getTop();
            }
            rows = result;
            status.setText(emptyText);
            status.setVisibility(rows.isEmpty() && !emptyText.isEmpty() ? View.VISIBLE : View.GONE);
            list.setVisibility(rows.isEmpty() ? View.GONE : View.VISIBLE);
            retryButton.setVisibility(View.GONE);
            notifyDataSetChanged();
            if (!retainScroll) list.setSelection(0);
            else if (anchor != 0) restoreTimelineAnchor(anchor, offset);
        }

        void scrollToStop(int order) { restoreTimelineAnchor(order, 0); }

        void revealStop(int order) {
            list.post(() -> {
                for (int i = 0; i < rows.size(); i++) {
                    if (getItemId(i) == order) {
                        list.smoothScrollToPosition(i);
                        break;
                    }
                }
            });
        }

        private void restoreTimelineAnchor(int anchor, int offset) {
            int target = 0;
            for (int i = 0; i < rows.size(); i++) {
                long id = getItemId(i);
                if (id == anchor) { target = i; break; }
                if (id == -anchor) target = i;
            }
            list.setSelectionFromTop(target, offset);
        }

        void showError() {
            show("查询失败，请检查网络后重试", Collections.emptyList());
            if (retry != null) retryButton.setVisibility(View.VISIBLE);
        }

        private void retry() {
            if (retry != null) retry.run();
        }

        @Override public int getCount() { return rows.size(); }
        @Override public Choice getItem(int index) { return rows.get(index); }
        @Override public boolean hasStableIds() { return timeline; }

        @Override public long getItemId(int index) {
            if (!timeline) return index;
            Choice choice = getItem(index);
            return choice.segment ? -choice.order : choice.order;
        }

        @Override public View getView(int index, View recycled, ViewGroup parent) {
            ChoiceRow row = recycled == null ? new ChoiceRow() : (ChoiceRow) recycled.getTag();
            Choice item = getItem(index);
            boolean newGroup = index > 0 && !item.eta.isEmpty() && !item.routeName.equals(getItem(index - 1).routeName);
            row.bind(item, stale, newGroup);
            return row.view;
        }
    }

    private final class ChoiceRow {
        final LinearLayout view;
        final TextView route, order, heading, subtitle, eta, etaDetail;
        final LinearLayout arrivalColumn;
        final ImageView place, arrow;
        final StopMarker marker;

        ChoiceRow() {
            view = horizontal();
            view.setMinimumHeight(dp(60));
            route = badge("");
            view.addView(route);
            order = label("", 13, MUTED, true);
            order.setGravity(Gravity.CENTER);
            view.addView(order, new LinearLayout.LayoutParams(dp(25), WRAP));
            marker = new StopMarker();
            view.addView(marker, new LinearLayout.LayoutParams(dp(24), MATCH));
            place = icon(R.drawable.ui_place, BLUE);
            view.addView(place, new LinearLayout.LayoutParams(dp(19), dp(19)));

            LinearLayout body = vertical();
            body.setPaddingRelative(dp(8), dp(8), dp(8), dp(8));
            view.addView(body, new LinearLayout.LayoutParams(0, WRAP, 1));
            heading = label("", 16, TEXT, true);
            body.addView(heading);
            subtitle = label("", 13, MUTED, false);
            add(body, subtitle, 3);
            arrivalColumn = vertical();
            arrivalColumn.setGravity(Gravity.END);
            view.addView(arrivalColumn);
            eta = label("", 15, TEXT, true);
            eta.setMaxWidth(dp(104));
            eta.setGravity(Gravity.END);
            arrivalColumn.addView(eta);
            etaDetail = label("", 12, MUTED, false);
            etaDetail.setMaxWidth(dp(104));
            etaDetail.setGravity(Gravity.END);
            arrivalColumn.addView(etaDetail);
            arrow = icon(R.drawable.ui_chevron_right, MUTED);
            view.addView(arrow, new LinearLayout.LayoutParams(dp(17), dp(17)));
            view.setTag(this);
        }

        void bind(Choice choice, boolean stale, boolean newGroup) {
            boolean timeline = choice.order > 0;
            int gap = newGroup ? dp(8) : 0;
            view.setMinimumHeight(dp(choice.segment ? 36 : timeline ? 50 : 56) + gap);
            view.setPaddingRelative(dp(timeline ? 0 : 12), gap, dp(12), 0);
            int background = timeline ? BACKGROUND : SURFACE;
            if (choice.active) background = TINT;
            if (choice.lineColor == GO && !choice.segment) background = GO_TINT;
            Drawable fill = ripple(background, 0, timeline ? 10 : 12);
            view.setBackground(newGroup ? new android.graphics.drawable.InsetDrawable(fill, 0, gap, 0, 0) : fill);
            route.setText(choice.routeName);
            route.setVisibility(choice.routeName.isEmpty() ? View.GONE : View.VISIBLE);
            order.setVisibility(timeline ? View.VISIBLE : View.GONE);
            marker.setVisibility(timeline ? View.VISIBLE : View.GONE);
            if (timeline) {
                order.setText(choice.segment ? "" : String.format(Locale.ROOT, "%02d", choice.order));
                order.setTextColor(choice.lineColor == GO ? GO : choice.active ? BLUE : MUTED);
                marker.choice = choice;
                marker.invalidate();
            }
            place.setVisibility(choice.place ? View.VISIBLE : View.GONE);
            heading.setText(choice.title);
            heading.setTextSize(choice.segment ? 13 : 16);
            heading.setTextColor(choice.lineColor == GO ? GO : choice.active ? INK_BLUE : TEXT);
            subtitle.setText(choice.subtitle);
            subtitle.setTextColor(choice.active ? INK_BLUE : choice.lineColor == GO ? GO : MUTED);
            subtitle.setVisibility(choice.subtitle.isEmpty() ? View.GONE : View.VISIBLE);
            arrivalColumn.setVisibility(choice.eta.isEmpty() ? View.GONE : View.VISIBLE);
            if (!choice.eta.isEmpty()) {
                String[] lines = choice.eta.split("\n", 2);
                setEta(eta, lines[0], !stale, 19, 14);
                etaDetail.setVisibility(lines.length > 1 ? View.VISIBLE : View.GONE);
                if (lines.length > 1) etaDetail.setText(lines[1]);
            }
            arrow.setVisibility(timeline ? View.GONE : View.VISIBLE);
        }
    }

    // Trackr's stop diagram convention: a continuous line, with a ring at the boarding stop.
    private final class StopMarker extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Drawable bus = getDrawable(R.drawable.ui_bus).mutate();
        Choice choice;

        StopMarker() {
            super(MainActivity.this);
            setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            bus.setTint(SURFACE);
        }

        @Override protected void onDraw(Canvas canvas) {
            if (choice == null) return;
            float x = getWidth() / 2f;
            float y = getHeight() / 2f;
            paint.setColor(choice.lineColor == MUTED ? 0xffa8b1bf : BLUE);
            paint.setStrokeWidth(dp(2));
            canvas.drawLine(x, choice.first ? y : 0, x, choice.last ? y : getHeight(), paint);
            if (choice.segment) {
                paint.setColor(GO);
                canvas.drawCircle(x, y, dp(11), paint);
                int radius = dp(8);
                bus.setBounds((int) x - radius, (int) y - radius, (int) x + radius, (int) y + radius);
                bus.draw(canvas);
                return;
            }
            paint.setColor(choice.active ? 0xffa6beef : BACKGROUND);
            canvas.drawCircle(x, y, dp(choice.active ? 10 : 6), paint);
            paint.setColor(choice.lineColor);
            canvas.drawCircle(x, y, dp(choice.active ? 6 : 4), paint);
        }
    }

    private LinearLayout vertical() {
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        return layout;
    }

    private LinearLayout horizontal() {
        LinearLayout layout = new LinearLayout(this);
        layout.setGravity(Gravity.CENTER_VERTICAL);
        return layout;
    }

    private void add(LinearLayout parent, View child, int topMargin) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(MATCH, WRAP);
        params.topMargin = dp(topMargin);
        parent.addView(child, params);
    }

    private void addAction(LinearLayout row, View button, boolean equalWidth) {
        LinearLayout.LayoutParams params = equalWidth
                ? new LinearLayout.LayoutParams(0, WRAP, 1) : new LinearLayout.LayoutParams(WRAP, WRAP);
        if (row.getChildCount() > 0) params.setMarginStart(dp(7));
        row.addView(button, params);
    }

    private TextView label(String text, int size, int color, boolean bold) {
        TextView label = new TextView(this);
        label.setText(text);
        label.setTextSize(size);
        label.setTextColor(color);
        if (bold) label.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        return label;
    }

    private Button button(String text, boolean primary, Runnable action) {
        Button button = new Button(this);
        button.setAllCaps(false);
        button.setText(text);
        button.setTextSize(14);
        button.setMinWidth(dp(48));
        button.setMinimumWidth(dp(48));
        button.setMinHeight(dp(48));
        button.setPaddingRelative(dp(10), 0, dp(10), 0);
        button.setTextColor(new ColorStateList(new int[][]{{-android.R.attr.state_enabled}, {}},
                new int[]{MUTED, primary ? SURFACE : INK_BLUE}));
        StateListDrawable background = new StateListDrawable();
        background.addState(new int[]{-android.R.attr.state_enabled}, shape(QUIET, 0, 12));
        background.addState(new int[]{}, primary ? new RippleDrawable(ColorStateList.valueOf(0x38ffffff),
                shape(BLUE, 0, 12), null) : ripple(SURFACE, BORDER, 12));
        button.setBackground(background);
        button.setStateListAnimator(null);
        button.setOnClickListener(view -> action.run());
        return button;
    }

    private GradientDrawable panel(int color, int border) {
        return shape(color, border, 16);
    }

    private GradientDrawable shape(int color, int border, int radius) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(color);
        shape.setCornerRadius(dp(radius));
        if (border != 0) shape.setStroke(dp(1), border);
        return shape;
    }

    private RippleDrawable ripple(int color, int border, int radius) {
        return new RippleDrawable(ColorStateList.valueOf(0x241f5fd6), shape(color, border, radius), null);
    }

    private TextView badge(String text) {
        TextView view = label(text, 14, INK_BLUE, true);
        view.setSingleLine();
        view.setMaxWidth(dp(108));
        view.setEllipsize(TextUtils.TruncateAt.END);
        view.setGravity(Gravity.CENTER);
        view.setPaddingRelative(dp(9), dp(5), dp(9), dp(5));
        view.setBackground(shape(TINT, 0, 10));
        return view;
    }

    private ImageView icon(int resource, int color) {
        ImageView view = new ImageView(this);
        view.setImageResource(resource);
        view.setImageTintList(ColorStateList.valueOf(color));
        view.setScaleType(ImageView.ScaleType.FIT_CENTER);
        view.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        return view;
    }

    private void setButtonIcon(Button button, int resource, boolean trailing) {
        Drawable drawable = getDrawable(resource).mutate();
        drawable.setTintList(button.getTextColors());
        drawable.setBounds(0, 0, dp(18), dp(18));
        button.setCompoundDrawablePadding(dp(4));
        button.setCompoundDrawablesRelative(trailing ? null : drawable, null, trailing ? drawable : null, null);
    }

    private Button searchTab(String title, boolean active, Runnable select) {
        Button tab = button(title, false, select);
        tab.setSelected(active);
        tab.setTextColor(active ? INK_BLUE : MUTED);
        if (active) tab.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        tab.setBackground(ripple(active ? SURFACE : QUIET, 0, 16));
        return tab;
    }

    private void setEta(TextView view, String text, boolean fresh, int numberSize, int otherSize) {
        Matcher match = ETA_VALUE.matcher(text.trim());
        boolean numeric = match.matches();
        if (numeric) {
            String number = match.group(1), unit = match.group(2);
            SpannableString formatted = new SpannableString(number + " " + unit);
            formatted.setSpan(new RelativeSizeSpan(0.62f), number.length(), formatted.length(), 0);
            view.setTextSize(numberSize);
            view.setText(formatted);
        } else {
            view.setTextSize(otherSize);
            view.setText(text);
        }
        int color = MUTED;
        if (fresh) {
            color = TEXT;
            if (text.contains("即将到站") || text.contains("已到站") || text.contains("小于1分钟")
                    || numeric && Integer.parseInt(match.group(1)) <= ("站".equals(match.group(2)) ? 1 : 3)) color = GO;
            else if (text.contains("停运") || text.contains("末班") || text.contains("运营时间")) color = WARN;
            else if (text.contains("等待") || text.contains("暂无") || text.contains("未开通")) color = MUTED;
        }
        view.setTextColor(color);
    }

    private void setPrediction(TextView view, Arrival arrival, long time, boolean live, int numberSize, int otherSize) {
        if (live && !Arrival.expired(time, System.currentTimeMillis())) {
            setEta(view, arrival.headline, true, numberSize, otherSize);
        } else {
            view.setTextSize(Math.min(otherSize, 18));
            view.setText("旧预报 · " + arrival.headline);
            view.setTextColor(WARN);
        }
    }

    private int dp(float value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
