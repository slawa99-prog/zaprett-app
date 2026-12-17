package com.slawa99.pockettv

import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.graphics.SurfaceTexture
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaExtractor
import android.media.MediaFormat
import android.os.*
import android.view.Surface
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** Only invoked by an explicit YouTube TV trial. Never runs at boot or during selection. */
internal object CodecProbes {
    enum class Clip(val file: String, val mime: String) {
        AVC("avc.mp4", "video/avc"), VP9("vp9.webm", "video/x-vnd.on2.vp9"),
        AV1("av1.mp4", "video/av01"), AAC("aac.m4a", "audio/mp4a-latm"), OPUS("opus.webm", "audio/opus")
    }
    enum class Result { OK, OK_HW, OK_SW, NO_DECODER, EXTRACT, OPEN, CONFIG, START, OUTPUT, RESOURCE, TIMEOUT, CRASH, SKIP }
    const val DONE = 100
    const val BEGIN = 101

    // Worker thread only. A vendor codec can hang inside a native call. Never
    // wait indefinitely and never share the player's process with those calls.
    fun run(context: Context): String {
        check(Looper.myLooper()!=Looper.getMainLooper())
        val done=CountDownLatch(1)
        val results=Array(Clip.entries.size) { Result.SKIP }
        var active=-1
        val reply=object : ResultReceiver(null) {
            override fun onReceiveResult(resultCode: Int, resultData: Bundle?) {
                synchronized(results) {
                    if (done.count==0L) return
                    when (resultCode) {
                        DONE -> done.countDown()
                        BEGIN -> active=resultData?.getInt("index",-1) ?: -1
                        in results.indices -> {
                            results[resultCode]=Result.entries.getOrNull(resultData?.getInt("value",-1) ?: -1) ?: Result.SKIP
                            active=-1
                        }
                    }
                }
            }
        }
        val link=object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, binder: IBinder) = Unit
            override fun onServiceDisconnected(name: ComponentName) = done.countDown()
            override fun onBindingDied(name: ComponentName) = done.countDown()
            override fun onNullBinding(name: ComponentName) = done.countDown()
        }
        val intent=Intent(context, CodecProbeService::class.java).putExtra("response",reply)
        try {
            if (!context.bindService(intent,link,Context.BIND_AUTO_CREATE)) return "нет связи"
            val received=done.await(14,TimeUnit.SECONDS)
            synchronized(results) {
                done.countDown()
                if (active in results.indices) results[active]=if (received) Result.CRASH else Result.TIMEOUT
                return Clip.entries.joinToString("  ") { it.name + "=" + results[it.ordinal].name }
            }
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            return "прервано"
        } catch (_: RuntimeException) {
            return "недоступно"
        } finally {
            runCatching { context.unbindService(link) }
        }
    }
}

/** Private secondary process. The samples use an off-screen output and no AudioTrack. */
class CodecProbeService : Service() {
    @Volatile private var checking=false
    @Suppress("DEPRECATION")
    override fun onBind(intent: Intent): IBinder? {
        val reply=intent.getParcelableExtra<ResultReceiver>("response") ?: return null
        if (android.app.Application.getProcessName()!=packageName+":codecprobe") return null
        checking=true
        thread(name="local-codecs",isDaemon=true) {
            try {
                for (clip in CodecProbes.Clip.entries) {
                    reply.send(CodecProbes.BEGIN,Bundle().apply { putInt("index",clip.ordinal) })
                    val result=test(clip)
                    reply.send(clip.ordinal,Bundle().apply { putInt("value",result.ordinal) })
                }
            } finally {
                checking=false
                reply.send(CodecProbes.DONE,null)
            }
        }
        return Binder()
    }

    override fun onDestroy() {
        super.onDestroy()
        // Drop resources even when a native vendor method never returned.
        if (checking && android.app.Application.getProcessName()==packageName+":codecprobe")
            android.os.Process.killProcess(android.os.Process.myPid())
    }

    private fun test(clip: CodecProbes.Clip): CodecProbes.Result {
        val extractor=MediaExtractor()
        var texture: SurfaceTexture?=null
        var surface: Surface?=null
        var codec: MediaCodec?=null
        var step=CodecProbes.Result.EXTRACT
        try {
            assets.openFd("decoder/"+clip.file).use {
                extractor.setDataSource(it.fileDescriptor,it.startOffset,it.length)
            }
            if (extractor.trackCount!=1) return step
            val format=extractor.getTrackFormat(0)
            if (format.getString(MediaFormat.KEY_MIME)!=clip.mime) return step
            extractor.selectTrack(0)
            step=CodecProbes.Result.OPEN
            val list=MediaCodecList(MediaCodecList.REGULAR_CODECS)
            val name=list.findDecoderForFormat(format) ?: return CodecProbes.Result.NO_DECODER
            val info=list.codecInfos.firstOrNull { it.name==name }
            codec=MediaCodec.createByCodecName(name)
            step=CodecProbes.Result.CONFIG
            if (clip.mime.startsWith("video/")) {
                texture=SurfaceTexture(false)
                surface=Surface(texture)
            }
            codec.configure(format,surface,null,0)
            step=CodecProbes.Result.START
            codec.start()
            step=CodecProbes.Result.OUTPUT
            return drain(codec,extractor,info)
        } catch (e: MediaCodec.CodecException) {
            if (e.errorCode==MediaCodec.CodecException.ERROR_INSUFFICIENT_RESOURCE ||
                e.errorCode==MediaCodec.CodecException.ERROR_RECLAIMED) return CodecProbes.Result.RESOURCE
            return step
        } catch (_: Exception) {
            return step
        } finally {
            runCatching { codec?.release() }
            runCatching { surface?.release() }
            runCatching { texture?.release() }
            runCatching { extractor.release() }
        }
    }

    private fun drain(codec: MediaCodec, extractor: MediaExtractor, decoder: MediaCodecInfo?): CodecProbes.Result {
        val deadline=SystemClock.elapsedRealtime()+1900
        val output=MediaCodec.BufferInfo()
        val pts=hashSetOf<Long>()
        var eos=false
        while (SystemClock.elapsedRealtime()<deadline) {
            val input=if (eos) -1 else codec.dequeueInputBuffer(5000L)
            if (input>=0) {
                val buffer=codec.getInputBuffer(input) ?: return CodecProbes.Result.OUTPUT
                buffer.clear()
                val bytes=extractor.readSampleData(buffer,0)
                if (bytes<0) {
                    codec.queueInputBuffer(input,0,0,0L,MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                    eos=true
                } else {
                    codec.queueInputBuffer(input,0,bytes,extractor.sampleTime,0)
                    extractor.advance()
                }
            }
            val index=codec.dequeueOutputBuffer(output,5000L)
            if (index>=0) {
                val last=output.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM!=0
                if (output.size>0 && output.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG==0) pts.add(output.presentationTimeUs)
                codec.releaseOutputBuffer(index,false)
                if (pts.size>=3) {
                    return when {
                        decoder==null || Build.VERSION.SDK_INT<29 -> CodecProbes.Result.OK
                        decoder.isHardwareAccelerated -> CodecProbes.Result.OK_HW
                        decoder.isSoftwareOnly -> CodecProbes.Result.OK_SW
                        else -> CodecProbes.Result.OK
                    }
                }
                if (last) return CodecProbes.Result.OUTPUT
            }
        }
        return CodecProbes.Result.TIMEOUT
    }
}
