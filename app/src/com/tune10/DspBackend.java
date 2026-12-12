package com.tune10;

import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioTrack;
import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * Decodes with MediaExtractor/MediaCodec, runs the PCM through AudioFx and plays it with AudioTrack,
 * so the equalizer works even though the runtime ignores Android's audio effects.
 * One audio thread does all decoding and writing; the main thread only flips flags under the lock.
 */
final class DspBackend implements Backend, Runnable {
    private static final long TIMEOUT_US = 10_000;
    private static final long STOP = -2;
    /** Time constant of the glide to a new loudness gain, so a late measurement eases in. */
    private static final float GAIN_GLIDE_S = 1.2f;
    /** Highest sample a boosted song may reach (about -0.5 dBFS), and how fast the limiter lets go. */
    private static final float CEILING = 30900f;
    private static final float LIMIT_RELEASE_S = 0.25f;

    private final String path;
    private final AudioFx.Processor fx;
    private final Listener listener;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Object lock = new Object();

    // Guarded by lock.
    private boolean playing, stopRequested, completed;
    private long seekToUs = -1;
    private AudioTrack track;

    private volatile long baseUs;
    /**
     * A seek the audio thread has taken up but not finished (the extractor is still seeking): position()
     * reports it, so the seek bar doesn't flash back to the old spot for that moment.
     */
    private volatile long seekingUs = -1;
    private volatile int rate = 44100;
    private volatile long durationUs;
    private volatile float volume = 1f;
    private volatile float targetGain = 1f;

    // Audio thread only.
    /** The gain applied now (NaN before the first buffer) and the limiter's reduction (1 = none). */
    private float gain = Float.NaN, limit = 1f;
    private int srcChannels = 2, outChannels = 2;
    /** The speed the current AudioTrack was last set to; NaN after a new track, so it is set again. */
    private float appliedSpeed = Float.NaN;
    private long framesWritten;
    private short[] pcm = new short[0];

    DspBackend(String path, AudioFx fx, Listener listener) {
        this.path = path;
        this.fx = fx.newProcessor();
        this.listener = listener;
    }

    // ---- main thread ----

    @Override
    public void prepare() {
        Thread t = new Thread(this, "tune10-audio");
        t.setDaemon(true);
        t.start();
    }

    @Override
    public void start() {
        synchronized (lock) {
            playing = true;
            if (track != null) track.play();
            lock.notifyAll();
        }
    }

    @Override
    public void pause() {
        synchronized (lock) {
            playing = false;
            if (track != null) track.pause();
        }
    }

    @Override
    public void seekTo(long ms) {
        synchronized (lock) {
            seekToUs = Math.max(0, ms) * 1000;
            completed = false;
            // Unblocks a write() waiting on a full buffer, so the audio thread sees the seek.
            if (track != null) {
                track.pause();
                track.flush();
            }
            lock.notifyAll();
        }
    }

    @Override
    public long position() {
        AudioTrack t;
        synchronized (lock) {
            if (seekToUs >= 0) return seekToUs / 1000;
            t = track;
        }
        long seeking = seekingUs;
        if (seeking >= 0) return seeking / 1000;
        long head = 0;
        if (t != null) {
            try {
                head = t.getPlaybackHeadPosition() & 0xFFFFFFFFL;
            } catch (IllegalStateException ignored) { }
        }
        long ms = baseUs / 1000 + head * 1000 / rate;
        long dur = duration();
        return dur > 0 ? Math.min(ms, dur) : ms;
    }

    @Override
    public long duration() {
        return durationUs / 1000;
    }

    @Override
    public void setVolume(float v) {
        volume = v;
        synchronized (lock) {
            if (track != null) track.setStereoVolume(v, v);
        }
    }

    @Override
    public void setGain(float g) {
        targetGain = g;
    }

    @Override
    public void release() {
        synchronized (lock) {
            stopRequested = true;
            if (track != null) {
                track.pause();
                track.flush();
            }
            lock.notifyAll();
        }
    }

    @Override
    public boolean appliesFx() {
        return true;
    }

    // ---- audio thread ----

    @Override
    public void run() {
        android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_AUDIO);
        MediaExtractor ex = null;
        MediaCodec codec = null;
        boolean prepared = false;
        try {
            ex = new MediaExtractor();
            ex.setDataSource(path);
            MediaFormat format = null;
            for (int i = 0; i < ex.getTrackCount(); i++) {
                MediaFormat f = ex.getTrackFormat(i);
                String mime = f.getString(MediaFormat.KEY_MIME);
                if (mime != null && mime.startsWith("audio/")) {
                    ex.selectTrack(i);
                    format = f;
                    break;
                }
            }
            if (format == null) throw new IOException("no audio track");
            String mime = format.getString(MediaFormat.KEY_MIME);
            durationUs = format.containsKey(MediaFormat.KEY_DURATION) ? format.getLong(MediaFormat.KEY_DURATION) : 0;
            // FLAC and WAV come out of the extractor already decoded.
            boolean raw = "audio/raw".equals(mime);
            if (!raw) {
                codec = MediaCodec.createDecoderByType(mime);
                codec.configure(format, null, null, 0);
                codec.start();
            }
            openTrack(format.getInteger(MediaFormat.KEY_SAMPLE_RATE),
                    format.getInteger(MediaFormat.KEY_CHANNEL_COUNT), 0);
            prepared = true;
            main.post(() -> {
                if (!isStopped()) listener.onPrepared();
            });
            if (raw) loopRaw(ex);
            else loopCodec(ex, codec);
        } catch (Throwable t) {
            // Includes a runtime without MediaCodec (NoClassDefFoundError) or without a decoder for this type.
            final boolean whilePreparing = !prepared;
            if (!isStopped()) main.post(() -> {
                if (!isStopped()) listener.onError(whilePreparing);
            });
        } finally {
            if (codec != null) {
                try { codec.stop(); } catch (RuntimeException ignored) { }
                codec.release();
            }
            if (ex != null) ex.release();
            synchronized (lock) {
                if (track != null) track.release();
                track = null;
            }
        }
    }

    private void loopCodec(MediaExtractor ex, MediaCodec codec) throws InterruptedException {
        ByteBuffer[] inputs = codec.getInputBuffers();
        ByteBuffer[] outputs = codec.getOutputBuffers();
        MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
        boolean inputDone = false, outputDone = false;
        long skipUntilUs = -1;
        while (true) {
            long seek = awaitTurn();
            if (seek == STOP) return;
            if (seek >= 0) {
                ex.seekTo(seek, MediaExtractor.SEEK_TO_PREVIOUS_SYNC);
                codec.flush();
                openTrack(rate, srcChannels, seek);
                skipUntilUs = seek; // decode from the sync point but only play from the target
                inputDone = outputDone = false;
                continue;
            }
            if (outputDone) {
                drainOrComplete();
                continue;
            }
            if (!inputDone) {
                int in = codec.dequeueInputBuffer(TIMEOUT_US);
                if (in >= 0) {
                    ByteBuffer b = inputs[in];
                    b.clear();
                    int n = ex.readSampleData(b, 0);
                    if (n < 0) {
                        codec.queueInputBuffer(in, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                        inputDone = true;
                    } else {
                        codec.queueInputBuffer(in, 0, n, ex.getSampleTime(), 0);
                        ex.advance();
                    }
                }
            }
            int out = codec.dequeueOutputBuffer(info, TIMEOUT_US);
            if (out >= 0) {
                if (info.size > 0 && info.presentationTimeUs >= skipUntilUs) {
                    ByteBuffer b = outputs[out];
                    b.position(info.offset);
                    b.limit(info.offset + info.size);
                    play(b);
                }
                codec.releaseOutputBuffer(out, false);
                if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) outputDone = true;
            } else if (out == MediaCodec.INFO_OUTPUT_BUFFERS_CHANGED) {
                outputs = codec.getOutputBuffers();
            } else if (out == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                MediaFormat f = codec.getOutputFormat();
                openTrack(f.getInteger(MediaFormat.KEY_SAMPLE_RATE), f.getInteger(MediaFormat.KEY_CHANNEL_COUNT), -1);
            }
        }
    }

    private void loopRaw(MediaExtractor ex) throws InterruptedException {
        ByteBuffer buf = ByteBuffer.allocate(256 * 1024);
        boolean done = false;
        while (true) {
            long seek = awaitTurn();
            if (seek == STOP) return;
            if (seek >= 0) {
                ex.seekTo(seek, MediaExtractor.SEEK_TO_CLOSEST_SYNC);
                long at = ex.getSampleTime();
                openTrack(rate, srcChannels, at >= 0 ? at : seek);
                done = false;
                continue;
            }
            if (done) {
                drainOrComplete();
                continue;
            }
            buf.clear();
            int n = ex.readSampleData(buf, 0);
            if (n < 0) {
                done = true;
                continue;
            }
            buf.position(0);
            buf.limit(n);
            play(buf);
            ex.advance();
        }
    }

    /** Blocks while paused or finished; returns a pending seek in µs, STOP, or -1 to keep going. */
    private long awaitTurn() throws InterruptedException {
        synchronized (lock) {
            while (!stopRequested && seekToUs < 0 && (!playing || completed)) {
                lock.wait();
                lastHead = -1; // a pause must not look like a stalled track when draining resumes
            }
            if (stopRequested) return STOP;
            long s = seekToUs;
            seekToUs = -1;
            if (s >= 0) seekingUs = s; // cleared by openTrack once the new position is in place
            return s;
        }
    }

    private long lastHead = -1, lastHeadChange;

    /** After the last sample is written, waits for the track to play it out, then reports completion. */
    private void drainOrComplete() throws InterruptedException {
        AudioTrack t;
        synchronized (lock) {
            t = track;
        }
        long head = t == null ? framesWritten : t.getPlaybackHeadPosition() & 0xFFFFFFFFL;
        long now = SystemClock.uptimeMillis();
        if (head != lastHead) {
            lastHead = head;
            lastHeadChange = now;
        }
        // Some tracks stop a few frames short of the end, so a stalled head also counts as finished.
        boolean finished = head >= framesWritten - rate / 50 || now - lastHeadChange > 600;
        if (!finished) {
            Thread.sleep(30);
            return;
        }
        synchronized (lock) {
            completed = true;
        }
        main.post(() -> {
            if (!isStopped()) listener.onCompletion();
        });
    }

    /** Converts, equalizes and writes one buffer of 16-bit PCM. */
    private void play(ByteBuffer b) throws InterruptedException {
        int samples = b.remaining() / 2;
        if (pcm.length < samples) pcm = new short[samples];
        b.order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(pcm, 0, samples);
        if (srcChannels > outChannels) {
            // Surround sources: keep front left/right.
            int frames = samples / srcChannels;
            for (int f = 0; f < frames; f++) {
                pcm[f * 2] = pcm[f * srcChannels];
                pcm[f * 2 + 1] = pcm[f * srcChannels + 1];
            }
            samples = frames * 2;
        }
        applyGain(samples);
        fx.process(pcm, samples, outChannels, rate);
        applySpeed();
        int off = 0;
        while (off < samples) {
            AudioTrack t;
            synchronized (lock) {
                if (stopRequested || seekToUs >= 0) return;
                t = track;
            }
            int w = t.write(pcm, off, samples - off);
            if (w < 0) throw new IllegalStateException("AudioTrack.write " + w);
            if (w == 0) {
                // A full buffer on a paused track: sleep until start, seek or release wakes us, not in a 5 ms loop.
                synchronized (lock) {
                    lock.wait(playing ? 5 : 500);
                }
            }
            off += w;
            framesWritten += w / outChannels;
        }
    }

    /**
     * Plays the track faster or slower, pitch included, by changing its output sample rate. The playback head
     * still counts source frames, so position() stays in song time.
     */
    private void applySpeed() {
        float sp = fx.speed();
        if (sp == appliedSpeed) return;
        appliedSpeed = sp;
        synchronized (lock) {
            if (track == null) return;
            try {
                track.setPlaybackRate(Math.max(1, Math.round(rate * sp)));
            } catch (RuntimeException ignored) {
                // a runtime without rate changes plays at normal speed
            }
        }
    }

    /**
     * Scales the buffer by the loudness gain, gliding towards a new one. A boost can push peaks past full
     * scale, so a peak limiter (instant attack, quick release) holds them under CEILING instead of clipping.
     */
    private void applyGain(int samples) {
        float target = targetGain;
        if (Float.isNaN(gain)) gain = target; // nothing heard yet: start at the right level
        if (gain == 1f && target == 1f && limit == 1f) return;
        int ch = outChannels;
        float glide = 1f / (rate * GAIN_GLIDE_S);
        float release = 1f / (rate * LIMIT_RELEASE_S);
        float g = gain, lim = limit;
        for (int i = 0; i + ch <= samples; i += ch) {
            if (g != target) {
                g += (target - g) * glide;
                if (Math.abs(target - g) < 1e-4f) g = target;
            }
            float peak = 0;
            for (int c = 0; c < ch; c++) peak = Math.max(peak, Math.abs(pcm[i + c] * g));
            if (peak * lim > CEILING) {
                lim = CEILING / peak;
            } else if (lim < 1f) {
                lim += (1f - lim) * release;
                if (lim > 0.9999f) lim = 1f;
            }
            float k = g * lim;
            for (int c = 0; c < ch; c++) {
                float v = pcm[i + c] * k;
                pcm[i + c] = (short) (v > 32767f ? 32767 : v < -32768f ? -32768 : v);
            }
        }
        gain = g;
        limit = lim;
    }

    /**
     * (Re)creates the AudioTrack for a format. startUs >= 0 restarts the clock there (seek);
     * -1 keeps counting from where the old track was (format change mid-stream).
     */
    private void openTrack(int sampleRate, int channels, long startUs) {
        srcChannels = channels;
        outChannels = Math.min(2, Math.max(1, channels));
        int config = outChannels == 1 ? AudioFormat.CHANNEL_OUT_MONO : AudioFormat.CHANNEL_OUT_STEREO;
        int min = AudioTrack.getMinBufferSize(sampleRate, config, AudioFormat.ENCODING_PCM_16BIT);
        int size = Math.max(min * 2, sampleRate * outChannels * 2 / 4); // at least ~250 ms
        AudioTrack t = new AudioTrack(AudioManager.STREAM_MUSIC, sampleRate, config,
                AudioFormat.ENCODING_PCM_16BIT, size, AudioTrack.MODE_STREAM);
        if (t.getState() != AudioTrack.STATE_INITIALIZED) {
            t.release();
            throw new IllegalStateException("AudioTrack not initialized");
        }
        synchronized (lock) {
            // Under the lock, so a setVolume() racing with this can't leave the new track at the old volume.
            t.setStereoVolume(volume, volume);
            AudioTrack old = track;
            if (old != null) {
                if (startUs < 0) {
                    long head = old.getPlaybackHeadPosition() & 0xFFFFFFFFL;
                    baseUs += head * 1_000_000L / rate;
                }
                old.release();
            }
            if (startUs >= 0) baseUs = startUs;
            rate = sampleRate;
            track = t;
            appliedSpeed = Float.NaN;
            framesWritten = 0;
            lastHead = -1;
            if (playing) t.play();
            if (startUs >= 0) seekingUs = -1;
        }
        fx.reset();
    }

    private boolean isStopped() {
        synchronized (lock) {
            return stopRequested;
        }
    }
}
