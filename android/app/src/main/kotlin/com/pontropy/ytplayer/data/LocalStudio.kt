package com.pontropy.ytplayer.data

import com.pontropy.ytplayer.YTPlayerApplication
import java.io.File
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlinx.coroutines.*
import kotlinx.serialization.json.*

internal object LocalStudio {
    data class Chapter(val start:String, val end:String, val title:String)
    data class Info(val seconds:Double, val codec:String, val chapters:List<Chapter>)

    private suspend fun run(app: YTPlayerApplication, entry:MediaEntry, probe:Boolean,
                            options:List<String>, seek:String?=null):String = withContext(Dispatchers.IO) {
        require(!entry.isRemoteStream && app.libraryRepository.entries.value.any { it.id==entry.id && it.filePath==entry.filePath })
        val file = File(entry.filePath).canonicalFile
        check(file.isFile && file.toPath().startsWith(app.libraryRepository.mediaDir.canonicalFile.toPath())) {
            "Файл отсутствует в локальной медиатеке"
        }
        check(app.ensureEngineReady()) { "Движок ещё не готов" }
        val lib = File(app.applicationInfo.nativeLibraryDir)
        val bin = File(lib, if(probe) "libffprobe.so" else "libffmpeg.so")
        val cmd = mutableListOf(bin.absolutePath, "-v","error","-protocol_whitelist","file,pipe")
        if (!probe) cmd += listOf("-nostdin","-n")
        if (seek!=null) cmd += listOf("-ss",seek)
        cmd += listOf("-i",file.absolutePath)
        cmd += options
        val builder = ProcessBuilder(cmd)
        val packages = File(app.noBackupFilesDir,"youtubedl-android/packages")
        builder.environment()["LD_LIBRARY_PATH"] = listOf(File(packages,"ffmpeg/usr/lib"),
            File(packages,"python/usr/lib"), lib).joinToString(":") { it.absolutePath }
        val proc = builder.start()
        proc.outputStream.close()
        val out = java.io.ByteArrayOutputStream()
        val drain = thread(isDaemon=true) {
            runCatching { proc.inputStream.use { input ->
                val buffer = ByteArray(4096)
                while(true) {
                    val n = input.read(buffer)
                    if (n<0) break
                    if (out.size()<2*1024*1024) out.write(buffer,0,n)
                }
            } }
        }
        thread(isDaemon=true) { runCatching { proc.errorStream.use { input ->
            val b = ByteArray(4096)
            while(input.read(b)>=0) { /* discard diagnostics, which may contain local paths */ }
        } } }
        try {
            val deadline = android.os.SystemClock.elapsedRealtime() + 600000
            while (!proc.waitFor(200, TimeUnit.MILLISECONDS)) {
                ensureActive()
                check(android.os.SystemClock.elapsedRealtime()<deadline) { "Превышено время обработки" }
            }
            drain.join(3000)
            check(proc.exitValue()==0 && !drain.isAlive) { "Не удалось обработать дорожку" }
            out.toString("UTF-8")
        } finally {
            if (proc.isAlive) proc.destroyForcibly()
        }
    }

    suspend fun hash(app:YTPlayerApplication, e:MediaEntry):String {
        val raw = run(app,e,false,listOf("-map","0:a:0","-c:a","pcm_s16le","-f","hash","-hash","sha256","-")).trim()
        require(raw.matches(Regex("SHA256=[0-9a-f]{64}")) && !raw.startsWith("SHA256=e3b0c44298fc1c14"))
        return raw
    }
    suspend fun inspect(app:YTPlayerApplication, e:MediaEntry):Info {
        val data = run(app,e,true,listOf("-show_entries","format=duration:stream=codec_name,codec_type:chapter=start_time,end_time:chapter_tags=title","-of","json"))
        return parse(data)
    }
    fun parse(data:String):Info {
        val root = Json.parseToJsonElement(data).jsonObject
        val secs = root["format"]?.jsonObject?.get("duration")?.jsonPrimitive?.doubleOrNull ?: 0.0
        val codec = root["streams"]?.jsonArray?.firstOrNull { it.jsonObject["codec_type"]?.jsonPrimitive?.content=="audio" }
            ?.jsonObject?.get("codec_name")?.jsonPrimitive?.content.orEmpty()
        val chapters = root["chapters"]?.jsonArray.orEmpty().mapIndexedNotNull { i, el ->
            val row=el.jsonObject
            val start=row["start_time"]?.jsonPrimitive?.doubleOrNull ?: return@mapIndexedNotNull null
            val end=row["end_time"]?.jsonPrimitive?.doubleOrNull ?: return@mapIndexedNotNull null
            if (start<0 || end<=start) return@mapIndexedNotNull null
            Chapter(start.toString(),end.toString(),row["tags"]?.jsonObject?.get("title")?.jsonPrimitive?.content ?: "Глава " + (i+1))
        }
        return Info(secs,codec,chapters)
    }

    suspend fun export(app:YTPlayerApplication,e:MediaEntry,info:Info,audio:Boolean,from:Double,to:Double):MediaEntry = withContext(Dispatchers.IO) {
        require(!e.isAudioOnly)
        if (!audio) require(from.isFinite() && to.isFinite() && from>=0 && to>from && to<=86400 &&
            (info.seconds<=0 || to<=info.seconds+0.5)) { "Проверьте границы клипа" }
        val ext = if (!audio) "mp4" else when(info.codec) {
            "opus","flac","mp3" -> info.codec
            "vorbis" -> "ogg"
            "" -> error("Нет звуковой дорожки")
            else -> "m4a"
        }
        val options=mutableListOf("-map_chapters","-1")
        if (audio) {
            options += listOf("-map","0:a:0","-vn","-c:a")
            if(ext=="m4a" && info.codec !in listOf("aac","alac")) options+=listOf("aac","-b:a","192k")
            else options+="copy"
        } else {
            options+=listOf("-t",(to-from).toString(),"-map","0:v:0","-map","0:a:0?","-c:v","libx264",
                "-preset","veryfast","-crf","20","-pix_fmt","yuv420p","-vf","pad=ceil(iw/2)*2:ceil(ih/2)*2",
                "-c:a","aac","-movflags","+faststart")
        }
        val title = e.title + if(audio) " · звук" else " · клип"
        val stage=File(app.cacheDir,"studio-"+UUID.randomUUID())
        check(stage.mkdir())
        try {
            val tmp=File(stage,title.replace(Regex("""[\\/:*?"<>|]+"""),"_").take(60)+"."+ext)
            run(app,e,false,options+tmp.absolutePath, if(audio) null else from.toString())
            require(tmp.length()>0)
            app.libraryRepository.importDownloadedFile(stagedFile=tmp, title=title, artist=e.artist, album=e.album,
                sourcePlatform="local", sourceUrl="local://"+UUID.randomUUID(), thumbnailUrl=e.thumbnailUrl,
                durationSeconds=if(audio) info.seconds.toInt() else (to-from).toInt(),
                preset=if(audio) QualityPreset.AUDIO_SOURCE else QualityPreset.VIDEO_MAX,
                audioCode=AudioLanguages.ORIGINAL, exportPublic=false)
        } finally { stage.deleteRecursively() }
    }

    suspend fun tags(entry:MediaEntry):SearchResultEntry = withContext(Dispatchers.IO) {
        val anchor = SearchResultEntry(id=entry.id,url="",title=entry.title,artist=entry.artist,
            album=entry.album,durationSeconds=entry.durationSeconds,isMusic=true)
        val result=MusicDiscoveryClient.probeTrackSources(anchor)
        (result.spotifyMetadata ?: result.candidates.firstOrNull { it.entry.url.isNotBlank() && it.matchScore>=65 }?.entry)
            ?.takeIf { it.durationSeconds<=0 || entry.durationSeconds<=0 || kotlin.math.abs(it.durationSeconds-entry.durationSeconds)<=10 }
            ?: error("Уверенное совпадение не найдено")
    }
}
