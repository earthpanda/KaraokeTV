package com.earthpanda.karaoketv;

import java.util.Arrays;

/** Detect quiet, delayed copies of the same microphone, without delaying the live signal. */
final class VoiceEchoGuard {
    // Keep a downsampled comparison window (3 kHz) in memory, local to this mic.
    private static final int STEP = 16;
    private static final int FRAME = VocalProcessor.FRAMES / STEP;
    private static final int WINDOW = 2 * FRAME;
    private static final int FIRST = 5 * FRAME;
    private static final int LAST = 36 * FRAME;
    private static final int SIZE = LAST + WINDOW;
    // The second copy avoids wrapping inside the correlation loop.
    private final float[] history = new float[2 * SIZE];
    private int cursor;
    private float envelope = 1;

    void reset() {
        Arrays.fill(history, 0);
        cursor = 0;
        envelope = 1;
    }

    void apply(float[] samples) {
        float energy = 0;
        for (int i = 0; i < samples.length; i += STEP) {
            float x = 0;
            for (int j = 0; j < STEP; j++) x += samples[i + j];
            x /= STEP;
            history[cursor] = history[cursor + SIZE] = x;
            if (++cursor == SIZE) cursor = 0;
            energy += x * x;
        }
        // A loud new syllable should always come through, even over a repeated sound.
        float mean = energy / FRAME;
        boolean repeat = mean > .001f * .001f && mean < .045f * .045f &&
                matches(cursor + SIZE - WINDOW);
        float target = repeat ? .12f : 1;
        if (target == 1 && envelope == 1) return;
        float step = (target - envelope) / 120;
        for (int i = 0; i < samples.length; i++) {
            if (i < 120) envelope += step;
            samples[i] *= envelope;
        }
        envelope = target;
    }

    private boolean matches(int now) {
        float current = 0;
        for (int j = 0; j < WINDOW; j++) current += history[now+j] * history[now+j];
        float reference = 0;
        int start = now - LAST;
        for (int j = 0; j < WINDOW; j++) reference += history[start+j] * history[start+j];
        for (int pos = start; pos <= now - FIRST; pos++) {
            // Require a much stronger earlier event. This protects sustained notes
            // and keeps quiet voices at full gain when there is no matching return.
            if (reference > 5 * current) {
                float dot = 0;
                for (int j = 0; j < WINDOW; j++) dot += history[now+j] * history[pos+j];
                if (dot * dot > .78f * .78f * current * reference) return true;
            }
            reference += history[pos+WINDOW] * history[pos+WINDOW] - history[pos] * history[pos];
        }
        return false;
    }
}
