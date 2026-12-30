package com.pontropy.ytplayer.data

import java.io.File
import java.nio.file.Files
import org.junit.Assert.*
import org.junit.Test

class RecoveryAndStudioTest {
    @Test fun failedExportRestoresOnlyPendingChaptersWithoutUrl() {
        val root = java.nio.file.Files.createTempDirectory("export-queue").toFile()
        try {
            val item = QueueItem(id="e1", url="https://example.com/?token=private", title="Album",
                quality=QualityPreset.AUDIO_MP3, audioCode="orig", savedInternally=true,
                savedEntryIds=listOf("one", "two"), pendingExportEntryIds=listOf("two"),
                status=QueueItemStatus.EXPORT_FAILED)
            QueueRecovery(root).store(listOf(item))
            val restored = QueueRecovery(root).load().single()
            assertEquals(QueueItemStatus.EXPORT_FAILED, restored.status)
            assertEquals(listOf("two"), restored.pendingExportEntryIds)
            assertTrue(root.listFiles()!!.none { it.readText().contains("private") })
        } finally { root.deleteRecursively() }
    }

    @Test fun onlyRestartableJobsAreRestored() {
        val dir=Files.createTempDirectory("resume-").toFile()
        try {
            val store=QueueRecovery(dir)
            val item=QueueItem("abc","https://youtu.be/abcd1234", quality=QualityPreset.AUDIO_SOURCE,
                audioCode="original",status=QueueItemStatus.DOWNLOADING,thumbnailUrl="secret",errorMessage="secret")
            store.store(listOf(item,item.copy(id="done",status=QueueItemStatus.DONE),
                item.copy(id="cancel",status=QueueItemStatus.CANCELLED),item.copy(id="signed",url="https://example.com/?token=secret"),
                item.copy(id="export",savedInternally=true),item.copy(id="../bad")))
            val restored=store.load().single()
            assertEquals("abc",restored.id)
            assertEquals(QueueItemStatus.ERROR,restored.status)
            assertEquals(QualityPreset.AUDIO_SOURCE,restored.quality)
            assertFalse(File(dir,"pending-v1.json").readText().contains("secret"))
            File(dir,"pending-v1.json").writeText("[")
            assertTrue(store.load().isEmpty())
        } finally {dir.deleteRecursively()}
    }

    @Test fun onlyPartialDownloadsAreResumed() {
        val dir=Files.createTempDirectory("parts-").toFile()
        try {
            val old=File(dir,"dl_test_abcdef01").apply{mkdirs()}
            val dst=File(dir,"dl_test_abcdef02").apply{mkdirs()}
            File(old,"1.mp4.part").writeText("ABCD")
            File(old,"1.mp4.ytdl").writeText("offset")
            File(old,"1.mp4").writeText("stale")
            DownloadParts.retain(old)
            DownloadParts.resume(dir,"test",dst)
            assertEquals("ABCD",File(dst,"1.mp4.part").readText())
            assertEquals("offset",File(dst,"1.mp4.ytdl").readText())
            assertFalse(File(dst,"1.mp4").exists())
            DownloadParts.clear(dir,"test")
            assertFalse(dst.exists())
        } finally {dir.deleteRecursively()}
    }

    @Test fun profilesFollowProbedStreamsAndEstimateSize(){
        val raw="""{"title":"Test","duration":100,"formats":[{"vcodec":"avc1.4d","height":1080,"fps":30,"tbr":3840,"acodec":"none"},
            {"vcodec":"vp9","height":1440,"fps":59.94,"tbr":6000,"acodec":"none"},
            {"vcodec":"none","acodec":"opus","abr":160}]}"""
        val info=MetadataJsonParser.parseSingleVideo(raw,"https://youtu.be/123456789ab")!!
        assertTrue(QualityPreset.VIDEO_H264_30 in info.availableVideoPresets)
        assertTrue(QualityPreset.VIDEO_VP9_60 in info.availableVideoPresets)
        assertFalse(QualityPreset.VIDEO_AV1_60 in info.availableVideoPresets)
        assertEquals(50,info.estimatedMb[QualityPreset.VIDEO_H264_30])
        assertEquals(2,info.estimatedMb[QualityPreset.AUDIO_SOURCE])
        assertEquals("best",PresetFlagBuilder.buildArgs(QualityPreset.AUDIO_SOURCE,"original").toMap()["--audio-format"])
        val selector=PresetFlagBuilder.buildArgs(QualityPreset.VIDEO_VP9_60,"original").toMap()["-f"]!!
        assertTrue(selector.contains("[vcodec^=vp9][fps>=48][fps<=60]"))
    }

    @Test fun repeatedChecksOnlyIncludeNewTracks(){
        val url="https://music.youtube.com/playlist?list=ABC"
        val sub=FollowedList("A",url,setOf("1"))
        assertTrue(SmartLists.canWatch(url))
        assertFalse(SmartLists.canWatch("https://fakeyoutube.com/playlist"))
        assertFalse(SmartLists.canWatch("https://soundcloud.com/user?secret_token=secret"))
        val all=listOf("1","2","2").map { PlaylistTrackEntry(it,"https://music.youtube.com/watch?v=0123456789"+it,"Test") }
        assertEquals("2",SmartLists.fresh(sub,all).single().id)
        assertTrue(SmartLists.fresh(sub.copy(seen=setOf("1","2")),all.reversed()).isEmpty())
    }

    @Test fun chooseVerifiedSourcesAndAllowFallback(){
        fun option(key:String)=VerifiedTrackSource(MediaPlatform.YOUTUBE_MUSIC,
            SearchResultEntry(key,key,key),"",97)
        val opts=listOf(option("A"),option("B"))
        assertEquals("B",MusicDiscoveryClient.prioritizeMeasured(opts,mapOf("A" to 96,"B" to 160)).first().entry.url)
        assertEquals("A",MusicDiscoveryClient.prioritizeMeasured(opts,emptyMap()).first().entry.url)
    }

    @Test fun rollingStatsBoundaries(){
        var rows=emptyMap<Long,List<Long>>()
        for (day in listOf(1L,2L,337L,360L,366L)) rows=ListeningDays.record(rows,day,true,12L)
        assertEquals(4,rows.size)
        assertEquals(2L to 24L,ListeningDays.totals(rows,366L,7))
        assertEquals(3L to 36L,ListeningDays.totals(rows,366L,30))
        assertEquals(4L to 48L,ListeningDays.totals(rows,366L,365))
    }

    @Test fun localChapterTimesAreRead(){
        val info=LocalStudio.parse("""{"format":{"duration":"23.451"},"streams":[{"codec_type":"audio","codec_name":"opus"}],
            "chapters":[{"start_time":"12.005","end_time":"22","tags":{"title":"Outro"}},{"start_time":"10","end_time":"9"}]}""")
        assertEquals("opus",info.codec)
        assertEquals("12.005",info.chapters.single().start)
    }
}
