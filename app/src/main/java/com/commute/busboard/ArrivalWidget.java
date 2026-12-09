package com.commute.busboard;

import android.app.PendingIntent;
import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.text.format.DateFormat;
import android.text.format.DateUtils;
import android.widget.RemoteViews;

import com.commute.busboard.FavoritesStore.Favorite;
import com.commute.busboard.TransitSource.Arrival;

import org.json.JSONException;

import java.io.IOException;
import java.util.Date;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

public final class ArrivalWidget extends AppWidgetProvider {
    private static final String REFRESH = "com.commute.busboard.REFRESH_WIDGET";
    private static final int JOB_ID = 6204;

    @Override public void onUpdate(Context context, AppWidgetManager manager, int[] ids) { updated(context); }

    @Override public void onReceive(Context context, Intent intent) {
        if (REFRESH.equals(intent.getAction())) updated(context);
        else super.onReceive(context, intent);
    }

    @Override public void onDisabled(Context context) {
        context.getSystemService(JobScheduler.class).cancel(JOB_ID);
    }

    static void updated(Context context) {
        if (!render(context)) return;
        JobInfo job = new JobInfo.Builder(JOB_ID, new ComponentName(context, RefreshJob.class))
                .setOverrideDeadline(1500L).build();
        context.getSystemService(JobScheduler.class).schedule(job);
    }

    static boolean render(Context context) {
        AppWidgetManager manager = AppWidgetManager.getInstance(context);
        int[] ids = manager.getAppWidgetIds(new ComponentName(context, ArrivalWidget.class));
        if (ids.length == 0) return false;
        Favorite target = favorite(context);
        RemoteViews views = new RemoteViews(context.getPackageName(), R.layout.arrival_widget);
        Intent open = new Intent(context, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        if (target == null) {
            views.setTextViewText(R.id.widget_route, "候车");
            views.setTextViewText(R.id.widget_eta, "添加收藏即可看车");
            views.setTextViewText(R.id.widget_status, "");
        } else {
            open.putExtra("favorite", target.key());
            SharedPreferences cache = context.getSharedPreferences("widget_cache", Context.MODE_PRIVATE);
            boolean matches = target.key().equals(cache.getString("key", ""));
            long cachedTime = matches ? cache.getLong("time", 0) : 0;
            long time = Math.max(target.updatedAt, cachedTime);
            String eta = cachedTime > target.updatedAt ? cache.getString("eta", "")
                    : target.snapshot == null ? "等待查询" : target.snapshot.headline;
            boolean failed = matches && cache.getLong("failed", 0) > time;
            boolean old = time > 0 && (failed || Arrival.expired(time, System.currentTimeMillis()));
            views.setTextViewText(R.id.widget_route, target.route.name + " · " + target.stop.name);
            String headline = time <= 0 ? eta : (old ? "旧预报 · " : "上次 · ") + eta;
            views.setTextViewText(R.id.widget_eta, headline);
            views.setTextColor(R.id.widget_eta, old ? 0xff8f5106 : 0xff0a2a6b);
            String stamp = "";
            if (time > 0) {
                Date date = new Date(time);
                stamp = "上次查询 " + (DateUtils.isToday(time) ? "" : DateFormat.getDateFormat(context).format(date) + " ")
                        + DateFormat.getTimeFormat(context).format(date);
            }
            if (failed) stamp = stamp.isEmpty() ? "更新失败" : "更新失败 · " + stamp;
            views.setTextViewText(R.id.widget_status, stamp);
        }
        views.setOnClickPendingIntent(R.id.widget_body, PendingIntent.getActivity(context, 15, open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE));
        Intent refresh = new Intent(context, ArrivalWidget.class).setAction(REFRESH);
        views.setOnClickPendingIntent(R.id.widget_refresh, PendingIntent.getBroadcast(context, 16, refresh,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE));
        manager.updateAppWidget(ids, views);
        return target != null;
    }

    private static Favorite favorite(Context context) {
        return new FavoritesStore(context.getSharedPreferences("busboard", Context.MODE_PRIVATE)).widgetFavorite();
    }

    public static final class RefreshJob extends JobService {
        private final Handler main = new Handler(Looper.getMainLooper());
        private final ExecutorService network = Executors.newCachedThreadPool();
        private JobParameters running;
        private Future<?> work;

        @Override public boolean onStartJob(JobParameters params) {
            Favorite target = favorite(this);
            if (target == null) return false;
            running = params;
            work = network.submit(() -> {
                Arrival arrival = null;
                try {
                    arrival = new TransitSources(this).get(target.source).arrival(target.city, target.route, target.stop);
                } catch (IOException | JSONException e) {
                    android.util.Log.w("BusBoard", "Widget refresh failed", e);
                }
                Arrival result = arrival;
                main.post(() -> complete(params, target, result));
            });
            return true;
        }

        private void complete(JobParameters params, Favorite target, Arrival result) {
            if (running != params) return;
            running = null;
            Favorite current = favorite(this);
            if (current != null && current.key().equals(target.key())) {
                SharedPreferences cache = getSharedPreferences("widget_cache", MODE_PRIVATE);
                SharedPreferences.Editor values = cache.edit();
                if (!target.key().equals(cache.getString("key", ""))) values.clear();
                values.putString("key", target.key());
                long now = System.currentTimeMillis();
                if (result != null) values.putString("eta", result.headline).putLong("time", now).remove("failed");
                else values.putLong("failed", now);
                values.apply();
            }
            render(this);
            jobFinished(params, false);
        }

        @Override public boolean onStopJob(JobParameters params) {
            running = null;
            if (work != null) work.cancel(true);
            return false;
        }

        @Override public void onDestroy() {
            network.shutdownNow();
            main.removeCallbacksAndMessages(null);
            super.onDestroy();
        }
    }
}
