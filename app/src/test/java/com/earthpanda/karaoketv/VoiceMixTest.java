package com.earthpanda.karaoketv;

import org.junit.Test;
import static org.junit.Assert.*;

public class VoiceMixTest {
    @Test public void soloAndQuietVoicesStayAtTheirSelectedLevel() {
        assertEquals(1,VoiceMix.scale(0),0);
        assertEquals(1,VoiceMix.scale(.25+.25),0);
        assertEquals(1,VoiceMix.scale(1),0);
    }
    @Test public void independentVoicesShareHeadroom() {
        for(int n=2;n<=4;n++) {
            double gain=VoiceMix.scale(n);
            assertEquals(1,n*gain*gain,1e-8);
        }
        assertEquals(.5,VoiceMix.scale(4),0);
    }
    @Test public void fadeIsBoundedAndMuteIsImmediate() {
        double gain=0;
        for(double target:new double[]{1,.5,.8,.15}) {
            for(int i=0;i<30;i++) {
                double next=VoiceMix.step(gain,target);
                assertTrue(next>=Math.min(gain,target) && next<=Math.max(gain,target));
                gain=next;
            }
            assertEquals(target,gain,0);
        }
        assertEquals(0,VoiceMix.step(1,0),0);
    }
}
