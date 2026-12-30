package com.earthpanda.karaoketv;

import java.util.Arrays;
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
        float[] sequence = new float[FRAMES * 50], packet = new float[FRAMES];
        for (int i = 0; i < 8 * FRAMES; i++) {
            sequence[i] = syllable(i);
            sequence[start + i] = echo ?
                    .18f * syllable(i) + .025f * syllable(Math.max(0, i - 27)) :
                    (float) (.02 * Math.sin(2 * Math.PI * 533 * i / 48000));
        }
        VoiceEchoGuard guard = new VoiceEchoGuard();
        double before = 0, after = 0;
        for (int n = 0; n < sequence.length; n += FRAMES) {
            if (reset && n == FRAMES * 9) guard.reset();
            System.arraycopy(sequence, n, packet, 0, FRAMES);
            guard.apply(packet);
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
        for (int ms : new int[]{100, 147, 203, 257, 333}) {
            assertTrue(secondPhrase(ms, true, false) < -10);
            assertEquals(0, secondPhrase(ms, false, false), .2);
        }
    }

    @Test public void resettingAndExpirationDiscardOldReferences() {
        assertEquals(0, secondPhrase(160, true, true), .001);
        assertEquals(0, secondPhrase(410, true, false), .001);
    }

    @Test public void equallyStrongRepetitionsAndSeparateMicsPassUnchanged() {
        VoiceEchoGuard a = new VoiceEchoGuard(), b = new VoiceEchoGuard();
        float[] packet = new float[FRAMES];
        for (int n = 0; n < 70; n++) {
            for (int i = 0; i < FRAMES; i++) packet[i] = .2f * syllable(i);
            float[] copy = Arrays.copyOf(packet, FRAMES);
            a.apply(packet);
            assertArrayEquals(copy, packet, 0);
            for (int i = 0; i < FRAMES; i++) copy[i] *= .25f;
            float[] quiet = copy.clone();
            b.apply(copy);
            assertArrayEquals(quiet, copy, 0);
        }
    }
}
