package io.github.u2yyy.numenshared.core;

public final class SharedProtocol {
    public static final int PROTOCOL_VERSION = 1;
    public static final int MAX_AUDIO_CHUNK_BYTES = 24 * 1024;
    public static final int SAMPLE_RATE = 24_000;
    public static final int MAX_CLIP_SAMPLES = 60 * SAMPLE_RATE;
    public static final int BLOCK_SAMPLES = SAMPLE_RATE / 10;
    public static final int MAX_SENTENCES = 8;
    public static final int SENTENCE_GAP_MS = 250;
    public static final int MAX_RECORDING_BYTES = 480_000;
    public static final int MAX_GLOBAL_BUFFER_BYTES = 8 * 1024 * 1024;
    public static final int MAX_TEXT_UTF8_BYTES = 4096;
    public static final long IDLE_CHUNK_TIMEOUT_MS = 3_000L;
    public static final int MAX_CONCURRENT_STT = 2;
    public static final long MIN_UTTERANCE_INTERVAL_MS = 1_000L;

    public static final byte DELIVERED = 0;
    public static final byte NOT_DELIVERED = 1;
    public static final byte FAILED = 2;

    private SharedProtocol() {}
}
