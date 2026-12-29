package com.apportable.activity;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.text.TextUtils;
import android.view.MotionEvent;
import android.view.View;
import java.util.HashSet;
import java.util.Set;

/** Mod settings and achievements, saved on the device. */
final class Mod {
    final SharedPreferences prefs;
    final Set<String> earned;
    boolean hold, live;
    int back, lang;

    Mod(Context c) {
        prefs = c.getSharedPreferences("mod", Context.MODE_PRIVATE);
        earned = new HashSet<>(prefs.getStringSet("achievements", new HashSet<>()));
        hold = prefs.getBoolean("holdA", false);
        live = prefs.getBoolean("animated", true);
        lang = Math.max(0, Math.min(Text.LANGS.length - 1, prefs.getInt("language", 1))); // default: English
        back = Math.max(0, Math.min(Text.BACKS.length - 1, prefs.getInt("background", 0)));
    }

    void save() {
        prefs.edit().putBoolean("holdA", hold).putBoolean("animated", live).putInt("background", back).putInt("language", lang)
                .putStringSet("achievements", new HashSet<>(earned)).apply();
    }

    String title(String id) {
        for (String[] t : Text.TROPHIES) if (t[0].equals(id)) return t[1 + 2 * lang];
        return null;
    }

    /** Full screen panel, driven by gamepad or touch. */
    static final class Panel extends View {
        private final Mod mod;
        private final Runnable changed, close;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Typeface bold = Typeface.create("sans-serif-condensed", Typeface.BOLD), plain = Typeface.create("sans-serif-condensed", Typeface.NORMAL);
        private boolean trophies;
        private int sel;
        private float scroll, u, left, right, top, bottom, downY, lastY;
        private boolean dragged;

        Panel(Context c, Mod m, boolean trophies, Runnable changed, Runnable close) {
            super(c);
            mod = m;
            this.trophies = trophies;
            this.changed = changed;
            this.close = close;
        }

        private float rowH() { return (trophies ? 15 : 14) * u; }
        private int rows() { return trophies ? Text.TROPHIES.length : 5; }

        void step(int dx, int dy) {
            if (dy != 0) {
                sel = Math.max(0, Math.min(rows() - 1, sel + dy));
                float y = sel * rowH(), h = bottom - top;
                scroll = Math.max(y + rowH() - h, Math.min(y, scroll));
                clamp();
            } else if (!trophies && dx != 0 && sel < 4) change(dx);
            invalidate();
        }

        void ok() {
            if (trophies) return;
            if (sel == 4) { trophies = true; sel = 0; scroll = 0; } else change(1);
            invalidate();
        }

        void back() {
            if (trophies) { trophies = false; sel = 4; scroll = 0; invalidate(); } else close.run();
        }

        private void change(int d) {
            if (sel == 0) mod.hold = !mod.hold;
            if (sel == 1) mod.back = (mod.back + d + Text.BACKS.length) % Text.BACKS.length;
            if (sel == 2) mod.live = !mod.live;
            if (sel == 3) mod.lang = (mod.lang + d + Text.LANGS.length) % Text.LANGS.length;
            mod.save();
            changed.run();
        }

        private void clamp() { scroll = Math.max(0, Math.min(Math.max(0, rows() * rowH() - (bottom - top)), scroll)); }

        @Override protected void onSizeChanged(int w, int h, int ow, int oh) {
            u = Math.min(w / 124f, h / 100f);
            left = w / 2f - 56 * u;
            right = w / 2f + 56 * u;
            top = h / 2f - 28 * u;
            bottom = h / 2f + 42 * u;
        }

        private void text(Canvas c, String s, float x, float y, float size, int color, Typeface f, float max) {
            p.setStyle(Paint.Style.FILL);
            p.setTypeface(f);
            p.setTextSize(size * u);
            p.setColor(color);
            float w = p.measureText(s);
            if (w > max) p.setTextSize(size * u * max / w);
            c.drawText(s, x, y, p);
        }

        @Override protected void onDraw(Canvas c) {
            p.setTextAlign(Paint.Align.LEFT);
            p.setStyle(Paint.Style.FILL);
            p.setColor(0xe0081630);
            c.drawRoundRect(left - 3 * u, top - 18 * u, right + 3 * u, bottom + 3 * u, 4 * u, 4 * u, p);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(.9f * u);
            p.setColor(0xffe8682a);
            c.drawRoundRect(left - 3 * u, top - 18 * u, right + 3 * u, bottom + 3 * u, 4 * u, 4 * u, p);
            int n = 0, g = mod.lang;
            for (String[] t : Text.TROPHIES) if (mod.earned.contains(t[0])) n++;
            text(c, trophies ? Text.TROPHY_TITLE[g] + "  " + n + "/" + Text.TROPHIES.length : Text.SETTINGS[g], left + 2 * u, top - 6 * u, 8, Color.WHITE, bold, 90 * u);
            text(c, "\u2715", right - 9 * u, top - 6 * u, 8, 0xffffa040, bold, 10 * u);
            c.save();
            c.clipRect(left - u, top, right + u, bottom);
            for (int i = 0; i < rows(); i++) {
                float y = top + i * rowH() - scroll, h = rowH() - 2 * u;
                if (y > bottom || y + h < top) continue;
                p.setStyle(Paint.Style.FILL);
                p.setColor(i == sel ? 0xff1d5fa8 : 0xff14305a);
                c.drawRoundRect(left, y + u, right, y + u + h, 2 * u, 2 * u, p);
                if (i == sel) {
                    p.setStyle(Paint.Style.STROKE);
                    p.setStrokeWidth(.8f * u);
                    p.setColor(0xffffc400);
                    c.drawRoundRect(left, y + u, right, y + u + h, 2 * u, 2 * u, p);
                }
                if (trophies) {
                    boolean on = mod.earned.contains(Text.TROPHIES[i][0]);
                    p.setStyle(Paint.Style.FILL);
                    p.setColor(on ? 0xffffc400 : 0xff4a5c78);
                    c.drawCircle(left + 8 * u, y + rowH() / 2, 4 * u, p);
                    text(c, on ? "\u2605" : "?", left + (on ? 5.7f : 6.7f) * u, y + rowH() / 2 + 1.8f * u, 5, 0xff081630, bold, 8 * u);
                    text(c, Text.TROPHIES[i][1 + 2 * g], left + 15 * u, y + 6.6f * u, 5, on ? 0xffffc400 : Color.WHITE, bold, 94 * u);
                    text(c, Text.TROPHIES[i][2 + 2 * g], left + 15 * u, y + 11.4f * u, 3.6f, 0xffb8cbe6, plain, 94 * u);
                } else {
                    String[] k = {Text.A_BUTTON[g], Text.BACKGROUND[g], Text.ANIMATED[g], Text.LANGUAGE[g], Text.TROPHY_ROW[g]};
                    String[] v = {(mod.hold ? Text.HOLD : Text.PRESS)[g], Text.BACKS[mod.back][g], (mod.live ? Text.YES : Text.NO)[g], Text.NAME[g], n + "/" + Text.TROPHIES.length};
                    text(c, k[i], left + 4 * u, y + 9 * u, 5.4f, Color.WHITE, bold, 48 * u);
                    p.setTextAlign(Paint.Align.RIGHT);
                    text(c, i < 4 ? "\u25c0 " + v[i] + " \u25b6" : v[i] + " \u25b6", right - 3 * u, y + 9 * u, 5, 0xffffa040, bold, 54 * u);
                    p.setTextAlign(Paint.Align.LEFT);
                }
            }
            c.restore();
        }

        @Override public boolean onTouchEvent(MotionEvent e) {
            float x = e.getX(), y = e.getY();
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN: downY = lastY = y; dragged = false; break;
                case MotionEvent.ACTION_MOVE:
                    if (Math.abs(y - downY) > 3 * u) dragged = true;
                    if (dragged) { scroll -= y - lastY; clamp(); invalidate(); }
                    lastY = y;
                    break;
                case MotionEvent.ACTION_UP:
                    if (dragged) break;
                    if (y < top) { if (x > right - 16 * u) back(); break; }
                    int i = (int) ((y - top + scroll) / rowH());
                    if (y > bottom || i < 0 || i >= rows() || x < left || x > right) break;
                    sel = i;
                    if (!trophies && i < 4 && x < getWidth() / 2f) change(-1); else ok();
                    invalidate();
                    break;
            }
            return true;
        }
    }
}
