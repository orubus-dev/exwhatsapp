package app.orubus.exwa.call

import android.graphics.SurfaceTexture
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.opengl.Matrix
import android.os.Handler
import android.util.Size
import android.view.Surface
import org.webrtc.EglBase
import org.webrtc.GlRectDrawer
import org.webrtc.GlUtil
import java.io.Closeable

// Camera2 supplies a sensor-corrected texture transform. Bake it into the
// pixels so receivers which prioritize upright RTP headers also see an
// upright picture. The encoder and GPU surface belong to the same worker.
internal class CameraBlit private constructor(private val egl:EglBase):Closeable {
    private var id=0
    private var texture:SurfaceTexture?=null
    private var input:Surface?=null
    private val drawer=GlRectDrawer()
    val surface:Surface get()=requireNotNull(input)
    var framePeriodNs=50_000_000L
    private var nextNs=0L
    private val transform=FloatArray(16)

    private fun setup(handler:Handler,output:Surface,size:Size,encoded:Size,
                      front:Boolean,display:Int,failed:()->Unit){
        egl.createSurface(output)
        egl.makeCurrent()
        id=GlUtil.generateTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES)
        val source=SurfaceTexture(id)
        texture=source
        source.setDefaultBufferSize(size.width,size.height)
        input=Surface(source)
        source.setOnFrameAvailableListener({ frame->
            if(texture!==frame)return@setOnFrameAvailableListener
            try{
                frame.updateTexImage()
                val now=frame.timestamp
                // Limit the encoder input, never drop individual P-frames
                // after encoding. Allow jitter on 15 fps cameras.
                if(nextNs>now && nextNs-now<500_000_000L)return@setOnFrameAvailableListener
                // Retain the fractional cadence on a 30 fps camera instead of
                // rounding every interval up to the next camera frame.
                nextNs=if(now<nextNs || now-nextNs>framePeriodNs)now+framePeriodNs else nextNs+framePeriodNs
                frame.getTransformMatrix(transform)
                Matrix.translateM(transform,0,0.5f,0.5f,0f)
                if(front)Matrix.scaleM(transform,0,-1f,1f,1f)
                Matrix.rotateM(transform,0,if(front)display.toFloat() else -display.toFloat(),0f,0f,1f)
                Matrix.translateM(transform,0,-0.5f,-0.5f,0f)
                drawer.drawOes(id,transform,size.width,size.height,0,0,encoded.width,encoded.height)
                egl.swapBuffers(now)
            }catch(_:Exception){failed()}
        },handler)
    }

    override fun close(){
        val frame=texture
        texture=null
        runCatching{frame?.setOnFrameAvailableListener(null)}
        runCatching{input?.release()}
        runCatching{frame?.release()}
        runCatching{drawer.release()}
        if(id!=0)runCatching{GLES20.glDeleteTextures(1,intArrayOf(id),0)}
        runCatching{egl.release()}
    }

    companion object {
        fun open(handler:Handler,output:Surface,size:Size,encoded:Size,front:Boolean,
                 display:Int,failed:()->Unit):CameraBlit{
            val renderer=CameraBlit(EglBase.create(null,EglBase.CONFIG_RECORDABLE))
            try{
                renderer.setup(handler,output,size,encoded,front,display,failed)
                return renderer
            }catch(e:Exception){renderer.close();throw e}
        }
    }
}
