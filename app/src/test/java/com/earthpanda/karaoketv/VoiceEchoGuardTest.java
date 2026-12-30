package com.earthpanda.karaoketv;

import java.util.Arrays;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import org.junit.Test;

import static com.earthpanda.karaoketv.VocalProcessor.FRAMES;
import static org.junit.Assert.*;

public class VoiceEchoGuardTest {
    private static float syllable(int sample) {
        double t = sample / 48000.0;
        double phase = 2 * Math.PI * (190 * t + 670 * t * t);
        return (float) (.12 * Math.sin(phase) + .05 * Math.sin(phase * 2) + .025 * Math.sin(phase * 3));
    }

    // A short phrase followed by either an attenuated return or a different, quiet note.
    private static double secondPhrase(int lagMs, boolean echo, boolean reset) {
        int start = lagMs * 48;
        float[] sequence = new float[FRAMES * 70], packet = new float[FRAMES];
        short[] speaker = new short[FRAMES];
        VoiceEchoGuard.Playback playback = new VoiceEchoGuard.Playback();
        for (int i = 0; i < 8 * FRAMES; i++) {
            sequence[i] = syllable(i);
            sequence[start + i] = echo ?
                    .18f * syllable(i) + .025f * syllable(Math.max(0, i - 27)) :
                    (float) (.02 * Math.sin(2 * Math.PI * 533 * i / 48000));
        }
        VoiceEchoGuard guard = new VoiceEchoGuard();
        double before = 0, after = 0;
        for (int n = 0; n < sequence.length; n += FRAMES) {
            if (reset && n == FRAMES * 9) {
                guard.reset();
                playback.reset();
            }
            System.arraycopy(sequence, n, packet, 0, FRAMES);
            guard.apply(packet, playback);
            VoiceInput.render(packet, speaker);
            playback.append(speaker);
            for (int i = 0; i < FRAMES; i++) {
                if (n + i < start) {
                    assertEquals(sequence[n+i], packet[i], 0);
                } else {
                    before += sequence[n+i] * sequence[n+i];
                    after += packet[i] * packet[i];
                }
            }
        }
        return 10 * Math.log10(after / before);
    }

    @Test public void quietReturnsAreReducedButNewNotesArePreserved() {
        for (int ms : new int[]{100, 147, 203, 257, 333, 398, 470}) {
            assertTrue(secondPhrase(ms, true, false) < -10);
            assertEquals(0, secondPhrase(ms, false, false), .2);
        }
    }

    @Test public void resettingAndExpirationDiscardOldReferences() {
        assertEquals(0, secondPhrase(160, true, true), .001);
        assertEquals(0, secondPhrase(600, true, false), .001);
    }

    @Test public void equallyStrongRepetitionsAndSeparateMicsPassUnchanged() {
        VoiceEchoGuard a = new VoiceEchoGuard(), b = new VoiceEchoGuard();
        VoiceEchoGuard.Playback playback = new VoiceEchoGuard.Playback();
        short[] speaker = new short[FRAMES];
        float[] packet = new float[FRAMES];
        for (int n = 0; n < 70; n++) {
            for (int i = 0; i < FRAMES; i++) packet[i] = .2f * syllable(i);
            float[] copy = Arrays.copyOf(packet, FRAMES);
            a.apply(packet, playback);
            assertArrayEquals(copy, packet, 0);
            for (int i = 0; i < FRAMES; i++) copy[i] *= .25f;
            float[] quiet = copy.clone();
            b.apply(copy, playback);
            assertArrayEquals(quiet, copy, 0);
            VoiceInput.render(packet, speaker);
            playback.append(speaker);
        }
    }

    @Test public void varyingVowelDoesNotTriggerDeepCutsInEitherMode() {
        for (boolean effects : new boolean[]{false, true}) {
            VoiceInput mic = new VoiceInput(), control = new VoiceInput();
            mic.setPhoneEffects(effects);
            control.setPhoneEffects(effects);
            mic.setLevel(1);
            control.setLevel(1);
            VoiceEchoGuard.Playback playback = new VoiceEchoGuard.Playback();
            VoiceEchoGuard.Playback silent = new VoiceEchoGuard.Playback();
            ByteBuffer input = ByteBuffer.allocate(FRAMES * 2).order(ByteOrder.nativeOrder());
            float[] mix = new float[FRAMES];
            short[] pcm = new short[FRAMES];
            double previousDb = 0;
            for (int frame = 0; frame < 400; frame++) {
                // Both inputs get the same continuous vowel with pitch and level changes.
                // Only the detector sees the loudspeaker reference. No sound leaks back.
                input.clear();
                for (int i = 0; i < FRAMES; i++) {
                    double t = (frame * FRAMES + i) / 48000.0;
                    double p = 2 * Math.PI * (207 * t + 1.7 * Math.sin(7 * t) + .4 * Math.sin(23 * t));
                    double vowel = 1.16 * Math.sin(p) + .61 * Math.sin(2 * p)
                            + .45 * Math.sin(3 * p) + .27 * Math.cos(4 * p);
                    double gain = .065 + .135 * Math.pow(.5 + .5 * Math.cos(8 * Math.PI * t), 1.25);
                    input.putShort((short) Math.round(32767 * vowel * gain));
                }
                input.flip();
                double reference = outputEnergy(control, silent, input, mix, pcm);
                double actual = outputEnergy(mic, playback, input, mix, pcm);
                playback.append(pcm);
                if (reference == 0) continue;
                double db = 10 * Math.log10(actual / reference);
                assertEquals("level at frame " + frame, 0, db, 3);
                assertEquals("change at frame " + frame, previousDb, db, 3);
                previousDb = db;
            }
        }
    }

    @Test public void fadingVowelDoesNotBringUpBackgroundNoiseBetweenSyllables() {
        for (boolean effects : new boolean[]{false, true}) {
            VoiceInput mic = new VoiceInput();
            mic.setPhoneEffects(effects);
            mic.setLevel(1);
            VoiceEchoGuard.Playback playback = new VoiceEchoGuard.Playback();
            ByteBuffer input = ByteBuffer.allocate(FRAMES * 2).order(ByteOrder.nativeOrder());
            float[] mix = new float[FRAMES];
            short[] pcm = new short[FRAMES];
            java.util.Random noise = new java.util.Random(139);
            double previous = 0;
            // The vowel fades over 120 ms. Only low, steady noise remains until
            // the microphone closes. There is no loudspeaker leakage in this case.
            for (int frame = 0; frame < 94; frame++) {
                input.clear();
                for (int i = 0; i < FRAMES; i++) {
                    double t = (frame * FRAMES + i) / 48000.0;
                    double p = 2 * Math.PI * 179 * t;
                    double x = Math.min(1, Math.max(0, (.82 - t) / .12));
                    double vowel = Math.sin(p) + .5 * Math.sin(2 * p) + .3 * Math.sin(3 * p);
                    double sample = .24 * x * x * (3 - 2 * x) * vowel + .034 * (noise.nextDouble() - .5);
                    input.putShort((short) Math.round(32767 * sample));
                }
                input.flip();
                double energy = outputEnergy(mic, playback, input, mix, pcm);
                playback.append(pcm);
                if (frame >= 70) {
                    assertTrue("tail rose over 6 dB at frame " + frame, energy < 4 * previous);
                }
                previous = energy;
            }
        }
    }

    private static double outputEnergy(VoiceInput mic, VoiceEchoGuard.Playback ref,
                                       ByteBuffer input, float[] mix, short[] pcm) {
        Arrays.fill(mix, 0);
        assertTrue(mic.receive(input, 16, 48000, 1, FRAMES));
        assertTrue(mic.mix(mix, 0, ref));
        VoiceInput.render(mix, pcm);
        double energy = 0;
        for (short value : pcm) energy += value * (double) value;
        return energy;
    }

    @Test public void speakerReturnIsReducedWithAndWithoutPhoneReverb() {
        for (boolean effects : new boolean[]{false, true}) {
            for (int lag : new int[]{167, 398}) {
                double[] normal = replay(effects, lag, 0, false);
                double[] echo = replay(effects, lag, .22, false);
                assertEquals(normal[0], echo[0], 1e-6);
                assertTrue(echo[0] > .01);
                assertTrue("return must be below the original", echo[1] < .05 * echo[0]);
                double[] overlapping = replay(effects, lag, .10, true);
                double[] clean = replay(effects, lag, 0, true);
                assertTrue("preserve different simultaneous input", overlapping[1] > .5 * clean[1]);
            }
        }
    }

    @Test public void anotherMicCanPickUpTheSharedSpeakerWithoutHavingSung() {
        VoiceEchoGuard.Playback playback = new VoiceEchoGuard.Playback();
        VoiceEchoGuard listener = new VoiceEchoGuard();
        float[] packet = new float[FRAMES];
        short[] speaker = new short[FRAMES];
        double before = 0, after = 0;
        for (int n = 0; n < 40; n++) {
            for (int i = 0; i < FRAMES; i++) {
                speaker[i] = n < 10 ? (short) (32767 * syllable(n * FRAMES + i)) : 0;
                packet[i] = n >= 20 && n < 30 ? .2f * syllable((n-20) * FRAMES + i) : 0;
                before += packet[i] * packet[i];
            }
            listener.apply(packet, playback);
            playback.append(speaker);
            for (float value : packet) after += value * value;
        }
        assertTrue(after < before * .1);
        // A fresh phrase after the return must not inherit the old attenuation.
        for (int i = 0; i < FRAMES; i++) packet[i] = .25f * (float)Math.sin(i * .12);
        float[] fresh = packet.clone();
        listener.apply(packet, playback);
        assertArrayEquals(fresh, packet, 0);
    }

    // Use the actual previously rendered signal as the return source, including
    // any processing and limiting, so an unguarded echo can feed back repeatedly.
    private static double[] replay(boolean effects, int lagMs, double leakage, boolean anotherNote) {
        VoiceInput mic = new VoiceInput();
        mic.setPhoneEffects(effects);
        mic.setLevel(1);
        VoiceEchoGuard.Playback playback = new VoiceEchoGuard.Playback();
        ByteBuffer buffer = ByteBuffer.allocate(FRAMES * 2).order(ByteOrder.nativeOrder());
        int delay = lagMs * 48, length = 10 * FRAMES;
        float[] played = new float[FRAMES * 75], mix = new float[FRAMES];
        short[] pcm = new short[FRAMES];
        double[] energy = new double[2];
        double real = 0, imaginary = 0;
        for (int frame = 0; frame < played.length; frame += FRAMES) {
            buffer.clear();
            for (int i = 0; i < FRAMES; i++) {
                int n = frame + i, returned = n - delay;
                double signal = n < length ? syllable(n) : 0;
                if (returned >= 0) {
                    signal += leakage * played[returned];
                    if (returned >= 92) signal -= .28 * leakage * played[returned-92];
                    if (returned >= 224) signal += .36 * leakage * played[returned-224];
                    if (anotherNote && returned < length) signal += .035 * Math.sin(2 * Math.PI * 570 * n / 48000);
                }
                buffer.putShort((short) (32767 * signal));
            }
            buffer.flip();
            assertTrue(mic.receive(buffer, 16, 48000, 1, FRAMES));
            Arrays.fill(mix, 0);
            assertTrue(mic.mix(mix, 0, playback));
            VoiceInput.render(mix, pcm);
            playback.append(pcm);
            for (int i = 0; i < FRAMES; i++) {
                int n = frame + i;
                float value = played[n] = pcm[i] / 32768f;
                if (n < length) energy[0] += value * value;
                if (n >= delay && n < delay + length) {
                    energy[1] += value * value;
                    if (anotherNote) {
                        double phase = 2 * Math.PI * 570 * n / 48000;
                        real += value * Math.cos(phase);
                        imaginary += value * Math.sin(phase);
                    }
                }
            }
        }
        // Compare the new note itself, not the total energy including the echo.
        if (anotherNote) energy[1] = 2 * (real * real + imaginary * imaginary) / length;
        return energy;
    }
}
