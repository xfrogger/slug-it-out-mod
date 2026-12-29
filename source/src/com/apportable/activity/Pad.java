package com.apportable.activity;

import android.app.Activity;
import android.app.Dialog;
import android.app.Presentation;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.hardware.display.DisplayManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.view.Choreographer;
import android.view.Display;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.Surface;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.FrameLayout;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;

/** Gamepad cursor and, on the AYN Thor, bottom screen with grid and slugs. In menus the d-pad and stick jump from button to button. */
final class Pad implements Choreographer.FrameCallback {
    private static final float TILE = 158f / 1080f; // grid pitch, as a fraction of the height
    private static final long HIDE_MS = 4000, REPEAT_FIRST_MS = 350, REPEAT_MS = 110;

    private final Activity act;
    private final ViewGroup decor;
    private Window win; // window that receives input: the game uses a Dialog above the activity
    private Overlay overlay;
    private final Handler main = new Handler(Looper.getMainLooper());
    private float x = -1, y, tx, ty, stickX, stickY;
    private int hatX, hatY;
    private long lastPad, nextRepeat, downTime, lastFrame;
    private boolean touching, running;
    private static boolean hooked, hookOk;
    private static native boolean hook(String libDir);
    private static native void setSurface(Surface s);
    private static native void state(float[] out);
    private static native void buttons(float[] out);
    private static native void card(int dir);
    private static native void config(int back, boolean live, String earned);
    private static native String events();
    private final Mod mod;
    private volatile Mod.Panel panel; // the game delivers keys on its own thread: only touch views through ui()
    private String banner, bannerSub;
    private long bannerEnd;
    private Bottom bottom;
    private final float[] st = new float[35], btn = new float[1 + 40 * 5]; // see bridge.c
    private float fx, fy = 320; // selected button, game coordinates; starts at the top left
    private boolean padUsed, own, swiping, hadCards, wasBattle;
    private static final int[] SLUG_KEYS = {KeyEvent.KEYCODE_BUTTON_X, KeyEvent.KEYCODE_BUTTON_Y, KeyEvent.KEYCODE_BUTTON_L1,
            KeyEvent.KEYCODE_BUTTON_R1, KeyEvent.KEYCODE_BUTTON_L2, KeyEvent.KEYCODE_BUTTON_R2};
    private static final String[] SLUG_NAMES = {"X", "Y", "L1", "R1", "L2", "R2"};
    private boolean onCard; // a deck card is selected
    private boolean auto; // selection picked by the mod: re-evaluated while buttons are still sliding in
    private long pauseAt; // START pressed: while the pause menu slides in, the selection stays on "resume"
    private long cardAt;
    private boolean topBlocked;
    private boolean backKey;
    private boolean grab; // piece picked with A, waiting for a direction
    private int col, row; // selected cell; col -1 = on the slugs

    Pad(Activity a) {
        act = a;
        mod = new Mod(a);
        decor = (ViewGroup) a.getWindow().getDecorView();
        attach();
    }

    /** Touch on the pause button, top centre. */
    private boolean onPause(MotionEvent e) {
        return Math.abs(e.getX() - decor.getWidth() / 2f) < decor.getWidth() * .1f && e.getY() < decor.getHeight() * .13f;
    }

    /** Mod menu icon, top left: on the Thor's bottom screen, over the game on a phone. Hidden in battle. */
    private boolean modButton() { return hookOk && panel == null && !battle() && st[8] == 0; }
    private boolean onModButton(MotionEvent e, float h) {
        return modButton() && e.getX() < (bottom != null ? 38 : 15) * h / 100 && e.getY() < 15 * h / 100;
    }

    private void drawModButton(Canvas c, Paint p, float u) {
        float x = 8 * u, y = 8 * u, w = bottom != null ? 36 * u : 14.5f * u;
        p.setStyle(Paint.Style.FILL);
        p.setColor(0xe0081630);
        c.drawRoundRect(1.5f * u, 1.5f * u, w, 14.5f * u, 6.5f * u, 6.5f * u, p);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(.9f * u);
        p.setColor(0xffe8682a);
        c.drawRoundRect(1.5f * u, 1.5f * u, w, 14.5f * u, 6.5f * u, 6.5f * u, p);
        p.setColor(Color.WHITE);
        p.setStrokeWidth(1.7f * u);
        for (int i = 0; i < 8; i++) { // gear
            double k = i * Math.PI / 4;
            float dx = (float) Math.cos(k) * u, dy = (float) Math.sin(k) * u;
            c.drawLine(x + 2.6f * dx, y + 2.6f * dy, x + 4.4f * dx, y + 4.4f * dy, p);
        }
        c.drawCircle(x, y, 2.4f * u, p);
        if (bottom == null) return;
        p.setStyle(Paint.Style.FILL);
        p.setTextAlign(Paint.Align.LEFT);
        p.setFakeBoldText(true);
        p.setTextSize(5 * u);
        c.drawText("SELECT", 14.5f * u, 9.8f * u, p);
        p.setFakeBoldText(false);
    }

    private void attach() {
        Dialog d = com.apportable.ui.Window.getKeyWindowDialog();
        Window w = d != null && d.isShowing() ? d.getWindow() : act.getWindow();
        if (w == win) return;
        if (touching) touch(MotionEvent.ACTION_CANCEL);
        win = w;
        // the game window lives on another thread: only touch its views with post/postInvalidate, otherwise the game freezes
        final Overlay old = overlay, now = new Overlay();
        if (old != null) old.post(() -> { if (old.getParent() != null) ((ViewGroup) old.getParent()).removeView(old); });
        final ViewGroup root = (ViewGroup) w.getDecorView();
        root.post(() -> root.addView(now, new ViewGroup.LayoutParams(-1, -1)));
        overlay = now;
        final Window.Callback cb = w.getCallback();
        if (Proxy.isProxyClass(cb.getClass())) return;
        w.setCallback((Window.Callback) Proxy.newProxyInstance(Pad.class.getClassLoader(), new Class<?>[]{Window.Callback.class}, (self, m, args) -> {
            if (m.getName().equals("dispatchKeyEvent")) {
                KeyEvent e = (KeyEvent) args[0];
                if (key(e)) return true;
                if (e.getKeyCode() == KeyEvent.KEYCODE_BUTTON_B)
                    args[0] = new KeyEvent(e.getDownTime(), e.getEventTime(), e.getAction(), KeyEvent.KEYCODE_BACK, e.getRepeatCount());
            } else if (m.getName().equals("dispatchTouchEvent")) {
                if (!own) {
                    // in battle only pause works on the top screen, everything else is touched below; a touch that started earlier runs to its end
                    MotionEvent t = (MotionEvent) args[0];
                    if (t.getActionMasked() == MotionEvent.ACTION_DOWN) topBlocked = bottom != null && battle() && !onPause(t);
                    if (t.getActionMasked() == MotionEvent.ACTION_DOWN && bottom == null && onModButton(t, decor.getHeight())) {
                        topBlocked = true;
                        ui(() -> openPanel(false));
                    }
                    if (topBlocked) return true;
                    padUsed = false; // finger on the screen: hide the selection
                }
            } else if (m.getName().equals("dispatchGenericMotionEvent") && motion((MotionEvent) args[0])) {
                return true;
            }
            try {
                return m.invoke(cb, args);
            } catch (InvocationTargetException x) {
                throw x.getCause();
            }
        }));
    }

    void resume() {
        running = true;
        lastFrame = 0;
        showBottom();
        Choreographer.getInstance().removeFrameCallback(this);
        Choreographer.getInstance().postFrameCallback(this);
    }

    void pause() {
        running = false;
        if (touching) touch(MotionEvent.ACTION_CANCEL);
        stickX = stickY = hatX = hatY = 0;
        if (bottom != null) closePanel(); else ui(this::closePanel);
        if (bottom != null) { bottom.dismiss(); bottom = null; }
        st[0] = 0;
    }

    // ---- gamepad ----

    /** true if the mod consumed the key. */
    private boolean key(KeyEvent e) {
        boolean down = e.getAction() == KeyEvent.ACTION_DOWN, first = down && e.getRepeatCount() == 0;
        switch (e.getKeyCode()) {
            case KeyEvent.KEYCODE_DPAD_LEFT: if (down) step(-1, 0); return true;
            case KeyEvent.KEYCODE_DPAD_RIGHT: if (down) step(1, 0); return true;
            case KeyEvent.KEYCODE_DPAD_UP: if (down) step(0, -1); return true;
            case KeyEvent.KEYCODE_DPAD_DOWN: if (down) step(0, 1); return true;
            case KeyEvent.KEYCODE_BUTTON_A:
            case KeyEvent.KEYCODE_DPAD_CENTER:
                if (first) press(); else if (!down) release();
                return true;
            case KeyEvent.KEYCODE_BUTTON_SELECT:
                if (first && hookOk) ui(() -> { if (panel != null) closePanel(); else if (!battle()) openPanel(false); });
                return true;
            case KeyEvent.KEYCODE_BUTTON_START:
                if (first && panel == null) { pauseAt = SystemClock.uptimeMillis(); tap(.5f, .069f); } // the pause selection starts on "resume"
                return true;
            case KeyEvent.KEYCODE_BACK:
                if (panel == null) return false;
                if (first) panelBack();
                return true;
            case KeyEvent.KEYCODE_BUTTON_B:
                if (panel != null) { if (first) panelBack(); return true; }
                if (grab) { if (first) grab = false; return true; }
                if (first) backKey = !back(); // without the game's own arrow it goes through as Back
                return !backKey;
            default:
                for (int i = 0; i < SLUG_KEYS.length; i++)
                    if (e.getKeyCode() == SLUG_KEYS[i] && guided()) {
                        if (first && battle()) slug(i);
                        return true;
                    }
                return false;
        }
    }

    /** Slug number i from the top, or -1. */
    private int slugAt(int i) {
        for (int k = 0; k < (int) st[8]; k++) {
            int above = 0;
            for (int j = 0; j < (int) st[8]; j++) if (st[10 + 2 * j] > st[10 + 2 * k] || st[10 + 2 * j] == st[10 + 2 * k] && j < k) above++;
            if (above == i) return k;
        }
        return -1;
    }

    /** Presses the game's back arrow, bottom left; false if there is none. */
    private boolean back() {
        if (!menu()) return false;
        if (swiping || touching) return true;
        for (int i = 0; i < (int) btn[0]; i++) {
            float bx = btn[1 + 5 * i], by = btn[2 + 5 * i];
            if (btn[5 + 5 * i] != 0 || bx >= 80 || by >= 80) continue;
            tap(winX(bx) / decor.getWidth(), winY(by) / decor.getHeight());
            return true;
        }
        return false;
    }

    private void slug(final int i) {
        if (!battle()) return;
        if (swiping) { main.postDelayed(() -> slug(i), 60); return; } // wait for the current move to finish
        int k = slugAt(i);
        wake();
        if (k >= 0) tap(winX(st[9 + 2 * k]) / decor.getWidth(), winY(st[10 + 2 * k]) / decor.getHeight());
    }

    private boolean motion(MotionEvent e) {
        if (!e.isFromSource(InputDevice.SOURCE_JOYSTICK) || e.getAction() != MotionEvent.ACTION_MOVE) return false;
        stickX = dead(e.getAxisValue(MotionEvent.AXIS_X));
        stickY = dead(e.getAxisValue(MotionEvent.AXIS_Y));
        int hx = Math.round(e.getAxisValue(MotionEvent.AXIS_HAT_X)), hy = Math.round(e.getAxisValue(MotionEvent.AXIS_HAT_Y));
        if (guided()) { // the stick behaves like the d-pad
            if (hx == 0 && hy == 0) {
                // lower release threshold: avoids repeated steps at the edge
                float on = hatX != 0 || hatY != 0 ? .35f : .55f;
                if (Math.abs(stickX) >= Math.abs(stickY)) hx = Math.abs(stickX) > on ? (int) Math.signum(stickX) : 0;
                else hy = Math.abs(stickY) > on ? (int) Math.signum(stickY) : 0;
            }
            stickX = stickY = 0;
        }
        if (hx != hatX || hy != hatY) {
            int dx = hx != hatX ? hx : 0, dy = hy != hatY ? hy : 0;
            hatX = hx;
            hatY = hy;
            nextRepeat = SystemClock.uptimeMillis() + REPEAT_FIRST_MS;
            step(dx, dy); // may stop the repeat
        }
        return true;
    }

    private static float dead(float v) {
        return Math.abs(v) < .18f ? 0 : v;
    }

    private void wake() {
        lastPad = SystemClock.uptimeMillis();
        padUsed = true;
        if (x < 0) { x = tx = decor.getWidth() / 2f; y = ty = decor.getHeight() * .571f; }
    }

    private void step(int dx, int dy) {
        if (dx == 0 && dy == 0) return;
        if (panel != null) { ui(() -> { if (panel != null) panel.step(dx, dy); }); return; }
        boolean shown = padUsed;
        wake();
        if (!shown && guided()) return; // the first press only shows the selection
        if (battle()) { cell(dx, dy); return; }
        if (menu()) { nav(dx, dy); return; }
        float s = decor.getHeight() * TILE;
        target(tx + dx * s, ty + dy * s);
    }

    // ---- menus: button selection ----

    private boolean guided() { return hookOk && bottom != null && st[1] > 0; }
    private boolean menu() { return guided() && !battle(); }

    /** Keeps the selection on the nearest button, also while it animates or the screen changes. */
    private int follow() {
        if (!padUsed) { fx = 0; fy = st[2]; }
        int n = (int) btn[0], best = -1;
        double bd = 0;
        boolean cards = false;
        for (int i = 0; i < n; i++) cards |= btn[5 + 5 * i] != 0;
        if (cards && (!hadCards || !padUsed)) { // deck just appeared: start from the centre card
            for (int i = 0; i < n; i++)
                if (btn[5 + 5 * i] != 0 && (best < 0 || Math.abs(btn[1 + 5 * i] - st[1] / 2) < Math.abs(btn[1 + 5 * best] - st[1] / 2))) best = i;
            fx = btn[1 + 5 * best];
            fy = btn[2 + 5 * best];
            best = -1;
            auto = false;
        }
        hadCards = cards;
        boolean pausing = SystemClock.uptimeMillis() - pauseAt < 900;
        if (pausing) { fx = st[1] * .713f; fy = st[2] / 2; auto = false; onCard = false; }
        if (best < 0 && onCard) fx = st[1] / 2; // in a deck the chosen card is always the centre one
        for (int i = 0; i < n; i++) {
            double d = Math.hypot(btn[1 + 5 * i] - fx, btn[2 + 5 * i] - fy);
            if (best < 0 || d < bd) { best = i; bd = d; }
        }
        if (best >= 0 && bd > 40 && !pausing) auto = true;
        if (best >= 0 && auto) best = fallback(n, best);
        if (best >= 0) { fx = btn[1 + 5 * best]; fy = btn[2 + 5 * best]; }
        onCard = best >= 0 && btn[5 + 5 * best] != 0;
        x = tx = winX(best < 0 ? st[1] / 2 : fx); // no buttons: A taps the centre
        y = ty = winY(best < 0 ? st[2] / 2 : fy);
        return best;
    }

    /** The selected button is gone: pick "forward" or the first entry, never the shop or "back". */
    private int fallback(int n, int near) {
        boolean back = false;
        for (int i = 0; i < n; i++) back |= btn[1 + 5 * i] < 80 && btn[2 + 5 * i] < 80;
        int best = -1;
        float bs = 0;
        for (int i = 0; i < n; i++) {
            float bx = btn[1 + 5 * i], by = btn[2 + 5 * i], s = back ? bx - by : by - bx;
            if (by > st[2] - 45 || bx < 80 && by < 80) continue;
            if (best < 0 || s > bs) { best = i; bs = s; }
        }
        return best < 0 ? near : best;
    }

    private void nav(int dx, int dy) {
        if (touching || swiping) return;
        int f = follow(), best = -1, n = (int) btn[0];
        auto = false;
        if (f < 0) return;
        if (onCard && dx != 0) { card(dx); cardAt = SystemClock.uptimeMillis(); return; }
        float bs = 0;
        for (int i = 0; i < n; i++) {
            float ax = btn[1 + 5 * i] - fx, ay = -(btn[2 + 5 * i] - fy);
            float along = ax * dx + ay * dy, side = Math.abs(ax * dy) + Math.abs(ay * dx), s = along + 2.5f * side;
            if (i != f && along > 4 && side <= 1.5f * along && (best < 0 || s < bs)) { best = i; bs = s; }
        }
        if (best < 0) return;
        float nx = btn[1 + 5 * best], ny = btn[2 + 5 * best];
        fx = nx;
        fy = ny;
        follow();
    }

    private void swipe(final float dx, final float dy) {
        swiping = true;
        final long t = SystemClock.uptimeMillis();
        final float sx = tx, sy = ty;
        send(t, MotionEvent.ACTION_DOWN, sx, sy);
        for (int i = 1; i <= 12; i++) {
            final int k = i;
            main.postDelayed(() -> {
                if (k <= 10) send(t, MotionEvent.ACTION_MOVE, sx + dx * k / 10f, sy + dy * k / 10f);
                else if (k == 11) send(t, MotionEvent.ACTION_UP, sx + dx, sy + dy);
                else swiping = false;
            }, k * 16);
        }
    }

    // ---- battle: game coordinates (origin at the bottom left) ----

    private boolean battle() { return st[0] != 0; }
    private float winX(float wx) { return wx * decor.getWidth() / st[1]; }
    private float winY(float wy) { return decor.getHeight() - wy * decor.getHeight() / st[2]; }

    /** Moves the cursor by one cell; the slugs are left of the grid. */
    private void cell(int dx, int dy) {
        if (swiping) return;
        if (grab) { // the picked piece moves to the next cell, then the pick ends
            int c = col + dx, r = row - dy;
            if (dx != 0 && dy != 0 || c < 0 || c >= (int) st[7] || r < 0 || r >= (int) st[6]) return;
            grab = false;
            moveCell(col, row);
            swipe(dx * winX(st[5]), dy * (winY(0) - winY(st[5])));
            moveCell(c, r);
            nextRepeat = Long.MAX_VALUE; // arrow still held: the cursor stays on the piece
            return;
        }
        float wx = tx * st[1] / decor.getWidth(), wy = (decor.getHeight() - ty) * st[2] / decor.getHeight();
        int cols = (int) st[7], rows = (int) st[6], n = (int) st[8];
        if (n > 0 && wx < st[3] - st[5] * .75f) { // on the slugs
            int i = nearest(wx, wy);
            if (dx > 0) { moveCell(0, Math.round((wy - st[4]) / st[5])); return; }
            int best = i;
            for (int k = 0; k < n; k++) {
                float d = (st[10 + 2 * k] - st[10 + 2 * i]) * -dy, b = best == i ? Float.MAX_VALUE : (st[10 + 2 * best] - st[10 + 2 * i]) * -dy;
                if (dy != 0 && d > 1 && d < b) best = k;
            }
            col = -1;
            target(winX(st[9 + 2 * best]), winY(st[10 + 2 * best]));
            return;
        }
        float fc = (wx - st[3]) / st[5], fr = (wy - st[4]) / st[5];
        int c = Math.round(fc), r = Math.round(fr);
        if (c < 0 || c >= cols || r < 0 || r >= rows) { moveCell(c, r); return; } // back into the grid
        if (dx < 0 && c == 0 && n > 0 && !touching) {
            int i = nearest(st[9], wy);
            col = -1;
            target(winX(st[9 + 2 * i]), winY(st[10 + 2 * i]));
        } else moveCell(c + dx, r - dy);
    }

    private void moveCell(int c, int r) {
        c = Math.max(0, Math.min((int) st[7] - 1, c));
        r = Math.max(0, Math.min((int) st[6] - 1, r));
        col = c;
        row = r;
        target(winX(st[3] + c * st[5]), winY(st[4] + r * st[5]));
    }

    private int nearest(float wx, float wy) {
        int best = 0;
        for (int k = 1; k < (int) st[8]; k++)
            if (Math.hypot(st[9 + 2 * k] - wx, st[10 + 2 * k] - wy) < Math.hypot(st[9 + 2 * best] - wx, st[10 + 2 * best] - wy)) best = k;
        return best;
    }

    /** Bottom screen region (index in st) that contains the game point, or -1. */
    private int region(float wx, float wy) {
        for (int i = 21; i <= 28; i += 7) {
            float k = st[i + 6];
            if (k > 0 && wx >= st[i + 4] && wx <= st[i + 4] + st[i + 2] / k && wy >= st[i + 5] && wy <= st[i + 5] + st[i + 3] / k) return i;
        }
        return -1;
    }

    private void target(float nx, float ny) {
        tx = Math.max(4, Math.min(decor.getWidth() - 4, nx));
        ty = Math.max(4, Math.min(decor.getHeight() - 4, ny));
    }

    private void press() {
        if (panel != null) { ui(() -> { if (panel != null) panel.ok(); }); return; }
        wake();
        if (swiping) return;
        if (menu() && onCard && SystemClock.uptimeMillis() - cardAt < 300) return; // the deck is still moving
        if (menu()) { follow(); auto = false; }
        if (battle() && col >= 0 && !mod.hold) { grab = !grab; return; }
        if (touching) return;
        x = tx;
        y = ty;
        touch(MotionEvent.ACTION_DOWN);
    }

    private void release() {
        if (!touching) return;
        if (x != tx || y != ty) { x = tx; y = ty; touch(MotionEvent.ACTION_MOVE); }
        touch(MotionEvent.ACTION_UP);
    }

    private void tap(final float fx, final float fy) {
        if (touching) return;
        final long t = SystemClock.uptimeMillis();
        send(t, MotionEvent.ACTION_DOWN, decor.getWidth() * fx, decor.getHeight() * fy);
        main.postDelayed(() -> send(t, MotionEvent.ACTION_UP, decor.getWidth() * fx, decor.getHeight() * fy), 60);
    }

    private void touch(int action) {
        if (action == MotionEvent.ACTION_DOWN) { touching = true; downTime = SystemClock.uptimeMillis(); }
        send(downTime, action, x, y);
        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) touching = false;
    }

    private void send(long down, int action, float px, float py) {
        MotionEvent e = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, px, py, 0);
        e.setSource(InputDevice.SOURCE_TOUCHSCREEN);
        own = true;
        win.getCallback().dispatchTouchEvent(e);
        own = false;
        e.recycle();
    }

    @Override public void doFrame(long ns) {
        if (!running) return;
        Choreographer.getInstance().postFrameCallback(this);
        attach();
        if (!hooked && com.apportable.ui.Window.getKeyWindowDialog() != null) {
            hooked = true;
            String libs = act.getApplicationInfo().nativeLibraryDir;
            try {
                System.load(libs + "/libslugbridge.so");
                hookOk = hook(libs);
            } catch (UnsatisfiedLinkError e) { // the game still starts, without the mod features
                Log.e(PatchActivity.TAG, "bridge", e);
            }
            if (hookOk) configure();
            if (hookOk && bottom != null && bottom.surface != null) setSurface(bottom.surface);
        }
        if (hookOk) for (String e = events(); e != null; e = null) for (String s : e.split(";")) onEvent(s);
        if (hookOk && bottom != null) {
            state(st);
            buttons(btn);
            if (menu() && !touching && !swiping) follow();
            if (battle() && !touching) {
                if (!wasBattle) { moveCell((int) st[7] / 2, (int) st[6] / 2); x = tx; y = ty; }
                else if (col >= 0) moveCell(col, row); // the grid may move or change size
            }
            wasBattle = battle();
            if (!wasBattle) grab = false;
        }
        long now = SystemClock.uptimeMillis();
        float dt = lastFrame == 0 ? 0 : Math.min(50, now - lastFrame) / 1000f, h = decor.getHeight();
        lastFrame = now;
        if ((hatX != 0 || hatY != 0) && !touching && now >= nextRepeat) {
            nextRepeat = now + (menu() ? 2 * REPEAT_MS : REPEAT_MS);
            step(hatX, hatY);
        }
        if (stickX != 0 || stickY != 0) {
            wake();
            target(tx + stickX * h * 1.1f * dt, ty + stickY * h * 1.1f * dt);
            x = tx;
            y = ty;
            if (touching) touch(MotionEvent.ACTION_MOVE);
        } else if (x >= 0 && (x != tx || y != ty)) {
            // gradual movement: the game must see a drag, not a jump
            float max = h * TILE * dt / .07f;
            x += Math.max(-max, Math.min(max, tx - x));
            y += Math.max(-max, Math.min(max, ty - y));
            if (touching) touch(MotionEvent.ACTION_MOVE);
        }
        overlay.postInvalidate();
        if (bottom != null) bottom.panel.invalidate();
    }

    // ---- settings and achievements ----

    /** Runs on the thread of the window that hosts the panel: the bottom one or, on a phone, the game's. */
    private void ui(Runnable r) { if (bottom != null) act.runOnUiThread(r); else win.getDecorView().post(r); }
    private void panelBack() { ui(() -> { if (panel != null) panel.back(); }); }

    private void configure() {
        StringBuilder b = new StringBuilder(";");
        for (String s : mod.earned) b.append(s).append(';');
        config(mod.back, mod.live, b.toString());
    }

    private void onEvent(String e) {
        if (e.startsWith("+")) {
            mod.earned.add(e.substring(1));
            mod.save();
            String t = mod.title(e.substring(1));
            if (t != null) banner(Text.UNLOCKED[mod.lang], t);
        } else if (e.equals("shop")) {
            banner(Text.SHOP[mod.lang], Text.SHOP_WHY[mod.lang]);
        } else ui(() -> openPanel(e.equals("achievements")));
    }

    private void banner(String a, String b) {
        banner = a;
        bannerSub = b;
        bannerEnd = SystemClock.uptimeMillis() + 4000;
    }

    /** Bottom screen on the Thor, over the game on a phone. */
    private void openPanel(boolean trophies) {
        closePanel();
        if (touching) touch(MotionEvent.ACTION_CANCEL);
        panel = new Mod.Panel(bottom != null ? bottom.getContext() : act, mod, trophies, this::configure, this::closePanel);
        ViewGroup to = bottom != null ? (ViewGroup) bottom.panel.getParent() : (ViewGroup) win.getDecorView();
        to.addView(panel, new ViewGroup.LayoutParams(-1, -1));
    }

    private void closePanel() {
        if (panel != null && panel.getParent() != null) ((ViewGroup) panel.getParent()).removeView(panel);
        panel = null;
    }

    private void drawBanner(Canvas c, Paint p, float w, float u) {
        if (banner == null || SystemClock.uptimeMillis() > bannerEnd) return;
        float l = w / 2 - 60 * u, t = 14 * u;
        p.setStyle(Paint.Style.FILL);
        p.setColor(0xf0081630);
        c.drawRoundRect(l, t, l + 120 * u, t + 20 * u, 4 * u, 4 * u, p);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(.8f * u);
        p.setColor(0xffffc400);
        c.drawRoundRect(l, t, l + 120 * u, t + 20 * u, 4 * u, 4 * u, p);
        p.setStyle(Paint.Style.FILL);
        p.setTextAlign(Paint.Align.CENTER);
        p.setTextSize(6 * u);
        c.drawText(banner, w / 2, t + 8 * u, p);
        p.setColor(Color.WHITE);
        p.setTextSize(5 * u);
        c.drawText(bannerSub, w / 2, t + 15.5f * u, p);
    }

    private boolean cursorVisible() {
        return x >= 0 && (touching || SystemClock.uptimeMillis() - lastPad < HIDE_MS);
    }

    /** Frame around the selected button. */
    private void drawFocus(Canvas c, Paint p) {
        for (int i = 0; i < (int) btn[0]; i++) {
            if (Math.hypot(btn[1 + 5 * i] - fx, btn[2 + 5 * i] - fy) > 1) continue;
            float k = decor.getWidth() / st[1], w = (btn[3 + 5 * i] / 2 + 3) * k, h = (btn[4 + 5 * i] / 2 + 3) * k, r = 12 * k;
            p.setStyle(Paint.Style.STROKE);
            p.setColor(Color.BLACK);
            p.setStrokeWidth(4 * k);
            c.drawRoundRect(x - w, y - h, x + w, y + h, r, r, p);
            p.setColor(0xffffc400);
            p.setStrokeWidth(2.2f * k);
            c.drawRoundRect(x - w, y - h, x + w, y + h, r, r, p);
            return;
        }
    }

    private void drawCursor(Canvas c, Paint p, float cx, float cy, float r) {
        p.setStyle(Paint.Style.STROKE);
        p.setColor(Color.BLACK);
        p.setStrokeWidth(r * .22f);
        c.drawCircle(cx, cy, r, p);
        p.setColor(touching || grab ? 0xffffc400 : Color.WHITE);
        p.setStrokeWidth(r * .11f);
        c.drawCircle(cx, cy, r, p);
    }

    private final class Overlay extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        Overlay() { super(act); }
        @Override protected void onDraw(Canvas c) {
            drawBanner(c, p, getWidth(), getHeight() / 100f);
            if (bottom == null && modButton()) drawModButton(c, p, getHeight() / 100f);
            if (panel != null) return;
            if (menu()) {
                if (padUsed && !swiping && btn[0] > 0) drawFocus(c, p);
            } else if (cursorVisible() && !(battle() && onBottom())) drawCursor(c, p, x, y, getHeight() * TILE * .42f);
        }
    }

    /** In battle the grid and slugs exist only on the bottom screen: the cursor goes there. */
    private boolean onBottom() {
        float wx = x * st[1] / decor.getWidth(), wy = (decor.getHeight() - y) * st[2] / decor.getHeight(), m = st[5] * .6f;
        return wx > st[3] - m && wx < st[3] + (st[7] - 1) * st[5] + m && wy > st[4] - m && wy < st[4] + (st[6] - 1) * st[5] + m
                || st[8] > 0 && Math.hypot(st[9 + 2 * nearest(wx, wy)] - wx, st[10 + 2 * nearest(wx, wy)] - wy) < 30;
    }

    // ---- second screen ----

    private void showBottom() {
        if (bottom != null || !"AYN Thor".equals(Build.MODEL)) return;
        DisplayManager dm = act.getSystemService(DisplayManager.class);
        int own = act.getWindowManager().getDefaultDisplay().getDisplayId();
        for (Display d : dm.getDisplays(DisplayManager.DISPLAY_CATEGORY_PRESENTATION)) {
            if (d.getDisplayId() == own) continue;
            try {
                Bottom b = new Bottom(d);
                b.show();
                bottom = b;
            } catch (RuntimeException e) {
                Log.e(PatchActivity.TAG, "second screen", e);
            }
            return;
        }
    }

    private final class Bottom extends Presentation implements SurfaceHolder.Callback {
        Panel panel;
        Surface surface;

        Bottom(Display d) { super(act, d); }

        @Override protected void onCreate(Bundle b) {
            super.onCreate(b);
            FrameLayout f = new FrameLayout(getContext());
            SurfaceView s = new SurfaceView(getContext());
            s.getHolder().addCallback(this);
            panel = new Panel(getContext());
            f.addView(s);
            f.addView(panel);
            setContentView(f);
            getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_FULLSCREEN
                    | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);
            setCancelable(false);
        }

        @Override public void surfaceCreated(SurfaceHolder h) {
            surface = h.getSurface();
            if (hookOk) setSurface(surface);
        }
        @Override public void surfaceChanged(SurfaceHolder h, int f, int w, int hh) {}
        @Override public void surfaceDestroyed(SurfaceHolder h) {
            surface = null;
            if (hookOk) setSurface(null);
        }

        // after a touch below, focus moves to this window: keys must still reach the game
        @Override public boolean dispatchKeyEvent(KeyEvent e) { return win.getCallback().dispatchKeyEvent(e); }
        @Override public boolean dispatchGenericMotionEvent(MotionEvent e) { return win.getCallback().dispatchGenericMotionEvent(e); }
    }

    /** Transparent layer over the game drawing: shows the selected cell and forwards touches on the grid. */
    private final class Panel extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private long down;
        private int reg = -1;

        Panel(Context c) { super(c); }

        @Override protected void onDraw(Canvas c) {
            if (Pad.this.panel != null) return;
            if (modButton()) drawModButton(c, p, getHeight() / 100f);
            slugKeys(c);
            if (!battle() || !padUsed || x < 0 || !onBottom()) return;
            float wx = x * st[1] / decor.getWidth(), wy = (decor.getHeight() - y) * st[2] / decor.getHeight();
            int i = region(wx, wy);
            if (i >= 0) drawCursor(c, p, st[i] + (wx - st[i + 4]) * st[i + 6], st[i + 1] + st[i + 3] - (wy - st[i + 5]) * st[i + 6], st[5] * .45f * st[i + 6]);
        }

        /** Button that fires each slug, next to the slug. */
        private void slugKeys(Canvas c) {
            float k = st[27], r = 9 * k;
            if (!guided() || k <= 0) return;
            p.setTextAlign(Paint.Align.CENTER);
            p.setTextSize(r * 1.05f);
            p.setFakeBoldText(true);
            for (int i = 0; i < SLUG_NAMES.length; i++) {
                int s = slugAt(i);
                if (s < 0) return;
                float cx = st[21] + (st[9 + 2 * s] + 20 - st[25]) * k, cy = st[22] + st[24] - (st[10 + 2 * s] - 20 - st[26]) * k;
                p.setStyle(Paint.Style.FILL);
                p.setColor(0xffff7a1a);
                c.drawCircle(cx, cy, r, p);
                p.setColor(Color.BLACK);
                c.drawCircle(cx, cy, r * .85f, p);
                p.setColor(Color.WHITE);
                c.drawText(SLUG_NAMES[i], cx, cy + r * .38f, p);
            }
        }

        @Override public boolean onTouchEvent(MotionEvent e) {
            int a = e.getActionMasked();
            if (a == MotionEvent.ACTION_POINTER_DOWN || a == MotionEvent.ACTION_POINTER_UP) return true;
            float ex = e.getX(), ey = e.getY();
            if (a == MotionEvent.ACTION_DOWN) {
                if (onModButton(e, getHeight())) { openPanel(false); reg = -1; return true; }
                if (touching) release();
                down = SystemClock.uptimeMillis();
                reg = -1;
                if (battle()) for (int i = 21; i <= 28; i += 7)
                    if (st[i + 6] > 0 && ex >= st[i] && ex < st[i] + st[i + 2]) reg = i;
            }
            if (reg < 0 || st[1] == 0) return true;
            padUsed = false;
            float wx = st[reg + 4] + (ex - st[reg]) / st[reg + 6], wy = st[reg + 5] + (st[reg + 1] + st[reg + 3] - ey) / st[reg + 6];
            send(down, a, winX(wx), winY(wy));
            return true;
        }
    }
}
