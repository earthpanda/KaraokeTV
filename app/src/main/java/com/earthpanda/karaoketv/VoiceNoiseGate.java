package com.earthpanda.karaoketv;

/** Per-mic downward expander for 10 ms frames, after echo suppression and before makeup gain. */
final class VoiceNoiseGate {
    private static final float INITIAL = .025f; // about -32 dBFS RMS
    private static final float FLOOR = .16f;    // up to 16 dB of attenuation
    private static final int HOLD = 12;
    private static final int ATTACK = VocalProcessor.RATE / 500; // 2 ms, no lookahead
    private static final float RELEASE = 1 - (float) Math.exp(-10.0 / 85);

    private float threshold = INITIAL;
    private float gain = FLOOR;
    private int hold, voiced;

    void reset() {
        threshold = INITIAL;
        gain = FLOOR;
        hold = voiced = 0;
    }

    void skip() {
        voiced = 0;
        if (hold > 0) hold--;
        else gain += (FLOOR - gain) * RELEASE;
    }

    void apply(float[] samples) {
        float power = 0;
        for (float sample : samples) power += sample * sample;
        float rms = (float) Math.sqrt(power / samples.length);

        // Only sustained, clearly audible input can calibrate the threshold.
        // Keep it within -34 to -29 dBFS even after a shout or a long pause.
        if (rms >= threshold) {
            voiced = Math.min(3, voiced + 1);
            if (voiced == 3 && rms >= .04f) {
                float reference = Math.max(.020f, Math.min(.035f, .20f * rms));
                threshold += .02f * (reference - threshold);
            }
            // A single click should not keep background sound open for a full phrase.
            hold = voiced == 3 ? HOLD : Math.max(hold, 2);
        } else {
            voiced = 0;
            // A syllable starting in the last 2 ms can be lost in the frame average.
            // Require a sharp rise, so continuous background noise still stays low.
            if (hold == 0 && power >= ATTACK * threshold * threshold) {
                float tail = 0;
                for (int i = samples.length - ATTACK; i < samples.length; i++)
                    tail += samples[i] * samples[i];
                if (tail > .75f * power && tail >= ATTACK * threshold * threshold) hold = 1;
            }
        }

        float ratio = rms / threshold;
        float target = hold > 0 ? 1 : Math.max(FLOOR, ratio * ratio);
        if (voiced == 0 && hold > 0) hold--;
        if (target == 1 && gain == 1) return;

        // Interpolate in the current frame. Open quickly for consonants, but
        // smooth small fluctuations in quiet input to avoid audible pumping.
        float next = target == 1 ? 1 : gain + (target - gain) * (target > gain ? .35f : RELEASE);
        int ramp = target == 1 ? ATTACK : samples.length;
        float step = (next - gain) / ramp;
        for (int i = 0; i < ramp; i++) {
            gain += step;
            samples[i] *= gain;
        }
        gain = next;
    }
}
