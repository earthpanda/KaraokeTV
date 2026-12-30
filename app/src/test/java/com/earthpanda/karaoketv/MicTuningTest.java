package com.earthpanda.karaoketv;

import org.junit.Test;

import static org.junit.Assert.*;

public class MicTuningTest {
    private static MicTuning patch(MicTuning tuning, String message) {
        return tuning.update(message.split(":", -1));
    }

    @Test public void startsWithRecommendedLevelsAndRestoresAllFourSettings() {
        assertEquals("85:40:25:1", MicTuning.restore(null).encode());
        assertEquals("100:35:20:1", MicTuning.restore("100:35:20:1").encode());
        assertEquals("85:40:25:1", patch(MicTuning.restore("75:30:55:0"),"85:40:85:25:1").encode());
        MicTuning edited = patch(MicTuning.DEFAULT, "78:26:78:42:0");
        assertEquals("78:26:42:0", MicTuning.restore(edited.encode()).encode());
    }

    @Test public void muteHeartbeatAndUnchangedSettingsDoNotTriggerWrites() {
        MicTuning saved = MicTuning.restore("65:25:30:0");
        assertSame(saved, patch(saved, "muted"));
        assertSame(saved, patch(saved, "100"));
        assertSame(saved, patch(saved, "100:25:65:30:0"));
        assertSame(saved, patch(saved, "muted::::"));
    }

    @Test public void editsFromDifferentPhonesOnlyChangeExplicitFields() {
        MicTuning saved = patch(MicTuning.DEFAULT, "86::86::");
        saved = patch(saved, "muted:18:::");
        saved = patch(saved, "37:::0:");
        saved = patch(saved, "80::::0");
        assertEquals("86:18:0:0", saved.encode());
        assertEquals("86:0:0:0", patch(saved, "12:0").encode());
        assertEquals("0:18:0:0", patch(saved, "muted::0::").encode());
    }

    @Test public void invalidValuesDoNotPartiallyChangeTheMix() {
        for (String invalid : new String[]{"1:-1", "1:20:101::", "muted:25:45:42:9", "1:25:20"}) {
            assertThrows(IllegalArgumentException.class, () -> patch(MicTuning.DEFAULT, invalid));
        }
        assertSame(MicTuning.DEFAULT, MicTuning.restore("12:55:bad:0"));
        assertSame(MicTuning.DEFAULT, MicTuning.restore("12:55"));
    }
}
