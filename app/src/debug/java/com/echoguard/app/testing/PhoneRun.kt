package com.echoguard.app.testing

import android.app.Activity
import android.app.Instrumentation
import android.os.*
import android.content.Intent
import android.media.*
import android.view.WindowManager
import android.widget.TextView
import com.echoguard.app.EchoGuardApplication
import com.echoguard.app.core.ai.*
import com.echoguard.app.core.audio.*
import com.echoguard.app.core.domain.*
import org.json.JSONObject
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.*

class RunScreen : Activity() {
    companion object { @Volatile var current: RunScreen?=null }
    override fun onResume(){ super.onResume(); current=this }
    override fun onPause(){ current=null; super.onPause() }
    lateinit var label: TextView
    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        label = TextView(this).apply { textSize=20f;setPadding(64,180,64,60);text="EchoGuard   ·   正在加载模型" }
        setContentView(label)
    }
}

class PhoneRun : Instrumentation() {
    private var mode = "offline"
    private var first = 0
    private var count = 49
    private lateinit var engine: OfflineSpeechEngine
    private lateinit var dialect: DialectSpeechEngine
    private lateinit var screen: RunScreen
    private fun now()=SystemClock.elapsedRealtime()
    private fun emit(json:JSONObject){
        json.put("wall_ms",System.currentTimeMillis()).put("elapsed_ms",now())
        sendStatus(1, Bundle().apply{putString("data",json.toString())})
    }
    override fun onCreate(args:Bundle?) {
        super.onCreate(args)
        mode=args?.getString("mode")?:"offline"
        first=args?.getString("first")?.toInt()?:0
        count=args?.getString("count")?.toInt()?:49
        start()
    }
    override fun onStart() {
        val t=now()
        val output=Bundle()
        var success=false
        try {
            while(targetContext.applicationContext==null && now()-t<10000)Thread.sleep(50)
            val app=targetContext.applicationContext as EchoGuardApplication
            while(runCatching { app.repository }.isFailure && now()-t<10000)Thread.sleep(50)
            val repo=app.repository
            engine=repo.speechEngine
            dialect=repo.javaClass.getDeclaredField("dialectSpeechEngine").apply{isAccessible=true}.get(repo) as DialectSpeechEngine
            while(!(engine.isInitialized && dialect.isReady) && now()-t<100000) Thread.sleep(100)
            check(engine.isInitialized && dialect.isReady){"model init"}
            val modelMs=now()-t
            emit(JSONObject().put("event","ready").put("init_ms",modelMs).put("mode",mode).put("model",Build.MODEL).put("api",Build.VERSION.SDK_INT))
            val until=now()+15000
            while(RunScreen.current==null && now()<until)Thread.sleep(100)
            if(RunScreen.current!=null) screen=RunScreen.current!!
            if(mode=="mic") check(::screen.isInitialized){"mic requires screen"}
            val cases=targetContext.assets.open("regression/cases.tsv").bufferedReader().readLines()
            for(i in first until first+count){
                val mic=mode=="mic"
                val parts=cases[if(mic)0 else i].split('\t')
                val kw=if(mic)"A38" else parts[1]
                val item=JSONObject().put("event","result").put("i",i).put("mode",mode).put("target",kw)
                val title=if(mic)"近场麦克风测试 · 仅在内存处理" else "离线语音回放 · 麦克风关闭"
                if(::screen.isInitialized) runOnMainSync {screen.label.text="EchoGuard\n\n"+title+"\n\n"+(i-first+1)+" / "+count+"\n\n目标   "+kw}
                if(mic) check(RunScreen.current!=null){"foreground lost"}
                val pcm=if(mic) capture(i,item) else {
                    val b=targetContext.assets.open("regression/"+parts[0]+".pcm").use{it.readBytes()}
                    val data=ShortArray(b.size/2)
                    ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(data)
                    data
                }
                try{evaluate(pcm,kw,item,mic)}finally{pcm.fill(0)}
                item.put("pss_kib",Debug.getPss())
                emit(item)
            }
            success=true
            output.putString("summary","completed "+count+" in "+(now()-t)+"ms")
        }catch(e:Throwable){output.putString("error",e.stackTraceToString().take(1600))}
        finally {
            if(::screen.isInitialized) runOnMainSync{screen.finish()}
            finish(if(success) Activity.RESULT_OK else Activity.RESULT_CANCELED,output)
        }
    }
    @Suppress("MissingPermission")
    private fun capture(i:Int,item:JSONObject):ShortArray {
        val ch=AudioFormat.CHANNEL_IN_MONO
        val fmt=AudioFormat.ENCODING_PCM_16BIT
        val rec=AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION,16000,ch,fmt,maxOf(AudioRecord.getMinBufferSize(16000,ch,fmt)*4,32000))
        val pcm=ShortArray(16000*7)
        try{
            rec.startRecording()
            check(rec.recordingState==AudioRecord.RECORDSTATE_RECORDING)
            val begin=now()
            emit(JSONObject().put("event","play").put("i",i))
            var off=0
            while(off<pcm.size) {
                val got=rec.read(pcm,off,minOf(1600,pcm.size-off))
                check(got>0){"mic read "+got}
                off+=got
            }
            item.put("capture_ms",now()-begin).put("input_type",rec.routedDevice?.type?:-1)
        }finally{
            if(rec.recordingState==AudioRecord.RECORDSTATE_RECORDING) rec.stop()
            rec.release()
        }
        fun db(start:Int,end:Int):Double{
            var sum=0.0
            for(k in start until end)sum+=pcm[k].toDouble()*pcm[k]
            return 10*log10(max(1.0,sum/(end-start))/1073741824.0)
        }
        item.put("floor_dbfs",db(0,8000)).put("max_dbfs",(0 until pcm.size step 1600).maxOf{db(it,it+1600)})
        item.put("clipped",pcm.count{abs(it.toInt())>=32760})
        return pcm
    }
    private fun evaluate(pcm:ShortArray,kw:String,item:JSONObject,mic:Boolean){
        val begin=now()
        val tasks=listOf(WatchTask("trial",kw,if(kw=="MU5101")TaskCategory.STATION_GATE else TaskCategory.QUEUE_NUMBER,expiresAtMs=null))
        val tracker=SpeechEventTracker()
        val gate=TwoStageVadGate()
        val booster=FarFieldAudioBooster()
        engine.resetSession()
        var primary=""
        var cues=0
        var high=0
        var low=0
        var awake=false
        var firstMs=-1L
        var active=0
        var peak=0L
        fun apply(r:OfflineSpeechEngine.SpeechInferenceResult?,end:Long,final:Boolean,loud:Boolean,wake:Boolean){
            if(r!=null||final){
                val p=r?.primaryText.orEmpty()
                if(p.isNotBlank())primary=p
                tracker.reconcilePrimaryText(p,final)
                r?.matchEvaluations?.forEach{tracker.offer(it,end)}
                if(wake)cues+=tracker.pollInstantWake(end).size
            }
            tracker.advance(end,loud,final).forEach{if(it.match.level==MatchLevel.HIGH_CONFIDENCE)high++ else low++}
            if(firstMs<0 && cues+high+low>0)firstMs=end/16
        }
        for(off in pcm.indices step 800){
            val tick=now()
            val frame=ShortArray(800)
            pcm.copyInto(frame,0,off,minOf(off+800,pcm.size))
            val end=off+800L
            val gain=booster.processInPlace(frame)
            val dec=gate.evaluate(frame,nowMs=end/16)
            val wake=dec.shouldWakeAiEngine
            tracker.noteVoiceActivity(end,dec.isEnergetic)
            val result=if(wake){
                active++
                val input=if(awake)frame else FarFieldAudioBooster.boostWindow(pcm.copyOfRange(maxOf(0,end.toInt()-4800),minOf(pcm.size,end.toInt())),gain)
                engine.processAudioFrame(input,input.size,tasks)
            }else if(awake)engine.flushRealtimeSession(tasks) else null
            apply(result,end,(!wake && awake)||result?.isFinal==true,dec.isEnergetic,wake)
            awake=wake
            peak=maxOf(peak,now()-tick)
        }
        apply(engine.flushRealtimeSession(tasks),pcm.size.toLong(),true,false,false)
        val startReview=now()
        var path="none"
        var outcome=if(high+cues>0)"AUTO" else if(low>0)"REVIEW" else "MISS"
        item.put("stream",outcome)
        if(outcome=="MISS"){
            val speech=if(mic)pcm else pcm.copyOfRange(32000,pcm.size-35200)
            val review=NoiseReviewPipeline.run(primary,speech,tasks,System.currentTimeMillis(),engine::transcribePrimaryPcm,engine::transcribePrimaryAlternatives)
            if(review.match!=null)path=review.path
            else if(now()-startReview<6000){
                val txt=dialect.transcribe(speech)
                if(DialectReviewPolicy.choose(primary,txt,tasks,System.currentTimeMillis())!=null)path="dialect"
            }
            if(now()-startReview>6000)path="timeout"
            if(path!="none" && path!="timeout")outcome="REVIEW"
            if(!mic)speech.fill(0)
        }
        val stop=now()
        if(!mic)item.put("primary",primary)
        item.put("decision",outcome).put("path",path).put("cues",cues).put("high",high).put("review",low)
            .put("stream_ms",startReview-begin).put("review_ms",stop-startReview).put("total_ms",stop-begin)
            .put("frames",(pcm.size+799)/800).put("active",active).put("audio_ms",pcm.size/16)
            .put("first_input_ms",firstMs).put("max_frame_ms",peak)
    }
}
