package app.orubus.exwa.ui.screens

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import app.orubus.exwa.Accounts
import app.orubus.exwa.call.CallWire
import app.orubus.exwa.data.ExwaPrefs
import app.orubus.exwa.data.HistoryReader
import app.orubus.exwa.data.Message
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.withContext
import okhttp3.Dns
import okhttp3.OkHttpClient
import org.json.JSONObject

internal const val STATUS_PRELOAD_BYTES=16L*1024*1024
private const val MOBILE_BUDGET=8L*1024*1024

// The UI and engine live in different processes. Share a short-lived,
// account-scoped cursor only, without persisting a contact name or address.
private fun focusFile(ctx:Context)=ctx.cacheDir.resolve(Accounts.scoped("status-focus"))
internal fun prioritizeStatus(ctx:Context,post:Message) {
    if(post.fromMe || post.deleted || post.viewOnce)return
    runCatching{focusFile(ctx).writeText(StickerMedia.statusPrefix(post))}
}

internal fun preloadOrder(posts:List<Message>,focus:String?):List<Message> {
    val current=focus?.let{key->posts.firstOrNull{StickerMedia.statusPrefix(it)==key}}
    // Newest active author first, but within an author playback starts at
    // the oldest post. Interleave authors so a busy feed cannot starve others.
    val groups=posts.sortedByDescending{it.ts}.groupBy{it.ownerKey()}.values.map{it.asReversed()}
    val upNext=if(current==null)emptyList() else posts.filter{
        it.ownerKey()==current.ownerKey() && it.ts>current.ts
    }.sortedBy{it.ts}.take(4)
    val result=ArrayList<Message>(posts.size)
    result.addAll(upNext)
    val queue=java.util.ArrayDeque(groups.map{it.iterator()})
    while(queue.isNotEmpty()){
        val it=queue.removeFirst()
        val item=it.next()
        if(item !in upNext && item!==current)result.add(item)
        if(it.hasNext())queue.addLast(it)
    }
    return result
}

internal fun preloadPowerAllowed(saver:Boolean,charging:Boolean,percent:Int)=
    !saver && (charging || percent in 21..100)

internal fun preloadBatchSize(allowMobile:Boolean,wifi:Boolean,cellular:Boolean,
    unmetered:Boolean,notRoaming:Boolean,dataSaver:Boolean):Int=when {
    dataSaver || !notRoaming || wifi==cellular -> 0
    wifi && unmetered -> 6
    cellular && allowMobile -> 3
    else -> 0
}

internal data class PreloadNetwork(val network:Network,val batchSize:Int,val cellular:Boolean)

@Suppress("DEPRECATION")
private fun preloadNetwork(ctx:Context,allowMobile:Boolean):PreloadNetwork? {
    val power=ctx.getSystemService(PowerManager::class.java) ?:return null
    val battery=ctx.getSystemService(BatteryManager::class.java) ?:return null
    if(!preloadPowerAllowed(power.isPowerSaveMode,battery.isCharging,
            battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)))return null
    val manager=ctx.getSystemService(ConnectivityManager::class.java) ?:return null
    val network=manager.activeNetwork ?:return null
    val caps=manager.getNetworkCapabilities(network) ?:return null
    if(!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN) ||
        !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED))return null
    val size=preloadBatchSize(
        allowMobile=allowMobile,
        wifi=caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI),
        cellular=caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR),
        unmetered=!manager.isActiveNetworkMetered && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED),
        notRoaming=if(Build.VERSION.SDK_INT>=28)caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_ROAMING)
            else manager.getNetworkInfo(network)?.isRoaming==false,
        dataSaver=manager.restrictBackgroundStatus!=ConnectivityManager.RESTRICT_BACKGROUND_STATUS_DISABLED
    )
    return if(size>0)PreloadNetwork(network,size,caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) else null
}

internal fun preloadItem(post:Message,now:Long,excluded:Set<String>):Message? {
    if(post.fromMe || post.deleted || post.viewOnce || post.id.isBlank() ||
        post.chatId!="status@broadcast" || post.kind!="status" || now-post.ts !in 0L until 86400000L ||
        !CallWire.direct(post.ownerKey()) || post.ownerKey() in excluded)return null
    val meta=runCatching{JSONObject(post.meta)}.getOrNull() ?:return null
    if(storyPreviewBudget(post,meta,true)<=0 || meta.optLong("fileLength")>STATUS_PRELOAD_BYTES)return null
    return post.copy(kind=meta.optString("mimetype").substringBefore('/'))
}

// Pin both DNS and sockets to the approved network. Losing Wi-Fi must never
// move a background transfer onto cellular. Keep the short preview timeout.
internal class StatusPreload(private val ctx:Context,private val route:PreloadNetwork,
    private val allowMobile:Boolean,private val job:kotlin.coroutines.CoroutineContext,
    val stillEligible:suspend ()->Boolean) {
    fun checkNetwork(){
        job.ensureActive()
        check(preloadNetwork(ctx,allowMobile)==route)
    }
    fun client(base:OkHttpClient):OkHttpClient {
        checkNetwork()
        val network=route.network
        return base.newBuilder().callTimeout(75,java.util.concurrent.TimeUnit.SECONDS).socketFactory(network.socketFactory).dns(object:Dns{
            override fun lookup(hostname:String)=network.getAllByName(hostname).toList()
        }).build()
    }
}

// Engine-owned and serial. No viewer, progress store or receipt RPC is involved.
internal suspend fun preloadStatuses(ctx:Context)=withContext(Dispatchers.IO){
    val prefs=ExwaPrefs(ctx)
    val reader=HistoryReader(ctx)
    val folder=ctx.cacheDir.resolve(Accounts.scoped("playback"))
    prefs.statusPreload.collectLatest { policy ->
        if(policy==null)return@collectLatest
        val attempted=mutableMapOf<String,Long>()
        var nextMobile=0L
        suspend fun scan(){
            val route=preloadNetwork(ctx,policy.mobile) ?:return
            val now=System.currentTimeMillis()
            val onMobile=route.cellular
            if(onMobile && now<nextMobile)return
            val excluded=prefs.statusPreloadExclusions(policy) ?:return
            val posts=reader.statusFeed(now)
            val cursor=focusFile(ctx)
            val focus=if(now-cursor.lastModified() in 0..300000L)runCatching{cursor.readText()}.getOrNull() else null
            var remainingBytes=if(onMobile)MOBILE_BUDGET else 48L*1024*1024
            StickerMedia.pruneStories(folder,posts,now)
            attempted.entries.removeAll{it.value<=now}
            var remaining=route.batchSize
            var fetched=0
            for(post in preloadOrder(posts,focus)){
                ensureActive()
                if(remaining==0 || ctx.cacheDir.usableSpace<64L*1024*1024)break
                val item=preloadItem(post,now,excluded) ?:continue
                val key=post.storyKey()
                val info=JSONObject(post.meta)
                val length=info.optLong("fileLength")
                if(length>remainingBytes || remainingBytes<=0 || key in attempted || StickerMedia.cached(ctx,item,info)!=null)continue
                val budget=minOf(remainingBytes,STATUS_PRELOAD_BYTES,if(length>0)length else 1024L*1024)
                val preload=StatusPreload(ctx,route,policy.mobile,currentCoroutineContext()){
                    val fresh=reader.quoted(post.chatId,post.id)
                    val hidden=prefs.statusPreloadExclusions(policy)
                    fresh!=null && hidden!=null && preloadItem(fresh,System.currentTimeMillis(),hidden)==item
                }
                remaining--
                remainingBytes-=budget
                if(onMobile)nextMobile=now+300000L
                attempted[key]=now+180000L
                try {
                    StickerMedia.mediaFile(ctx,item,previewOnly=true,previewBudget=budget,preload=preload)
                    fetched++
                    // Eviction must not start a loop of re-downloading the same posts.
                    attempted[key]=post.ts+86400000L
                }catch(e:CancellationException){throw e}
                catch(_:Exception){ /* Manual playback can still retry immediately. */ }
            }
            if(remaining<route.batchSize){
                StickerMedia.pruneStories(folder,posts,System.currentTimeMillis())
                android.util.Log.i("EXWA-preload","cached=$fetched attempted=${route.batchSize-remaining} mobile=$onMobile")
            }
        }
        while(true){
            try { scan() }
            catch(e:CancellationException){throw e}
            catch(_:Exception){ /* Storage, permissions or the network may change during a pass. */ }
            delay(60000L)
        }
    }
}
