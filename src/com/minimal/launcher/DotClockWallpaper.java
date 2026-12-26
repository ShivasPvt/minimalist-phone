package com.minimal.launcher;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.BlurMaskFilter;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.os.BatteryManager;
import android.os.Handler;
import android.os.Looper;
import android.service.wallpaper.WallpaperService;
import android.text.format.DateFormat;
import android.view.SurfaceHolder;

import java.util.Calendar;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Live wallpaper: a dot-matrix clock, date and battery bar on a faint dot grid.
 * Redraws once a minute (and on battery changes) only while visible. No permissions.
 */
public class DotClockWallpaper extends WallpaperService {

    @Override
    public Engine onCreateEngine() {
        return new DotEngine();
    }

    // 5x7 dot glyphs (own design). '#' = lit dot.
    private static final Map<Character, String[]> GLYPHS = new HashMap<>();
    static {
        g('0', ".###.", "#...#", "#..##", "#.#.#", "##..#", "#...#", ".###.");
        g('1', "..#..", ".##..", "..#..", "..#..", "..#..", "..#..", ".###.");
        g('2', ".###.", "#...#", "....#", "...#.", "..#..", ".#...", "#####");
        g('3', "#####", "...#.", "..#..", "...#.", "....#", "#...#", ".###.");
        g('4', "...#.", "..##.", ".#.#.", "#..#.", "#####", "...#.", "...#.");
        g('5', "#####", "#....", "####.", "....#", "....#", "#...#", ".###.");
        g('6', "..##.", ".#...", "#....", "####.", "#...#", "#...#", ".###.");
        g('7', "#####", "....#", "...#.", "..#..", ".#...", ".#...", ".#...");
        g('8', ".###.", "#...#", "#...#", ".###.", "#...#", "#...#", ".###.");
        g('9', ".###.", "#...#", "#...#", ".####", "....#", "...#.", ".##..");
        g('A', ".###.", "#...#", "#...#", "#####", "#...#", "#...#", "#...#");
        g('B', "####.", "#...#", "#...#", "####.", "#...#", "#...#", "####.");
        g('C', ".###.", "#...#", "#....", "#....", "#....", "#...#", ".###.");
        g('D', "####.", "#...#", "#...#", "#...#", "#...#", "#...#", "####.");
        g('E', "#####", "#....", "#....", "####.", "#....", "#....", "#####");
        g('F', "#####", "#....", "#....", "####.", "#....", "#....", "#....");
        g('G', ".###.", "#...#", "#....", "#.###", "#...#", "#...#", ".####");
        g('H', "#...#", "#...#", "#...#", "#####", "#...#", "#...#", "#...#");
        g('I', ".###.", "..#..", "..#..", "..#..", "..#..", "..#..", ".###.");
        g('J', "..###", "...#.", "...#.", "...#.", "...#.", "#..#.", ".##..");
        g('L', "#....", "#....", "#....", "#....", "#....", "#....", "#####");
        g('M', "#...#", "##.##", "#.#.#", "#.#.#", "#...#", "#...#", "#...#");
        g('N', "#...#", "#...#", "##..#", "#.#.#", "#..##", "#...#", "#...#");
        g('O', ".###.", "#...#", "#...#", "#...#", "#...#", "#...#", ".###.");
        g('P', "####.", "#...#", "#...#", "####.", "#....", "#....", "#....");
        g('R', "####.", "#...#", "#...#", "####.", "#.#..", "#..#.", "#...#");
        g('S', ".####", "#....", "#....", ".###.", "....#", "....#", "####.");
        g('T', "#####", "..#..", "..#..", "..#..", "..#..", "..#..", "..#..");
        g('U', "#...#", "#...#", "#...#", "#...#", "#...#", "#...#", ".###.");
        g('V', "#...#", "#...#", "#...#", "#...#", "#...#", ".#.#.", "..#..");
        g('W', "#...#", "#...#", "#...#", "#.#.#", "#.#.#", "#.#.#", ".#.#.");
        g('Y', "#...#", "#...#", ".#.#.", "..#..", "..#..", "..#..", "..#..");
        g('%', "##...", "##..#", "...#.", "..#..", ".#...", "#..##", "...##");
        g(':', ".", "#", "#", ".", "#", "#", ".");
        g(' ', "..", "..", "..", "..", "..", "..", "..");
    }

    private static void g(char c, String... rows) {
        GLYPHS.put(c, rows);
    }

    private static final String[] DAYS = {"SUN", "MON", "TUE", "WED", "THU", "FRI", "SAT"};
    private static final String[] MONTHS = {"JAN", "FEB", "MAR", "APR", "MAY", "JUN",
            "JUL", "AUG", "SEP", "OCT", "NOV", "DEC"};

    private static final int WHITE = 0xFFF2F2F2;
    private static final int RED = 0xFFFF3B30;

    private final class DotEngine extends Engine {
        private final Handler handler = new Handler(Looper.getMainLooper());
        private final Paint dot = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint glow = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint grid = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint vignette = new Paint();
        private int width, height;
        private boolean visible;
        private int battery = -1;
        private boolean charging;
        private boolean registered;

        private final Runnable tick = new Runnable() {
            @Override public void run() {
                draw();
                scheduleNextMinute();
            }
        };

        private final BroadcastReceiver receiver = new BroadcastReceiver() {
            @Override public void onReceive(Context c, Intent i) {
                if (Intent.ACTION_BATTERY_CHANGED.equals(i.getAction())) readBattery(i);
                draw();
            }
        };

        @Override
        public void onVisibilityChanged(boolean v) {
            visible = v;
            if (v) {
                register();
                draw();
                scheduleNextMinute();
            } else {
                handler.removeCallbacks(tick);
                unregister();
            }
        }

        @Override
        public void onSurfaceChanged(SurfaceHolder holder, int format, int w, int h) {
            width = w;
            height = h;
            vignette.setShader(new RadialGradient(w / 2f, h * 0.42f, Math.max(w, h) * 0.75f,
                    new int[]{0x00000000, 0x00000000, 0xE6000000},
                    new float[]{0f, 0.45f, 1f}, Shader.TileMode.CLAMP));
            draw();
        }

        @Override
        public void onSurfaceDestroyed(SurfaceHolder holder) {
            visible = false;
            handler.removeCallbacks(tick);
            unregister();
        }

        @Override
        public void onDestroy() {
            handler.removeCallbacks(tick);
            unregister();
        }

        private void register() {
            if (registered) return;
            IntentFilter f = new IntentFilter();
            f.addAction(Intent.ACTION_TIME_CHANGED);
            f.addAction(Intent.ACTION_TIMEZONE_CHANGED);
            f.addAction(Intent.ACTION_BATTERY_CHANGED);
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
            long delay = 60_000 - (now % 60_000) + 50;
            handler.postDelayed(tick, delay);
        }

        // ---------- Drawing ----------

        private void draw() {
            if (width == 0 || height == 0) return;
            SurfaceHolder holder = getSurfaceHolder();
            Canvas c = null;
            try {
                c = holder.lockCanvas();
                if (c != null) render(c);
            } finally {
                if (c != null) {
                    try { holder.unlockCanvasAndPost(c); } catch (IllegalStateException ignored) {}
                }
            }
        }

        private void render(Canvas c) {
            c.drawColor(Color.BLACK);

            Calendar now = Calendar.getInstance();
            boolean h24 = DateFormat.is24HourFormat(DotClockWallpaper.this);
            int hour = now.get(h24 ? Calendar.HOUR_OF_DAY : Calendar.HOUR);
            if (!h24 && hour == 0) hour = 12;
            String time = String.format(Locale.ROOT, "%02d:%02d", hour, now.get(Calendar.MINUTE));
            String date = DAYS[now.get(Calendar.DAY_OF_WEEK) - 1] + " "
                    + now.get(Calendar.DAY_OF_MONTH) + " " + MONTHS[now.get(Calendar.MONTH)];

            // Big clock: grid pitch chosen so the time fills ~82% of the width.
            int timeCols = columns(time);
            float pitch = (width * 0.82f) / timeCols;
            float originX = (width - timeCols * pitch) / 2f;

            // Faint full-screen dot grid aligned to the clock's grid.
            grid.setColor(0x16FFFFFF);
            float gr = pitch * 0.10f;
            float startX = originX % pitch;
            for (float y = pitch / 2f; y < height; y += pitch) {
                for (float x = startX + pitch / 2f; x < width; x += pitch) {
                    c.drawCircle(x, y, gr, grid);
                }
            }

            // Align the clock's top row to the grid, a little above the middle.
            int rowTop = Math.round((height * 0.36f) / pitch);
            float clockY = rowTop * pitch;
            drawText(c, time, originX, clockY, pitch, 0.40f, true, true);

            // Date: small dots, three grid rows under the clock.
            float small = pitch / 3f;
            float dateY = clockY + 9 * pitch;
            float dateW = columns(date) * small;
            drawText(c, date, (width - dateW) / 2f, dateY, small, 0.36f, false, false);

            // Battery: 20-dot bar + percentage.
            if (battery >= 0) {
                float barY = dateY + 7 * small + 3 * small;
                int dots = 20;
                float barW = dots * small * 1.5f;
                float bx = (width - barW) / 2f;
                int lit = Math.max(1, Math.round(battery / 5f));
                for (int i = 0; i < dots; i++) {
                    float cx = bx + i * small * 1.5f + small * 0.75f;
                    float cy = barY + small / 2f;
                    boolean on = i < lit;
                    int color = !on ? 0x26FFFFFF
                            : (battery <= 20 ? RED : (charging && i == lit - 1 ? RED : WHITE));
                    dotAt(c, cx, cy, small * 0.36f, color, on);
                }
                String pct = battery + "%";
                float pw = columns(pct) * small;
                drawText(c, pct, (width - pw) / 2f, barY + 3 * small, small, 0.36f, false, false);
            }

            c.drawRect(0, 0, width, height, vignette);
        }

        private int columns(String s) {
            int cols = 0;
            for (int i = 0; i < s.length(); i++) {
                String[] gph = GLYPHS.get(s.charAt(i));
                cols += (gph == null ? 5 : gph[0].length()) + (i < s.length() - 1 ? 1 : 0);
            }
            return cols;
        }

        /** Draws a string as dots; unlit dots inside each glyph are shown faintly like an LED matrix. */
        private void drawText(Canvas c, String s, float x, float y, float pitch, float radius,
                              boolean showUnlit, boolean redColon) {
            float cx = x;
            for (int i = 0; i < s.length(); i++) {
                char ch = s.charAt(i);
                String[] gph = GLYPHS.get(ch);
                if (gph == null) gph = GLYPHS.get(' ');
                int w = gph[0].length();
                for (int row = 0; row < 7; row++) {
                    for (int col = 0; col < w; col++) {
                        boolean on = gph[row].charAt(col) == '#';
                        float px = cx + col * pitch + pitch / 2f;
                        float py = y + row * pitch + pitch / 2f;
                        if (on) {
                            int color = (redColon && ch == ':') ? RED : WHITE;
                            dotAt(c, px, py, pitch * radius, color, pitch > 20);
                        } else if (showUnlit && ch != ':') {
                            dotAt(c, px, py, pitch * radius * 0.55f, 0x1AFFFFFF, false);
                        }
                    }
                }
                cx += (w + 1) * pitch;
            }
        }

        private void dotAt(Canvas c, float x, float y, float r, int color, boolean withGlow) {
            if (withGlow) {
                glow.setColor(color);
                glow.setAlpha(70);
                glow.setMaskFilter(new BlurMaskFilter(r * 1.4f, BlurMaskFilter.Blur.NORMAL));
                c.drawCircle(x, y, r * 1.25f, glow);
            }
            dot.setColor(color);
            c.drawCircle(x, y, r, dot);
        }
    }
}
