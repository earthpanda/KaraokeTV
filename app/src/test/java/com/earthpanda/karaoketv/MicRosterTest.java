package com.earthpanda.karaoketv;

import org.junit.Test;
import static org.junit.Assert.*;

public class MicRosterTest {
    @Test public void removalIsTargetedAndCannotAutoRejoin() {
        MicRoster roster = new MicRoster();
        for (int i = 1; i <= 4; i++) {
            assertEquals(i,roster.join("phone" + i,false).number);
            roster.update("phone" + i,MicRoster.State.LIVE);
        }
        assertNull(roster.join("new",false));
        assertEquals(3,roster.join("phone3",true).number);
        assertFalse(roster.find("phone3").connected());
        MicRoster.Seat left=roster.leave("phone2",true);
        assertEquals(MicRoster.State.REMOVED,left.state);
        assertNull(roster.join("phone2",true));
        assertNull(roster.join("phone2",false));
        assertEquals(2,roster.join("new",false).number);
        roster.clearNotice(left);
        assertEquals("new",roster.snapshot()[1].client);
        assertEquals(4,roster.find("phone4").number);
        assertTrue(roster.find("phone4").connected());
        assertNull(roster.leave("phone2",true));
        assertFalse(roster.blocked("new"));
    }

    @Test public void disconnectNoticeExpiresAndMuteStillCounts() {
        MicRoster roster = new MicRoster();
        roster.join("singer",false);
        roster.update("singer",MicRoster.State.MUTED);
        MicRoster.Seat[] previous = roster.snapshot();
        assertTrue(previous[0].connected());
        MicRoster.Seat left=roster.leave("singer",false);
        assertFalse(left.connected());
        assertTrue(previous[0].connected());
        assertFalse(roster.blocked("singer"));
        roster.clearNotice(left);
        assertNull(roster.snapshot()[0]);
        assertEquals(1,roster.join("singer",true).number);
    }

    @Test public void namesAreBoundedAndDoNotChangeSeatIdentity() {
        MicRoster roster = new MicRoster();
        roster.join("one",false);
        roster.identify("one","测试  Phone-1");
        roster.identify("one","bad\nname");
        roster.identify("one","x".repeat(70));
        assertEquals("测试 Phone-1",roster.find("one").name);
        assertEquals("测试 Phone-1",roster.join("one",true).name);
        roster.leave("one",false);
        assertEquals("手机",roster.join("two",false).name);
    }
}
