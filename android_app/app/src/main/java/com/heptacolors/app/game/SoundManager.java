package com.heptacolors.app.game;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.SoundPool;

import com.heptacolors.app.R;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * SoundPool wrapper playing all 9 original HeptaColors .wav assets from res/raw.
 */
public class SoundManager {
    private final SoundPool soundPool;
    private final Map<String, Integer> soundIds = new ConcurrentHashMap<>();
    private int chargeStreamId = 0;
    private boolean muted = false;
    private volatile boolean released = false;

    public SoundManager(Context context) {
        AudioAttributes attrs = new AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_GAME)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build();
        soundPool = new SoundPool.Builder()
                .setMaxStreams(6)
                .setAudioAttributes(attrs)
                .build();

        final Context appCtx = context.getApplicationContext();
        new Thread(() -> {
            load(appCtx, "bounce", R.raw.bounce);
            load(appCtx, "hazard", R.raw.hazard_hit);
            load(appCtx, "win", R.raw.level_win);
            load(appCtx, "lose", R.raw.level_lose);
            load(appCtx, "dot", R.raw.green_dot);
            load(appCtx, "launch", R.raw.enter);
            load(appCtx, "click", R.raw.click);
            load(appCtx, "hover", R.raw.hover);
            load(appCtx, "hover_ball", R.raw.hover_ball);
        }, "HeptaSoundLoader").start();
    }

    private void load(Context context, String name, int resId) {
        if (released) return;
        try {
            soundIds.put(name, soundPool.load(context, resId, 1));
        } catch (Exception ignored) {
        }
    }

    public void setMuted(boolean muted) {
        this.muted = muted;
        if (muted) stopCharge();
    }

    public void play(String name) {
        if (muted) return;
        Integer id = soundIds.get(name);
        if (id != null && id > 0) {
            soundPool.play(id, 1f, 1f, 1, 0, 1f);
        }
    }

    public void startCharge() {
        if (muted || chargeStreamId != 0) return;
        Integer id = soundIds.get("launch");
        if (id != null && id > 0) {
            chargeStreamId = soundPool.play(id, 1f, 1f, 1, 0, 1f);
        }
    }

    public void stopCharge() {
        if (chargeStreamId != 0) {
            soundPool.stop(chargeStreamId);
            chargeStreamId = 0;
        }
    }

    public void release() {
        released = true;
        stopCharge();
        soundPool.release();
    }
}
