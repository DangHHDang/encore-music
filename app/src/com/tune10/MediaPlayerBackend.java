package com.tune10;

import android.media.AudioManager;
import android.media.MediaPlayer;
import android.os.Handler;
import android.os.Looper;

import java.io.IOException;

/** The system player: plays everything the runtime supports, but the equalizer has no effect on it. */
final class MediaPlayerBackend implements Backend, MediaPlayer.OnPreparedListener,
        MediaPlayer.OnCompletionListener, MediaPlayer.OnErrorListener {
    private final MediaPlayer mp = new MediaPlayer();
    private final String path;
    private final Listener listener;
    private boolean prepared, released;
    private float volume = 1f, gain = 1f;

    MediaPlayerBackend(String path, Listener listener) {
        this.path = path;
        this.listener = listener;
    }

    @Override
    public void prepare() {
        mp.setAudioStreamType(AudioManager.STREAM_MUSIC);
        mp.setOnPreparedListener(this);
        mp.setOnCompletionListener(this);
        mp.setOnErrorListener(this);
        try {
            mp.setDataSource(path);
            mp.prepareAsync();
        } catch (IOException | RuntimeException e) {
            new Handler(Looper.getMainLooper()).post(() -> {
                if (!released) listener.onError(true);
            });
        }
    }

    @Override
    public void onPrepared(MediaPlayer m) {
        prepared = true;
        applyVolume();
        listener.onPrepared();
    }

    @Override
    public void onCompletion(MediaPlayer m) {
        if (prepared) listener.onCompletion();
    }

    @Override
    public boolean onError(MediaPlayer m, int what, int extra) {
        listener.onError(!prepared);
        return true;
    }

    @Override public void start() { if (prepared) mp.start(); }
    @Override public void pause() { if (prepared && mp.isPlaying()) mp.pause(); }
    @Override public void seekTo(long ms) { if (prepared) mp.seekTo((int) ms); }
    @Override public long position() { return prepared ? mp.getCurrentPosition() : 0; }
    @Override public long duration() { return prepared ? Math.max(0, mp.getDuration()) : 0; }
    @Override public boolean appliesFx() { return false; }

    @Override
    public void setVolume(float v) {
        volume = v;
        applyVolume();
    }

    /** The system player cannot go above full volume, so a quiet song stays as it is here; loud ones are cut. */
    @Override
    public void setGain(float g) {
        gain = Math.min(1f, g);
        applyVolume();
    }

    private void applyVolume() {
        if (prepared) mp.setVolume(volume * gain, volume * gain);
    }

    @Override
    public void release() {
        released = true;
        mp.release();
    }
}
