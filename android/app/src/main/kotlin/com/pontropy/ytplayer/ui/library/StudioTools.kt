package com.pontropy.ytplayer.ui.library

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.pontropy.ytplayer.YTPlayerApplication
import com.pontropy.ytplayer.data.*
import kotlinx.coroutines.*

@Composable
internal fun DuplicateAction(tracks:List<MediaEntry>) {
    var open by remember { mutableStateOf(false) }
    FilterChip(selected=open, onClick={open=true},label={Text("Дубликаты")})
    if (!open) return
    val app = LocalContext.current.applicationContext as YTPlayerApplication
    val scope = rememberCoroutineScope()
    val repo = app.libraryRepository
    val pairs = remember { mutableStateListOf<Pair<MediaEntry,MediaEntry>>() }
    var status by remember { mutableStateOf("Подготовка…") }
    var busy by remember { mutableStateOf(false) }
    var canShow by remember { mutableStateOf(repo.entries.value.any { it.mergedInto!=null }) }
    LaunchedEffect(Unit) {
        val known = mutableMapOf<String,MediaEntry>()
        var skipped=0
        val rows=tracks.filter { !it.isRemoteStream }.sortedByDescending { it.fileSizeBytes }
        for ((i,t) in rows.withIndex()) {
            status="Сравнение · "+(i+1)+" / "+rows.size
            try {
                val hash=LocalStudio.hash(app,t)
                val existing=known.putIfAbsent(hash,t)
                if (existing!=null) pairs.add(existing to t)
            } catch (e:CancellationException) { throw e } catch (_:Exception){skipped++}
        }
        status="Проверено "+rows.size+" · пропущено $skipped"
    }
    AlertDialog(
        onDismissRequest={ open=false },
        title={ Text("Дубликаты по звуку") },
        text={
            Column(verticalArrangement=Arrangement.spacedBy(10.dp)) {
                Text("Первая запись получит избранное и места в плейлистах. Вторая скроется. Оба файла сохранятся.")
                Text(status,style=MaterialTheme.typography.labelLarge,color=MaterialTheme.colorScheme.primary)
                if (canShow) TextButton(enabled=!busy,onClick={
                    scope.launch {
                        busy=true
                        try { repo.showCopies(); open=false }
                        catch (_:Exception) { status="Не удалось показать копии" }
                        finally { busy=false }
                    }
                }) { Text("Показать скрытые копии") }
                LazyColumn(Modifier.heightIn(max=300.dp)) {
                    items(pairs,key={it.second.id}) { pair ->
                        val (main,dup)=pair
                        Text(main.fileName+" ← "+dup.fileName,style=MaterialTheme.typography.bodySmall)
                        OutlinedButton(enabled=!busy,onClick={
                            scope.launch {
                                busy=true
                                try { repo.mergeAudio(main.id,dup.id); pairs.remove(pair);canShow=true;status="Записи объединены" }
                                catch (_:Exception){status="Не удалось подтвердить совпадение"}
                                finally {busy=false}
                            }
                        }) { Text("Объединить") }
                    }
                }
            }
        },
        confirmButton={ TextButton(onClick={open=false}){Text("Закрыть")} },
    )
}

@Composable
internal fun FileTools(entry: MediaEntry, onClose:()->Unit) {
    val app = LocalContext.current.applicationContext as YTPlayerApplication
    val scope = rememberCoroutineScope()
    var info by remember { mutableStateOf<LocalStudio.Info?>(null) }
    var tags by remember { mutableStateOf<SearchResultEntry?>(null) }
    var start by remember { mutableStateOf("0") }
    var end by remember { mutableStateOf("30") }
    var status by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    fun perform(block:suspend ()->String) {
        if (busy) return
        busy=true
        scope.launch {
            try { status=block() }
            catch(e:CancellationException) {throw e}
            catch (_:Exception){ status="Операция не удалась. Проверьте файл и параметры." }
            finally {busy=false}
        }
    }
    LaunchedEffect(entry.id) {
        if (!entry.isAudioOnly) perform {
            val meta=LocalStudio.inspect(app,entry)
            info=meta
            if (meta.seconds>0) end=minOf(30.0,meta.seconds).toString()
            "Длительность · "+meta.seconds.toInt()+" сек"
        }
    }
    @Composable fun field(value:String,label:String,change:(String)->Unit) {
        OutlinedTextField(value=value,onValueChange=change,label={Text(label)},singleLine=true,
            keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Decimal),modifier=Modifier.fillMaxWidth())
    }
    AlertDialog(onDismissRequest=onClose,title={ Text(if(entry.isAudioOnly) "Теги и обложка" else "Звук, главы и клипы") },
        text={Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(10.dp)) {
            Text(entry.title,style=MaterialTheme.typography.titleSmall)
            if (entry.isAudioOnly) {
                Text("Для поиска отправляются название и исполнитель в музыкальные каталоги.")
                OutlinedButton(enabled=!busy,onClick={perform {
                    tags=LocalStudio.tags(entry)
                    "Проверьте совпадение перед сохранением"
                }}) {Text("Подобрать автоматически")}
                tags?.let { tag ->
                    Text(listOf(tag.title,tag.artist,tag.album).filter { it.isNotBlank() }.joinToString(" · "))
                    val cover=tag.thumbnailUrl?.takeIf { it.startsWith("https://") }
                    if(cover!=null) Text("Найдена обложка")
                    Button(enabled=!busy,onClick={perform {
                        val ok=app.libraryRepository.updateEntryMetadata(entry.id,tag.title.ifBlank{entry.title},
                            tag.artist.ifBlank{entry.artist},tag.album.ifBlank{entry.album},entry.genre,entry.year,
                            entry.trackNumber,coverUrl=cover)
                        tags=null
                        if(ok) "Теги сохранены" else "Проверьте запись тегов в файл"
                    }}){Text("Применить к треку")}
                }
            } else {
                Text("Копия сохранится в медиатеку. Оригинал останется без изменений.")
                info?.let { meta ->
                    if (meta.codec.isNotBlank()) OutlinedButton(enabled=!busy,onClick={perform{
                        val result=LocalStudio.export(app,entry,meta,true,0.0,0.0)
                        "Готово · "+result.fileName
                    }}) { Text("Извлечь звук · "+meta.codec.uppercase()) }
                    if(meta.chapters.isNotEmpty()) {
                        Text("Выбрать главу",style=MaterialTheme.typography.labelLarge)
                        for(chapter in meta.chapters) TextButton(onClick={start=chapter.start;end=chapter.end}) {
                            Text(chapter.title+" · "+chapter.start+" с")
                        }
                    }
                    field(start,"Начало, сек"){start=it}
                    field(end,"Конец, сек"){end=it}
                    val a=start.replace(',','.').toDoubleOrNull() ?: -1.0
                    val b=end.replace(',','.').toDoubleOrNull() ?: -1.0
                    Button(enabled=!busy && a>=0 && b>a && (meta.seconds<=0 || b<=meta.seconds+0.5),onClick={perform{
                        val result=LocalStudio.export(app,entry,meta,false,a,b)
                        "Готово · "+result.fileName
                    }}) { Text("Сохранить клип MP4") }
                }
            }
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (status.isNotBlank()) Text(status,style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.primary)
        }},
        confirmButton={TextButton(onClick=onClose){Text(if(busy) "Отменить" else "Закрыть")}},
    )
}
