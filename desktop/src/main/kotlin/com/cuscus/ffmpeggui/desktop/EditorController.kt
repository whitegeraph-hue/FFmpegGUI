package com.cuscus.ffmpeggui.desktop

import androidx.compose.runtime.*
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import com.cuscus.ffmpeggui.conversion.*
import com.cuscus.ffmpeggui.core.editing.*
import com.cuscus.ffmpeggui.core.model.*
import com.cuscus.ffmpeggui.core.preview.mapToTimeline
import com.cuscus.ffmpeggui.core.subtitles.*
import com.cuscus.ffmpeggui.core.timeline.*
import kotlinx.coroutines.*
import java.io.File
import java.util.UUID

class EditorController(val scope: CoroutineScope, val autosave:DesktopAutosave=DesktopAutosave(), val proxies:DesktopProxies=DesktopProxies()) {
    var autosaveStatus by mutableStateOf("Automatic recovery ready")
        private set
    private var autosaveJob:Job?=null
    var closeRecoveryFailed by mutableStateOf(false)
    private var recoveredSnapshot:DesktopProject?=null
    private var writingRecoverySnapshot:DesktopProject?=null
    private var pendingRecoverySnapshot:DesktopProject?=null
    private fun queueAutosave() {
        val snapshot=project ?: return
        autosaveJob?.cancel()
        pendingRecoverySnapshot=snapshot
        autosaveStatus="Saving recovery…"
        autosaveJob=scope.launch {
            delay(600)
            try {
                writingRecoverySnapshot=snapshot
                try {autosave.save(snapshot)}finally {writingRecoverySnapshot=null}
                if(project===snapshot) {recoveredSnapshot=snapshot;autosaveStatus="All edits saved for recovery"}
            } catch(e:CancellationException) {throw e}
            catch(e:Exception) {autosaveStatus="Recovery save failed: ${e.message}. Use Save project."}
        }
    }
    suspend fun flushAutosave():Boolean {
        autosaveJob?.cancelAndJoin();autosaveJob=null
        val snapshot=project ?: return true
        if(snapshot===recoveredSnapshot || (snapshot==savedProject && projectFile!=null))return true
        return try {
            autosave.save(snapshot);recoveredSnapshot=snapshot;autosaveStatus="All edits saved for recovery";true
        } catch(e:Exception) {autosaveStatus="Recovery save failed: ${e.message}. Use Save project.";error=autosaveStatus;false}
    }
    fun closeSafely(done:()->Unit) {
        scope.launch {job?.cancelAndJoin();if(flushAutosave()){close();done()}else closeRecoveryFailed=true}
    }
    fun recoverProject(file:File)=work("Recovering automatic save…") {
        check(flushAutosave()) {"Current recovery could not be saved."}
        val loaded=DesktopProjects.load(file,media)
        replaceProject(loaded,saveInitial=false);autosave.resume(file);projectFile=null;savedProject=null;recoveredSnapshot=loaded;autosaveStatus="All edits saved for recovery"
        status="Recovered edits. Save project to choose a permanent project filename."
    }

    var smartClipId by mutableStateOf<String?>(null)
    fun selectSmartClip(id:String?) {
        if(busy)return
        smartClipId=id
        val p=project ?: return
        p.timeline.clips.firstOrNull {it.id==id}?.let {clip->selectedSource=p.sources.indexOfFirst {it.path==clip.sourceId}.coerceAtLeast(0)}
        resetAnalysis()
    }
    var selectedSource by mutableStateOf(0)
    var project by mutableStateOf<DesktopProject?>(null)
    var projectFile by mutableStateOf<File?>(null)
        private set
    private var savedProject by mutableStateOf<DesktopProject?>(null)
    val hasUnsavedChanges:Boolean get()=project!=null && project!=savedProject
    fun markProjectSaved(saved:DesktopProject) { savedProject=saved }
    fun saveProject(file:File) {
        val snapshot=project ?: return
        work("Saving project…") {
            DesktopProjects.save(snapshot,file)
            if(project===snapshot)projectFile=file.absoluteFile
            markProjectSaved(snapshot)
            status="Project saved: ${file.path}. Previous manual save, when present: ${DesktopProjects.previousFile(file).name}"
        }
    }
    var sourceFrame by mutableStateOf<ImageBitmap?>(null)
    var previewFrame by mutableStateOf<ImageBitmap?>(null)
    var inspectedOutputMs by mutableStateOf<Long?>(null)
        private set
    var drawingFrame by mutableStateOf<ImageBitmap?>(null)
    var position by mutableStateOf(0L)
    var busy by mutableStateOf(false)
    var status by mutableStateOf("Open a video, audio file or picture to begin.")
    var error by mutableStateOf<String?>(null)
    var tab by mutableStateOf("Edit")
    var pauseStatus by mutableStateOf<PauseCutsStatus>(PauseCutsStatus.Idle)
    var sceneStatus by mutableStateOf<SceneSplitsStatus>(SceneSplitsStatus.Idle)
    var beatStatus by mutableStateOf<BeatsStatus>(BeatsStatus.Idle)
    var followStatus by mutableStateOf<FollowCropStatus>(FollowCropStatus.Idle)
    var snap by mutableStateOf(false)
    var modelStatus by mutableStateOf(DesktopModels.present())
    val models=DesktopModelWorker()
    var rendered by mutableStateOf<File?>(null)
    var job: Job? = null
    private var frameJob: Job? = null
    private data class HistoryEntry(val project:DesktopProject,val clipId:String?,val source:Int,val position:Long)
    private val history = ArrayDeque<HistoryEntry>()
    private val future = ArrayDeque<HistoryEntry>()
    private fun snapshot()=project?.let {HistoryEntry(it,smartClipId,selectedSource,position)}
    private fun rememberEdit() {snapshot()?.let {history.addLast(it);if(history.size>50)history.removeFirst()};future.clear()}
    val media = DesktopMedia()
    val thumbnails=DesktopThumbnails(media)
    internal val waveforms=DesktopWaveforms(media)
    val exporter = DesktopExport(media)
    val studio=DesktopStudio(media)
    var studioText by mutableStateOf("")
    var studioCatalog by mutableStateOf(com.cuscus.ffmpeggui.core.command.studio.FfmpegCatalog.BUILT_IN)
    val player=DesktopPlayer(scope,media)

    // ---- Preview copies: the low-spec path through editing ----------------
    var previewQuality by mutableStateOf(PreviewQuality.AUTOMATIC)
        private set
    var previewCopyStatus by mutableStateOf("Preview copies are not needed yet.")
        private set
    private var proxyJob:Job?=null
    private val previewHeights=java.util.HashMap<String,Int>()
    init {
        media.previewCopy = { path -> synchronized(previewHeights) {previewHeights[path]}?.let {height->proxies.ready(File(path),height)?.path} }
    }

    fun usePreviewQuality(value:PreviewQuality) {
        if(previewQuality==value)return
        previewQuality=value;refreshPreviewCopies()
    }

    /**
     * Makes preview copies for the heavy footage of this project, one file at a time,
     * in the background. Editing never waits for one and never fails without one.
     */
    fun refreshPreviewCopies() {
        proxyJob?.cancel();proxyJob=null
        synchronized(previewHeights){previewHeights.clear()}
        val p=project
        if(p==null) {previewCopyStatus="Preview copies are not needed yet.";return}
        val wanted=p.sources.filter {PreviewPolicy.wantsCopy(previewQuality,it.info)}
        if(wanted.isEmpty()) {
            previewCopyStatus=when(previewQuality) {
                PreviewQuality.FULL -> "Full quality: the original files are decoded as they are."
                else -> "This footage is light enough. No preview copy is needed."
            }
            return
        }
        proxyJob=scope.launch {
            var made=0
            for(source in wanted) {
                val file=File(source.path)
                val height=PreviewPolicy.heightFor(source.info)
                val existing=proxies.ready(file,height)
                if(existing!=null) {synchronized(previewHeights){previewHeights[source.path]=height};made++;continue}
                previewCopyStatus="Making a ${height}p preview copy of ${file.name} in the background. Editing continues."
                try {
                    proxies.build(file,source.info,height) {fraction->
                        previewCopyStatus="Making a ${height}p preview copy of ${file.name}: ${(fraction*100).toInt()}%. Editing continues."
                    }
                    synchronized(previewHeights){previewHeights[source.path]=height};made++
                } catch(e:CancellationException) {throw e}
                catch(e:Exception) {previewCopyStatus="Preview copy failed for ${file.name}: ${e.message} Editing continues on the original file."}
            }
            if(made>0)previewCopyStatus="Preview copies ready for $made of ${wanted.size} files. Scrubbing uses them; export uses the originals."
        }
    }

    /** Deletes every preview copy on this machine. Nothing else is touched. */
    fun clearPreviewCopies() {
        proxyJob?.cancel();proxyJob=null
        synchronized(previewHeights){previewHeights.clear()}
        val removed=proxies.clear()
        previewCopyStatus=if(removed==0) "There were no preview copies to delete." else "Deleted $removed preview copies. The next heavy project makes new ones."
    }
    val id: () -> String = { UUID.randomUUID().toString() }

    fun work(message: String, block: suspend () -> Unit) {
        if (busy) return
        busy=true; error=null; status=message
        job=scope.launch {
            try { block() }
            catch (e: CancellationException) { status="Stopped. Your original files are untouched."; throw e }
            catch (e: Exception) { error=e.message ?: e.toString(); status="Could not finish. Your original files are untouched." }
            finally { busy=false }
        }
    }
    fun open(path: String) = work("Reading media locally…") {
        val source=media.probe(path)
        replaceProject(DesktopProject.create(source))
        projectFile=null
        status="${File(path).name} · ${source.info.durationFormatted} · ${source.info.width} × ${source.info.height}"
    }
    private suspend fun replaceProject(loaded:DesktopProject,saveInitial:Boolean=true) {
        check(flushAutosave()) {"Current edits could not be saved for recovery. Save manually before switching projects."}
        autosave.nextProject();recoveredSnapshot=null
        frameJob?.cancelAndJoin();frameJob=null
        player.stop();rendered?.delete();rendered=null;previewFrame=null;inspectedOutputMs=null;sourceFrame=null;drawingFrame=null
        project=loaded;savedProject=loaded;selectedSource=0;smartClipId=null;history.clear();future.clear();resetAnalysis()
        position=0;pruneMasks();seek(0);if(saveInitial)queueAutosave() else autosaveStatus="Manual project opened"
        refreshPreviewCopies()
    }
    fun openProject(file:File)=work("Opening project…") {
        // Validate first so a rejected project cannot disturb the current edit.
        val loaded=DesktopProjects.load(file,media)
        replaceProject(loaded,saveInitial=false);projectFile=file.absoluteFile;status="Project opened: ${file.name}"
    }
    fun selectSource(index:Int) {
        val p=project ?: return
        smartClipId=null;selectedSource=index.coerceIn(p.sources.indices);resetAnalysis()
        p.timeline.clips.indexOfFirst {it.sourceId==p.sources[selectedSource].path}.takeIf {it>=0}?.let {seek(p.timeline.startOf(it))}
    }
    fun append(path:String)=work("Adding source…") {
        val p=project ?: return@work
        require(p.sources.first().info.isVideo && !p.sources.first().info.isStill && p.sources.all {it.info.isVideo}){"Start with a video to combine video and still clips. Audio files can be added as sound tracks."}
        val source=media.probe(path)
        require(source.info.isVideo){"Choose a video or still picture. Add audio-only files under Sound tracks."}
        val sources=if(p.sources.any {it.path==source.path})p.sources else p.sources+source
        mutate(p.copy(sources=sources,timeline=p.timeline.append(Clip(id(),source.path,endMs=if(source.info.isStill)5000 else source.info.durationMs)),followCrop=null))
        selectedSource=sources.indexOfFirst {it.path==source.path};resetAnalysis();status="Source added: ${File(source.path).name}"
    }
    private fun pruneMasks(){DesktopMasks.prune((history.map {it.project}+future.map {it.project}+listOfNotNull(project,savedProject,pendingRecoverySnapshot,writingRecoverySnapshot)).flatMap {listOfNotNull(it.image.key?.mask,it.image.hdr?.mask,it.image.hdr?.brush)}.toSet())}
    fun resetAnalysis() { pauseStatus=PauseCutsStatus.Idle; sceneStatus=SceneSplitsStatus.Idle; beatStatus=BeatsStatus.Idle; snap=false; followStatus=FollowCropStatus.Idle }
    fun mutate(next: DesktopProject) {
        rememberEdit()
        project=project?.let {next.rebindSplitLooks(it)} ?: next
        selectedSource=selectedSource.coerceIn(next.sources.indices)
        player.stop();rendered?.delete(); rendered=null;previewFrame=null;inspectedOutputMs=null
        position=position.coerceAtMost(next.timeline.durationMs)
        resetAnalysis()
        if(next.timeline.clips.none {it.id==smartClipId})smartClipId=null
        seek(position)
        pruneMasks();queueAutosave()
    }
    private fun restore(saved:HistoryEntry) {
        project=saved.project
        selectedSource=saved.source.coerceIn(saved.project.sources.indices)
        smartClipId=saved.clipId?.takeIf {id->saved.project.timeline.clips.any {it.id==id}}
        player.stop();rendered?.delete();rendered=null;previewFrame=null;inspectedOutputMs=null;resetAnalysis()
        seek(saved.position);pruneMasks();queueAutosave()
    }
    fun undo() {
        if(busy || history.isEmpty())return
        snapshot()?.let {future.addLast(it)}
        restore(history.removeLast());status="Undid the last edit."
    }
    fun redo() {
        if(busy || future.isEmpty())return
        snapshot()?.let {history.addLast(it);if(history.size>50)history.removeFirst()}
        restore(future.removeLast());status="Redid the last edit."
    }

    fun seek(at: Long) {
        val p=project ?: return
        if(inspectedOutputMs!=null){previewFrame=null;inspectedOutputMs=null;status=if(rendered!=null)"Rendered preview. Play edit resumes the movie." else "Source frame. Inspect frame or Play edit to see the edit."}
        player.stop()
        position=at.coerceIn(0,p.timeline.durationMs)
        val pos=p.timeline.locate(position) ?: return
        val clip=p.timeline.clips[pos.index]
        frameJob?.cancel()
        frameJob=scope.launch {
            delay(120)
            try {
                rendered?.let {player.cue(it,p.outputAt(position));return@launch}
                val info=p.sources.first { it.path==clip.sourceId }.info
                if (!info.isVideo) { sourceFrame=null; return@launch }
                // Source seek at duration-1 may be after the last decodable video frame.
                // Keep the edit clock exact; clamp only the source thumbnail request.
                val frameMs=kotlin.math.ceil(1000.0/(info.frameRate.takeIf {it>0} ?: 25f).toDouble()).toLong().coerceAtLeast(1)
                val decodeAt=(clip.startMs+pos.offsetMs).coerceAtMost((info.durationMs-frameMs).coerceAtLeast(0))
                val frame=media.frame(clip.sourceId,decodeAt)
                sourceFrame=frame?.toComposeImageBitmap()
            } catch (e: CancellationException) { throw e } catch (_: Exception) { sourceFrame=null }
        }
    }
    fun visibleFootagePosition():Long {
        val p=project ?: return position
        return if(player.engaged)p.clock().mediaMsForOutput(player.positionMs) else position
    }
    fun togglePlayback() {
        val p=project ?: return
        if(player.playing)player.pause()
        else rendered?.let {player.play(it,if(player.engaged)player.positionMs else p.outputAt(position))} ?: preview(true)
    }
    fun stepOutput(direction:Int) {
        val p=project ?: return
        val current=if(player.engaged)player.positionMs else p.outputAt(position)
        // The integrated preview is 25 fps, independently of source/export frame rate.
        val output=(current+direction*40L).coerceIn(0,p.outputDurationMs)
        seekOutput(output)
    }
    fun seekWord(word: SpokenWord) {
        val p=project ?: return
        val at=ClipToolScope.cuts(p.timeline,smartClipId,p.sources[selectedSource].path,listOf(CutRange(word.startMs,word.endMs))).firstOrNull()?.startMs
        if (at==null) status="This word is no longer on the edited timeline." else seek(at)
    }
    fun splitHere() {
        val p=project ?: return
        val beats=(beatStatus as? BeatsStatus.Ready)?.beatsMs.orEmpty()
        val visible=visibleFootagePosition()
        val at=if (snap) BeatTrack.nearest(beats,visible) ?: visible else visible
        if(!p.timeline.canSplitAt(at)){status="Choose a point inside a clip, not an existing boundary.";return}
        position=at
        mutate(p.copy(timeline=p.splitFootageAt(listOf(at)),followCrop=null))
        status="Split at ${time(at)}. Export applies the timeline; source is untouched."
    }
    fun duplicateSelected() {
        val p=project ?: return;val clip=p.timeline.clips.firstOrNull {it.id==smartClipId} ?: return
        val next=id();mutate(p.copy(timeline=p.timeline.duplicate(clip.id,next),looks=p.looks+p.looks.filter{it.clipId==clip.id}.map{it.copy(clipId=next)},followCrop=null));selectSmartClip(next);status="Duplicated selected clip. Undo removes the copy."
    }
    internal var titleTextDraft:TitleTextDraft? = null
    internal fun routeTitleTextHistory(redo:Boolean):Boolean {
        val draft=titleTextDraft ?: return false
        if(redo)draft.redo() else draft.undo()
        return true
    }
    internal fun applyTitleText(draft:TitleTextDraft):Boolean {
        if(!draft.isCurrent(this))return false
        val layer=draft.layer.copy(text=draft.value.text)
        if(layer==draft.layer)return true
        mutate(draft.expected.copy(captions=draft.expected.captions.mapIndexed {i,old->if(i==draft.index)layer else old}))
        status="Text applied. Undo restores the previous text."
        return true
    }
    internal fun applySoundTiming(expected:DesktopProject,index:Int,sound:DesktopSound,timing:SoundTiming):Boolean {
        if(busy || project!==expected || expected.sounds.getOrNull(index)!==sound)return false
        val valid=soundTiming(timing.startMs.toString(),timing.inMs.toString(),timing.outMs.toString(),sound.source.info.durationMs,expected.outputDurationMs) ?: return false
        // A null end is semantically distinct for repeat/length handling, even at known duration.
        val end=if(sound.placed.trimEndMs==null && valid.outMs==sound.source.info.durationMs)null else valid.outMs
        val placed=sound.placed.copy(startMs=valid.startMs,trimStartMs=valid.inMs,trimEndMs=end)
        if(placed==sound.placed)return true
        mutate(expected.copy(sounds=expected.sounds.mapIndexed{i,old->if(i==index)old.copy(placed=placed)else old}))
        status="Sound timing applied in milliseconds. Output timing stays fixed after clip edits."
        return true
    }
    fun trimSelected(start:Long,end:Long) {
        if(busy)return
        val p=project ?: return;val clip=p.timeline.clips.firstOrNull {it.id==smartClipId} ?: return
        val source=p.sources.first {it.path==clip.sourceId}
        if(start<0 || end-start<120 || (!source.info.isStill && end>source.info.durationMs)) {error="Keep at least 0.12 seconds inside the source.";return}
        if(start==clip.startMs && end==(clip.endMs ?: source.info.durationMs))return
        mutate(p.copy(timeline=p.timeline.trim(clip.id,start,end,source.info.durationMs),followCrop=null))
    }
    /** Marks source in/out, not visual left/right. Playback uses the edited output clock. */
    fun trimSelectedAtPlayhead(inPoint:Boolean) {
        if(busy)return
        val p=project ?: return
        val clip=p.timeline.clips.firstOrNull {it.id==smartClipId}
        if(clip==null){status="Select a clip before marking source in or out.";return}
        val source=p.sources.first {it.path==clip.sourceId}
        if(source.info.isStill){status="Use Still duration for a picture clip.";return}
        val visible=visibleFootagePosition()
        val at=p.timeline.locate(visible) ?: return
        if(p.timeline.clips[at.index].id!=clip.id){status="Move the playhead inside the selected clip before marking source in or out.";return}
        val sourceMs=clip.startMs+at.offsetMs
        val start=if(inPoint)sourceMs else clip.startMs
        val end=if(inPoint)(clip.endMs ?: source.info.durationMs) else sourceMs
        if(end-start<120){status="Keep at least 0.12 seconds in the selected clip.";return}
        if(start==clip.startMs && end==(clip.endMs ?: source.info.durationMs)){status="That source boundary is already set.";return}
        position=visible
        trimSelected(start,end)
        val next=project ?: return
        val index=next.timeline.clips.indexOfFirst {it.id==clip.id}
        // Keep the same source frame visible after earlier footage is removed.
        seek(next.timeline.startOf(index)+(sourceMs-start).coerceIn(0,(end-start-1).coerceAtLeast(0)))
        status=if(inPoint)"Source in set at the playhead. Undo restores the previous trim." else "Source out set at the playhead. Undo restores the previous trim."
    }
    val canUndo:Boolean get()=history.isNotEmpty()
    val canRedo:Boolean get()=future.isNotEmpty()
    fun removeClip(index: Int) { val p=project ?: return; mutate(p.copy(timeline=p.timeline.remove(p.timeline.clips[index].id),followCrop=null)) }
    fun moveClip(index: Int, offset: Int) {
        val p=project ?: return
        if(index !in p.timeline.clips.indices)return
        val target=(index.toLong()+offset).coerceIn(0L,p.timeline.clips.lastIndex.toLong()).toInt()
        reorderClip(p,p.timeline.clips[index].id,target)
    }
    /** Left and right refer to the output shown, even when global reverse is on. */
    fun moveSelectedVisual(direction:Int) {
        val p=project ?: return
        val index=p.timeline.clips.indexOfFirst {it.id==smartClipId}
        if(index<0 || direction !in listOf(-1,1))return
        moveClip(index,if(p.effects.reversed)-direction else direction)
    }
    /** Ruler and frame-step seeks share endpoint ownership with Home/End. */
    fun seekOutput(at:Long) {
        val p=project ?: return
        if(busy)return
        val output=at.coerceIn(0,p.outputDurationMs)
        when(output) {
            0L->seekOutputEdge(false)
            p.outputDurationMs->seekOutputEdge(true)
            else->seek(p.clock().mediaMsForOutput(output))
        }
    }
    fun seekOutputEdge(end:Boolean) {
        val p=project ?: return
        if(busy)return
        val spans=p.outputClipSpans()
        val span=if(end)spans.maxByOrNull {it.endMs} else spans.minByOrNull {it.startMs}
        span ?: return
        // An exact footage boundary can belong to a different clip after reversal.
        // Keep the endpoint inside the lane that actually owns this output edge.
        seek(p.mediaForClipOutput(span.index,if(end)span.endMs else span.startMs))
    }
    fun reorderClip(expected:DesktopProject,clipId:String,to:Int) {
        val p=project ?: return
        if(busy || p!==expected)return
        val from=p.timeline.clips.indexOfFirst {it.id==clipId}
        if(from<0 || to !in p.timeline.clips.indices || from==to)return
        val selected=smartClipId?.let {id->p.timeline.clips.firstOrNull {it.id==id}}
        val selectedIndex=p.timeline.clips.indexOfFirst {it.id==selected?.id}
        val local=if(selectedIndex>=0)(position-p.timeline.startOf(selectedIndex)).coerceIn(0,(selected!!.lengthMs-1).coerceAtLeast(0)) else null
        val next=p.copy(timeline=p.timeline.move(clipId,to-from),followCrop=null)
        mutate(next)
        if(local!=null)seek(next.timeline.startOf(next.timeline.clips.indexOfFirst {it.id==selected!!.id})+local)
        status="Moved clip ${from+1} to ${to+1}. Undo restores the order."
    }
    fun positionCaption(expected:DesktopProject,id:String,x:Float,y:Float) {
        val p=project ?: return
        if(busy || p!==expected || !x.isFinite() || !y.isFinite() || x !in 0f..1f || y !in 0f..1f)return
        val layer=p.captions.firstOrNull {it.id==id} ?: return
        if(layer.hidden || layer.locked || layer.keyframes.hasPositionValues() || layer.x==x && layer.y==y)return
        mutate(p.copy(captions=p.captions.map {if(it.id==id)it.copy(x=x,y=y)else it}))
        status="Text alignment changed. Render to inspect. Undo restores the position."
    }
    fun positionPicture(expected:DesktopProject,index:Int,x:Float,y:Float) {
        val p=project ?: return
        if(busy || p!==expected || !x.isFinite() || !y.isFinite() || x !in 0f..1f || y !in 0f..1f)return
        val layer=p.pictures.getOrNull(index) ?: return
        val v=layer.placement
        if(layer.hidden || v.cover || v.keyframes.hasPositionValues() || v.x==x && v.y==y)return
        mutate(p.copy(pictures=p.pictures.mapIndexed {i,old->if(i==index)old.copy(placement=v.copy(x=x,y=y))else old}))
        status="Picture alignment changed. Render to inspect. Undo restores the position."
    }
    fun transcriptCut(block: WordBlock, keepOnly: Boolean) {
        val p=project ?: return
        val selected=p.timeline.clips.firstOrNull {it.id==smartClipId}
        if(selected!=null && (selected.sourceId!=p.sources[selectedSource].path || block.endMs<=selected.startMs || block.startMs>=(selected.endMs ?: selected.startMs))) {status="That line is outside the selected clip. No change made.";return}
        val sourceCuts=if (keepOnly) TranscriptEdits.keepOnly(DesktopSpeech.words(p,selectedSource,smartClipId),block.firstIndex,block.lastIndex,p.sources[selectedSource].info.durationMs)
            else listOfNotNull(DesktopSpeech.words(p,selectedSource,smartClipId).cutRangeFor(block.firstIndex,block.lastIndex))
        val cuts=ClipToolScope.cuts(p.timeline,smartClipId,p.sources[selectedSource].path,sourceCuts)
        mutate(p.copy(timeline=ClipToolScope.remove(p.timeline,cuts,id),followCrop=null))
        status=if(selected!=null) {if(keepOnly)"Kept this line in the selected clip. Other clips are unchanged."else "Cut this line from the selected clip. Other clips are unchanged."} else if (keepOnly) "Kept this source line. Other sources are unchanged." else "Cut the selected line from the timeline."
    }
    fun findPauses() {
        val p=project ?: return
        if (DesktopSpeech.words(p,selectedSource,smartClipId).isEmpty()) { pauseStatus=PauseCutsStatus.NeedsWords; return }
        pauseStatus=PauseCutsStatus.Working
        work("Finding pauses and hesitations locally…") {
            try {
                val silence=media.silence(p.sources[selectedSource])
                val cuts=PauseCuts.suggest(DesktopSpeech.words(p,selectedSource,smartClipId),silence,p.sources[selectedSource].info.durationMs).flatMap { c ->
                    ClipToolScope.cuts(p.timeline,smartClipId,p.sources[selectedSource].path,listOf(c))
                }
                pauseStatus=PauseCutsStatus.Ready(cuts,cuts.indices.toSet()); status=if(cuts.isEmpty())"No pause or hesitation cuts found in this scope."else "Review the suggestions, then choose Cut."
            } catch (e: Exception) { pauseStatus=PauseCutsStatus.Failed; throw e }
        }
    }
    fun findScenes() {
        val p=project ?: return
        sceneStatus=SceneSplitsStatus.Working
        work("Finding scene changes locally…") {
            try {
                val points=ClipToolScope.points(p.timeline,smartClipId,p.sources[selectedSource].path,media.scenes(p.sources[selectedSource])).filter(p.timeline::canSplitAt)
                sceneStatus=SceneSplitsStatus.Ready(points,points.indices.toSet()); status=if(points.isEmpty())"No scene changes found in this scope."else "Review the scene boundaries, then choose Split."
            } catch (e: Exception) { sceneStatus=SceneSplitsStatus.Failed; throw e }
        }
    }
    fun findBeats() {
        val p=project ?: return
        beatStatus=BeatsStatus.Working
        work("Finding musical beats locally…") {
            try {
                val result=withContext(Dispatchers.Default) { BeatTrack.analyze(media.samples(p.sources[selectedSource].path),16000,p.sources[selectedSource].info.durationMs) }
                check(result.tempoBpm!=null && result.beatsMs.isNotEmpty()) { "No steady beat found. Use at least five seconds of rhythmic music." }
                val points=ClipToolScope.points(p.timeline,smartClipId,p.sources[selectedSource].path,result.beatsMs).filter(p.timeline::canSplitAt)
                beatStatus=BeatsStatus.Ready(result.onsetsMs,points,result.tempoBpm); status=if(points.isEmpty())"No splittable beats found in this scope."else "Review the beats. Snapping also applies to Split here."
            } catch (e: Exception) { beatStatus=BeatsStatus.Failed; throw e }
        }
    }
    internal val exportHistory=DesktopExportHistory()
    fun export(output: File,settings:DesktopProject?=project) {
        val p=settings ?: return
        work("Exporting locally with the shared FFmpeg engine…") {
            val result=exporter.export(p,output){status=it}
            // Remember confirmed choices only after a completed export. Cancellation
            // and a failed export leave both the project and its Undo history alone.
            if(project!=p) {
                val previous=project
                rememberEdit()
                project=p;pruneMasks();queueAutosave()
                // The preview keeps its picture when only the delivery container changes.
                // Encoding changes can change cached dimensions, cadence or audio quality.
                if(previous?.encoding!=p.encoding) {
                    player.stop();rendered?.delete();rendered=null;previewFrame=null;inspectedOutputMs=null
                }
            }
            val historyError=runCatching {exportHistory.record(File(result.path),p.format,p.encoding)}.exceptionOrNull()
            status="Export complete: ${result.path} · ${result.info.durationFormatted}"+(historyError?.let {" · Recent history could not be saved: ${it.message}"} ?: "")
        }
    }
    fun inspectFrame() {
        val p=project ?: return
        if(busy)return
        val at=if(player.engaged)player.positionMs else p.outputAt(position)
        position=p.clock().mediaMsForOutput(at).coerceIn(0,p.timeline.durationMs)
        frameJob?.cancel()
        player.stop()
        work("Rendering the current edited frame. Reverse and stabilization may take longer…") {
            val frame=exporter.editedFrame(p,at)
            try {
                if(project===p) {
                    previewFrame=frame.toComposeImageBitmap()
                    inspectedOutputMs=at.coerceIn(0,(p.outputDurationMs-40).coerceAtLeast(0))
                    status="Edited frame at ${time(inspectedOutputMs!!)}. Temporary MP4 preview, no audio/motion or delivery compression, cover or stream copy. Play edit renders the movie."
                }
            } finally {frame.flush()}
        }
    }
    fun preview(playWhenReady:Boolean=false) {
        val current=project ?: return
        if(current.format==OutputFormat.SVG || current.format.isTextArt) {
            status="SVG and text art can be exported. Their in-editor preview is still being ported.";return
        }
        // Playback previews the edit, not the chosen delivery container. Exporting
        // audio from a video project must not remove its picture from the monitor.
        val p=current.copy(format=when {
            current.sources[0].info.isStill -> OutputFormat.PNG
            current.sources[0].info.isVideo -> OutputFormat.MP4
            else -> OutputFormat.WAV
        })
        // A preview is judged on timing, cuts and effects, not on delivery sharpness. Above 720
        // lines the render itself is the slow part on a cheap laptop, so the preview is rendered
        // smaller and the status line says so. Export keeps the chosen resolution.
        val outputHeight=when(val chosen=p.encoding.resolution) {Resolution.ORIGINAL->p.sources.first().info.height;else->chosen.height}
        val smallerPreview=previewQuality!=PreviewQuality.FULL && outputHeight>720 && p.format.hasVideo
        val preview=p.takeIf {!smallerPreview} ?: p.copy(encoding=p.encoding.copy(resolution=Resolution.P720))
        player.stop();inspectedOutputMs=null
        val file=File.createTempFile("ffmpeggui-preview-", ".${preview.format.extension}").apply { delete() }
        work("Rendering an exact edited preview. This includes cuts and effects…") {
            try {
                exporter.export(preview,file){status=it}
                rendered?.delete(); rendered=file
                if (preview.format.hasVideo || preview.format.isImage) previewFrame=media.frame(file.path,0)?.toComposeImageBitmap()
                if(playWhenReady && !preview.sources[0].info.isStill)player.play(file,preview.outputAt(position))
                val note=if(smallerPreview)" Preview rendered at 720p to stay smooth on this machine; Export keeps your chosen quality." else ""
                status=if(preview.sources[selectedSource].info.isStill) "Edited picture is ready. Source file is unchanged." else "Edited preview is ready. Play inside the editor to inspect audio and motion."+note
            } catch (e: Exception) { file.delete(); throw e }
        }
    }
    fun listen() {
        val p=project ?: return
        val source=selectedSource;val clipId=smartClipId
        work(if(clipId==null)"Listening to this source locally…" else "Listening to the selected clip only…") {
            val warnings=mutableListOf<String>()
            suspend fun infer(path:String)=models.transcribe(path,DesktopModels.speechDirectory,{warnings+=it}) {step->
                scope.launch {status="$step locally. Stop ends the isolated model process."}
            }
            val words=if(clipId==null)infer(p.sources[source].path) else DesktopSpeech.useRawClip(p,clipId,media) {path,start,end->DesktopSpeech.onSourceClock(infer(path),start,end)}
            check(words.isNotEmpty()) {if(warnings.isEmpty())"No speech recognized. This does not prove the scope has no speech." else "No words recognized. "+warnings.joinToString(" ")}
            mutate(DesktopSpeech.apply(p,source,clipId,words))
            tab="Transcript";status="Heard ${words.size} words in ${if(clipId==null)"this source" else "the selected clip only"}. Check against playback before cutting."
            if(warnings.isNotEmpty())error="Transcript may be incomplete. "+warnings.joinToString(" ")
        }
    }
    fun follow() {
        val p=project ?: return
        if(p.sources.size>1){error="Following crop across multiple sources is still being ported. Use per-clip framing for now.";return}
        if(!DesktopModels.cutoutFile.isFile) { followStatus=FollowCropStatus.NoModel;return }
        followStatus=FollowCropStatus.Working(0f)
        work("Following the subject locally. Stop ends the isolated model process…") {
            try {
                val tracked=models.track(p.sources[selectedSource].path,p.sources[selectedSource].info.durationMs,DesktopModels.cutoutFile,progress={ value -> scope.launch { followStatus=FollowCropStatus.Working(value) } })
                val mapped=tracked.points.flatMap { point -> mapToTimeline(point.atMs,point.atMs+1,p.request().segments,0).map { point.copy(atMs=it.first) } }
                check(mapped.isNotEmpty()) { "No track points on the current timeline." }
                val size=FollowCropTrack.windowSize(tracked.frameWidth,tracked.frameHeight,9,16)
                mutate(p.copy(followCrop=FollowCropTrack(mapped,tracked.frameWidth,tracked.frameHeight,size.first,size.second,p.sources[selectedSource].path)))
                followStatus=FollowCropStatus.Idle;status="Following crop set. Render edited preview to inspect motion before export."
            } catch(e:CancellationException) { followStatus=FollowCropStatus.Idle;throw e }
            catch(e:Exception) { followStatus=FollowCropStatus.Failed;throw e }
        }
    }
    fun refineSubject(points:List<Float>,radius:Float,keep:Boolean)=work("Updating subject mask…") {
        val p=project ?: return@work
        require(points.size>=2 && points.size%2==0 && points.all {it.isFinite()})
        val key=p.image.key ?: error("Cut out a subject first.")
        val file=File(key.mask ?: error("Cut out a subject first."))
        val bitmap=javax.imageio.ImageIO.read(file) ?: error("Cannot read subject mask")
        val target=File(file.parentFile,"${UUID.randomUUID()}.png")
        try {
            val w=bitmap.width;val h=bitmap.height
            val mask=IntArray(w*h) {i->bitmap.getRGB(i%w,i/w) ushr 24}
            com.cuscus.ffmpeggui.core.cutout.MaskEditing.paint(mask,w,h,points.mapIndexed {i,v->v.coerceIn(0f,1f)*if(i%2==0)w else h}.toFloatArray(),radius.coerceIn(.002f,.25f)*w,keep)
            bitmap.setRGB(0,0,w,h,IntArray(w*h) {(mask[it] shl 24) or 0xffffff},0,w)
            check(javax.imageio.ImageIO.write(bitmap,"png",target))
            mutate(p.copy(image=p.image.copy(key=key.copy(mask=target.absolutePath))))
            status="Subject mask refined. Render to inspect. Undo restores the previous mask."
        } catch(e:Throwable) {target.delete();throw e} finally {bitmap.flush()}
    }
    fun cutoutPicture()=work("Finding picture subject offline…") {
        val p=project ?: return@work
        require(p.sources.first().info.isStill) {"Subject cutout currently needs a still picture."}
        val image=models.cutout(p.sources.first().path,DesktopModels.cutoutFile)
        val directory=DesktopMasks.directory()
        val file=File(directory,"${UUID.randomUUID()}.png")
        try {
            check(javax.imageio.ImageIO.write(image,"png",file))
            mutate(p.copy(image=p.image.copy(key=ColorKey(mode=KeyMode.SUBJECT,mask=file.absolutePath))))
            drawingFrame=null
            status="Subject mask ready. Render to inspect its edges. You can undo the cutout."
        } catch(e:Throwable) {file.delete();throw e} finally {image.flush()}
    }
    fun drawingBackground()=work("Rendering drawing background…") {
        val p=project ?: return@work
        val file=File.createTempFile("ffmpeggui-drawing-",".png")
        try {exporter.export(p.copy(format=OutputFormat.PNG,image=p.image.copy(strokes=emptyList(),border=null,corners=0f,output=ImageOutput())),file);drawingFrame=media.frame(file.path,0)?.toComposeImageBitmap();status="Drawing background ready. Render the finished picture to verify."} finally {file.delete()}
    }
    fun smartUi() = com.cuscus.ffmpeggui.SmartEditUi(
        pauseCuts=pauseStatus, sceneSplits=sceneStatus, beats=beatStatus, snapToBeats=snap,
        followCrop=followStatus, followCropSet=project?.followCrop!=null,
        onFindPauseCuts=::findPauses,
        onTogglePauseCut={ index -> (pauseStatus as? PauseCutsStatus.Ready)?.let { s -> pauseStatus=s.copy(chosen=toggle(s.chosen,index)) } },
        onApplyPauseCuts={ val p=project; val s=pauseStatus as? PauseCutsStatus.Ready; if (p!=null && s!=null) mutate(p.copy(timeline=ClipToolScope.remove(p.timeline,s.cuts.filterIndexed { i,_ -> i in s.chosen },id),followCrop=null)) },
        onDismissPauseCuts={ pauseStatus=PauseCutsStatus.Idle }, onListen={ tab="Transcript";listen() },
        onFindSceneSplits=::findScenes,
        onToggleSceneSplit={ index -> (sceneStatus as? SceneSplitsStatus.Ready)?.let { s -> sceneStatus=s.copy(chosen=toggle(s.chosen,index)) } },
        onApplySceneSplits={ val p=project; val s=sceneStatus as? SceneSplitsStatus.Ready; if (p!=null && s!=null) {mutate(p.copy(timeline=p.splitFootageAt(s.points.filterIndexed { i,_ -> i in s.chosen }),followCrop=null));status="Scene splits applied. Undo restores the previous timeline."} },
        onDismissSceneSplits={ sceneStatus=SceneSplitsStatus.Idle;status="Scene suggestions dismissed." }, onFindBeats=::findBeats,
        onToggleBeat={ index -> (beatStatus as? BeatsStatus.Ready)?.let { s -> beatStatus=s.copy(chosen=toggle(s.chosen,index)) } },
        onSnapToBeats={ snap=it },
        onApplyBeatCuts={ val p=project; val s=beatStatus as? BeatsStatus.Ready; if (p!=null && s!=null) mutate(p.copy(timeline=p.splitFootageAt(s.beatsMs.filterIndexed { i,_ -> i in s.chosen }),followCrop=null)) },
        onDismissBeats={ beatStatus=BeatsStatus.Idle }, onTrackSubject=::follow,
        onStopFollowCrop={ job?.cancel(); followStatus=FollowCropStatus.Idle },
        onClearFollowCrop={ project?.let { mutate(it.copy(followCrop=null)) } }, onOpenCutoutModel={ tab="Models" }
    )
    fun close() { autosaveJob?.cancel();proxyJob?.cancel();player.stop(); job?.cancel(); frameJob?.cancel(); rendered?.delete() }
}
private fun toggle(set: Set<Int>, index: Int) = if (index in set) set-index else set+index
fun time(ms: Long) = java.lang.String.format(java.util.Locale.US,"%d:%02d.%01d",ms/60000,(ms/1000)%60,(ms/100)%10)
