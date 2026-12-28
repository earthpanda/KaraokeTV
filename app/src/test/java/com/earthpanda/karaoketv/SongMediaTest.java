package com.earthpanda.karaoketv;

import org.junit.Test;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertEquals;

public class SongMediaTest {
    @Test public void foundVideoAndTimedTextDoNotProveKaraokeReadiness() {
        SongMedia media = new SongMedia("fixture", "1", "Song", "Singer", "", 0);
        media.applyOnline("https://example.invalid/video", "MV", 0, "", "");
        media.lyricsKind = SongMedia.LyricsKind.SIDE_SYNC;
        media.lyricsStatus = SongMedia.Status.AVAILABLE;
        media.vocalKind = SongMedia.VocalKind.SEPARATE_TRACKS;
        media.vocalStatus = SongMedia.Status.AVAILABLE;
        assertTrue(media.videoText().contains("待播放验证"));
        assertTrue(media.videoText().contains("版本待确认"));
        assertFalse(media.singableText().contains("可唱候选"));
        media.videoPlaybackVerified = true;
        assertTrue(media.videoText().contains("已播放"));
        assertFalse(media.singableText().contains("可唱候选"));
    }

    @Test public void comparesCandidateMetadataWithoutClaimingIdentity() {
        SongMedia media = new SongMedia("fixture", "1", "Song", "Singer", "", 180000);
        media.applyOnline("https://example.invalid/video", "MV", 220000, "", "Song (Live)");
        assertTrue(media.candidateEvidence().contains("名称不同"));
        assertTrue(media.candidateEvidence().contains("40 秒"));
        assertTrue(media.candidateEvidence().contains("版本待确认"));
        media.videoCandidateTitle = " Song ";
        assertTrue(media.candidateEvidence().contains("名称与歌名相同"));
        assertTrue(media.candidateEvidence().contains("版本待确认"));
        media.videoCandidateTitle = "";
        assertTrue(media.candidateEvidence().contains("未提供视频名称"));
    }

    @Test public void olderSavedVideoLabelsStillShowUnconfirmedVersion() {
        SongMedia media = new SongMedia("fixture", "1", "Song", "Singer", "", 0);
        media.videoKind = SongMedia.VideoKind.ONLINE_VIDEO;
        media.videoStatus = SongMedia.Status.AVAILABLE;
        media.videoLabel = "MV";
        assertTrue(media.headline().contains("版本待确认"));
    }

    @Test public void changingMediaDoesNotKeepPreviousSourceVersion() {
        SongMedia media = new SongMedia("fixture", "1", "Song", "Singer", "", 0);
        media.applyOnline("https://example.invalid/a", "MV", 0, "Live", "Song");
        assertEquals("Live", media.version);
        media.applyOnline("https://example.invalid/b", "MV", 0, "", "Song");
        assertEquals("", media.version);
        media.applyOnline("https://example.invalid/c", "MV", 0, "Live", "Song");
        media.setLocalDocument("content://fixture/video");
        assertEquals("", media.version);
    }
}
