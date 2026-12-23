package com.dualphone.bridge;

import android.content.Context;
import android.graphics.Color;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.InputDevice;
import android.view.KeyCharacterMap;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.widget.FrameLayout;
import android.widget.TextView;

/**
 * HP 1: permukaan layar penuh yang menangkap mouse dan keyboard fisik lalu meneruskannya ke HP 2.
 * Dipakai di dua tempat: jendela overlay (pemicu tepi layar) dan RemoteControlActivity.
 *
 * Mode relatif (utama): pointer capture. Kursor HP 1 disembunyikan, gerakan mouse menggerakkan kursor
 * virtual dalam koordinat ternormalisasi 0..1 sehingga terasa seperti dual monitor (masuk dari tepi HP 2
 * yang bersebelahan, keluar dengan mendorong mouse melewati tepi asal).
 * Mode absolut (cadangan bila pointer capture ditolak): posisi mouse di layar HP 1 dipetakan proporsional
 * ke layar HP 2; keluar dengan menyentuh tepi keluar atau mengetuk "Keluar" dengan jari.
 *
 * Kerja ini terjadi hanya saat permukaan terlihat; tombol Kembali, ketukan jari pada "Keluar", dan
 * putusnya koneksi selalu mengembalikan kendali ke HP 1.
 */
final class RemoteSurface extends FrameLayout {

    interface Host {
        void onExitRequested(String why);
    }

    private static final long MOVE_INTERVAL_MS = 12L;

    private final RemoteSender sender;
    private final Host host;
    private final String exitEdge;
    private final TextView hint;
    private final TextView exitLabel;
    private final Rect exitRect = new Rect();
    private final float edgePx;

    private float virtX;
    private float virtY;
    private boolean primaryDown;
    private boolean secondaryDown;
    private long lastMoveMs;
    private boolean captured;
    private boolean exited;

    /**
     * @param exitEdge "left" atau "right": tepi tempat mouse keluar kembali ke HP 1
     * @param startNx  posisi awal kursor HP 2 (0 = tepi kiri, 1 = kanan)
     * @param startNy  posisi awal vertikal (0..1)
     */
    RemoteSurface(Context ctx, RemoteSender sender, Host host, String exitEdge, float startNx, float startNy) {
        super(ctx);
        this.sender = sender;
        this.host = host;
        this.exitEdge = "right".equals(exitEdge) ? "right" : "left";
        this.virtX = clamp01(startNx);
        this.virtY = clamp01(startNy);
        this.edgePx = dp(6);

        setBackgroundColor(0x88000000);
        setFocusable(true);
        setFocusableInTouchMode(true);

        hint = new TextView(ctx);
        hint.setTextColor(Color.WHITE);
        hint.setTypeface(Typeface.DEFAULT_BOLD);
        hint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        hint.setGravity(Gravity.CENTER);
        hint.setPadding(dp(16), dp(10), dp(16), dp(10));
        GradientDrawable hb = new GradientDrawable();
        hb.setColor(0xCC1565C0);
        hb.setCornerRadius(dp(12));
        hint.setBackground(hb);
        LayoutParams hp = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT,
                Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        hp.topMargin = dp(48);
        addView(hint, hp);

        exitLabel = new TextView(ctx);
        exitLabel.setText("Keluar");
        exitLabel.setTextColor(Color.WHITE);
        exitLabel.setTypeface(Typeface.DEFAULT_BOLD);
        exitLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        exitLabel.setGravity(Gravity.CENTER);
        exitLabel.setPadding(dp(28), dp(14), dp(28), dp(14));
        GradientDrawable eb = new GradientDrawable();
        eb.setColor(0xCCB00020);
        eb.setCornerRadius(dp(24));
        exitLabel.setBackground(eb);
        LayoutParams ep = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        ep.bottomMargin = dp(72);
        addView(exitLabel, ep);

        updateHint();
    }

    private int dp(int v) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v,
                getResources().getDisplayMetrics()));
    }

    private static float clamp01(float v) {
        return v < 0f ? 0f : (v > 1f ? 1f : v);
    }

    private String edgeName() {
        return "left".equals(exitEdge) ? "kiri" : "kanan";
    }

    private void updateHint() {
        hint.setText(captured
                ? "Mengendalikan HP 2\nDorong mouse melewati tepi " + edgeName() + " untuk kembali ke HP 1"
                : "Mengendalikan HP 2 (mode absolut)\nGerakkan mouse ke tepi " + edgeName()
                        + " atau ketuk Keluar dengan jari");
    }

    // ------------------------------------------------------------------ siklus hidup

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        requestFocus();
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus && !exited) {
            requestFocus();
            try {
                requestPointerCapture();
            } catch (RuntimeException ignored) {
                // Pointer capture ditolak: tetap jalan di mode absolut.
            }
        }
    }

    @Override
    public void onPointerCaptureChange(boolean hasCapture) {
        super.onPointerCaptureChange(hasCapture);
        captured = hasCapture;
        updateHint();
        if (hasCapture && !exited) {
            sender.pointerMove(clamp01(virtX), clamp01(virtY));
        }
    }

    @Override
    protected void onDetachedFromWindow() {
        exited = true;
        try {
            releasePointerCapture();
        } catch (RuntimeException ignored) {
            // Sudah dilepas.
        }
        releaseButtons();
        super.onDetachedFromWindow();
    }

    private void requestExit(String why) {
        if (exited) {
            return;
        }
        exited = true;
        releaseButtons();
        host.onExitRequested(why);
    }

    private void releaseButtons() {
        if (primaryDown) {
            primaryDown = false;
            sender.pointerUp(clamp01(virtX), clamp01(virtY));
        }
        secondaryDown = false;
    }

    // ------------------------------------------------------------------ mouse

    private static boolean isMouse(MotionEvent e) {
        return e.getToolType(0) == MotionEvent.TOOL_TYPE_MOUSE || e.isFromSource(InputDevice.SOURCE_MOUSE);
    }

    private boolean atExitEdge(float x) {
        return "left".equals(exitEdge) ? x <= edgePx : x >= getWidth() - edgePx;
    }

    /** Pemrosesan umum: tombol (tepi naik/turun), gerakan (dibatasi laju), dan roda scroll. */
    private void process(MotionEvent e, float nx, float ny) {
        if (e.getActionMasked() == MotionEvent.ACTION_SCROLL) {
            float v = e.getAxisValue(MotionEvent.AXIS_VSCROLL);
            if (v != 0f) {
                sender.scroll(nx, ny, -v);
            }
            return;
        }
        int bs = e.getButtonState();
        boolean prim = (bs & MotionEvent.BUTTON_PRIMARY) != 0
                && e.getActionMasked() != MotionEvent.ACTION_UP
                && e.getActionMasked() != MotionEvent.ACTION_CANCEL;
        boolean sec = (bs & MotionEvent.BUTTON_SECONDARY) != 0;
        if (prim && !primaryDown) {
            primaryDown = true;
            sender.pointerDown(nx, ny);
        } else if (!prim && primaryDown) {
            primaryDown = false;
            sender.pointerUp(nx, ny);
        } else {
            long t = e.getEventTime();
            if (t - lastMoveMs >= MOVE_INTERVAL_MS) {
                lastMoveMs = t;
                sender.pointerMove(nx, ny);
            }
        }
        if (sec && !secondaryDown) {
            secondaryDown = true;
            sender.keySpecial(Protocol.KEY_BACK);
        } else if (!sec) {
            secondaryDown = false;
        }
    }

    /** Mode relatif (pointer capture). */
    @Override
    public boolean onCapturedPointerEvent(MotionEvent e) {
        if (exited) {
            return true;
        }
        float w = Math.max(1f, getWidth());
        float h = Math.max(1f, getHeight());
        if (e.isFromSource(InputDevice.SOURCE_MOUSE_RELATIVE)) {
            virtX += e.getX() / w;
            virtY += e.getY() / h;
        } else {
            virtX = e.getX() / w;
            virtY = e.getY() / h;
        }
        boolean beyond = "left".equals(exitEdge) ? virtX < -0.03f : virtX > 1.03f;
        if (beyond && !primaryDown) {
            requestExit("Mouse melewati tepi " + edgeName());
            return true;
        }
        virtX = Math.max(-0.03f, Math.min(1.03f, virtX));
        virtY = clamp01(virtY);
        process(e, clamp01(virtX), clamp01(virtY));
        return true;
    }

    /** Mode absolut: hover (tanpa tombol). */
    @Override
    public boolean dispatchGenericMotionEvent(MotionEvent e) {
        if (exited) {
            return true;
        }
        if (isMouse(e)) {
            float x = e.getX();
            int a = e.getActionMasked();
            if ((a == MotionEvent.ACTION_HOVER_MOVE || a == MotionEvent.ACTION_HOVER_ENTER)
                    && !primaryDown && atExitEdge(x)) {
                requestExit("Mouse menyentuh tepi " + edgeName());
                return true;
            }
            float nx = clamp01(x / Math.max(1, getWidth()));
            float ny = clamp01(e.getY() / Math.max(1, getHeight()));
            virtX = nx;
            virtY = ny;
            process(e, nx, ny);
            return true;
        }
        return super.dispatchGenericMotionEvent(e);
    }

    /** Mode absolut: tombol mouse dan seret. Jari hanya dipakai untuk tombol Keluar. */
    @Override
    public boolean dispatchTouchEvent(MotionEvent e) {
        if (exited) {
            return true;
        }
        if (isMouse(e)) {
            float nx = clamp01(e.getX() / Math.max(1, getWidth()));
            float ny = clamp01(e.getY() / Math.max(1, getHeight()));
            virtX = nx;
            virtY = ny;
            process(e, nx, ny);
            return true;
        }
        if (e.getActionMasked() == MotionEvent.ACTION_DOWN) {
            exitLabel.getHitRect(exitRect);
            if (exitRect.contains((int) e.getX(), (int) e.getY())) {
                requestExit("Tombol Keluar");
            }
        }
        return true;
    }

    // ------------------------------------------------------------------ keyboard

    @Override
    public boolean dispatchKeyEvent(KeyEvent e) {
        if (exited) {
            return true;
        }
        int code = e.getKeyCode();
        if (code == KeyEvent.KEYCODE_VOLUME_UP || code == KeyEvent.KEYCODE_VOLUME_DOWN
                || code == KeyEvent.KEYCODE_VOLUME_MUTE || code == KeyEvent.KEYCODE_POWER) {
            return super.dispatchKeyEvent(e);
        }
        if (code == KeyEvent.KEYCODE_BACK) {
            if (e.getAction() == KeyEvent.ACTION_UP) {
                requestExit("Tombol Kembali");
            }
            return true;
        }
        if (e.getAction() != KeyEvent.ACTION_DOWN) {
            return true;
        }
        mapKey(e);
        return true;
    }

    private void mapKey(KeyEvent e) {
        int code = e.getKeyCode();
        if (e.isCtrlPressed()) {
            switch (code) {
                case KeyEvent.KEYCODE_C:
                    sender.keySpecial(Protocol.KEY_COPY);
                    break;
                case KeyEvent.KEYCODE_V:
                    sender.keySpecial(Protocol.KEY_PASTE);
                    break;
                case KeyEvent.KEYCODE_X:
                    sender.keySpecial(Protocol.KEY_CUT);
                    break;
                case KeyEvent.KEYCODE_A:
                    sender.keySpecial(Protocol.KEY_SELECT_ALL);
                    break;
                default:
                    break;
            }
            return;
        }
        switch (code) {
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_NUMPAD_ENTER:
                sender.keySpecial(Protocol.KEY_ENTER);
                return;
            case KeyEvent.KEYCODE_DEL:
                sender.keySpecial(Protocol.KEY_BACKSPACE);
                return;
            case KeyEvent.KEYCODE_FORWARD_DEL:
                sender.keySpecial(Protocol.KEY_DEL_FORWARD);
                return;
            case KeyEvent.KEYCODE_DPAD_UP:
                sender.keySpecial(Protocol.KEY_ARROW_UP);
                return;
            case KeyEvent.KEYCODE_DPAD_DOWN:
                sender.keySpecial(Protocol.KEY_ARROW_DOWN);
                return;
            case KeyEvent.KEYCODE_DPAD_LEFT:
                sender.keySpecial(Protocol.KEY_ARROW_LEFT);
                return;
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                sender.keySpecial(Protocol.KEY_ARROW_RIGHT);
                return;
            case KeyEvent.KEYCODE_TAB:
                sender.keySpecial(Protocol.KEY_TAB);
                return;
            case KeyEvent.KEYCODE_ESCAPE:
                sender.keySpecial(Protocol.KEY_ESCAPE);
                return;
            default:
                break;
        }
        if (e.isAltPressed() || e.isMetaPressed()) {
            return;
        }
        int uc = e.getUnicodeChar();
        if (uc == 0 || (uc & KeyCharacterMap.COMBINING_ACCENT) != 0 || uc < 32 || uc == 127) {
            return;
        }
        sender.keyText(new String(Character.toChars(uc)));
    }
}
