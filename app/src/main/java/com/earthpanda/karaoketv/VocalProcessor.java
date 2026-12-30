package com.earthpanda.karaoketv;

import java.util.Arrays;

/** Independent dynamics and short room reflections for one decoded mono microphone. */
final class VocalProcessor {
    static final int RATE = 48000;
    static final int FRAMES = RATE / 100;
    private static final int BLOCK = 120;
    private static final float POWER = coefficient(BLOCK, .020);
    private static final float ATTACK = coefficient(BLOCK, .008);
    private static final float RELEASE = coefficient(BLOCK, .038);
    private static final float RECOVER = coefficient(1, .022);
    private static final float BLEND = coefficient(1, .015);
    private float power, gain = 1, ceiling = 1, wet, low, high;
    private final float[] delay = new float[2048];
    private int at;

    private static float coefficient(int samples, double seconds) {
        return (float) (1 - Math.exp(-samples / (RATE * seconds)));
    }

    void reset() {
        gain = ceiling = 1;
        power = wet = low = high = 0;
        Arrays.fill(delay, 0);
        at = 0;
    }

    // Work in short blocks inside the current packet. No lookahead or extra packet delay.
    void process(float[] samples, int room) {
        process(samples, room, false);
    }

    void process(float[] samples, int room, boolean phoneEffects) {
        // Match the level of an already processed uplink without adding another
        // room effect. Limit makeup gain and leave the quiet reverb tail alone.
        float amount = phoneEffects ? 0 : .55f * room / 100;
        double floor = phoneEffects ? .009 : .003;
        double range = phoneEffects ? .021 : .007;
        for (int i = 0; i < FRAMES; i += BLOCK) {
            float energy = 0;
            for (int j = i; j < i + BLOCK; j++) energy += samples[j] * samples[j];
            energy /= BLOCK;
            power += (energy - power) * POWER;
            double rms = Math.sqrt(power);
            double t = Math.max(0, Math.min(1, (rms - floor) / range));
            double level = Math.max(floor, rms);
            double target = phoneEffects
                    ? Math.max(.85, Math.min(2.6, Math.pow(.35 / level, .78)))
                    : dryGain(level);
            float wanted = energy < floor * floor ? 1 : (float) (1 + t * t * (3 - 2 * t) * (target - 1));
            float step = (wanted - gain) * (wanted < gain ? ATTACK : RELEASE) / BLOCK;
            for (int j = i; j < i + BLOCK; j++) {
                gain += step;
                float direct = samples[j] * gain;
                ceiling += (1 - ceiling) * RECOVER;
                if (Math.abs(direct) * ceiling > .78f) ceiling = .78f / Math.abs(direct);
                direct *= ceiling;
                wet += (amount - wet) * BLEND;
                // Band-limit only the reflections. Uneven taps keep the direct voice clear.
                low += .0233f * (direct - low);
                high += .507f * (direct - low - high);
                float tail = .55f * delay[(at - 613) & 2047] + .43f * delay[(at - 997) & 2047]
                        - .36f * delay[(at - 1409) & 2047] + .27f * delay[(at - 1877) & 2047];
                delay[at] = high + tail * .32f;
                at = (at + 1) & 2047;
                samples[j] = limit(direct + wet * tail);
            }
        }
    }

    private static double dryGain(double level) {
        // Keep about 0.8 dB per input dB around normal voice levels. The fourth
        // power bends the curve smoothly toward 0.45 RMS for loud sustained notes.
        double ratio = level / .28;
        double squared = ratio * ratio;
        return Math.min(2.1, 1.75 * Math.pow(.18 / (level * (1 + squared * squared)), .20));
    }

    private static float limit(float sample) {
        float p = Math.abs(sample);
        return p <= .65f ? sample : Math.copySign(.65f + .19f * (float) Math.tanh((p - .65) / .19), sample);
    }
}
