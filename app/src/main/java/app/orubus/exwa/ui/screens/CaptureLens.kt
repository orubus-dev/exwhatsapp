package app.orubus.exwa.ui.screens

import android.graphics.Bitmap
import android.graphics.SurfaceTexture
import android.opengl.EGL14.*
import android.opengl.EGLConfig
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.opengl.GLES11Ext.GL_TEXTURE_EXTERNAL_OES
import android.opengl.GLES20.*
import android.opengl.Matrix
import android.os.Handler
import android.util.Size
import android.view.Surface
import java.io.Closeable
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.webrtc.GlShader
import org.webrtc.GlUtil

internal enum class Lens(val label:String, val chip:Long) {
    Plain("Original",0xff454545), Fisheye("Fisheye",0xff232327), TV("Vintage TV",0xff706c6c),
    Indie("Indie kid",0xffffb065), Mono("Mono",0xff888888), Arctic("Arctic",0xff91ceff),
    Sunset("Sunset",0xffff867a), Halo("Halo",0xfff8d2ef), Mirror("Mirror",0xffab8dcc),
    Midnight("Midnight",0xff294366), Paper("Paper",0xfff3ddaf),
    Sky("Sky",0xff8aceee), Aurora("Aurora",0xff9660dd), Sand("Sand",0xfff9be82),
    Charm("Kitten freckles",0xffdb93aa), Grain("Silver grain",0xffb3cdc1)
}

// All three destinations use the same texture and fragment program. Keeping
// a single EGL context on the camera worker avoids CPU copies during recording.
internal class CaptureLens : Closeable {
    private val display=eglGetDisplay(EGL_DEFAULT_DISPLAY)
    private var context=EGL_NO_CONTEXT
    private var preview=EGL_NO_SURFACE
    private var movie=EGL_NO_SURFACE
    private lateinit var config:EGLConfig
    private var program:GlShader?=null
    private var texture:SurfaceTexture?=null
    private var input:Surface?=null
    private var textureId=0
    private var rotation=0f
    private val matrix=FloatArray(16)
    private var size=Size(1,1)
    private val quad=GlUtil.createFloatBuffer(floatArrayOf(-1f,-1f,1f,-1f,-1f,1f,1f,1f))
    private val dimensions=IntArray(2)
    private var lastFrame=0L
    var faceRotation=0
    private var sourceAspect=1f
    private val face=floatArrayOf(.5f,.5f,0f,0f)
    private var seed=0f

    // Camera2 face bounds use the sensor's active array, whereas the texture
    // uses the largest matching center crop. Keep only the current rectangle.
    fun track(bounds:android.graphics.Rect?,area:android.graphics.Rect){
        if(bounds==null || bounds.isEmpty || area.isEmpty){
            face[2]=0f
            return
        }
        val w=minOf(area.width().toFloat(),area.height()*sourceAspect)
        val h=minOf(area.height().toFloat(),area.width()/sourceAspect)
        val mix=if(face[2]>0f).4f else 1f
        face[0]+=mix*(.5f+(bounds.exactCenterX()-area.exactCenterX())/w-face[0])
        face[1]+=mix*(.5f+(bounds.exactCenterY()-area.exactCenterY())/h-face[1])
        face[2]+=mix*(bounds.width()/w-face[2])
        face[3]+=mix*(bounds.height()/h-face[3])
    }

    fun open(output:Surface,sensor:Size,upright:Size,degrees:Int,front:Boolean,worker:Handler,frame:()->Unit):Surface {
        check(eglInitialize(display,null,0,null,0))
        val configs=arrayOfNulls<EGLConfig>(1)
        check(eglChooseConfig(display,intArrayOf(EGL_RED_SIZE,8,EGL_GREEN_SIZE,8,EGL_BLUE_SIZE,8,
            EGL_RENDERABLE_TYPE,EGL_OPENGL_ES2_BIT,EGL_SURFACE_TYPE,EGL_WINDOW_BIT,
            0x3142,1,EGL_NONE),0,configs,0,1,IntArray(1),0))
        config=requireNotNull(configs[0])
        context=eglCreateContext(display,config,EGL_NO_CONTEXT,intArrayOf(EGL_CONTEXT_CLIENT_VERSION,2,EGL_NONE),0)
        check(context!=EGL_NO_CONTEXT)
        preview=window(output)
        bind(preview)
        size=upright
        sourceAspect=sensor.width.toFloat()/sensor.height
        rotation=if(front) degrees.toFloat() else -degrees.toFloat()
        program=GlShader("attribute vec2 p; varying vec2 uv; void main(){uv=p*.5+.5; gl_Position=vec4(p,0.,1.);}",fragment)
        textureId=GlUtil.generateTexture(GL_TEXTURE_EXTERNAL_OES)
        val stream=SurfaceTexture(textureId)
        texture=stream
        stream.setDefaultBufferSize(sensor.width,sensor.height)
        stream.setOnFrameAvailableListener({ if(it===texture)frame() },worker)
        return Surface(stream).also{input=it}
    }

    private fun window(out:Surface)=eglCreateWindowSurface(display,config,out,intArrayOf(EGL_NONE),0)
        .also{check(it!=EGL_NO_SURFACE)}
    private fun bind(target:EGLSurface){check(eglMakeCurrent(display,target,target,context))}
    fun attach(out:Surface){movie=window(out);lastFrame=0}
    fun detach(){
        if(movie!=EGL_NO_SURFACE){
            eglMakeCurrent(display,preview,preview,context)
            eglDestroySurface(display,movie)
            movie=EGL_NO_SURFACE
        }
    }

    private fun draw(width:Int,height:Int,effect:Lens,note:Boolean,flip:Boolean=false){
        val shader=requireNotNull(program)
        glViewport(0,0,width,height)
        shader.useProgram()
        shader.setVertexAttribArray("p",2,quad)
        glActiveTexture(GL_TEXTURE0)
        glBindTexture(GL_TEXTURE_EXTERNAL_OES,textureId)
        glUniform1i(shader.getUniformLocation("imageTex"),0)
        glUniformMatrix4fv(shader.getUniformLocation("transform"),1,false,matrix,0)
        val ratio=width.toFloat()/height
        val source=size.width.toFloat()/size.height
        glUniform2f(shader.getUniformLocation("crop"),minOf(1f,ratio/source),minOf(1f,source/ratio)*(if(flip)-1f else 1f))
        glUniform1f(shader.getUniformLocation("aspect"),ratio)
        glUniform1i(shader.getUniformLocation("style"),effect.ordinal)
        if(effect==Lens.Charm){
            glUniform4fv(shader.getUniformLocation("face"),1,face,0)
            glUniform1i(shader.getUniformLocation("turn"),faceRotation)
        }
        if(effect==Lens.Grain)glUniform1f(shader.getUniformLocation("grainPhase"),seed)
        glUniform1i(shader.getUniformLocation("roundNote"),if(note)1 else 0)
        glDrawArrays(GL_TRIANGLE_STRIP,0,4)
        GlUtil.checkNoGLES2Error("Camera render")
    }

    fun render(effect:Lens,note:Boolean){
        val stream=requireNotNull(texture)
        bind(preview)
        stream.updateTexImage()
        seed=(stream.timestamp/50_000_000L%127L).toFloat()
        stream.getTransformMatrix(matrix)
        Matrix.translateM(matrix,0,.5f,.5f,0f)
        Matrix.rotateM(matrix,0,rotation,0f,0f,1f)
        Matrix.translateM(matrix,0,-.5f,-.5f,0f)
        check(eglQuerySurface(display,preview,EGL_WIDTH,dimensions,0))
        check(eglQuerySurface(display,preview,EGL_HEIGHT,dimensions,1))
        draw(dimensions[0],dimensions[1],effect,note)
        check(eglSwapBuffers(display,preview))
        if(movie!=EGL_NO_SURFACE){
            val now=System.nanoTime()
            if(now-lastFrame<30_000_000L)return
            lastFrame=now
            bind(movie)
            if(note)draw(720,720,effect,true) else draw(size.width,size.height,effect,false)
            EGLExt.eglPresentationTimeANDROID(display,movie,now)
            check(eglSwapBuffers(display,movie))
        }
    }

    fun photo(effect:Lens):Bitmap {
        bind(preview)
        val w=size.width
        val h=size.height
        val color=GlUtil.generateTexture(GL_TEXTURE_2D)
        val buffers=IntArray(1)
        glGenFramebuffers(1,buffers,0)
        try{
            glTexImage2D(GL_TEXTURE_2D,0,GL_RGBA,w,h,0,GL_RGBA,GL_UNSIGNED_BYTE,null)
            glBindFramebuffer(GL_FRAMEBUFFER,buffers[0])
            glFramebufferTexture2D(GL_FRAMEBUFFER,GL_COLOR_ATTACHMENT0,GL_TEXTURE_2D,color,0)
            check(glCheckFramebufferStatus(GL_FRAMEBUFFER)==GL_FRAMEBUFFER_COMPLETE)
            draw(w,h,effect,false,true)
            val bytes=ByteBuffer.allocateDirect(w*h*4).order(ByteOrder.nativeOrder())
            glReadPixels(0,0,w,h,GL_RGBA,GL_UNSIGNED_BYTE,bytes)
            GlUtil.checkNoGLES2Error("Capture photo")
            return Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888).apply{copyPixelsFromBuffer(bytes)}
        }finally{
            glBindFramebuffer(GL_FRAMEBUFFER,0)
            glDeleteFramebuffers(1,buffers,0)
            glDeleteTextures(1,intArrayOf(color),0)
        }
    }

    override fun close(){
        val stream=texture
        texture=null
        stream?.setOnFrameAvailableListener(null)
        input?.release()
        stream?.release()
        detach()
        if(context!=EGL_NO_CONTEXT){
            program?.release()
            if(textureId!=0)glDeleteTextures(1,intArrayOf(textureId),0)
            eglMakeCurrent(display,EGL_NO_SURFACE,EGL_NO_SURFACE,EGL_NO_CONTEXT)
            if(preview!=EGL_NO_SURFACE)eglDestroySurface(display,preview)
            eglDestroyContext(display,context)
        }
        eglReleaseThread()
        eglTerminate(display)
    }

    companion object {
        private const val fragment="""
            #extension GL_OES_EGL_image_external : require
            precision mediump float;
            #ifdef GL_FRAGMENT_PRECISION_HIGH
            #define GRAIN_PRECISION highp
            #else
            #define GRAIN_PRECISION mediump
            #endif
            varying vec2 uv;
            uniform samplerExternalOES imageTex;
            uniform mat4 transform;
            uniform vec2 crop;
            uniform float aspect;
            uniform int style;
            uniform int roundNote;
            uniform int turn;
            uniform vec4 face;
            uniform float grainPhase;
            float disk(vec2 p,float r){
                return 1.-smoothstep(r-.035,r+.035,length(p));
            }
            vec3 charm(vec3 c,vec2 p) {
                // Mirrored rows of tiny hand-drawn cats, leaving the eyes clear.
                vec2 grid=(p+vec2(0.,.02))*vec2(3.5,3.);
                vec2 u=(fract(grid+.5)-.5)*2.35;
                vec2 v=vec2(abs(u.x),u.y);
                float edge=max(disk(v*vec2(.85,1.12),.64),disk(v-vec2(.46,-.39),.24));
                float inner=max(disk(v*vec2(.85,1.12),.57),disk(v-vec2(.46,-.39),.17));
                vec3 ink=vec3(.08,.055,.08);
                vec3 cat=mix(ink,vec3(.9,.88,.89),inner);
                cat=mix(cat,ink,max(disk(v-vec2(.28,.0),.075),disk(v-vec2(0.,.17),.065)));
                cat=mix(cat,vec3(.88,.15,.32),disk(v-vec2(.4,.20),.085));
                float marks=1.-smoothstep(.43,.51,length(p*vec2(1.,.9)));
                marks*=smoothstep(.02,.1,abs(p.y+.13));
                return mix(c,cat,edge*marks*.84);
            }
            void main() {
                vec2 p=uv*2.-1.;
                vec2 q=p*vec2(max(aspect,1.),max(1./aspect,1.));
                float r=length(q);
                float mask=roundNote==1 ? 1.-smoothstep(.984,1.,r) : 1.;
                if(style==1){
                    p*=.56+.43*r*r;
                    mask*=1.-smoothstep(.945,1.,r);
                }else if(style==2){
                    p*=.88+.14*dot(p,p);
                    mask*=1.-smoothstep(.96,1.04,pow(abs(p.x),6.)+pow(abs(p.y),6.));
                }else if(style==8){p.x=-abs(p.x);}
                vec2 pos=(transform*vec4(.5+.5*p*crop,0.,1.)).xy;
                vec3 c=texture2D(imageTex,pos).rgb;
                float l=dot(c,vec3(.299,.587,.114));
                if(style==2)c=vec3(1.05,.97,.82)*mix(c,vec3(l),.23)*(.95+.05*sin(uv.y*950.));
                if(style==3)c=(c-.44)*vec3(1.27,1.15,.98)+vec3(.53,.46,.38);
                if(style==4)c=vec3(l);
                if(style==5)c=c*vec3(.88,1.,1.13)+vec3(.02,.02,.05);
                if(style==6)c=c*vec3(1.14,.94,.83)+vec3(.07,.012,.02);
                if(style==7)c+=vec3(.23,.11,.2)*smoothstep(.4,1.1,r);
                if(style==9)c=c*vec3(.7,.83,1.)*(1.-.47*smoothstep(.2,1.1,r));
                if(style==10)c=vec3(1.,.91,.75)*smoothstep(.05,.85,l);
                if(style==14){
                    c=vec3(.1+.89*l);
                    vec2 f=(pos-face.xy)/max(face.zw,vec2(.01));
                    if(turn==90)f=vec2(-f.y,f.x);
                    else if(turn==270)f=vec2(f.y,-f.x);
                    else if(turn==180)f=-f;
                    if(face.z==0.)f=q*.68;
                    c=charm(c,f);
                }
                if(style==15){
                    GRAIN_PRECISION vec2 cell=floor(pos*vec2(940.,1250.))+grainPhase;
                    GRAIN_PRECISION vec3 n=fract(vec3(cell.xyx)*.1031);
                    n+=dot(n,n.yzx+33.33);
                    float grain=fract((n.x+n.y)*n.z)-.5;
                    c=mix(vec3(.16,.126,.14),vec3(.86,.91,.85),l)+grain*.136;
                    mask*=1.-smoothstep(.83,.835,max(abs(q.x),abs(q.y)*.76));
                }
                if(style>=11 && style<=13){
                    vec3 bg=mix(vec3(.20,.61,.94),vec3(.81,.93,.98),uv.y);
                    if(style==12)bg=mix(vec3(.24,.07,.52),vec3(.25,.91,.73),.5+.5*sin(3.*p.y+4.*p.x));
                    if(style==13)bg=mix(vec3(.91,.61,.37),vec3(.98,.94,.82),.5+.5*cos(8.*p.y+sin(3.*p.x)));
                    c=mix(c,bg,smoothstep(.83,.85,r));
                }
                gl_FragColor=vec4(clamp(c,0.,1.)*mask,1.);
            }
        """
    }
}
