package com.tune10;

import android.app.Notification;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.media.AudioManager;
import android.os.Binder;
import android.os.Handler;
import android.os.IBinder;
import android.os.PowerManager;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class PlayerService extends Service implements AudioManager.OnAudioFocusChangeListener {

    interface Listener {
        void onPlayerChanged();
    }

    static final String ACTION_TOGGLE = "com.tune10.TOGGLE";
    static final String ACTION_NEXT = "com.tune10.NEXT";
    static final String ACTION_PREV = "com.tune10.PREV";
    static final String ACTION_PLAY = "com.tune10.PLAY";
    static final String ACTION_PAUSE = "com.tune10.PAUSE";
    static final int REPEAT_OFF = 0, REPEAT_ALL = 1, REPEAT_ONE = 2;
    private static final int NOTIFICATION_ID = 1;

    final class LocalBinder extends Binder {
        PlayerService service() {
            return PlayerService.this;
        }
    }

    private final LocalBinder binder = new LocalBinder();
    private final Handler handler = new Handler();
    private final ArrayList<Listener> listeners = new ArrayList<>();
    private final Random random = new Random();

    /** Tracks in the order they were queued. */
    private final ArrayList<Track> queue = new ArrayList<>();
    /** Play order: indexes into queue. Identity unless shuffled. */
    private final ArrayList<Integer> order = new ArrayList<>();
    private int pos = -1;
    private boolean shuffle;
    private int repeat = REPEAT_OFF;

    private Backend backend;
    /** The previous track while it fades out under the new one; null outside a crossfade. */
    private Backend fadingOut;
    private long fadeStart;
    private AudioFx fx;
    private PowerManager.WakeLock wakeLock;
    /** Prepare failures of the equalizing backend in a row; after a few, the system player is used directly. */
    private int dspFailures;
    private boolean dspDisabled;
    private boolean prepared, preparing, playWhenReady, resumeOnFocusGain;
    private int pendingSeek = -1;
    private int consecutiveErrors;
    private String lastError;
    private AudioManager audio;
    private boolean noisyRegistered, foreground;

    private final BroadcastReceiver noisy = new BroadcastReceiver() {
        @Override
        public void onReceive(Context c, Intent i) {
            if (AudioManager.ACTION_AUDIO_BECOMING_NOISY.equals(i.getAction())) pause();
        }
    };

    /** Equal-power fade: the sum of the two tracks stays at a steady loudness. */
    private final Runnable fadeStep = new Runnable() {
        @Override
        public void run() {
            if (fadingOut == null) return;
            long ms = Settings.crossfadeMs(PlayerService.this);
            float t = ms <= 0 ? 1f : (android.os.SystemClock.uptimeMillis() - fadeStart) / (float) ms;
            if (t >= 1f) {
                endFade();
                return;
            }
            if (prepared) backend.setVolume((float) Math.sin(t * Math.PI / 2));
            fadingOut.setVolume((float) Math.cos(t * Math.PI / 2));
            handler.postDelayed(this, 40);
        }
    };

    private static final long SLEEP_FADE_MS = 8000;

    /** While playing: crossfade start, play counting and the sleep timer. */
    private final Runnable playTick = new Runnable() {
        @Override
        public void run() {
            maybeStartCrossfade();
            countPlay();
            checkSleep();
            if (playWhenReady) handler.postDelayed(this, 200);
        }
    };

    private boolean countedThisTrack;
    /** Uptime at which the sleep timer pauses playback; 0 when off. */
    private long sleepAt;
    private boolean sleepAfterTrack;

    private final Runnable periodicSave = new Runnable() {
        @Override
        public void run() {
            saveState();
            if (playWhenReady) handler.postDelayed(this, 5000);
        }
    };

    @Override
    public void onCreate() {
        super.onCreate();
        Settings.applyLanguage(this);
        audio = (AudioManager) getSystemService(AUDIO_SERVICE);
        wakeLock = ((PowerManager) getSystemService(POWER_SERVICE))
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "tune10:playback");
        wakeLock.setReferenceCounted(false);
        restore();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return binder;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String a = intent == null ? null : intent.getAction();
        if (ACTION_TOGGLE.equals(a)) toggle();
        else if (ACTION_NEXT.equals(a)) next();
        else if (ACTION_PREV.equals(a)) prev();
        else if (ACTION_PLAY.equals(a)) play();
        else if (ACTION_PAUSE.equals(a)) pause();
        return START_NOT_STICKY;
    }

    @Override
    public void onTaskRemoved(Intent rootIntent) {
        if (!playWhenReady) stopSelf();
    }

    @Override
    public void onDestroy() {
        saveState();
        if (fx != null) fx.flush();
        handler.removeCallbacksAndMessages(null);
        releaseBackend();
        wakeLock.release();
        audio.abandonAudioFocus(this);
        audio.unregisterMediaButtonEventReceiver(new ComponentName(this, MediaButtonReceiver.class));
        setNoisyReceiver(false);
        stopForeground(true);
        super.onDestroy();
    }

    void addListener(Listener l) {
        listeners.add(l);
    }

    void removeListener(Listener l) {
        listeners.remove(l);
    }

    // ---- state ----

    Track current() {
        return pos >= 0 && pos < order.size() ? queue.get(order.get(pos)) : null;
    }

    boolean isPlaying() {
        return playWhenReady;
    }

    boolean isShuffle() {
        return shuffle;
    }

    int repeatMode() {
        return repeat;
    }

    int queuePosition() {
        return pos;
    }

    int queueSize() {
        return order.size();
    }

    /** The queue in play order. */
    List<Track> playOrder() {
        ArrayList<Track> out = new ArrayList<>(order.size());
        for (int i : order) out.add(queue.get(i));
        return out;
    }

    Track upNext() {
        if (order.isEmpty()) return null;
        if (repeat == REPEAT_ONE) return current();
        if (pos + 1 < order.size()) return queue.get(order.get(pos + 1));
        return repeat == REPEAT_ALL ? queue.get(order.get(0)) : null;
    }

    long position() {
        if (prepared) return backend.position();
        return Math.max(pendingSeek, 0);
    }

    long duration() {
        if (prepared && backend.duration() > 0) return backend.duration();
        Track t = current();
        return t == null ? 0 : t.duration;
    }

    boolean isPrepared() {
        return prepared;
    }

    /** Whether the equalizer is heard on the current track (false while on the system player). */
    boolean fxActive() {
        return prepared && backend.appliesFx();
    }

    String takeError() {
        String e = lastError;
        lastError = null;
        return e;
    }

    // ---- queue ----

    /** Plays list from startIndex; with shuffle, startIndex < 0 picks a random first track. */
    void playList(List<Track> list, int startIndex, boolean shuffled) {
        if (list.isEmpty()) return;
        queue.clear();
        queue.addAll(list);
        shuffle = shuffled;
        int first = startIndex >= 0 ? startIndex : (shuffled ? random.nextInt(list.size()) : 0);
        buildOrder(first);
        pos = shuffle ? 0 : first;
        pendingSeek = -1;
        consecutiveErrors = 0;
        saveQueue();
        load(true);
    }

    void playNext(Track t) {
        if (current() == null) {
            playList(Collections.singletonList(t), 0, false);
            return;
        }
        queue.add(t);
        order.add(pos + 1, queue.size() - 1);
        saveQueue();
        changed();
    }

    void addToQueue(Track t) {
        if (current() == null) {
            playList(Collections.singletonList(t), 0, false);
            return;
        }
        queue.add(t);
        order.add(queue.size() - 1);
        saveQueue();
        changed();
    }

    /** Removes the entry at a play-order position; the current track cannot be removed. */
    void removeAt(int orderPos) {
        if (orderPos == pos || orderPos < 0 || orderPos >= order.size()) return;
        order.remove(orderPos);
        if (orderPos < pos) pos--;
        saveQueue();
        changed();
    }

    /**
     * Drops queued tracks that are no longer in the library (deleted, or the card removed).
     * If the current track is gone, playback stops on the next surviving track; an empty queue hides the player.
     */
    void retainOnly(Set<String> paths) {
        ArrayList<Track> keptQueue = new ArrayList<>();
        ArrayList<Integer> keptOrder = new ArrayList<>();
        HashMap<Integer, Integer> remap = new HashMap<>();
        int newPos = -1, keptBefore = 0;
        for (int i = 0; i < order.size(); i++) {
            int qi = order.get(i);
            Track t = queue.get(qi);
            if (!paths.contains(t.path)) continue;
            Integer ni = remap.get(qi);
            if (ni == null) {
                ni = keptQueue.size();
                keptQueue.add(t);
                remap.put(qi, ni);
            }
            if (i == pos) newPos = keptOrder.size();
            if (i < pos) keptBefore++;
            keptOrder.add(ni);
        }
        if (keptOrder.size() == order.size()) return;

        boolean currentGone = current() != null && newPos < 0;
        if (currentGone) {
            pause();
            releaseBackend();
            pendingSeek = -1;
            newPos = keptOrder.isEmpty() ? -1 : Math.min(keptBefore, keptOrder.size() - 1);
        }
        queue.clear();
        queue.addAll(keptQueue);
        order.clear();
        order.addAll(keptOrder);
        pos = newPos;
        saveQueue();
        onPlayStateChanged();
    }

    void jumpTo(int orderPos) {
        if (orderPos < 0 || orderPos >= order.size()) return;
        pos = orderPos;
        pendingSeek = -1;
        load(true);
    }

    void toggleShuffle() {
        Track cur = current();
        int curIndex = cur == null ? -1 : order.get(pos);
        // Rebuild from the entries still in the queue, keeping removed ones out.
        ArrayList<Integer> live = new ArrayList<>(order);
        Collections.sort(live);
        shuffle = !shuffle;
        order.clear();
        if (shuffle) {
            if (curIndex >= 0) live.remove(Integer.valueOf(curIndex));
            Collections.shuffle(live, random);
            if (curIndex >= 0) order.add(curIndex);
            order.addAll(live);
            pos = curIndex >= 0 ? 0 : -1;
        } else {
            order.addAll(live);
            pos = curIndex >= 0 ? order.indexOf(curIndex) : -1;
        }
        saveQueue();
        changed();
    }

    void cycleRepeat() {
        repeat = (repeat + 1) % 3;
        saveState();
        changed();
    }

    private void buildOrder(int first) {
        order.clear();
        for (int i = 0; i < queue.size(); i++) order.add(i);
        if (shuffle) {
            order.remove(Integer.valueOf(first));
            Collections.shuffle(order, random);
            order.add(0, first);
        }
    }

    // ---- transport ----

    void toggle() {
        if (playWhenReady) pause();
        else play();
    }

    private boolean requestFocus() {
        if (audio.requestAudioFocus(this, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN)
                != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
            return false;
        }
        audio.registerMediaButtonEventReceiver(new ComponentName(this, MediaButtonReceiver.class));
        return true;
    }

    void play() {
        if (current() == null || !requestFocus()) return;
        if (sleepAt > 0 && sleepRemaining() == 0) sleepAt = 0; // expired while paused
        playWhenReady = true;
        if (prepared) {
            backend.setVolume(1f);
            backend.start();
        } else if (!preparing) {
            load(true);
            return;
        }
        onPlayStateChanged();
    }

    void pause() {
        pauseInternal();
        resumeOnFocusGain = false;
        audio.abandonAudioFocus(this);
    }

    private void pauseInternal() {
        playWhenReady = false;
        endFade();
        if (prepared) backend.pause();
        onPlayStateChanged();
    }

    void next() {
        advance(true);
    }

    void prev() {
        if (position() > 3000) {
            seekTo(0);
            return;
        }
        prevTrack();
    }

    /** The previous song even if this one has played a while (a swipe means "that song", not "restart"). */
    void prevTrack() {
        if (pos <= 0 && repeat != REPEAT_ALL) {
            seekTo(0);
            return;
        }
        pos = pos > 0 ? pos - 1 : order.size() - 1;
        pendingSeek = -1;
        load(playWhenReady);
    }

    void seekTo(long ms) {
        endFade();
        if (prepared) backend.seekTo(ms);
        else pendingSeek = (int) ms;
        saveState();
        changed();
    }

    private void advance(boolean byUser) {
        if (order.isEmpty()) return;
        if (!byUser && sleepAfterTrack) {
            // "Stop after this song": line up the next one, paused.
            sleepAfterTrack = false;
            int next = autoNextPosition();
            if (next >= 0) pos = next;
            pendingSeek = -1;
            audio.abandonAudioFocus(this);
            load(false);
            return;
        }
        if (!byUser && repeat == REPEAT_ONE) {
            pendingSeek = -1;
            load(true);
            return;
        }
        pendingSeek = -1;
        if (pos + 1 < order.size()) {
            pos++;
            load(byUser ? playWhenReady : true);
        } else if (repeat == REPEAT_ALL || byUser) {
            pos = 0;
            load(byUser ? playWhenReady : true);
        } else {
            // End of the queue: rewind to the start and stop.
            pos = 0;
            load(false);
        }
    }

    AudioFx fx() {
        if (fx == null) fx = new AudioFx(this);
        return fx;
    }

    /** Next play-order position for an automatic advance, or -1 when playback would stop. */
    private int autoNextPosition() {
        if (repeat == REPEAT_ONE || order.isEmpty()) return -1;
        if (pos + 1 < order.size()) return pos + 1;
        return repeat == REPEAT_ALL ? 0 : -1;
    }

    /** A play counts once the track has been heard for 30 s or half its length. */
    private void countPlay() {
        if (countedThisTrack || !prepared || !playWhenReady) return;
        long dur = duration();
        long need = dur > 0 ? Math.min(30000, dur / 2) : 30000;
        if (backend.position() < need) return;
        countedThisTrack = true;
        Track t = current();
        if (t != null) UserData.get(this).recordPlay(t.path);
    }

    /** minutes > 0 sets a timer, 0 turns it off, -1 stops at the end of the current track. */
    void setSleepTimer(int minutes) {
        sleepAt = minutes > 0 ? android.os.SystemClock.uptimeMillis() + minutes * 60_000L : 0;
        sleepAfterTrack = minutes < 0;
        if (prepared && fadingOut == null) backend.setVolume(1f);
        changed();
    }

    /** Milliseconds until the sleep timer pauses playback, or 0 when it is off. */
    long sleepRemaining() {
        return sleepAt > 0 ? Math.max(0, sleepAt - android.os.SystemClock.uptimeMillis()) : 0;
    }

    boolean sleepsAfterTrack() {
        return sleepAfterTrack;
    }

    /** Fades out over the last seconds, then pauses. */
    private void checkSleep() {
        if (sleepAt == 0 || !playWhenReady) return;
        long left = sleepAt - android.os.SystemClock.uptimeMillis();
        if (left > SLEEP_FADE_MS) return;
        if (left <= 0) {
            sleepAt = 0;
            pause();
            return;
        }
        if (prepared && fadingOut == null) backend.setVolume(left / (float) SLEEP_FADE_MS);
    }

    private void maybeStartCrossfade() {
        if (!playWhenReady || !prepared || fadingOut != null || sleepAfterTrack) return;
        long ms = Settings.crossfadeMs(this);
        if (ms <= 0) return;
        long dur = backend.duration();
        // Short tracks would spend most of their length fading.
        if (dur <= 0 || dur < ms * 3 || dur - backend.position() > ms) return;
        int next = autoNextPosition();
        if (next < 0) return;
        // The old backend keeps playing (its callbacks are now ignored) while the next one starts silent.
        fadingOut = backend;
        backend = null;
        prepared = false;
        pos = next;
        pendingSeek = -1;
        consecutiveErrors = 0;
        preparing = true;
        openBackend(current(), !dspDisabled);
        saveState();
        onPlayStateChanged();
    }

    /** Stops any fade at once: the outgoing track is dropped and the current one goes to full volume. */
    private void endFade() {
        handler.removeCallbacks(fadeStep);
        if (fadingOut != null) {
            fadingOut.release();
            fadingOut = null;
        }
        if (prepared && backend != null) backend.setVolume(1f);
    }

    private void releaseBackend() {
        endFade();
        if (backend != null) backend.release();
        backend = null;
        prepared = false;
        preparing = false;
    }

    private void load(boolean play) {
        Track t = current();
        if (t == null) return;
        if (play && !requestFocus()) play = false;
        releaseBackend();
        preparing = true;
        playWhenReady = play;
        openBackend(t, !dspDisabled);
        saveState();
        onPlayStateChanged();
    }

    /** Tries the equalizing backend first; if it cannot open the file, the system player takes over. */
    private void openBackend(Track t, boolean dsp) {
        countedThisTrack = false;
        Callbacks cb = new Callbacks(t);
        backend = dsp ? new DspBackend(t.path, fx(), cb) : new MediaPlayerBackend(t.path, cb);
        cb.owner = backend;
        backend.prepare();
        applyLoudness(backend, t);
    }

    // ---- even volume ----

    /** Songs are brought to this loudness (what YouTube and Spotify play at). */
    private static final float TARGET_LUFS = -14f;
    /** A quiet song is raised at most this much: more would lean on the limiter. Loud ones may drop further. */
    private static final float MAX_BOOST_DB = 4f, MAX_CUT_DB = 12f;

    static float gainFor(float lufs) {
        if (Float.isNaN(lufs)) return 1f;
        float db = Math.max(-MAX_CUT_DB, Math.min(MAX_BOOST_DB, TARGET_LUFS - lufs));
        return (float) Math.pow(10, db / 20);
    }

    /**
     * Sets b's gain from its song's measured loudness, or back to 1 with even volume off. A song not measured
     * yet starts at 1 and glides to its level once the measurement (a second or two) is done.
     */
    private void applyLoudness(final Backend b, Track t) {
        if (!Settings.evenVolume(this)) {
            b.setGain(1f);
            return;
        }
        Waveform.get(this).loudness(t.path, (path, lufs) -> {
            if (b == backend || b == fadingOut) b.setGain(gainFor(lufs));
        });
    }

    /** The even-volume setting changed: applies it to the song playing now. */
    void evenVolumeChanged() {
        Track t = current();
        if (backend != null && t != null) applyLoudness(backend, t);
    }

    /** Measures the next song while this one plays, so it starts at its own level rather than gliding there. */
    private void measureUpNext() {
        Track next = upNext();
        if (next != null && Settings.evenVolume(this)) {
            Waveform.get(this).prepare(Collections.singletonList(next.path));
        }
    }

    /** Routes one backend's events to the service, ignoring them once that backend is replaced. */
    private final class Callbacks implements Backend.Listener {
        final Track track;
        Backend owner;

        Callbacks(Track track) {
            this.track = track;
        }

        @Override
        public void onPrepared() {
            if (owner != backend) return;
            if (owner instanceof DspBackend) dspFailures = 0;
            PlayerService.this.onPrepared();
        }

        @Override
        public void onCompletion() {
            if (owner != backend || !prepared) return;
            advance(false);
        }

        @Override
        public void onError(boolean whilePreparing) {
            if (owner != backend) return;
            if (whilePreparing && owner instanceof DspBackend) {
                if (++dspFailures >= 3) dspDisabled = true; // this runtime can't decode for us; stop trying
                owner.release();
                openBackend(track, false);
                return;
            }
            onPlaybackError();
        }
    }

    private void onPrepared() {
        preparing = false;
        prepared = true;
        consecutiveErrors = 0;
        if (pendingSeek > 0) backend.seekTo(pendingSeek);
        pendingSeek = -1;
        if (playWhenReady && fadingOut != null) {
            backend.setVolume(0f);
            backend.start();
            fadeStart = android.os.SystemClock.uptimeMillis();
            handler.removeCallbacks(fadeStep);
            handler.post(fadeStep);
        } else if (playWhenReady) {
            endFade();
            backend.setVolume(1f);
            backend.start();
        } else {
            endFade();
        }
        measureUpNext();
        onPlayStateChanged();
    }

    private void onPlaybackError() {
        releaseBackend();
        Track t = current();
        lastError = L.t("Không phát được: ", "Cannot play:") + (t == null ? "?" : t.fileName());
        consecutiveErrors++;
        if (consecutiveErrors < Math.min(order.size(), 8)) {
            handler.post(() -> advance(false));
        } else {
            consecutiveErrors = 0;
            playWhenReady = false;
            onPlayStateChanged();
        }
    }

    @Override
    public void onAudioFocusChange(int change) {
        switch (change) {
            case AudioManager.AUDIOFOCUS_LOSS:
                pause();
                break;
            case AudioManager.AUDIOFOCUS_LOSS_TRANSIENT:
                if (playWhenReady) {
                    resumeOnFocusGain = true;
                    pauseInternal();
                }
                break;
            case AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK:
                if (prepared) backend.setVolume(0.2f);
                break;
            case AudioManager.AUDIOFOCUS_GAIN:
                if (prepared) backend.setVolume(1f);
                if (resumeOnFocusGain) {
                    resumeOnFocusGain = false;
                    play();
                }
                break;
        }
    }

    // ---- notification, receivers, listeners ----

    private void onPlayStateChanged() {
        // Started (not only bound) while playing, so music outlives the activity.
        if (playWhenReady) startService(new Intent(this, PlayerService.class));
        // The audio thread decodes in software, so the CPU must stay awake while playing.
        if (playWhenReady) wakeLock.acquire();
        else wakeLock.release();
        setNoisyReceiver(playWhenReady);
        updateNotification();
        handler.removeCallbacks(periodicSave);
        handler.removeCallbacks(playTick);
        if (playWhenReady) {
            handler.postDelayed(periodicSave, 5000);
            handler.postDelayed(playTick, 200);
        } else {
            saveState();
        }
        changed();
    }

    private void changed() {
        for (Listener l : new ArrayList<>(listeners)) l.onPlayerChanged();
    }

    private void setNoisyReceiver(boolean on) {
        if (on == noisyRegistered) return;
        if (on) registerReceiver(noisy, new IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY));
        else unregisterReceiver(noisy);
        noisyRegistered = on;
    }

    private PendingIntent serviceIntent(String action, int requestCode) {
        Intent i = new Intent(this, PlayerService.class).setAction(action);
        return PendingIntent.getService(this, requestCode, i, PendingIntent.FLAG_UPDATE_CURRENT);
    }

    /** The notification shows the artist, or "unknown artist" in the chosen language. */
    void languageChanged() {
        if (current() != null) updateNotification();
    }

    private void updateNotification() {
        Track t = Library.get(this).resolve(current());
        if (t == null) {
            stopForeground(true);
            foreground = false;
            // The paused notification was posted with notify(), which stopForeground does not remove.
            ((android.app.NotificationManager) getSystemService(NOTIFICATION_SERVICE)).cancel(NOTIFICATION_ID);
            return;
        }
        Intent open = new Intent(this, MainActivity.class)
                .setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra(MainActivity.EXTRA_NOW_PLAYING, true);
        Notification n = new Notification.Builder(this)
                .setSmallIcon(playWhenReady ? android.R.drawable.ic_media_play : android.R.drawable.ic_media_pause)
                .setContentTitle(t.title)
                .setContentText(t.artistOrUnknown())
                .setContentIntent(PendingIntent.getActivity(this, 0, open, PendingIntent.FLAG_UPDATE_CURRENT))
                .setOngoing(playWhenReady)
                .setShowWhen(false)
                .addAction(android.R.drawable.ic_media_previous, "", serviceIntent(ACTION_PREV, 1))
                .addAction(playWhenReady ? android.R.drawable.ic_media_pause : android.R.drawable.ic_media_play, "",
                        serviceIntent(ACTION_TOGGLE, 2))
                .addAction(android.R.drawable.ic_media_next, "", serviceIntent(ACTION_NEXT, 3))
                .build();
        if (playWhenReady) {
            startForeground(NOTIFICATION_ID, n);
            foreground = true;
        } else {
            if (foreground) stopForeground(false);
            foreground = false;
            ((android.app.NotificationManager) getSystemService(NOTIFICATION_SERVICE)).notify(NOTIFICATION_ID, n);
        }
    }

    // ---- persistence ----

    private SharedPreferences prefs() {
        return getSharedPreferences("player", MODE_PRIVATE);
    }

    private void saveState() {
        prefs().edit()
                .putInt("pos", pos)
                .putLong("position", position())
                .putBoolean("shuffle", shuffle)
                .putInt("repeat", repeat)
                .apply();
    }

    /**
     * Writes queue files one after another, off the main thread. Static, so a service created again in the
     * same process still waits behind the last instance's write.
     */
    private static final ExecutorService DISK = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "queue-save");
        t.setDaemon(true);
        return t;
    });

    /** Bumped on every change to the queue or its order, so a screen can tell those from a play/pause. */
    private int queueVersion;

    int queueVersion() {
        return queueVersion;
    }

    /** queue.tsv: one track per line (path, title, artist, album, duration), then the play order. */
    private void saveQueue() {
        queueVersion++;
        // Snapshot on the main thread (the queue is only changed here); write on DISK.
        StringBuilder sb = new StringBuilder(queue.size() * 120 + 16);
        for (Track t : queue) {
            sb.append(t.path).append('\t').append(nz(t.title)).append('\t').append(nz(t.artist)).append('\t')
                    .append(nz(t.album)).append('\t').append(t.duration).append('\n');
        }
        sb.append("#order");
        for (int i : order) sb.append('\t').append(i);
        sb.append('\n');
        final String text = sb.toString();
        final File f = new File(getFilesDir(), "queue.tsv");
        DISK.execute(() -> writeAtomically(f, text));
        saveState();
    }

    /** Writes a temporary file and renames it over f, so a crash mid-write never leaves half a queue. */
    private static void writeAtomically(File f, String text) {
        File tmp = new File(f.getPath() + ".tmp");
        Writer w = null;
        try {
            w = new OutputStreamWriter(new FileOutputStream(tmp), "UTF-8");
            w.write(text);
            w.close();
            w = null;
            if (!tmp.renameTo(f)) tmp.delete();
        } catch (IOException e) {
            tmp.delete();
        } finally {
            if (w != null) try { w.close(); } catch (IOException ignored) { }
        }
    }

    private static String nz(String s) {
        return s == null ? "" : s.replace('\t', ' ').replace('\n', ' ');
    }

    private void restore() {
        File f = new File(getFilesDir(), "queue.tsv");
        if (!f.exists()) return;
        BufferedReader r = null;
        try {
            r = new BufferedReader(new InputStreamReader(new FileInputStream(f), "UTF-8"));
            String line;
            while ((line = r.readLine()) != null) {
                String[] p = line.split("\t", -1);
                if (p[0].equals("#order")) {
                    for (int i = 1; i < p.length; i++) {
                        int idx = Integer.parseInt(p[i]);
                        if (idx >= 0 && idx < queue.size()) order.add(idx);
                    }
                } else if (p.length >= 5) {
                    Track t = new Track(p[0]);
                    t.title = p[1].isEmpty() ? null : p[1];
                    t.artist = p[2].isEmpty() ? null : p[2];
                    t.album = p[3].isEmpty() ? null : p[3];
                    t.duration = Long.parseLong(p[4]);
                    t.fillFromFileName();
                    queue.add(t);
                }
            }
        } catch (IOException | RuntimeException e) {
            queue.clear();
            order.clear();
        } finally {
            if (r != null) try { r.close(); } catch (IOException ignored) { }
        }
        SharedPreferences sp = prefs();
        shuffle = sp.getBoolean("shuffle", false);
        repeat = sp.getInt("repeat", REPEAT_OFF);
        pos = Math.min(sp.getInt("pos", 0), order.size() - 1);
        long saved = sp.getLong("position", 0);
        pendingSeek = saved > 0 ? (int) saved : -1;
    }
}
