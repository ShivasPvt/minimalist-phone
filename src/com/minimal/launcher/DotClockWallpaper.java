package com.minimal.launcher;

import android.app.AlarmManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Bitmap;
import android.graphics.BlurMaskFilter;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.os.BatteryManager;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.service.wallpaper.WallpaperService;
import android.text.format.DateFormat;
import android.view.SurfaceHolder;

import java.util.Calendar;
import java.util.Locale;

/**
 * "Stacked" dot-matrix lock screen: huge hours over minutes on an LED grid, date and
 * status in a thin monospace, one red accent dot, and a soft reveal when the screen wakes.
 * Redraws once a minute while visible. Uses no permissions.
 */
public class DotClockWallpaper extends WallpaperService {

    @Override
    public Engine onCreateEngine() {
        return new DotEngine();
    }

    // 5x7 digits (original design). '#' = lit dot.
    private static final String[][] DIGITS = {
            {".###.", "#...#", "#...#", "#...#", "#...#", "#...#", ".###."}, // 0
            {"..#..", ".##..", "..#..", "..#..", "..#..", "..#..", ".###."}, // 1
            {".###.", "#...#", "....#", "...#.", "..#..", ".#...", "#####"}, // 2
            {"#####", "...#.", "..#..", "...#.", "....#", "#...#", ".###."}, // 3
            {"...#.", "..##.", ".#.#.", "#..#.", "#####", "...#.", "...#."}, // 4
            {"#####", "#....", "####.", "....#", "....#", "#...#", ".###."}, // 5
            {"..##.", ".#...", "#....", "####.", "#...#", "#...#", ".###."}, // 6
            {"#####", "....#", "...#.", "..#..", ".#...", ".#...", ".#..."}, // 7
            {".###.", "#...#", "#...#", ".###.", "#...#", "#...#", ".###."}, // 8
            {".###.", "#...#", "#...#", ".####", "....#", "...#.", ".##.."}, // 9
    };

    private static final String[] DAYS = {"SUN", "MON", "TUE", "WED", "THU", "FRI", "SAT"};
    private static final String[] MONTHS = {"JAN", "FEB", "MAR", "APR", "MAY", "JUN",
            "JUL", "AUG", "SEP", "OCT", "NOV", "DEC"};

    private static final int WHITE = 0xFFF2F2F2;
    private static final int RED = 0xFFFF3B30;
    private static final long REVEAL_MS = 650;

    private final class DotEngine extends Engine {
        private final Handler handler = new Handler(Looper.getMainLooper());
        private final Paint dot = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint glow = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint vignette = new Paint();
        private final Paint bitmapPaint = new Paint(Paint.FILTER_BITMAP_FLAG);
        private final Path clip = new Path();

        private int width, height;
        private boolean visible, registered, charging;
        private int battery = -1;
        private Bitmap frame;
        private float revealX, revealY;
        private long revealStart = -1;

        private final Runnable tick = new Runnable() {
            @Override public void run() {
                rebuild();
                present();
                scheduleNextMinute();
            }
        };

        private final Runnable animate = new Runnable() {
            @Override public void run() {
                present();
                if (revealStart >= 0) handler.postDelayed(this, 16);
            }
        };

        private final BroadcastReceiver receiver = new BroadcastReceiver() {
            @Override public void onReceive(Context c, Intent i) {
                if (Intent.ACTION_BATTERY_CHANGED.equals(i.getAction())) {
                    int oldBattery = battery;
                    boolean oldCharging = charging;
                    readBattery(i);
                    if (oldBattery == battery && oldCharging == charging) return;
                }
                rebuild();
                present();
            }
        };

        @Override
        public void onCreate(SurfaceHolder holder) {
            super.onCreate(holder);
            text.setTypeface(Typeface.create("monospace", Typeface.NORMAL));
            text.setLetterSpacing(0.14f);
        }

        @Override
        public void onVisibilityChanged(boolean v) {
            visible = v;
            if (v) {
                register();
                rebuild();
                revealStart = SystemClock.uptimeMillis();
                handler.removeCallbacks(animate);
                handler.post(animate);
                scheduleNextMinute();
            } else {
                handler.removeCallbacks(tick);
                handler.removeCallbacks(animate);
                revealStart = -1;
                unregister();
            }
        }

        @Override
        public void onSurfaceChanged(SurfaceHolder holder, int format, int w, int h) {
            width = w;
            height = h;
            vignette.setShader(new RadialGradient(w * 0.35f, h * 0.45f, Math.max(w, h) * 0.8f,
                    new int[]{0x00000000, 0x00000000, 0xD9000000},
                    new float[]{0f, 0.5f, 1f}, Shader.TileMode.CLAMP));
            if (frame != null) frame.recycle();
            frame = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            rebuild();
            present();
        }

        @Override
        public void onSurfaceDestroyed(SurfaceHolder holder) {
            visible = false;
            handler.removeCallbacksAndMessages(null);
            unregister();
        }

        @Override
        public void onDestroy() {
            handler.removeCallbacksAndMessages(null);
            unregister();
            if (frame != null) frame.recycle();
            frame = null;
        }

        private void register() {
            if (registered) return;
            IntentFilter f = new IntentFilter();
            f.addAction(Intent.ACTION_TIME_CHANGED);
            f.addAction(Intent.ACTION_TIMEZONE_CHANGED);
            f.addAction(Intent.ACTION_BATTERY_CHANGED);
            f.addAction(AlarmManager.ACTION_NEXT_ALARM_CLOCK_CHANGED);
            Intent sticky = registerReceiver(receiver, f);
            if (sticky != null) readBattery(sticky);
            registered = true;
        }

        private void unregister() {
            if (!registered) return;
            try { unregisterReceiver(receiver); } catch (IllegalArgumentException ignored) {}
            registered = false;
        }

        private void readBattery(Intent i) {
            int level = i.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
            int scale = i.getIntExtra(BatteryManager.EXTRA_SCALE, 100);
            if (level >= 0 && scale > 0) battery = Math.round(level * 100f / scale);
            int status = i.getIntExtra(BatteryManager.EXTRA_STATUS, -1);
            charging = status == BatteryManager.BATTERY_STATUS_CHARGING
                    || status == BatteryManager.BATTERY_STATUS_FULL;
        }

        private void scheduleNextMinute() {
            handler.removeCallbacks(tick);
            if (!visible) return;
            long now = System.currentTimeMillis();
            handler.postDelayed(tick, 60_000 - (now % 60_000) + 50);
        }

        // ---------- Frame ----------

        /** Renders the whole static frame into the cached bitmap. */
        private void rebuild() {
            if (frame == null || width == 0) return;
            Canvas c = new Canvas(frame);
            c.drawColor(Color.BLACK);

            Calendar now = Calendar.getInstance();
            boolean h24 = DateFormat.is24HourFormat(DotClockWallpaper.this);
            int hour = now.get(h24 ? Calendar.HOUR_OF_DAY : Calendar.HOUR);
            if (!h24 && hour == 0) hour = 12;
            int minute = now.get(Calendar.MINUTE);

            // Grid: two 5-column digits + 1 gap = 11 columns, one grid column of left margin.
            // originX is a whole number of columns so the digits land on the background grid.
            float pitch = width / 13.6f;
            float originX = pitch;
            int topRow = Math.round(height * 0.19f / pitch);
            float hoursY = topRow * pitch;
            float minutesY = hoursY + 9 * pitch;
            revealX = originX;
            revealY = hoursY;

            // Faint full-screen grid on the same pitch.
            dot.setColor(0x12FFFFFF);
            for (float y = pitch / 2f; y < height; y += pitch) {
                for (float x = pitch / 2f; x < width; x += pitch) {
                    c.drawCircle(x, y, pitch * 0.07f, dot);
                }
            }

            drawNumber(c, hour, originX, hoursY, pitch);
            drawNumber(c, minute, originX, minutesY, pitch);

            // Red accent on the grid, right of the minutes' last row. Brighter when it matters.
            float accentX = originX + 11 * pitch + pitch / 2f;
            float accentY = minutesY + 6 * pitch + pitch / 2f;
            boolean alert = charging || (battery >= 0 && battery <= 20);
            drawDot(c, accentX, accentY, pitch * (alert ? 0.24f : 0.18f), RED, alert ? 120 : 70);

            // Text block, left-aligned with the digits.
            float textX = originX + pitch * 0.15f;
            float dateY = minutesY + 7 * pitch + pitch * 1.6f;
            text.setTextSize(width * 0.050f);
            text.setColor(0xD9FFFFFF);
            String date = DAYS[now.get(Calendar.DAY_OF_WEEK) - 1] + " "
                    + now.get(Calendar.DAY_OF_MONTH) + " " + MONTHS[now.get(Calendar.MONTH)];
            c.drawText(date, textX, dateY, text);

            text.setTextSize(width * 0.034f);
            text.setColor(0x80FFFFFF);
            c.drawText(statusLine(), textX, dateY + width * 0.062f, text);

            c.drawRect(0, 0, width, height, vignette);
        }

        private String statusLine() {
            StringBuilder s = new StringBuilder();
            if (battery >= 0) {
                s.append(battery).append('%');
                if (charging) s.append(battery >= 100 ? "  FULL" : "  CHARGING");
            }
            AlarmManager am = (AlarmManager) getSystemService(Context.ALARM_SERVICE);
            AlarmManager.AlarmClockInfo next = am == null ? null : am.getNextAlarmClock();
            if (next != null && next.getTriggerTime() - System.currentTimeMillis() < 24 * 3600_000L) {
                Calendar a = Calendar.getInstance();
                a.setTimeInMillis(next.getTriggerTime());
                boolean h24 = DateFormat.is24HourFormat(DotClockWallpaper.this);
                int h = a.get(h24 ? Calendar.HOUR_OF_DAY : Calendar.HOUR);
                if (!h24 && h == 0) h = 12;
                if (s.length() > 0) s.append("  ·  ");
                s.append(String.format(Locale.ROOT, "ALARM %d:%02d", h, a.get(Calendar.MINUTE)));
            }
            return s.toString();
        }

        private void drawNumber(Canvas c, int value, float x, float y, float pitch) {
            drawDigit(c, DIGITS[(value / 10) % 10], x, y, pitch);
            drawDigit(c, DIGITS[value % 10], x + 6 * pitch, y, pitch);
        }

        private void drawDigit(Canvas c, String[] g, float x, float y, float pitch) {
            for (int row = 0; row < 7; row++) {
                for (int col = 0; col < 5; col++) {
                    float px = x + col * pitch + pitch / 2f;
                    float py = y + row * pitch + pitch / 2f;
                    if (g[row].charAt(col) == '#') {
                        drawDot(c, px, py, pitch * 0.38f, WHITE, 60);
                    } else {
                        dot.setColor(0x1CFFFFFF);
                        c.drawCircle(px, py, pitch * 0.16f, dot);
                    }
                }
            }
        }

        private void drawDot(Canvas c, float x, float y, float r, int color, int glowAlpha) {
            glow.setColor(color);
            glow.setAlpha(glowAlpha);
            glow.setMaskFilter(new BlurMaskFilter(r * 1.1f, BlurMaskFilter.Blur.NORMAL));
            c.drawCircle(x, y, r * 1.2f, glow);
            dot.setColor(color);
            c.drawCircle(x, y, r, dot);
        }

        // ---------- Present ----------

        /** Copies the cached frame to the screen, through a growing circle while revealing. */
        private void present() {
            if (frame == null || width == 0) return;
            SurfaceHolder holder = getSurfaceHolder();
            Canvas c = null;
            try {
                c = holder.lockCanvas();
                if (c == null) return;
                float t = 1f;
                if (revealStart >= 0) {
                    t = Math.min(1f, (SystemClock.uptimeMillis() - revealStart) / (float) REVEAL_MS);
                    if (t >= 1f) revealStart = -1;
                }
                if (t >= 1f) {
                    c.drawBitmap(frame, 0, 0, bitmapPaint);
                } else {
                    float eased = 1f - (float) Math.pow(1f - t, 3);
                    float maxR = (float) Math.hypot(width, height);
                    c.drawColor(Color.BLACK);
                    clip.reset();
                    clip.addCircle(revealX, revealY, maxR * eased, Path.Direction.CW);
                    c.save();
                    c.clipPath(clip);
                    c.drawBitmap(frame, 0, 0, bitmapPaint);
                    c.restore();
                }
            } finally {
                if (c != null) {
                    try { holder.unlockCanvasAndPost(c); } catch (IllegalStateException ignored) {}
                }
            }
        }
    }
}
