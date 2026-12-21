package app.orubus.exwa.call

import android.content.Context
import android.graphics.SurfaceTexture
import android.view.TextureView
import org.webrtc.EglBase
import org.webrtc.EglRenderer
import org.webrtc.GlRectDrawer

// Keep both invitation video sinks in the normal view hierarchy. A
// SurfaceView overlay would ignore Compose clipping and cover the small tile.
internal class CallTexture(context:Context):TextureView(context),TextureView.SurfaceTextureListener {
    val renderer=EglRenderer("EXWA call")
    private var released=false
    fun attach(shared:EglBase.Context,self:Boolean){
        renderer.init(shared,EglBase.CONFIG_PLAIN,GlRectDrawer())
        renderer.setMirror(self)
        surfaceTextureListener=this
        surfaceTexture?.let{onSurfaceTextureAvailable(it,width,height)}
    }
    fun release(){
        if(released)return
        released=true
        surfaceTextureListener=null
        renderer.release()
    }
    override fun onSurfaceTextureAvailable(texture:SurfaceTexture,w:Int,h:Int){
        if(released)return
        onSurfaceTextureSizeChanged(texture,w,h)
        renderer.createEglSurface(texture)
    }
    override fun onSurfaceTextureSizeChanged(texture:SurfaceTexture,w:Int,h:Int){
        if(!released && w>0 && h>0)renderer.setLayoutAspectRatio(w.toFloat()/h)
    }
    override fun onSurfaceTextureUpdated(texture:SurfaceTexture){}
    override fun onSurfaceTextureDestroyed(texture:SurfaceTexture):Boolean{
        if(released)return true
        renderer.releaseEglSurface { texture.release() }
        return false
    }
}
