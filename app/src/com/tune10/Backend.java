package com.tune10;

/** Plays one track. PlayerService makes a new one per track and releases it when moving on. */
interface Backend {
    interface Listener {
        void onPrepared();

        void onCompletion();

        /** whilePreparing: the file never started, so another backend may be tried. */
        void onError(boolean whilePreparing);
    }

    /** Opens the file asynchronously; the listener hears onPrepared or onError on the main thread. */
    void prepare();

    void start();

    void pause();

    void seekTo(long ms);

    long position();

    /** 0 when unknown. */
    long duration();

    void setVolume(float v);

    /**
     * Evens this song's loudness out with the others: a linear factor on top of the volume. Before the song is
     * heard it applies at once; while playing it glides there, so a measurement that arrives late is no jolt.
     */
    void setGain(float gain);

    void release();

    /** Whether the equalizer is applied to this playback. */
    boolean appliesFx();
}
