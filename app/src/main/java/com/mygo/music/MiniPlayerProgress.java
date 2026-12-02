package com.mygo.music;

import android.content.Context;
import android.graphics.Color;
import android.view.Gravity;
import android.view.MotionEvent;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;

import java.util.Locale;
import java.util.function.IntConsumer;
import java.util.function.Supplier;

/** Keeps the library player's drag preview independent of the service clock. */
final class MiniPlayerProgress extends LinearLayout {
    private static final int SCALE = 10000;
    final SeekBar bar;
    final TextView time;
    private final Supplier<PlaybackService.Snapshot> snapshot;
    private PlaybackService.Snapshot gesture;
    private boolean scrubbing;
    private int target;

    MiniPlayerProgress(Context context, Supplier<PlaybackService.Snapshot> snapshot, IntConsumer seek) {
        super(context);
        this.snapshot = snapshot;
        setGravity(Gravity.CENTER_VERTICAL);
        bar = new SeekBar(context);
        bar.setMax(SCALE);
        bar.setContentDescription("首页播放进度");
        addView(bar, new LayoutParams(0, LayoutParams.MATCH_PARENT, 1));
        time = new TextView(context);
        time.setTextColor(Color.rgb(206, 194, 217));
        time.setTextSize(10);
        time.setSingleLine();
        time.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        time.setMinWidth(dp(75));
        time.setPadding(dp(2), 0, dp(8), 0);
        addView(time, new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT));

        bar.setOnTouchListener((view, event) -> {
            if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
                scrubbing = false;
                gesture = snapshot.get();
            } else if (event.getActionMasked() == MotionEvent.ACTION_CANCEL) {
                gesture = null;
            }
            return false;
        });
        bar.addOnLayoutChangeListener((view, l, t, r, b, oldL, oldT, oldR, oldB) -> {
            if (r - l != oldR - oldL && gesture != null) cancelPreview();
        });
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onStartTrackingTouch(SeekBar view) {
                scrubbing = true;
                if (seekable(gesture)) target = positionFor(view.getProgress(), gesture.duration);
            }

            @Override public void onProgressChanged(SeekBar view, int progress, boolean fromUser) {
                if (!fromUser) return;
                PlaybackService.Snapshot state = snapshot.get();
                if (scrubbing) {
                    if (sameGesture(state)) {
                        target = positionFor(progress, gesture.duration);
                        showTime(target, gesture.duration);
                    }
                } else if (seekable(state)) {
                    seek.accept(positionFor(progress, state.duration));
                }
            }

            @Override public void onStopTrackingTouch(SeekBar view) {
                boolean commit = scrubbing && sameGesture(snapshot.get());
                scrubbing = false;
                gesture = null;
                if (commit) seek.accept(target);
                render(snapshot.get());
            }
        });
        render(null);
    }

    void cancelPreview() {
        gesture = null;
        render(snapshot.get());
    }

    void render(PlaybackService.Snapshot state) {
        boolean available = seekable(state);
        if (gesture != null && !sameGesture(state)) gesture = null;
        bar.setEnabled(available);
        bar.setSecondaryProgress(available ? Math.max(0, Math.min(100, state.buffered)) * (SCALE / 100) : 0);
        if (scrubbing && gesture != null) return;
        bar.setProgress(available ? (int) (state.position * (long) SCALE / state.duration) : 0);
        String status = state == null ? "" : state.transportStatus();
        if (!status.isEmpty()) setTime(status);
        else if (available) showTime(state.position, state.duration);
        else setTime(state != null && state.live ? "直播" : "");
    }

    private boolean sameGesture(PlaybackService.Snapshot state) {
        return seekable(state) && seekable(gesture) && state.generation == gesture.generation
            && state.uri.equals(gesture.uri) && state.duration == gesture.duration;
    }

    private static boolean seekable(PlaybackService.Snapshot state) {
        return state != null && state.ready && !state.live && !state.uri.isEmpty() && state.duration > 0;
    }

    private static int positionFor(int progress, int duration) {
        return (int) (progress * (long) duration / SCALE);
    }

    private void showTime(int position, int duration) {
        setTime(format(position) + " / " + format(duration));
    }

    private void setTime(String text) {
        if (!text.contentEquals(time.getText())) time.setText(text);
    }

    private static String format(int millis) {
        return String.format(Locale.getDefault(), "%02d:%02d", millis / 60000, millis / 1000 % 60);
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
