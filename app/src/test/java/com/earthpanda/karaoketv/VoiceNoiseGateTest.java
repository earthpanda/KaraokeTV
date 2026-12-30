package com.earthpanda.karaoketv;

import org.junit.Test;

import java.util.Arrays;

import static com.earthpanda.karaoketv.VocalProcessor.FRAMES;
import static org.junit.Assert.*;

public class VoiceNoiseGateTest {
    private static float lastGain(VoiceNoiseGate gate, float level, int frames) {
        float[] block = new float[FRAMES];
        for (int i = 0; i < frames; i++) {
            Arrays.fill(block, level);
            gate.apply(block);
        }
        return block[FRAMES - 1] / level;
    }

    @Test public void steadyBackgroundIsReducedWithoutHardMuting() {
        VoiceNoiseGate gate = new VoiceNoiseGate();
        assertEquals(.16, lastGain(gate, .008f, 250), .001);
        assertEquals(.64, lastGain(gate, .020f, 250), .001);
        assertEquals(1, lastGain(gate, .030f, 1), .001);
    }

    @Test public void quietEndsOfPhrasesAreHeldThenFadeGradually() {
        VoiceNoiseGate gate = new VoiceNoiseGate();
        lastGain(gate, .10f, 30);
        assertEquals(1, lastGain(gate, .005f, 12), .001);
        float previous = 1;
        for (int i = 0; i < 45; i++) {
            float gain = lastGain(gate, .005f, 1);
            assertTrue(gain <= previous && previous - gain < .1);
            previous = gain;
        }
        assertEquals(.16, previous, .01);
        assertEquals(1, lastGain(gate, .08f, 1), .001);
    }

    @Test public void lateOnsetSurvivesWithoutGivingClicksALongHold() {
        VoiceNoiseGate gate = new VoiceNoiseGate();
        float[] block = new float[FRAMES];
        Arrays.fill(block, FRAMES - 96, FRAMES, .035f);
        gate.apply(block);
        assertEquals(.035, block[FRAMES - 96], .0001);
        assertTrue(lastGain(gate, .005f, 4) < .8);
        gate.reset();
        lastGain(gate, .3f, 1);
        assertTrue(lastGain(gate, .005f, 6) < .8);
    }

    @Test public void calibrationIsBoundedAndDoesNotLeakAcrossMicsOrResets() {
        VoiceNoiseGate softMic = new VoiceNoiseGate(), loudMic = new VoiceNoiseGate();
        lastGain(softMic, .06f, 300);
        lastGain(loudMic, .3f, 300);
        assertEquals(1, lastGain(softMic, .022f, 60), .001);
        assertTrue(lastGain(loudMic, .022f, 60) < .5);
        assertEquals(1, lastGain(loudMic, .036f, 1), .001);
        softMic.reset();
        assertEquals(.16, lastGain(softMic, .005f, 1), .001);
        assertEquals(.64, lastGain(softMic, .020f, 60), .001);
    }

    @Test public void longDecoderGapsCloseGateButBriefDropoutsKeepTheTail() {
        VoiceNoiseGate gate = new VoiceNoiseGate();
        lastGain(gate, .12f, 5);
        gate.skip();
        assertEquals(1, lastGain(gate, .005f, 1), .001);
        for (int i = 0; i < 70; i++) gate.skip();
        assertEquals(.16, lastGain(gate, .005f, 1), .001);
    }
}
