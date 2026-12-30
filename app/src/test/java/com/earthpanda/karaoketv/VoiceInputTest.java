package com.earthpanda.karaoketv;

import org.junit.Test;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;

import static com.earthpanda.karaoketv.VocalProcessor.FRAMES;
import static org.junit.Assert.*;

public class VoiceInputTest {
    private static final VoiceEchoGuard.Playback SILENCE = new VoiceEchoGuard.Playback();
    private static ByteBuffer frame(int rate, int channels, double amplitude) {
        ByteBuffer data = ByteBuffer.allocateDirect(rate / 100 * channels * 2).order(ByteOrder.nativeOrder());
        for (int i = 0; i < rate / 100; i++) {
            short sample = (short) Math.round(32767 * amplitude * Math.sin(i * 400 * 2 * Math.PI / rate));
            for (int j = 0; j < channels; j++) data.putShort(sample);
        }
        data.flip();
        return data;
    }

    private static float[] run(VoiceInput input, double amplitude, int ticks, int room) {
        ByteBuffer buffer = frame(48000, 1, amplitude);
        float[] sum = new float[FRAMES];
        for (int i = 0; i < ticks; i++) {
            Arrays.fill(sum, 0);
            assertTrue(input.receive(buffer, 16, 48000, 1, FRAMES));
            assertEquals(0, buffer.position());
            assertTrue(input.mix(sum, room, SILENCE));
        }
        // A second mix is a missing 10 ms frame. Only simulate it after the stream.
        assertFalse(input.mix(sum, room, SILENCE));
        return sum;
    }

    private static double rms(float[] x) {
        double sum = 0;
        for (float f : x) sum += f * f;
        return Math.sqrt(sum / x.length);
    }

    @Test public void dryVoicePreservesDynamicsAndNormalLevelWithoutRaisingSilence() {
        VoiceInput input = new VoiceInput();
        input.setLevel(1);
        double soft = rms(run(input, .10, 70, 0));
        double normal = rms(run(input, .25, 70, 0));
        // A 7.96 dB increase used to produce just 1.76 dB of output change.
        assertEquals(-10.42, 20 * Math.log10(normal), .25);
        double change = 20 * Math.log10(normal / soft);
        assertTrue(change >= 6 && change <= 8);
        assertEquals(.16 * .001 / Math.sqrt(2), rms(run(input, .001, 70, 0)), .00001);
        assertEquals(0, rms(run(input, 0, 1, 0)), 0);
    }

    @Test public void loudDryNotesRiseGraduallyAndStayBelowTheSoftClipper() {
        VoiceInput input = new VoiceInput();
        input.setLevel(1);
        double previous = rms(run(input, .18, 70, 0));
        double strong = rms(run(input, .45, 70, 0));
        assertTrue(20 * Math.log10(strong / previous) > 4.5);
        previous = strong;
        for (double peak : new double[]{.55, .63, .75, .90}) {
            float[] samples = run(input, peak, 70, 0);
            double level = rms(samples);
            assertTrue(level > previous);
            for (float sample : samples) assertTrue(Math.abs(sample) < .65);
            previous = level;
        }
    }

    @Test public void phoneEffectsMatchNormalDryLevelWithoutAnotherReverb() {
        VoiceInput input = new VoiceInput();
        input.setLevel(.75);
        double dry = rms(run(input, .25, 60, 0));
        input.setPhoneEffects(true);
        double wet = rms(run(input, .30, 60, 100));
        assertTrue(Math.abs(20 * Math.log10(wet / dry)) < 1);
        assertEquals(0, rms(run(input, 0, 1, 100)), 0);
        assertEquals(.16 * .75 * .003 / Math.sqrt(2), rms(run(input, .003, 60, 100)), .00001);
        input.setPhoneEffects(false);
        double softDry = rms(run(input, .15, 60, 0));
        assertTrue(softDry > .15);
        input.setPhoneEffects(true);
        assertEquals(0, rms(run(input, 0, 1, 100)), 0);
        double softWet = rms(run(input, .18, 60, 100));
        assertTrue(softWet > softDry && 20 * Math.log10(softWet / softDry) < 3);
    }

    @Test public void gatePrecedesMakeupGainAndResetsOnMuteAndModeChange() {
        VoiceInput input = new VoiceInput();
        input.setLevel(1);
        for (boolean effects : new boolean[]{false, true}) {
            input.setPhoneEffects(effects);
            // A -40 dBFS signal used to trigger full amplification in dry mode.
            double quiet = rms(run(input, .01414, 1, 0));
            assertEquals(.0016, quiet, .00005);
            assertTrue(rms(run(input, .15, 60, 0)) > .17);
            assertTrue(rms(run(input, .01414, 1, 0)) > 5 * quiet);
            input.setLevel(0);
            input.setLevel(1);
            assertEquals(quiet, rms(run(input, .01414, 1, 0)), .00001);
            run(input, .15, 60, 0);
        }
    }

    @Test public void reverbAndPendingAudioCannotSurviveMute() {
        VoiceInput input = new VoiceInput();
        input.setLevel(1);
        run(input, .2, 50, 75);
        assertTrue(rms(run(input, 0, 1, 75)) > .001);
        assertTrue(input.receive(frame(48000, 1, .1), 16, 48000, 1, FRAMES));
        input.setLevel(0);
        assertFalse(input.mix(new float[FRAMES], 75, SILENCE));
        input.setLevel(1);
        assertEquals(0, rms(run(input, 0, 1, 75)), 0);
    }

    @Test public void sampleRateChangesStereoAndInvalidFrames() {
        VoiceInput input = new VoiceInput();
        input.setLevel(1);
        input.setPhoneEffects(true);
        VoiceInput reference = new VoiceInput();
        reference.setLevel(1);
        reference.setPhoneEffects(true);
        for (int rate : new int[]{8000, 16000, 24000, 32000, 44100, 48000}) {
            for (int channels : new int[]{1, 2}) {
                assertTrue(input.receive(frame(rate, channels, .4), 16, rate, channels, rate / 100));
                float[] sum = new float[FRAMES];
                assertTrue(input.mix(sum, 0, SILENCE));
                float[] mono = run(reference, .4, 1, 0);
                assertEquals(rms(mono), rms(sum), .004);
                for (int j = 0; j < FRAMES - 6; j++) assertEquals(mono[j], sum[j], .009);
            }
        }
        assertFalse(input.receive(ByteBuffer.allocate(8), 16, 48000, 1, FRAMES));
        assertFalse(input.receive(frame(48000, 1, 0), 32, 48000, 1, FRAMES));
        assertFalse(input.mix(new float[FRAMES], 0, SILENCE));
    }

    @Test public void fourSynchronizedPeaksCannotOverflowAndQuietPhrasesRecover() {
        float[] sum = new float[FRAMES];
        for (int n = 0; n < 4; n++) {
            VoiceInput in = new VoiceInput();
            in.setLevel(VoiceMix.scale(4));
            double soft = rms(run(in, .03, 40, 0));
            assertTrue(in.receive(frame(48000, 1, 1), 16, 48000, 1, FRAMES));
            assertTrue(in.mix(sum, 100, SILENCE));
            assertTrue(rms(run(in, .03, 20, 0)) > .8 * soft);
        }
        short[] out = new short[FRAMES];
        VoiceInput.render(sum, out);
        assertTrue(sum[30] > 1 && out[30] > 30000 && out[90] < -30000);
        for (short sample : out) assertTrue(Math.abs(sample) < 32500);
    }

    @Test public void newSessionsAskForDryAudioWithoutOverwritingStoredEdits() {
        MicTuning t = MicTuning.restore("75:30:42:1");
        assertEquals("75:30:42:0", t.forReceiver());
        assertEquals("75:30:42:1", t.encode());
    }
}
