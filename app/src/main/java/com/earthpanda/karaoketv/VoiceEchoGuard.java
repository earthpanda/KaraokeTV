package com.earthpanda.karaoketv;

import java.util.Arrays;

/** Compare incoming voice with the recent speaker mix, without delaying new syllables. */
final class VoiceEchoGuard {
    private static final int STEP = 16; // 48 kHz to 3 kHz for comparison only
    private static final int FRAME = VocalProcessor.FRAMES / STEP;
    private static final int WINDOW = 2 * FRAME;
    private static final int FIRST = 5 * FRAME;
    private static final int LAST = 50 * FRAME;
    private static final int SIZE = LAST + WINDOW;
    private static final float STRONG_ENERGY = FRAME * .16f * .16f;
    private static final float QUIET_POWER = .022f * .022f;
    private static final int STRONG_HOLD = 16; // 160 ms for a softer syllable after a loud vowel

    /** The output thread owns this reference. It contains only the post-limiter voice mix. */
    static final class Playback {
        // Mirror the ring to keep the inner loop contiguous across wraparound.
        private final float[] history = new float[SIZE * 2];
        private int cursor;

        void reset() {
            Arrays.fill(history, 0);
            cursor = 0;
        }

        void append(short[] pcm) {
            for (int i = 0; i < pcm.length; i += STEP) {
                int sum = 0;
                for (int j = 0; j < STEP; j++) sum += pcm[i + j];
                history[cursor] = history[cursor + SIZE] = sum / (32768f * STEP);
                if (++cursor == SIZE) cursor = 0;
            }
        }
    }

    private final float[] recent = new float[WINDOW];
    private final float[] levels = new float[SIZE / FRAME];
    private int tick, matchedDelay;
    private int phraseFrames, strongFramesLeft;
    private float similarity, confidence;
    private float lastPower;
    private float envelope = 1;

    void reset() {
        Arrays.fill(recent, 0);
        Arrays.fill(levels, 0);
        tick = matchedDelay = 0;
        phraseFrames = strongFramesLeft = 0;
        lastPower = 0;
        envelope = 1;
    }

    void skip() {
        Arrays.fill(recent, 0);
        levels[tick] = 0;
        // A missing decoder frame gives no evidence of a pause.
        if (phraseFrames > 0) phraseFrames = Math.min(phraseFrames + 1, levels.length);
        if (strongFramesLeft > 0) strongFramesLeft--;
        if (++tick == levels.length) tick = 0;
        matchedDelay = 0;
        lastPower = 0;
        envelope = 1;
    }

    void apply(float[] samples, Playback playback) {
        System.arraycopy(recent, FRAME, recent, 0, FRAME);
        float energy = 0, inputPower = 0;
        for (int i = 0; i < FRAME; i++) {
            float x = 0;
            for (int j = 0; j < STEP; j++) {
                float sample = samples[i * STEP + j];
                x += sample;
                inputPower += sample * sample;
            }
            x /= STEP;
            recent[FRAME + i] = x;
            energy += x * x;
        }
        float current = energy;
        for (int j = 0; j < FRAME; j++) current += recent[j] * recent[j];
        levels[tick] = current;
        phraseFrames = energy >= FRAME * .012f * .012f ? Math.min(phraseFrames + 1, levels.length) : 0;
        strongFramesLeft = energy > STRONG_ENERGY ? STRONG_HOLD : Math.max(0, strongFramesLeft - 1);
        int lastDelay = matchedDelay;
        matchedDelay = energy > FRAME * .001f * .001f && energy < FRAME * .12f * .12f ?
                findDelay(playback, current) : 0;
        if (++tick == levels.length) tick = 0;
        // A partial match can be a new singer over a return. Preserve that input
        // and only apply the full reduction for a strongly correlated frame.
        if (matchedDelay == 0) confidence = 0;
        else if (Math.abs(matchedDelay - lastDelay) >= FRAME || similarity >= .84f) confidence = similarity;
        else confidence += .45f * (similarity - confidence);
        float evidence = Math.min(confidence, similarity + .08f);
        // Tolerate a brief loss of correlation while the return delay stays stable.
        if (envelope < .4f && Math.abs(matchedDelay - lastDelay) < FRAME)
            evidence += .10f;
        float reduction = Math.max(0, Math.min(1, (evidence - .68f) / .06f));
        // A vowel can correlate with a louder part of itself as its pitch and level
        // vary. Limit the cut to about 1.2 dB only within the same continuous phrase.
        boolean samePhrase = matchedDelay > 0 && matchedDelay < phraseFrames * FRAME;
        if (samePhrase && strongFramesLeft > 0 && current > WINDOW * .035f * .035f) {
            reduction *= .14f;
        }
        float target = 1 - .90f * reduction;
        float previousPower = lastPower;
        lastPower = inputPower;
        if (target == 1 && envelope == 1) return;
        // When the vowel fades, its correlation can disappear before the noise
        // does. Release by about 1 dB per frame on that quiet tail. Use full-band
        // power so a new consonant or a rise after silence can still pass promptly.
        if (target > envelope && inputPower > 0 && inputPower < samples.length * QUIET_POWER
                && inputPower <= 2.5f * previousPower) {
            target = Math.min(target, envelope * 1.12f);
        } else if (samePhrase && target > envelope) {
            target = Math.min(target, envelope * 1.4f);
        }
        int ramp = phraseFrames > 3 && strongFramesLeft > 0 ? samples.length : 120;
        float step = (target - envelope) / ramp;
        for (int i = 0; i < samples.length; i++) {
            if (i < ramp) envelope += step;
            samples[i] *= envelope;
        }
        envelope = target;
    }

    private int findDelay(Playback playback, float current) {
        float[] ref = playback.history;
        // The current input is mixed before this tick's output is written.
        int now = playback.cursor + SIZE - WINDOW + FRAME;
        int start = now - LAST;
        int bestDelay = 0;
        float bestScore = .70f * .70f;
        float energy = 0;
        for (int j = 0; j < WINDOW; j++) energy += ref[start+j] * ref[start+j];
        for (int pos = start; pos <= now - FIRST; pos++) {
            int delay = now - pos;
            // A small change of the transport delay is normal during a phrase.
            boolean tracking = matchedDelay > 0 && Math.abs(delay - matchedDelay) < FRAME;
            if (energy > (tracking ? 3 : 5) * current) {
                // A sustained quiet note can match its own amplified output. Require
                // a drop in mic level, or a return from an otherwise quiet mic.
                int lag = (delay + FRAME / 2) / FRAME;
                float previous = levels[(tick + levels.length - lag) % levels.length];
                if (tracking || previous > 1.6f * current || previous < .15f * current || energy > 30 * current) {
                    float dot = 0;
                    for (int j = 0; j < WINDOW; j++) dot += recent[j] * ref[pos+j];
                    float correlation = dot * dot / (current * energy);
                    float score = tracking ? correlation * 1.35f : correlation;
                    if (score > bestScore) {
                        // A much quieter copy can be distorted by the room and codec.
                        similarity = previous > 9 * current && energy > 45 * current ? correlation * 1.18f : correlation;
                        bestScore = score;
                        bestDelay = delay;
                    }
                }
            }
            energy += ref[pos+WINDOW] * ref[pos+WINDOW] - ref[pos] * ref[pos];
        }
        return bestDelay;
    }
}
