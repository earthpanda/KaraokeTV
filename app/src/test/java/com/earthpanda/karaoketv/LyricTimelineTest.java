package com.earthpanda.karaoketv;

import org.junit.Test;
import static org.junit.Assert.assertEquals;

public class LyricTimelineTest {
    @Test public void sortsTimesAppliesOffsetAndCombinesSimultaneousLines() {
        LyricTimeline timeline = LyricTimeline.parse("[offset:-100]\n[00:02.50]SECOND\n"
                + "[00:01.0][00:03.25]FIRST\n[00:04.00]\n[00:02.50]EXTRA");
        assertEquals("", timeline.at(899));
        assertEquals("FIRST", timeline.at(900));
        assertEquals("SECOND\nEXTRA", timeline.at(2400));
        assertEquals("FIRST", timeline.at(3150));
        assertEquals("", timeline.at(3900));
    }

    @Test public void appliesOffsetRegardlessOfWhereMetadataAppears() {
        LyricTimeline timeline = LyricTimeline.parse("[00:00.20]FIRST\n[offset:-500]\n[00:01.01]SECOND");
        assertEquals("FIRST", timeline.at(0));
        assertEquals("FIRST", timeline.at(509));
        assertEquals("SECOND", timeline.at(510));
    }

    @Test(expected=IllegalArgumentException.class) public void rejectsUntimedText() {
        LyricTimeline.parse("plain text");
    }

    @Test(expected=IllegalArgumentException.class) public void rejectsInvalidSeconds() {
        LyricTimeline.parse("[00:61.0]invalid");
    }
}
