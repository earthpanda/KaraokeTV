package com.earthpanda.karaoketv;

/** The receiver remembers the last deliberate edit to each control across sessions. */
final class MicTuning {
    static final MicTuning DEFAULT = new MicTuning(85, 40, 25, true);
    final int voice, mv, reverb;
    final boolean singing;

    private MicTuning(int voice, int mv, int reverb, boolean singing) {
        this.voice = voice;
        this.mv = mv;
        this.reverb = reverb;
        this.singing = singing;
    }

    String encode() {
        return voice + ":" + mv + ":" + reverb + ":" + (singing ? "1" : "0");
    }

    // Start with a dry uplink. A phone can explicitly opt into its own effects
    // without changing the processing of a different microphone.
    String forReceiver() {
        return voice + ":" + mv + ":" + reverb + ":0";
    }

    static MicTuning restore(String saved) {
        if (saved == null) return DEFAULT;
        try {
            String[] parts = saved.split(":", -1);
            if (parts.length == 4) return DEFAULT.edit(parts[0], parts[1], parts[2], parts[3]);
        } catch (IllegalArgumentException ignored) {
            // Ignore an invalid preference without blocking microphone pairing.
        }
        return DEFAULT;
    }

    // The live volume (or "muted") is independent of the defaults. Older clients
    // send just that field and optionally an explicit MV edit.
    MicTuning update(String[] fields) {
        if (fields.length == 1) return this;
        if (fields.length == 2) return edit("", fields[1], "", "");
        if (fields.length != 5) throw new IllegalArgumentException();
        return edit(fields[2], fields[1], fields[3], fields[4]);
    }

    private MicTuning edit(String voiceEdit, String mvEdit, String reverbEdit, String modeEdit) {
        int v = percent(voiceEdit, voice);
        int m = percent(mvEdit, mv);
        int r = percent(reverbEdit, reverb);
        if (!modeEdit.isEmpty() && !"1".equals(modeEdit) && !"0".equals(modeEdit))
            throw new IllegalArgumentException();
        boolean s = modeEdit.isEmpty() ? singing : "1".equals(modeEdit);
        return v == voice && m == mv && r == reverb && s == singing ? this : new MicTuning(v, m, r, s);
    }

    private static int percent(String text, int fallback) {
        if (text.isEmpty()) return fallback;
        int n = Integer.parseInt(text);
        if (n < 0 || n > 100) throw new IllegalArgumentException();
        return n;
    }
}
