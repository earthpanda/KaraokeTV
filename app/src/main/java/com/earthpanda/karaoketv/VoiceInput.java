package com.earthpanda.karaoketv;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;

import static com.earthpanda.karaoketv.VocalProcessor.FRAMES;

/** One 10 ms decoder frame per call. Never retain the decoder's native memory. */
final class VoiceInput {
    private final float[] samples = new float[FRAMES];
    private final VocalProcessor processor = new VocalProcessor();
    private final VoiceEchoGuard echo = new VoiceEchoGuard();
    private final VoiceNoiseGate gate = new VoiceNoiseGate();
    private boolean pending, phoneEffects;
    private float level;
    volatile long frames;

    synchronized void setLevel(double value) {
        if (value == 0 && level != 0) clear();
        level = (float) value;
    }

    synchronized void setPhoneEffects(boolean enabled) {
        if (phoneEffects != enabled) clear();
        phoneEffects = enabled;
    }

    private void clear() {
        pending = false;
        processor.reset();
        echo.reset();
        gate.reset();
        Arrays.fill(samples, 0);
    }

    synchronized boolean receive(ByteBuffer pcm, int bits, int rate, int channels, int count) {
        if (bits != 16 || rate < 8000 || rate > 48000 || count * 100 != rate ||
                (channels != 1 && channels != 2) || pcm.remaining() < count * channels * 2) return false;
        frames++;
        if (level == 0) return true;
        pcm.order(ByteOrder.nativeOrder());
        int start = pcm.position();
        if (channels == 1 && count == FRAMES) {
            for (int i = 0; i < FRAMES; i++) samples[i] = pcm.getShort(start + i * 2) / 32768f;
        } else {
            // The decoder may change sample rate or deliver stereo after negotiation.
            for (int i = 0; i < FRAMES; i++) {
                int pos = i * count, index = pos / FRAMES;
                float t = (pos % FRAMES) / (float) FRAMES;
                int a = start + 2 * channels * index;
                int b = index + 1 < count ? a + 2 * channels : a;
                int first = pcm.getShort(a), second = pcm.getShort(b);
                if (channels == 2) {
                    first += pcm.getShort(a + 2);
                    second += pcm.getShort(b + 2);
                }
                samples[i] = (first + t * (second - first)) / (32768f * channels);
            }
        }
        pending = true;
        return true;
    }

    synchronized boolean mix(float[] sum, int room, VoiceEchoGuard.Playback playback) {
        if (!pending) {
            if (level != 0) {
                echo.skip();
                gate.skip();
            }
            return false;
        }
        pending = false;
        echo.apply(samples, playback);
        gate.apply(samples);
        processor.process(samples, room, phoneEffects);
        for (int i = 0; i < FRAMES; i++) sum[i] += level * samples[i];
        return true;
    }

    static void render(float[] sum, short[] output) {
        for (int i = 0; i < FRAMES; i++) {
            float v = sum[i];
            if (Math.abs(v) > .85f)
                v = Math.copySign(.85f + .14f * (float) Math.tanh((Math.abs(v) - .85f) / .14f), v);
            output[i] = (short) Math.round(v * 32767);
        }
    }
}
