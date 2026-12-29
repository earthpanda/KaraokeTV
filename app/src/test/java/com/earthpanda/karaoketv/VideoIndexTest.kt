package com.earthpanda.karaoketv

import org.junit.Assert.*
import org.junit.Test

class VideoIndexTest {
    @Test fun localNamesIgnoreOnlyTheFinalExtension() {
        assertEquals("现场.2026" to "歌手",VideoNames.parts("歌手 - 现场.2026.MP4"))
        assertEquals("录像_001" to "",VideoNames.parts("录像_001.mkv"))
    }
    @Test fun filterDoesNotImportSidecars(){
        assertTrue(VideoNames.accepts("演示.MKV","application/octet-stream"))
        assertTrue(VideoNames.accepts("演示","video/mp4"))
        for(ext in listOf("lrc","srt","mp3","flac","jpg","txt"))
            assertFalse(VideoNames.accepts("演示.$ext","application/octet-stream"))
    }
    @Test fun overlappingFoldersRequireTheSameVolumeAndAnExactPathBoundary(){
        fun root(vol:String,path:String)=VideoIndex.Folder(VideoIndex.Drive(vol,"USB"), VideoNames.dir(path))
        val f=root("a","/MV")
        assertTrue(f.contains(root("a","MV/live/")))
        assertFalse(f.contains(root("a","MV2/live")))
        assertFalse(f.contains(root("b","MV/live")))
        assertEquals("a:MV/",f.key)
    }
}
