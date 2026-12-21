package app.orubus.exwa

import android.graphics.Color
import android.graphics.SurfaceTexture
import android.os.Handler
import android.os.HandlerThread
import android.util.Size
import android.view.Surface
import app.orubus.exwa.ui.screens.CaptureLens
import app.orubus.exwa.ui.screens.Lens
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

// Exercise the device GL implementation with a generated frame only.
internal fun verifyCaptureLens() {
    val thread=HandlerThread("CheckCapture").apply{start()}
    val worker=Handler(thread.looper)
    val done=CompletableFuture<Unit>()
    worker.post {
        val preview=SurfaceTexture(false).apply{setDefaultBufferSize(128,128)}
        val output=Surface(preview)
        val lens=CaptureLens()
        fun close(){
            lens.close()
            output.release()
            preview.release()
        }
        try{
            val size=Size(128,128)
            val source=lens.open(output,size,size,0,false,worker){
                try{
                    lens.render(Lens.Plain,false)
                    val colors=mutableSetOf<Int>()
                    for(style in Lens.values()){
                        val image=lens.photo(style)
                        val center=image.getPixel(64,64)
                        colors.add(center)
                        if(style==Lens.Plain)check(Color.red(center)>Color.blue(center))
                        if(style==Lens.Fisheye)check(image.getPixel(0,0)==Color.BLACK)
                        if(style==Lens.Mono)check(Color.red(center)==Color.green(center))
                        image.recycle()
                    }
                    check(colors.size>=5)
                    done.complete(Unit)
                }catch(e:Throwable){done.completeExceptionally(e)}
                finally{close()}
            }
            val canvas=source.lockCanvas(null)
            canvas.drawColor(Color.rgb(194,118,55))
            source.unlockCanvasAndPost(canvas)
        }catch(e:Throwable){done.completeExceptionally(e);close()}
    }
    try{done.get(12,TimeUnit.SECONDS)}
    finally{thread.quitSafely();thread.join(2000)}
}
