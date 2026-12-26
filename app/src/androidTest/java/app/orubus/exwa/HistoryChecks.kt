package app.orubus.exwa

import app.orubus.exwa.ui.screens.*
import app.orubus.exwa.features.LocalJob
import app.orubus.exwa.ui.screens.storyKey
import app.orubus.exwa.data.ConversationAuthors
import app.orubus.exwa.ui.screens.storyReplyLines
import app.orubus.exwa.ui.screens.composerLines
import app.orubus.exwa.ui.screens.controlBand
import app.orubus.exwa.ui.screens.mediaOrder
import androidx.media3.common.PlaybackException
import app.orubus.exwa.ui.components.avatarInitials
import app.orubus.exwa.data.retryableStatus
import app.orubus.exwa.ui.screens.canPresentStory
import app.orubus.exwa.ui.screens.singleSearchHeader
import app.orubus.exwa.ui.screens.inlineInbox
import app.orubus.exwa.data.withPingRecovery
import app.orubus.exwa.data.SocketStopped
import app.orubus.exwa.ui.screens.fadeColor
import app.orubus.exwa.ui.screens.compactForwardSearch
import app.orubus.exwa.ui.screens.ForwardTarget
import app.orubus.exwa.ui.screens.forwardTargets
import androidx.compose.ui.graphics.compositeOver
import app.orubus.exwa.ui.screens.mediaControlSurface
import app.orubus.exwa.ui.screens.mediaControlInk
import app.orubus.exwa.ui.screens.receiptBlue
import app.orubus.exwa.ui.screens.composerPurpose
import app.orubus.exwa.ota.OtaManager
import app.orubus.exwa.data.QueueSignal
import app.orubus.exwa.ui.theme.CollectionStyle
import androidx.compose.ui.graphics.luminance
import app.orubus.exwa.ui.screens.clampPhotoPan
import app.orubus.exwa.ui.screens.storyPreviewBudget
import kotlinx.coroutines.launch
import app.orubus.exwa.data.StatusQueue
import app.orubus.exwa.ui.screens.chatThumbnail
import app.orubus.exwa.ui.screens.mayFetchPreview
import app.orubus.exwa.ui.screens.canReshare
import app.orubus.exwa.notify.MessageAlerts
import app.orubus.exwa.ui.screens.muteDeadline
import app.orubus.exwa.ui.screens.toggleMedia
import app.orubus.exwa.data.StatusPrivacy
import app.orubus.exwa.data.StatusContact
import app.orubus.exwa.ui.screens.StickerPack
import app.orubus.exwa.data.Outbox
import app.orubus.exwa.data.Uploads
import org.json.JSONObject
import app.orubus.exwa.ui.screens.*
import app.orubus.exwa.data.Message
import app.orubus.exwa.notify.NotificationEngine
import android.app.Activity
import android.app.Instrumentation
import android.database.sqlite.SQLiteDatabase
import android.os.Bundle
import app.orubus.exwa.data.HistoryReader
import app.orubus.exwa.ui.screens.StickerMedia
import app.orubus.exwa.ui.screens.OpusNote
import app.orubus.exwa.ui.screens.verifiedCallId
import app.orubus.exwa.data.ExwaPrefs
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking

// Only expose aggregate metrics. Never export identifiers, keys, message text or media.
class HistoryChecks : Instrumentation() {
    private var sampleMedia = false
    private var counts = false
    private var opticsOnly=false
    private var surfaceChecks=false
    private var videoUploadOnly=false
    private var chatPositionOnly=false
    private var notePlaybackOnly=false
    private var silentPeers=false
    private var studioChecks=false
    private var readOnly=false
    private var voiceOnly=false
    private var aiChecks=false
    override fun onCreate(arguments: Bundle?) {
        videoUploadOnly=arguments?.getString("videoUpload")=="synthetic"
        chatPositionOnly=arguments?.getString("chatPosition")=="synthetic"
        notePlaybackOnly=arguments?.getString("voiceNotes")=="background"
        silentPeers=arguments?.getString("loopback")=="silent"
        opticsOnly=arguments?.getString("surfaces")=="optics"
        surfaceChecks=opticsOnly || arguments?.getString("surfaces")=="yes"
        studioChecks=arguments?.getString("orubus")=="studio"
        readOnly=arguments?.getString("orubus")=="read"
        voiceOnly=readOnly || arguments?.getString("orubus")=="voice"
        aiChecks=voiceOnly || arguments?.getString("orubus")=="synthetic"
        super.onCreate(arguments)
        sampleMedia = arguments?.getString("sampleMedia") == "yes"
        counts = arguments?.getString("localCounts") == "yes"
        start()
    }
    private fun interfaceChecks(out:Bundle) {
        val aboutResult=JSONObject().put("text","Here").put("emoji","🌀").put("expiresAt",5L)
        check(visibleAbout(aboutResult,4).label=="🌀 Here")
        check(visibleAbout(aboutResult,5).label.isEmpty() && visibleAbout(JSONObject(),4).label.isEmpty())
        out.putString("profileAboutVisibility","passed")
        // Old saved indices are identity keys, including after the tab reorder.
        check(destinations(true,true,true)==listOf(1,3,2,0,4))
        check(destinations(false,false,false)==listOf(0,4))
        check(destinations(true,false,true)==listOf(1,3,0,4))
        check(!canSubmit(" ",false) && !canSubmit("",false))
        check(!canSubmit("reply",true) && canSubmit("reply",false))
        check(app.orubus.exwa.ui.screens.recoverUnsentText("Draft","")=="Draft")
        check(app.orubus.exwa.ui.screens.recoverUnsentText("Draft","New")=="Draft\nNew")
        out.putString("sendRecovery","passed")
        val now=System.currentTimeMillis()
        val first=Message("one","status@broadcast",false,now-1000,"A1",sender="101:7@s.whatsapp.net")
        val middle=first.copy(id="two",ts=now-500,sender="102@s.whatsapp.net",body="B1")
        val latest=first.copy(id="three",ts=now,sender="101@s.whatsapp.net",body="A2")
        val byPerson=storyGroups(listOf(latest,first,middle,latest))
        checkStoryOrder(first,latest,middle)
        for(enabled in listOf(true,false)){
            val scrub=StoryGestures()
            scrub.down(lower=true,enabled=enabled)
            check(scrub.paused==!enabled)
            scrub.scrub(.5f,.25f)
            check(scrub.position==.75f && scrub.forward)
            scrub.scrub(.5f,-.5f)
            check(scrub.position==.25f && !scrub.forward)
            scrub.scrub(.5f,-1f)
            check(scrub.position==0f)
            scrub.scrub(.5f,.125f)
            check(scrub.position==.125f)
            scrub.scrub(.5f,1f)
            scrub.tick(6500)
            check(scrub.position==1f && scrub.rate==1f)
            scrub.release()
            check(scrub.paused && scrub.seeking)
            scrub.settle()
            check(!scrub.paused)
        }
        check(storyDrag(false,-80f,0f,10f,true)==StoryDrag.Navigate)
        check(storyDrag(true,-80f,0f,10f,true)==StoryDrag.Seek)
        check(storyDrag(true,80f,0f,10f,true)==StoryDrag.Seek)
        check(storyDrag(true,8f,80f,10f,true)==StoryDrag.Vertical)
        out.putString("statusSeekDirection","passed")
        val archivePolicy=app.orubus.exwa.notify.NotificationEngine
        val archivedEvent=org.json.JSONObject().put("archived",true).put("muted",false)
            .put("mentioned",true).put("quoted","reply")
        check(archivePolicy.archiveHolds(archivedEvent,false,false,false))
        check(!archivePolicy.archiveHolds(archivedEvent,false,true,false))
        check(!archivePolicy.archiveHolds(archivedEvent,false,false,true))
        archivedEvent.put("archived",false)
        check(archivePolicy.archiveHolds(archivedEvent,true,false,false))
        check(!archivePolicy.archiveHolds(archivedEvent,false,false,false))
        out.putString("archiveSilence","passed")
        out.putString("statusPlaybackOrder","passed")
        check(byPerson.size==2 && byPerson[0]==listOf(first,latest) && byPerson[1]==listOf(middle))
        check(storyGroups(listOf(latest.copy(fromMe=true),middle.copy(fromMe=true))).size==1)
        check(storyGroups(listOf(first.copy(sender=""),middle.copy(sender=""))).size==2)
        val opts=ExwaPrefs.Options()
        val sample=first.copy(kind="image",chatId="111@s.whatsapp.net")
        val thumbMeta=org.json.JSONObject().put("thumbnail","/9j/2Q==").put("mediaKey","test")
            .put("directPath","/test").put("fileLength",4096L)
        val legacy=JSONObject(thumbMeta.toString()).apply{remove("fileLength");remove("thumbnail");put("mimetype","image/jpeg")}
        val storyPost=sample.copy(chatId="status@broadcast",kind="status")
        check(storyPreviewBudget(storyPost,legacy,false)==1048576L)
        check(storyPreviewBudget(sample,legacy,true)==0L)
        check(storyPreviewBudget(storyPost.copy(viewOnce=true),legacy,true)==0L)
        check(storyPreviewBudget(storyPost.copy(deleted=true),legacy,true)==0L)
        legacy.put("fileLength",9L*1048576L).put("mimetype","video/mp4")
        check(storyPreviewBudget(storyPost,legacy,true)==16777216L)
        check(storyPreviewBudget(storyPost,legacy,false)==0L)
        check(storyPreviewBudget(storyPost,legacy.put("fileLength",Long.MAX_VALUE),true)==0L)
        out.putString("legacyStatusPreview","passed")
        check(chatThumbnail(sample,thumbMeta)?.size==4)
        check(chatThumbnail(sample.copy(kind="video"),thumbMeta)?.size==4)
        check(chatThumbnail(sample.copy(kind="document"),thumbMeta)?.size==4)
        check(chatThumbnail(sample.copy(viewOnce=true),thumbMeta)==null)
        check(chatThumbnail(sample.copy(deleted=true),thumbMeta)==null)
        check(mayFetchPreview(sample,thumbMeta) && !mayFetchPreview(sample.copy(viewOnce=true),thumbMeta))
        check(!mayFetchPreview(sample,thumbMeta.put("fileLength",2000000000L)))
        check(chatThumbnail(sample,thumbMeta.put("thumbnail","not-jpeg"))==null)
        check(chatThumbnail(sample,thumbMeta.put("thumbnail","A".repeat(45001)))==null)
        val mediaDir=app.orubus.exwa.Accounts.files(targetContext).resolve("media").apply{mkdirs()}
        val previewFile=java.io.File.createTempFile("sample",".jpg",mediaDir)
        try {
            previewFile.writeBytes(byteArrayOf(1,2,3))
            check(StickerMedia.cached(targetContext,sample,org.json.JSONObject().put("path",previewFile.path))==previewFile.canonicalFile)
            check(StickerMedia.cached(targetContext,sample.copy(viewOnce=true),org.json.JSONObject().put("path",previewFile.path))==null)
        }finally{previewFile.delete()}
        check(quoteSummary(sample.copy(kind="video",body=""),165)=="Video (2:45)")
        check(quoteSummary(sample.copy(kind="image",body=""),0)=="Photo")
        check(quoteSummary(sample.copy(kind="image",body="Hidden",viewOnce=true),0)=="View once")
        check(quoteSummary(sample.copy(body="Hidden",deleted=true),0)=="Message deleted")
        out.putString("quoteCards","passed")
        out.putString("inlineMedia","passed")
        val pattern=android.graphics.Bitmap.createBitmap(240,240,android.graphics.Bitmap.Config.ARGB_8888)
        pattern.eraseColor(android.graphics.Color.WHITE)
        for(i in 0..239 step 2)for(j in 0..239)pattern.setPixel(i,j,android.graphics.Color.BLACK)
        for(brush in listOf(PhotoBrush.Blur,PhotoBrush.Pixelate)){
            val line=LineInk(listOf(.25f to .5f,.75f to .5f),0,.2f,brush)
            val altered=applyPhoto(pattern,UploadEdit(ink=listOf(line)))
            check(altered.getPixel(2,2)==pattern.getPixel(2,2))
            check(altered.getPixel(120,120)!=pattern.getPixel(120,120))
            altered.recycle()
        }
        pattern.recycle()
        out.putString("photoBrushes","passed")
        val policy=app.orubus.exwa.features.WorkflowPolicy
        val proposal=policy.draft("""{"name":"Night shift","action":"priority","trigger":"schedule","condition":"22-7"}""")
        check(!proposal.enabled && !policy.matches(proposal,"","", "text",0))
        val enabled=proposal.copy(enabled=true)
        check(policy.matches(enabled,"","","text",22*60))
        check(policy.matches(enabled,"","","text",419))
        check(!policy.matches(enabled,"","","text",420))
        check(!policy.valid(enabled.copy(condition="0-99")))
        check(!policy.valid(enabled.copy(action="send")))
        check(runCatching{policy.draft("""{"name":"x","action":"log","trigger":"message","condition":"","script":"x"}""")}.isFailure)
        check(policy.matches(enabled.copy(trigger="media",condition="document"),"","","document",5))
        out.putString("ruleBoundaries","passed")
        checkAutomationPolicies()
        out.putString("automationPolicy","passed")
        verifySpaceCreation()
        out.putString("spaceCreation","passed")
        verifyProfilePhotoActions()
        out.putString("profilePhotoActions","passed")
        checkUploadLayers()
        checkDocumentViewer(targetContext)
        check(app.orubus.exwa.ui.screens.dialingRegions.size==245)
        check(app.orubus.exwa.ui.screens.parseDialingInput("+234 803 123 4567","US")==("NG" to "8031234567"))
        check(app.orubus.exwa.ui.screens.contactNumber("NG","08031234567")=="2348031234567")
        check(app.orubus.exwa.ui.screens.contactEditorIntent("Fixture","12025550122","","",null)
            .getStringExtra(android.provider.ContactsContract.Intents.Insert.PHONE)=="+12025550122")
        out.putString("contactDialing","passed")
        out.putString("documentViewer","passed")
        out.putString("uploadLayers","passed")
        val link66=Message("link","direct",false,1L,"See https://example.org/info")
        check(messageDetails(link66)?.title=="example.org")
        check(messageDetails(link66.copy(body="https://fake.org@real.org"))==null)
        check(messageDetails(link66.copy(viewOnce=true))==null)
        check(messageDetails(link66.copy(kind="location",body=""))?.label=="Location shared")
        check(messageDetails(link66.copy(kind="contact",meta=JSONObject().put("vcard","TEL;type=CELL:+1234").toString()))?.label=="+1234")
        out.putString("messageCards","passed")
        val original66=Message("original","88@g.us",false,1L,"private",sender="123@lid")
        val reply66=voicePayload(original66.chatId,7,original66,"999")
        check(reply66.getString("quoteAuthor")=="123@lid" && reply66.getString("quoteId")=="original")
        check(!reply66.toString().contains("private") && reply66.getInt("seconds")==7)
        check(voicePayload("88@g.us",2,original66.copy(fromMe=true),"999:4@s.whatsapp.net").getString("quoteAuthor")=="999@s.whatsapp.net")
        check(!voicePayload("88@g.us",2,null,"").has("quoteId"))
        for(invalid in listOf(original66.copy(chatId="other"),original66.copy(deleted=true),original66.copy(viewOnce=true))){
            check(runCatching{voicePayload("88@g.us",2,invalid,"999")}.isFailure)
        }
        val story66=original66.copy(kind="status",chatId="status@broadcast",ts=System.currentTimeMillis())
        check(voicePayload("123@lid",2,story66,"").getString("quoteId")==story66.id)
        check(runCatching{voicePayload("123@lid",2,story66.copy(ts=1L),"")}.isFailure)
        out.putString("voiceReplies","passed")
        check(voiceRelease(false,true,false,false,1500)==VoiceRelease.SEND)
        check(voiceRelease(false,true,false,false,120)==VoiceRelease.LOCK)
        check(voiceRelease(false,true,false,true,1500)==VoiceRelease.KEEP)
        check(voiceRelease(false,true,true,false,1500)==VoiceRelease.DISCARD)
        check(voiceRelease(false,false,false,false,1500)==VoiceRelease.DISCARD)
        check(voiceRelease(true,false,false,true,80)==VoiceRelease.KEEP)
        check(voiceRelease(true,true,false,true,80)==VoiceRelease.SEND)
        out.putString("voiceRelease","passed")
        val sample66=android.graphics.Bitmap.createBitmap(4096,128,android.graphics.Bitmap.Config.ARGB_8888)
        val png66=java.io.ByteArrayOutputStream()
        check(sample66.compress(android.graphics.Bitmap.CompressFormat.PNG,100,png66))
        sample66.recycle()
        val decoded66=decodeProtectedPhoto(png66.toByteArray())
        check(decoded66.width<=3072 && decoded66.width==32*decoded66.height)
        decoded66.recycle()
        check(runCatching{decodeProtectedPhoto(ByteArray(24))}.isFailure)
        check(exportType(png66.toByteArray(),true)==("png" to "image/png"))
        check(exportType("....ftypisom".toByteArray(),false)==("mp4" to "video/mp4"))
        check(exportType(byteArrayOf(),true)==null)
        check(exportType(png66.toByteArray(),false)==null)
        out.putString("protectedExportTypes","passed")
        verifiedVideoChecks(targetContext.cacheDir,out)
        out.putString("protectedDecode","passed")
        val once=app.orubus.exwa.data.Message("fixture","fixture",false,1L,"","view_once",viewOnce=true)
        val notice = once.copy(kind="view_once_notice")
        check(notice.pendingNotice() && !notice.canOpenProtected())
        check(!notice.copy(status="played").pendingNotice() && !notice.copy(deleted=true).pendingNotice())
        check(!notice.copy(fromMe=true).pendingNotice() && !once.pendingNotice())
        val direct = checkNotNull(noticeChatIntent("12025550101@s.whatsapp.net",null))
        check(direct.dataString=="whatsapp://send?phone=12025550101" && direct.getPackage()=="com.whatsapp")
        check(direct.extras==null && noticeChatIntent("12345678901@lid",null)==null)
        check(noticeChatIntent("12345678901@lid","+12025550101")?.data==direct.data)
        check(noticeChatIntent("12345678901@g.us","+12025550101")==null)
        check(noticeChatIntent("12345678901@lid","+12025550101&text=x")==null)
        out.putString("noticeHandoff","passed")
        check(once.canOpenProtected())
        check(!once.copy(deleted=true).canOpenProtected())
        check(!once.copy(viewOnce=false).canOpenProtected())
        check(!once.copy(status="played").canOpenProtected())
        check(!once.copy(meta=JSONObject().put("opened",true).toString()).canOpenProtected())
        check(!once.copy(fromMe=true).canOpenProtected())
        out.putString("protectedBubble","passed")
        check(promptTask(AiTask.Chat,"Please generate an image of a blue cup")==AiTask.Create)
        check(promptTask(AiTask.Chat,"Create an image prompt for a dog")==AiTask.Chat)
        check(promptTask(AiTask.Chat,"Explain how to generate an image")==AiTask.Chat)
        check(promptTask(AiTask.See,"Draw a tree")==AiTask.See)
        check(promptTask(AiTask.Web,"Generate an image")==AiTask.Web)
        check("limit" in orubusFailure(AiTask.Create,com.orubus.duckai.DuckEngine.DuckException(429,"")))
        check("No picture" in orubusFailure(AiTask.Create,com.orubus.duckai.DuckEngine.DuckException(0,"imggen:no-image")))
        out.putString("imageRouting","passed")
        val relays=com.orubus.duckai.VoiceChat.parseRelays("""{"iceServers":[{"urls":["stun:unused","turns:relay.example:443"]}]}""")
        check(relays.single().urls.single()=="turns:relay.example:443")
        check(runCatching{com.orubus.duckai.VoiceChat.parseRelays("""{"iceServers":[]}""")}.isFailure)
        val speechSdp="v=0\r\nm=audio 9 UDP/TLS/RTP/SAVPF 111\r\na=sendrecv\r\nm=application 9 UDP/DTLS/SCTP webrtc-datachannel"
        check(app.orubus.exwa.ui.screens.remoteSpeech(speechSdp))
        check(!app.orubus.exwa.ui.screens.remoteSpeech(speechSdp.replace("sendrecv","inactive")))
        check(!app.orubus.exwa.ui.screens.remoteSpeech(speechSdp.replace("audio 9","audio 0")))
        check(!app.orubus.exwa.ui.screens.remoteSpeech(speechSdp.substringAfter("sendrecv")))
        out.putString("directSpeech","passed")
        out.putString("voiceRelay","passed")
        for(enabled in listOf(false,true)){
            val upper=StoryGestures()
            upper.down(lower=false,enabled=enabled);upper.tick(6000)
            check(upper.paused && !upper.speedZone && upper.rate==1f)
            upper.release()
            check(!upper.paused)
        }
        run{
            val gesture=StoryGestures()
            gesture.down(lower=true,enabled=true)
            check(gesture.speedZone && !gesture.paused)
            for((ms,rate) in listOf(1999L to 1f,2000L to 2f,3250L to 2.5f,4500L to 3f,8000L to 3f)){
                gesture.tick(ms);check(gesture.rate==rate)
            }
            gesture.release();check(gesture.rate==1f)
            gesture.down(true,true);gesture.tick(2010);gesture.lock();gesture.tick(5000);gesture.release()
            check(gesture.rate==2f)
            gesture.down(false,true);gesture.tick(6000)
            check(!gesture.speedZone && gesture.paused && gesture.rate==2f)
            gesture.release()
            check(gesture.rate==2f && StoryGestures().rate==1f)
        }
        for(flags in 0..15){
            val expected=flags==3
            for(age in listOf(-1L,0L,86_399_999L,86_400_000L)){
                val actual=canPresentStory(flags and 1!=0,flags and 2!=0,flags and 4!=0,
                    flags and 8!=0,1_000L,1_000L+age)
                check(actual==(expected && age>=0 && age<86_400_000L))
            }
        }
        out.putString("storyVisibilityBoundary","passed")
        val far=androidx.compose.ui.geometry.Offset(9000f,-9000f)
        check(clampPhotoPan(far,400f,800f,2f,1f)==androidx.compose.ui.geometry.Offset.Zero)
        check(clampPhotoPan(far,400f,800f,2f,2f)==androidx.compose.ui.geometry.Offset(200f,0f))
        val tallPan=clampPhotoPan(far,800f,400f,.5f,2f)
        check(tallPan.x==0f && tallPan.y== -200f)
        check(ExwaPrefs.Options().get("interface")=="ios")
        val migrated=ExwaPrefs.Options("""{"|rightControls":"true","|interface":"ios"}""")
        check(!migrated.rightComposer() && migrated.rightComposer(false))
        val separate=ExwaPrefs.Options("""{"|rightControls":"false","|iosRightControls":"true"}""")
        check(!separate.rightComposer() && separate.rightComposer(true))
        check(migrated.composerKey()=="iosRightControls" && separate.composerKey()=="rightControls")
        out.putString("composerParity","passed")
        check(useSideViewer(812f,375f,1f,false))
        check(useSideViewer(812f,155f,1.8f,true))
        check(!useSideViewer(375f,812f,1f,false))
        check(!useSideViewer(812f,375f,3.5f,false))
        out.putString("adaptivePhoto","passed")
        check(tileHeightLimit(412,891,1f,true)==null && tileHeightLimit(840,510,1.5f,false)==null)
        check(tileHeightLimit(850,388,1.8f,true)==168)
        check(tileHeightLimit(540,250,2f,true)==112)
        check(tileHeightLimit(520,320,1.8f,true)==112)
        check(useSideViewer(520f,295f,.46f,false))
        check(useSideViewer(520f,113f,.46f,true))
        check(!useSideViewer(490f,200f,.46f,true))
        check(tileHeightLimit(800,400,1f,false)==248)
        check(clipRatio(0,100,1f)==0f && clipRatio(640,0,1f)==0f)
        check(clipRatio(400,200,Float.NaN)==0f && clipRatio(640,480,.75f)==1f)
        check(useSideViewer(820f,375f,clipRatio(540,1170,1f),false))
        check(!useSideViewer(375f,820f,clipRatio(540,1170,1f),false))
        check(viewerRailWidth(520f,1.8f)==320f && viewerRailWidth(500f,2f)==300f)
        check(viewerRailWidth(680f,1f)==286f && viewerRailWidth(1800f,1f)==356f)
        out.putString("adaptiveVideo","passed")
        check(clipProblem(PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED)==ClipProblem.FORMAT)
        check(clipProblem(PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES)==ClipProblem.FORMAT)
        check(clipProblem(PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND)==ClipProblem.MISSING)
        check(clipProblem(PlaybackException.ERROR_CODE_DECODER_INIT_FAILED)==ClipProblem.TEMPORARY)
        out.putString("videoErrorRecovery","passed")
        for ((w,h) in listOf(320 to 560, 852 to 393, 720 to 1560, 2340 to 1080)) {
            val window=androidx.compose.ui.unit.IntSize(w,h)
            val menu=androidx.compose.ui.unit.IntSize(minOf(w,248),minOf(h,420))
            for(x in listOf(0,w/2,w)) for(y in listOf(0,h/2,h)) {
                val offset=app.orubus.exwa.ui.screens.dropMenuOffset(
                    androidx.compose.ui.geometry.Offset(x.toFloat(), y.toFloat()), window, menu, 12)
                check(offset.x in 0..w-menu.width && offset.y in 0..h-menu.height)
                if (y==h && h>=menu.height+24) check(offset.y+menu.height<=h-12)
            }
        }
        out.putString("assistantDropBounds","passed")
        check(showDockLabels(1f, 138, 138))
        check(!showDockLabels(1.3f, 138, 139))
        check(!showDockLabels(1.8f, 240, 140))
        check(!showDockLabels(1f, 200, 0))
        out.putString("adaptiveDockLabels","passed")
        check(avatarInitials("Studio • team")=="ST")
        check(avatarInitials("👩🏽‍🎨 Artist")=="👩🏽‍🎨A")
        check(avatarInitials("👩🏽‍🎨 Artist",1)=="👩🏽‍🎨")
        check(avatarInitials("e\u0301 Studio")=="E\u0301S")
        check(avatarInitials("  ")=="#")
        out.putString("avatarGraphemes","passed")
        check(inlineInbox(568,320))
        check(inlineInbox(800,393))
        check(!inlineInbox(393,800))
        check(!inlineInbox(460,355))
        check(!inlineInbox(1138,640))
        out.putString("shortInbox","passed")
        check(singleSearchHeader(true,true,true,false))
        check(singleSearchHeader(false,false,false,true))
        check(!singleSearchHeader(false,false,false,false))
        check(!singleSearchHeader(true,false,false,true))
        out.putString("singleSearchHeader","passed")
        check(composerPurpose(false,false) == "Message")
        check(composerPurpose(false,true) == "Type a reply")
        check(composerPurpose(true,false) == "Edit message")
        check(composerPurpose(true,true) == "Edit message")
        out.putString("composerPurpose","passed")
        run {
            val linked=ForwardTarget("41414@lid","Maya", "+12025550115")
            val direct=ForwardTarget("12025550115@s.whatsapp.net","Second name")
            val group=ForwardTarget("11223@g.us","Design")
            val all=listOf(linked,direct,group)
            val many=(1..12).map{"$it@lid"}
            val dispatch=app.orubus.exwa.ui.screens.forwardJobs(3,many+many.first())
            check(dispatch.size==36 && dispatch.map{it.target}.distinct()==many)
            check(dispatch.filter{it.target==many.last()}.map{it.item}==listOf(0,1,2))
            out.putString("largeForwardBatch","passed")
            check(forwardTargets(all,""){false}==listOf(group,linked))
            check(forwardTargets(all,""){it==linked.id}==listOf(group))
            check(forwardTargets(all,""){it==direct.id}==listOf(group))
            check(forwardTargets(all,direct.id){false}==listOf(group))
            check(linked.matches("(202) 555-0115") && linked.matches(" MAYA "))
            check(!linked.matches("41414") && !group.matches("11223"))
            check(ForwardTarget("sample@s.whatsapp.net","Friend").phone==null)
            out.putString("forwardTargetIdentity","passed")
            check(compactForwardSearch(155f,1.8f))
            check(compactForwardSearch(320f,1.5f))
            check(!compactForwardSearch(480f,1.8f))
            check(!compactForwardSearch(640f,1f))
            out.putString("forwardSearchViewport","passed")
        }
        run {
            fun ratio(ink:androidx.compose.ui.graphics.Color, background:androidx.compose.ui.graphics.Color):Float {
                val a=ink.luminance()
                val b=background.luminance()
                return (maxOf(a,b)+.05f)/(minOf(a,b)+.05f)
            }
            for (dark in listOf(false,true)) {
                for (wall in listOf(androidx.compose.ui.graphics.Color.Black, androidx.compose.ui.graphics.Color.White)) {
                    val control=mediaControlSurface(dark).compositeOver(wall)
                    check(ratio(mediaControlInk(dark),control)>=4.5f)
                    val stamp=mediaControlSurface(true).compositeOver(wall)
                    check(ratio(receiptBlue(dark,true),stamp)>=4.5f)
                    check(ratio(androidx.compose.ui.graphics.Color.White,stamp)>=4.5f)
                }
            }
            check(receiptBlue(false,true)!=receiptBlue(false,false))
            out.putString("mediaContrast","passed")
            for (surface in listOf(androidx.compose.ui.graphics.Color(0xff190e21),androidx.compose.ui.graphics.Color(0xffeef7fa))) {
                val ink=androidx.compose.ui.graphics.Color(0xff8077bb)
                for (opacity in listOf(0f,.025f,.075f,.3f,.76f,1f)) {
                    val direct=fadeColor(opacity,surface).compositeOver(ink)
                    val masked=ink.copy(alpha=fadeColor(opacity,null).alpha).compositeOver(surface)
                    check(kotlin.math.abs(direct.red-masked.red)<.01f &&
                        kotlin.math.abs(direct.green-masked.green)<.01f &&
                        kotlin.math.abs(direct.blue-masked.blue)<.01f)
                }
            }
            out.putString("flatInboxFade","passed")
            for(head in listOf(0f,48f,58f))for(foot in listOf(0f,46f)){
                for(gap in listOf(0f,1f,8f,20f,48f,160f,780f))for(extra in listOf(11f,18f)){
                    val h=head+foot+gap
                    val a=controlBand(h,head,foot,extra)
                    val b=controlBand(h,foot,head,extra)
                    check(a>=head && b>=foot && a+b<=h-gap*.67f+.001f)
                    if(head==0f)check(a==0f)
                    if(foot==0f)check(b==0f)
                }
            }
            check(composerLines(320,2f,true)==1 && composerLines(360,1f,true)==1)
            check(composerLines(320,2f,false)==2 && composerLines(568,2f,true)==2)
            check(composerLines(568,1f,true)==4 && composerLines(840,1.5f,true)==4)
            out.putString("keyboardFadeBounds","passed")
            for(scale in listOf(1f,1.3f,1.5f,2f)){
                check(storyReplyLines(103f,scale)==1)
                check(storyReplyLines(420f,scale)==4)
                check((90..400).map{storyReplyLines(it.toFloat(),scale)}.zipWithNext().all{it.first<=it.second})
            }
            out.putString("statusReplyLayout","passed")
            runBlocking {
                var attempts=0
                val response=withPingRecovery("ping"){if(++attempts==1) throw SocketStopped() else "ready"}
                check(response=="ready" && attempts==2)
                attempts=0
                check(runCatching { withPingRecovery<Unit>("ping"){attempts++; throw SocketStopped()} }.isFailure && attempts==2)
                for (method in listOf("messages.send","status.post","messages.media")) {
                    attempts=0
                    check(runCatching {withPingRecovery<Unit>(method){attempts++; throw SocketStopped()} }.isFailure)
                    check(attempts==1)
                }
                attempts=0
                check(runCatching {withPingRecovery<Unit>("ping"){
                    attempts++; throw kotlinx.coroutines.CancellationException("Caller cancelled")
                }}.isFailure && attempts==1)
            }
            out.putString("pingRecovery","passed")
        }
        run {
            val pkg = "app.orubus.exwa"
            val second = "app.orubus.whatsapp"
            val path = "https://github.com/orubus-dev/exwhatsapp/releases/download/v1.2.3/"
            val hash = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
            fun entry(name:String) = org.json.JSONObject().put("url",path+name+"-1.2.3.apk")
                .put("sizeBytes",3).put("sha256",hash)
            val data = entry("exwa").put("version","1.2.3").put("code",65)
            val selected = checkNotNull(OtaManager.parse(data,pkg,64))
            check(OtaManager.parse(data,pkg,65)==null)
            check(runCatching { OtaManager.parse(data,second,64) }.isFailure)
            check(runCatching { OtaManager.parse(data,"$pkg.debug",64) }.isFailure)
            data.put("packages",org.json.JSONObject().put(second,entry("exwa2")))
            check(OtaManager.parse(data,second,64)?.url==path+"exwa2-1.2.3.apk")
            data.put("url",path+"exwa2-1.2.3.apk")
            check(runCatching { OtaManager.parse(data,pkg,64) }.isFailure)
            data.put("url",selected.url).put("sha256","")
            check(runCatching { OtaManager.parse(data,pkg,64) }.isFailure)
            out.putString("updateIdentity","passed")
            kotlinx.coroutines.runBlocking {
                for (text in listOf("abc","ab","abcd","xyz")) {
                    val sink = java.io.ByteArrayOutputStream()
                    val ok=runCatching { OtaManager.copyVerified(text.byteInputStream(),sink,selected) }.isSuccess
                    check(ok == (text=="abc"))
                    if (ok) check(sink.toString()==text)
                }
            }
            out.putString("updateStream","passed")
        }
        out.putString("photoPan","passed")
        out.putString("storyGestures","passed")
        val post=first.copy(kind="status")
        check(post.canReshare(opts,now))
        check(!post.copy(deleted=true).canReshare(opts,now))
        check(!post.copy(viewOnce=true).canReshare(opts,now))
        check(!post.canReshare(opts,now+86400000))
        check(!post.canReshare(ExwaPrefs.Options(JSONObject().put(latest.sender+"|private",true).toString()),now))
        check(first.visibleStory(now,opts,emptySet()))
        check(!first.visibleStory(now,opts,setOf(latest.sender)))
        check(!first.visibleStory(now,ExwaPrefs.Options(org.json.JSONObject().put(latest.sender+"|locked",true).toString()),emptySet()))
        check(!first.copy(viewOnce=true).visibleStory(now,opts,emptySet()))
        check(!first.copy(ts=now-86400000L).visibleStory(now,opts,emptySet()))
        check(!first.copy(ts=now+1).visibleStory(now,opts,emptySet()))
        check(findMessages(listOf(first,latest.copy(deleted=true),first.copy(viewOnce=true),middle)," a ")==listOf(first))
        check(findMessages(listOf(first)," ").isEmpty())
        val midnight=java.time.LocalDate.now().atStartOfDay(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
        check(dayStamp(midnight)=="Today" && dayStamp(midnight-1)=="Yesterday")
        check(!sameRun(first.copy(ts=midnight-1),first.copy(ts=midnight)))
        check(sameRun(first.copy(ts=midnight),first.copy(ts=midnight+1)))
        check(!sameRun(first,middle))
        check(!sameRun(first,first.copy(ts=now+300001)))
        for(flags in 0..31) {
            val canPlay=playStory(flags and 1!=0,flags and 2!=0,flags and 4!=0,flags and 8!=0,flags and 16!=0)
            check(canPlay==(flags==3))
        }
        val card=requireNotNull(renderStatusCard("A bright morning 🌱",android.graphics.Color.BLUE))
        check(card.width==1080 && card.height==1920 && card.getPixel(0,0)==android.graphics.Color.BLUE)
        card.recycle()
        check(renderStatusCard("x".repeat(651),0)==null && renderStatusCard(" ",0)==null)
        val favorites=PersonalList("one","Weekend",setOf("123@lid","family@g.us"))
        val lists=listOf(favorites,PersonalList("two","Plans",emptySet()))
        check(decodeLists(encodeLists(lists))==lists)
        check(availableName("Weekend","one",lists))
        check(!availableName(" weekend ","three",lists))
        check(!availableName("ALL","three",lists))
        check(!availableName(" ","three",lists))
        check(availableName("Weekend","three",lists.drop(1)))
        out.putString("personalLists","passed")
        check(internationalNumber("+1 (202) 555-0122")=="12025550122")
        check(internationalNumber("2025550122")==null && internationalNumber("+123x4567890")==null)
        check(internationalNumber("+0123456789")==null)
        check(sharedType(listOf("image/png","image/jpeg"))=="image/*")
        check(sharedType(listOf("video/mp4","video/mp4"))=="video/mp4")
        check(sharedType(listOf("audio/wav","text/plain"))=="*/*")
        out.putString("selectionTypes","passed")
        val url="https://wa.me/12025550122"
        val qr=contactCode(url)
        val pixels=IntArray(qr.width*qr.height)
        qr.getPixels(pixels,0,qr.width,0,0,qr.width,qr.height)
        val image=com.google.zxing.RGBLuminanceSource(qr.width,qr.height,pixels)
        check(com.google.zxing.qrcode.QRCodeReader().decode(com.google.zxing.BinaryBitmap(
            com.google.zxing.common.HybridBinarizer(image))).text==url)
        qr.recycle()
        check(runCatching{contactCode("invalid")}.isFailure)
        out.putString("publicContactCode","passed")
        val rules=org.json.JSONObject().put("1@lid|receipt","read")
            .put("2@lid|receipt","delivery").put("3@lid|receipt","read")
            .put("3@lid|private",true).put("4@lid|receipt","read")
            .put("5@g.us|receipt","read").put("6@lid|locked",true).put("6@lid|receipt","read")
        check(app.orubus.exwa.data.ExwaPrefs.Options(rules.toString()).receiptChats("[\"4@lid\"]")==
            mapOf("1@lid" to "read","2@lid" to "delivery"))
        check(app.orubus.exwa.data.ExwaPrefs.Options(rules.put("|ghost",true).toString()).receiptChats("[]").isEmpty())
        rules.remove("|ghost")
        val everyone=app.orubus.exwa.data.ExwaPrefs.Options(rules.put("|everyone","read").put("7@lid|receipt","quiet").toString())
        val choices=everyone.receiptChats("[\"4@lid\"]")
        check(choices["*"]=="read" && choices["7@lid"]=="quiet" && choices["2@lid"]=="delivery")
        check(listOf("3@lid","4@lid","6@lid").all{choices[it]=="inactive"})
        out.putString("selectiveReceipts","passed")
        check(generateSequence(1f){app.orubus.exwa.ui.screens.nextSpeed(it)}.take(7)
            .map{app.orubus.exwa.ui.screens.speedLabel(it)}.toList()==listOf("1×","1.5×","2×","2.5×","3×","0.5×","1×"))
        out.putString("voiceRates","passed")
        out.putString("interfaceChecks","passed")
    }

    private suspend fun synthetic(out: Bundle) {
        check(app.orubus.exwa.ui.screens.reactionBadgeText("a:❤️")=="❤️")
        check(app.orubus.exwa.ui.screens.reactionBadgeText("a:😂\nb:❤️\nc:❤️")=="❤️😂 3")
        check(app.orubus.exwa.ui.screens.reactionBadgeText("a:\ninvalid").isEmpty())
        out.putString("reactionBadge","passed")
        verifyStickerEdits(targetContext)
        out.putString("stickerEdits","passed")
        verifyCameraBlit()
        out.putString("cameraProjection","passed")
        val avc=android.media.MediaCodec.createEncoderByType("video/avc")
        val caps=try{avc.codecInfo.getCapabilitiesForType("video/avc").videoCapabilities}finally{avc.release()}
        if(caps?.areSizeAndRateSupported(2160,3840,30.0)==true){
            verifyCameraBlit(uhd=true)
            out.putString("portraitUltraHd","passed")
            verifyCameraBlit(hd=true,oversample=true)
            out.putString("uhdCaptureHdSend","passed")
        }else out.putString("portraitUltraHd","unsupported")
        if(caps?.areSizeAndRateSupported(720,1280,30.0)==true){
            verifyCameraBlit(true)
            out.putString("portraitHd","passed")
            if(caps.areSizeAndRateSupported(432,768,30.0)){
                verifyCameraBlit(hd=true,resize=true)
                out.putString("adaptiveEncoderSurface","passed")
            }
        }
        verifyCaptureLens()
        out.putString("captureLens","passed")
        verifyNativeVideoCodec()
        out.putString("nativeVideoCodec","passed")
        checkNativeMedia()
        out.putString("nativeAudioFrames","passed")
        val offer69=org.json.JSONObject("""{"native":true,"ringing":true,"id":"remote-call","chatId":"12@lid","video":true}""")
        val token69=app.orubus.exwa.call.CallInbox.native(targetContext,offer69)!!
        try{
            check(token69.length==32)
            val ptr=app.orubus.exwa.call.CallInbox.load(targetContext)!!
            check(matchesNativeOffer(ptr,offer69))
            check(!matchesNativeOffer(ptr,org.json.JSONObject(offer69.toString()).put("chatId","3@lid")))
            check(!matchesNativeOffer(ptr,org.json.JSONObject(offer69.toString()).put("id","another")))
            check(!matchesNativeOffer(ptr,org.json.JSONObject(offer69.toString()).put("video",false)))
            offer69.put("ringing",false)
            check(!matchesNativeOffer(ptr,offer69))
            app.orubus.exwa.call.CallInbox.native(targetContext,offer69)
            check(app.orubus.exwa.call.CallInbox.load(targetContext)==null)
        }finally{app.orubus.exwa.call.CallInbox.dismiss(targetContext,token69)}
        out.putString("nativeOfferIdentity","passed")
        kotlinx.coroutines.runBlocking {
            val methods=mutableListOf<String>()
            val request=JSONObject().put("token","fixture")
            val result=startWhatsAppCall(request,{method,params->
                methods.add(method)
                if(method=="calls.start")check(params===request)
                if(methods.size==1) JSONObject().put("ok",false).put("error","Calling unavailable while disconnected")
                else JSONObject().put("ok",true)
            },{})
            check(result.optBoolean("ok") && methods==listOf("calls.start","session.reconnect","calls.start"))
            for(error in listOf("Another call is ringing","Another call is active","Unknown")){
                methods.clear()
                startWhatsAppCall(request,{method,_->
                    methods.add(method)
                    JSONObject().put("ok",false).put("error",error)
                },{error("unexpected retry")})
                check(methods==listOf("calls.start"))
            }
            methods.clear()
            check(runCatching{startWhatsAppCall(request,{method,_->
                methods.add(method)
                throw java.io.IOException()
            },{})}.isFailure)
            check(methods==listOf("calls.start"))
        }
        out.putString("directCallReconnect","passed")
        val name="test-outbox-"+java.util.UUID.randomUUID()+".db"
        val number="12025550123"
        val room="12025550124@s.whatsapp.net"
        val storyDb="story-"+name
        val story=JSONObject().put("text","First").put("kind","text")
            .put("_privacy","snapshot").put("audience",org.json.JSONArray().put(room))
        try{
            QueueSignal.STATUS.listen(targetContext){signal->
                QueueSignal.CHAT.listen(targetContext){chats->
                    val start=android.os.SystemClock.elapsedRealtime()
                    StatusQueue(targetContext,storyDb).use{it.enqueue(number,story)}
                    kotlinx.coroutines.withTimeout(2000L){signal.receive()}
                    check(chats.tryReceive().isFailure)
                    out.putString("statusWakeMs",(android.os.SystemClock.elapsedRealtime()-start).toString())
                    out.putString("statusWake","passed")
                }
            }
            StatusQueue(targetContext,storyDb).use{q->
                val first=q.list(number,true).single()
                check(q.list("12025550127").isEmpty())
                kotlinx.coroutines.withTimeout(6000){
                    val started=kotlinx.coroutines.CompletableDeferred<Unit>()
                    val release=kotlinx.coroutines.CompletableDeferred<Unit>()
                    val worker=launch{
                        q.dispatch(first,{null}){p->
                            check(!p.has("_privacy") && p.getString("text")=="First")
                            started.complete(Unit)
                            release.await()
                            JSONObject().put("ok",true).put("result",JSONObject().put("id","a"))
                        }
                    }
                    started.await()
                    StatusQueue(targetContext,storyDb).use{ui->
                        ui.enqueue(number,story.put("text","Second"))
                        check(ui.list(number).map{it.state}==listOf("sending","queued"))
                        check(!ui.cancel(first))
                        ui.dispatch(first,{null}){error("double claim")}
                        check(ui.list(number).first().state=="sending")
                    }
                    release.complete(Unit)
                    worker.join()
                }
                val second=q.list(number).single()
                check(JSONObject(second.payload).getString("text")=="Second")
                q.dispatch(second,{null}){JSONObject().put("error","Offline")}
                check(q.list(number).single().state=="queued")
                q.dispatch(second,{"Privacy changed"}){error("audience changed")}
                check(q.list(number).single().error=="Privacy changed")
                check(!q.retry(q.list(number).single()))
                check(q.cancel(q.list(number).single()))
                q.enqueue(number,story)
                val queued=q.overview(number).single()
                check(q.overview("12025550127").isEmpty())
                check(q.lookup(queued.copy(owner="12025550127"))==null)
                q.dispatch(requireNotNull(q.lookup(queued)),{null}){JSONObject().put("error","Media upload failed")}
                check(q.lookup(queued)==null)
                val failed=q.overview(number).single()
                check(failed.error=="Media upload failed" && failed.state=="failed")
                check(q.lookup(failed.copy(error="Missing file"))==null)
                check(q.retry(requireNotNull(q.lookup(failed))))
                check(q.lookup(failed)==null)
                q.dispatch(requireNotNull(q.lookup(queued)),{null}){JSONObject().put("error","Missing file")}
                check(!q.retry(q.list(number).single()) && q.lookup(failed)==null)
                check(q.cancel(q.list(number).single()))
                check(listOf("Caption too long","Unsupported media","Privacy changed","Expired","File changed")
                    .none{retryableStatus("failed",it)})
                check(!retryableStatus("sending","") && retryableStatus("unconfirmed","Send unconfirmed"))
                q.enqueue(number,story)
                out.putString("statusRetryIsolation","passed")
                q.dispatch(q.list(number).single(),{null}){JSONObject().put("error","Send unconfirmed")}
                check(q.list(number,true).isEmpty() && q.list(number).single().state=="unconfirmed")
                check(q.retry(q.list(number).single()))
                q.writableDatabase.execSQL("UPDATE posts SET state='sending'")
                q.recover()
                check(q.list(number).single().state=="unconfirmed")
                check(q.cancel(q.list(number).single()) && q.list(number).isEmpty())
                q.enqueue(number,story)
                check(q.cancel(q.list(number).single()) && q.list(number).isEmpty())
                check(runCatching{q.enqueue(number,JSONObject())}.isFailure)
            }
            out.putString("statusQueue","passed")
        }finally{targetContext.deleteDatabase(storyDb)}
        val payload=JSONObject().put("to",room).put("text","Hello")
        try{
            Outbox(targetContext,name).use{queue->
                val other="12025550126@s.whatsapp.net"
                val second="12025550127@s.whatsapp.net"
                queue.add(number,"messages.media",JSONObject().put("to",room))
                queue.add(number,"messages.reply",payload)
                queue.add(number,"messages.media",JSONObject().put("to",other))
                queue.add(number,"messages.send",JSONObject().put("to",second).put("text","test"))
                val upload=checkNotNull(queue.nextReady(number))
                check(upload.method=="messages.media" && queue.change(upload,"sending"))
                check(queue.nextReady("12025550125")==null)
                val parallel=checkNotNull(queue.nextReady(number))
                check(parallel.method=="messages.send" && queue.change(parallel,"sending"))
                check(queue.nextReady(number)==null)
                check(queue.remove(upload.copy(state="sending")))
                check(queue.nextReady(number)?.method=="messages.reply")
                check(queue.remove(parallel.copy(state="sending")))
                check(queue.remove(queue.list(number,room).single()))
                check(queue.remove(queue.list(number,other).single()))
                out.putString("parallelChatOrder","passed")
                queue.add(number,"messages.send",payload)
                queue.add(number,"messages.reply",payload)
                check(queue.next("12025550125")==null)
                check(queue.list(number,room).size==2)
            }
            Outbox(targetContext,name).use{queue->
                queue.listenForSends{wake->
                    val startWake=android.os.SystemClock.elapsedRealtime()
                    Outbox.notifyReady(targetContext)
                    kotlinx.coroutines.withTimeout(2000L){wake.receive()}
                    out.putString("signalMs",(android.os.SystemClock.elapsedRealtime()-startWake).toString())
                    check(queue.list(number,room).size==2)
                }
                out.putString("outboxWake","passed")
                val first=queue.next(number)!!
                check(first.method=="messages.send")
                check(!queue.dispatch(first){_,_->JSONObject().put("ok",false).put("error","Offline")})
                check(queue.next(number)==first)
                check(queue.dispatch(first){_,_->JSONObject().put("ok",true).put("result",JSONObject().put("id","receipt"))})
                check(queue.receipt(first.id)=="receipt")
                check(queue.receipt(first.id+1)==null)
                val pending=first.timelineMessage(room)
                val repeat=first.copy(id=first.id+1).timelineMessage(room)
                check(pending.id!=repeat.id && pending.body==repeat.body && pending.status=="pending")
                val confirmed=pending.copy(id="receipt",status="sent")
                val read=confirmed.copy(status="read")
                check(mergeConfirmed(listOf(read),listOf(confirmed,confirmed))==listOf(read))
                check(mergeConfirmed(listOf(read),listOf(confirmed.copy(id="second"))).size==2)
                check(sameRun(confirmed,repeat))
                out.putString("timelineHandoff","passed")
                out.putString("receiptIdentity","passed")
                queue.dispatch(first){_,_->error("duplicate send")}
                check(queue.list(number,room).size==1)
                val next=queue.next(number)!!
                check(next.method=="messages.reply")
                queue.dispatch(next){_,_->throw java.io.IOException()}
                check(queue.next(number)==null)
                check(queue.list(number,room).single().state=="unconfirmed")
                check(!queue.remove(next))
                check(queue.change(next.copy(state="unconfirmed"),"queued"))
                check(queue.change(next,"sending"))
                queue.recover()
                check(queue.next(number)==null && queue.list(number,room).single().state=="unconfirmed")
                check(queue.remove(next.copy(state="unconfirmed")))
                for((reason,state) in listOf("Missing recipient key" to "devices",
                    "Invalid group key" to "verify","Could not save sessions" to "write",
                    "Account database damaged" to "damaged","Check storage space" to "storage",
                    "Send unconfirmed" to "unconfirmed","Disconnected" to "unconfirmed")){
                    queue.add(number,"messages.send",payload)
                    val attempt=checkNotNull(queue.next(number))
                    queue.dispatch(attempt){_,_->JSONObject().put("error",reason)}
                    val retained=queue.list(number,room).single()
                    check(retained.state==state && retained.payload==attempt.payload && queue.next(number)==null)
                    check(queue.indicators(number)[room]==if(state=="unconfirmed")"Check send" else "Not sent")
                    check(queue.remove(retained))
                }
                out.putString("sendFailureStages","passed")
                queue.add(number,"messages.react",JSONObject().put("chatId",room).put("emoji","👍"))
                check(queue.next(number)!!.preview().contains("👍"))
                check(queue.remove(queue.next(number)!!))
                for(case in listOf("expired","blocked","unknown","allowed")){
                    val deadline=System.currentTimeMillis()+(if(case=="expired")-1000 else 60000)
                    queue.add(number,"messages.send",JSONObject(payload.toString()).put("_scheduledUntil",deadline))
                    val item=queue.next(number)!!
                    val trace=mutableListOf<String>()
                    queue.dispatch(item){method,params->
                        trace+=method
                        if(method=="blocklist.get"){
                            check(params.getString("chatId")==room)
                            JSONObject().put("ok",case!="unknown").put("result",JSONObject().put("blocked",case=="blocked"))
                        } else {
                            check(!params.has("_scheduledUntil") && params.getString("text")=="Hello")
                            JSONObject().put("ok",true).put("result",JSONObject().put("id","scheduled-ack"))
                        }
                    }
                    check(trace==when(case){
                        "expired"->emptyList()
                        "allowed"->listOf("blocklist.get","messages.send")
                        else->listOf("blocklist.get")
                    })
                    if(case=="allowed")check(queue.receipt(item.id)=="scheduled-ack")
                    else check(queue.remove(item.copy(state="failed")))
                }
                out.putString("scheduledDispatch","passed")
                out.putString("offlineOrderAndRecovery","passed")
                out.putString("reactionOutbox","passed")
                check(app.orubus.exwa.data.Outbox.file(targetContext,JSONObject().put("file","../invalid"))==null)
                val bitmap=android.graphics.Bitmap.createBitmap(20,10,android.graphics.Bitmap.Config.ARGB_8888)
                bitmap.eraseColor(android.graphics.Color.GREEN)
                val dir=targetContext.cacheDir.resolve("captures").apply{mkdirs()}
                val file=java.io.File.createTempFile("test",".png",dir)
                try{
                    file.outputStream().use{bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it)}
                    val uri=androidx.core.content.FileProvider.getUriForFile(targetContext,targetContext.packageName+".fileprovider",file)
                    val item=Uploads.stage(targetContext,uri,"caption",true)
                    val staged=Outbox.file(targetContext,item)!!
                    try{
                        check(item.getBoolean("once") && item.getString("mime")=="image/jpeg")
                        val sticker=makeSticker(staged.readBytes(),false,90,true)
                        val decoded=android.graphics.BitmapFactory.decodeByteArray(sticker,0,sticker.size)
                        check(decoded.width==512 && decoded.height==512)
                        queue.add(number,"messages.media",item.put("to",room))
                        val job=queue.next(number)!!
                        check(job.preview()=="View once")
                        check(queue.remove(job) && !staged.exists())
                        out.putString("viewOnceStaging","passed")
                        out.putString("stickerEditor","passed")
                        val pack=dir.resolve(java.util.UUID.randomUUID().toString()).apply{mkdirs()}
                        try{
                            val workers=java.util.concurrent.Executors.newFixedThreadPool(4)
                            try{
                                val attempts=(1..12).map{workers.submit<Boolean>{StickerPack.save(pack,sticker)}}
                                check(attempts.count{it.get()}==1)
                            }finally{workers.shutdown()}
                            check(pack.listFiles()!!.size==1)
                            check(pack.listFiles()!!.single().renameTo(pack.resolve("legacy.webp")))
                            pack.resolve("older.webp").writeBytes(sticker)
                            check(!StickerPack.save(pack,sticker) && StickerPack.index(pack).size==1)
                            check(StickerPack.save(pack,sticker+1.toByte()) && StickerPack.index(pack).size==2)
                            out.putString("stickerDuplicates","passed")
                            val incoming=pack.resolve("legacy.webp")
                            check(StickerPack.importFile(pack,incoming)==StickerPack.id(sticker))
                            val second=pack.resolve("new").apply{mkdirs()}
                            repeat(3){StickerPack.importFile(second,incoming)}
                            check(StickerPack.index(second).size==1)
                            val digest64=StickerPack.id(sticker)
                            StickerPack.removeLocal(second,digest64)
                            StickerPack.importFile(second,incoming)
                            check(StickerPack.index(second).isEmpty() && incoming.isFile && StickerPack.removed(second,digest64))
                            check(StickerPack.save(second,sticker) && !StickerPack.removed(second,digest64))
                            out.putString("stickerRemoval","passed")
                            val msg=app.orubus.exwa.data.Message("1","12@lid",false,1,"","sticker",meta="{}")
                            fun allowed(item:app.orubus.exwa.data.Message,hidden:String="[]")=
                                app.orubus.exwa.ui.screens.maySaveSticker(item,app.orubus.exwa.data.ExwaPrefs.Options(),hidden)
                            check(allowed(msg) && !allowed(msg.copy(deleted=true)) && !allowed(msg.copy(viewOnce=true)))
                            check(!allowed(msg.copy(meta="{\"expiration\":86400}")) && !allowed(msg,"[\"12@lid\"]"))
                            out.putString("incomingStickerLibrary","passed")
                        }finally{pack.deleteRecursively()}
                    }finally{staged.delete()}
                }finally{file.delete();bitmap.recycle()}
            }
        }finally{targetContext.deleteDatabase(name)}

        interfaceChecks(out)
        statusGapChecks(out)
        statusPreloadChecks(out)
        val file = java.io.File.createTempFile("history-test", ".db", targetContext.cacheDir)
        val chat = "2345678999@lid"
        try {
            SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
                db.execSQL("CREATE TABLE chats(jid text, name text, ts int, unread int, muted int, pinned int, archived int, favorite int)")
                db.execSQL("CREATE TABLE prefs(k text,v text)")
                db.execSQL("CREATE TABLE messages(id text,chat_id text,from_me int,ts int,body text,kind text,deleted int,view_once int,status text,meta text,sender text,edited int,reactions text)")
                db.execSQL("INSERT INTO chats VALUES(?, '',1,0,0,0,1,0),('123456@lid','',1,0,0,0,0,0),('status@broadcast','',1,0,0,0,0,0)", arrayOf(chat))
                db.execSQL("INSERT INTO prefs VALUES(?, 'Test name')",arrayOf("contact:$chat"))
                db.beginTransaction()
                try {
                    repeat(206) { i ->
                        db.execSQL("INSERT INTO messages VALUES(?,?,0,?,?,?,0,0,'read','','',0,'')",
                            arrayOf(i.toString(),chat, i / 100, if (i<204) "text" else "", if (i==204) "sticker" else "text"))
                    }
                    db.setTransactionSuccessful()
                } finally { db.endTransaction() }
            }
            val privateCard=app.orubus.exwa.ui.screens.renderSingleUseCard("Hello 🌊\nمرحبا")
            try {
                val postcard=app.orubus.exwa.ui.screens.stageSingleUseCard(targetContext,privateCard)
                val staged=requireNotNull(Outbox.file(targetContext,postcard))
                try {
                    check(postcard.getBoolean("once") && !postcard.has("text") && !postcard.has("thumbnail") &&
                        postcard.getString("kind")=="image" && staged.length()>0)
                    check(runCatching{app.orubus.exwa.ui.screens.renderSingleUseCard("x".repeat(4097))}.isFailure)
                    out.putString("singleUseCard","passed")
                } finally { staged.delete() }
            } finally { privateCard.recycle() }
            val lens=app.orubus.exwa.ui.screens.chatCameraGap(384f,680f/3.75f,760f/3.75f)
            check(lens in 33f..34f)
            check(app.orubus.exwa.ui.screens.chatCameraGap(384f,10f,40f)==0f)
            check(app.orubus.exwa.ui.screens.chatCameraGap(320f,148f,172f)==0f)
            out.putString("cameraGap","passed")
            val testCard=app.orubus.exwa.data.Message("card","12@lid",false,4000L,"Voice call","call")
            fun cardLabel(outcome:String,seconds:Int=-1)=app.orubus.exwa.ui.screens.threadCall(testCard.copy(
                meta=org.json.JSONObject().put("callResult",outcome).put("durationSeconds",seconds).toString()))
            check(cardLabel("missed").detail=="Tap to call back")
            check(cardLabel("answered_elsewhere").detail=="Answered on another device")
            check(cardLabel("answered",2825).detail=="47 min")
            check(cardLabel("silenced").detail!="Focus mode")
            check(app.orubus.exwa.ui.screens.threadCall(testCard.copy(body="Video call")).video)
            out.putString("threadCalls","passed")
            val liveCall=app.orubus.exwa.ui.screens.CallCapture(muted=false,camera=true,suspended=false)
            val ringing=liveCall.copy(suspended=true)
            check(ringing.silence && !ringing.showCamera)
            val answered=ringing.copy(suspended=false)
            check(!answered.silence && answered.showCamera)
            val manual=ringing.copy(muted=true,camera=false,suspended=false)
            check(manual.silence && !manual.showCamera)
            out.putString("callFocusRestore","passed")
            val callLife=app.orubus.exwa.ui.screens.CallLifetime()
            var releasedCount=0
            callLife.cleanup={releasedCount++;Unit}
            check(callLife.release() && !callLife.release() && releasedCount==1 && callLife.cleanup==null)
            out.putString("callLifetime","passed")
            checkNoteQueue(targetContext)
            out.putString("consecutiveVoiceNotes","passed")
            val fixtures=HistoryReader(targetContext,file)
            check(fixtures.cachedCalls().isEmpty())
            check(fixtures.chats(firstScreen=true).size<=10)
            out.putString("startup64","passed")
            SQLiteDatabase.openOrCreateDatabase(file,null).use { db ->
                db.execSQL("CREATE INDEX messages_for_chat ON messages(chat_id,ts)")
                db.beginTransaction()
                try {
                    repeat(2000) { i ->
                        val key="${110000000+i}@s.whatsapp.net"
                        db.execSQL("INSERT INTO chats VALUES(?,'',?,0,0,?,0,0)",arrayOf(key,i+10,if(i==0) 1 else 0))
                        db.execSQL("INSERT INTO messages VALUES(?,?,0,?,'fixture','text',0,0,'read','','',0,'')",
                            arrayOf("burst"+i,key,i+10))
                    }
                    db.setTransactionSuccessful()
                } finally { db.endTransaction() }
            }
            val firstStart=android.os.SystemClock.elapsedRealtime()
            val initialRows=fixtures.chats(firstScreen=true)
            out.putLong("firstTenMs",android.os.SystemClock.elapsedRealtime()-firstStart)
            check(initialRows.size==10 && initialRows.any{it.id=="110000000@s.whatsapp.net"} &&
                initialRows.any{it.id=="110001999@s.whatsapp.net"} && initialRows.none{it.id==chat})
            out.putString("shortlistPriority","passed")
            SQLiteDatabase.openOrCreateDatabase(file,null).use { db ->
                db.execSQL("DELETE FROM chats WHERE jid LIKE '%@s.whatsapp.net'")
                db.execSQL("DELETE FROM messages WHERE kind='text' AND body='fixture'")
            }
            val retained=Message("aa","status@broadcast",false,800L,"retained","status",deleted=true)
            check(retainedText(listOf(retained,retained.copy(id="b",ts=710L,body="prior")),900L)=="prior\n\nretained")
            for(bad in listOf(retained.copy(viewOnce=true),retained.copy(deleted=false),retained.copy(chatId=chat))){
                check(runCatching{retainedText(listOf(bad),900L)}.isFailure)
            }
            check(runCatching{retainedText(listOf(retained),86400800L)}.isFailure)
            out.putString("retainedScope","passed")
            val source64=android.graphics.Bitmap.createBitmap(4,2,android.graphics.Bitmap.Config.ARGB_8888)
            source64.setPixel(0,0,android.graphics.Color.RED)
            val flipped=applyPhoto(source64,UploadEdit(mirror=true))
            check(flipped.getPixel(3,0)==android.graphics.Color.RED)
            source64.recycle();flipped.recycle()
            out.putString("mirror","passed")
            val fonts64=app.orubus.exwa.ui.theme.families.values.filter{it!=0}
            check(fonts64.size>=10 && fonts64.all{targetContext.resources.getFont(it)!=null})
            out.putString("bundledFonts","passed")
            val reader64=HistoryReader(targetContext,file)
            check(reader64.unreadBoundary(chat)==null)
            SQLiteDatabase.openDatabase(file.path,null,SQLiteDatabase.OPEN_READWRITE).use{ db->
                db.execSQL("UPDATE chats SET unread=7 WHERE jid=?",arrayOf(chat))
                db.execSQL("UPDATE messages SET status='sent' WHERE cast(id as int)>=185")
                val anchor=checkNotNull(reader64.unreadBoundary(chat))
                check(anchor.id=="198" && anchor.count==7 && anchor.label=="7 unread messages")
                db.execSQL("UPDATE chats SET unread=1 WHERE jid=?",arrayOf(chat))
                check(reader64.unreadBoundary(chat)?.label=="1 unread message")
                out.putString("unreadDivider","passed")
                db.execSQL("UPDATE messages SET status='read'")
                db.execSQL("UPDATE chats SET unread=0")
            }
            out.putString("unreadSuffix","passed")
            val custom=ExwaPrefs.Options("""{"|showEdits":"false","12@lid|showEdits":"true"}""")
            check(custom.showEdits("12@lid") && !custom.showEdits("23@lid") && ExwaPrefs.Options().showEdits("12@lid"))
            out.putString("editedLabels","passed")
            check(mentionQuery("Hello @ada")=="ada" && mentionQuery("mail@abc")==null)
            val (wire64,ids64)=encodeMentions("Hello @Ada B and @Ada B!",mapOf("Ada B" to "12345@lid","Ada" to "86@lid"))
            check(wire64=="Hello @12345 and @12345!" && ids64==listOf("12345@lid"))
            val marked64=app.orubus.exwa.data.Message("m","1@g.us",false,1,wire64,meta="""{"mentions":["12345@lid"]}""")
            val rich64=mentionText(marked64,mapOf("12345@lid" to "Ada B")){}
            check(rich64.text=="Hello @Ada B and @Ada B!" && rich64.getLinkAnnotations(0,rich64.length).size==2)
            check(mentionText(marked64,emptyMap()){}.text=="Hello @Participant and @Participant!")
            check(mentionText(marked64.copy(meta="{}"),emptyMap()){}.text==wire64)
            out.putString("groupMentions","passed")
            var turns=0
            val live=OrubusTranscript { a,b->check(a=="Hi" && b=="Hello");turns++ }
            check(live.receive("bad")==null)
            check(live.receive("""{"type":"input_audio_buffer.speech_started"}""")==LivePhase.Hearing)
            check(live.receive("""{"type":"response.output_audio_transcript.delta","delta":"Hello"}""")==null)
            check(live.receive("""{"type":"output_audio_buffer.started"}""")==LivePhase.Speaking)
            live.receive("""{"type":"response.done"}""")
            check(turns==0)
            live.receive("""{"type":"conversation.item.input_audio_transcription.completed","transcript":"Hi"}""")
            live.receive("""{"type":"response.done"}""")
            check(turns==1)
            var completed72=""
            val partial72=OrubusTranscript{ask,answer->completed72="$ask/$answer"}
            partial72.receive("""{"type":"input_audio_buffer.speech_started","item_id":"a"}""")
            partial72.receive("""{"type":"conversation.item.input_audio_transcription.delta","item_id":"a","delta":"Hel"}""")
            check(partial72.heard=="Hel")
            partial72.receive("""{"type":"conversation.item.input_audio_transcription.completed","item_id":"a","transcript":"Hello"}""")
            partial72.receive("""{"type":"response.output_item.done","item":{"type":"message","content":[{"type":"audio","transcript":"Hi"}]}}""")
            partial72.receive("""{"type":"response.done"}""")
            check(completed72=="Hello/Hi")
            val interrupted69=OrubusTranscript{_,_->error("Mixed interrupted voice turns")}
            interrupted69.receive("""{"type":"input_audio_buffer.speech_started","item_id":"1"}""")
            interrupted69.receive("""{"type":"response.created","response":{"id":"old"}}""")
            interrupted69.receive("""{"type":"input_audio_buffer.speech_started","item_id":"2"}""")
            interrupted69.receive("""{"type":"conversation.item.input_audio_transcription.completed","item_id":"1","transcript":"late"}""")
            interrupted69.receive("""{"type":"response.output_audio_transcript.done","response_id":"old","transcript":"unrelated"}""")
            check(interrupted69.heard.isEmpty() && interrupted69.reply.isEmpty())
            val voiceContext=voiceHistory(listOf(Turn(true,"Hi"),Turn(false,"Hello")), "test")!!
            check(voiceContext.getJSONArray("messages").length()==2)
            check(voiceHistory(listOf(Turn(true,"Photo"),Turn(false,"Image",byteArrayOf(1))), "test")==null)
            out.putString("voiceTranscript","passed")
            val base=targetContext.packageName
            check(Accounts.slotOf(base,base)==1)
            for(i in 2..3) {
                check(Accounts.slotOf(base+":account"+i,base)==i)
                check(Accounts.slotOf(base+":engine"+i,base)==i)
            }
            check(runCatching{Accounts.slotOf(base+":invalid",base)}.isFailure)
            check(Accounts.range.map{Accounts.root(targetContext.filesDir,it).canonicalPath}.distinct().size==3)
            check(Accounts.root(targetContext.filesDir,1)==targetContext.filesDir)
            out.putString("accountPaths","passed")
            val proof=app.orubus.exwa.engine.HandoffProof
            val sid="ab".repeat(16)
            val firstProof=proof.derive(sid,"123456",1)
            check(firstProof.matches(Regex("[0-9a-f]{64}")))
            check(firstProof==proof.derive(sid,"123456",1))
            check(firstProof!=proof.derive(sid,"123456",2))
            check(firstProof!=proof.derive(sid,"654321",1))
            check(firstProof!=proof.derive("bc".repeat(16),"123456",1))
            check(runCatching{proof.derive("bad","123456",1)}.isFailure)
            // A test-only digest, never the handoff secret. The second test
            // launch must reproduce it after a full process restart.
            val marker=targetContext.cacheDir.resolve("proof-fixture-v1")
            val digest=java.security.MessageDigest.getInstance("SHA-256").digest(firstProof.toByteArray())
            if(marker.exists()) {
                check(marker.readBytes().contentEquals(digest))
                out.putString("handoffRestart","passed")
            } else marker.writeBytes(digest)
            out.putString("handoff","passed")
            val activity=org.json.JSONObject().put("chatId","12@lid").put("online",true)
            check(app.orubus.exwa.ui.screens.sharedActivity(activity,"12@lid",50000L)=="online")
            check(app.orubus.exwa.ui.screens.sharedActivity(activity,"42@lid",50000L)==null)
            val alternate="12025550122@s.whatsapp.net"
            activity.put("alias",alternate)
            check(app.orubus.exwa.ui.screens.sharedActivity(activity,alternate,50000L)=="online")
            check(!app.orubus.exwa.ui.screens.activityMatches(activity,"42@lid"))
            activity.put("online",false).put("last","deny")
            check(app.orubus.exwa.ui.screens.sharedActivity(activity,alternate,50000L)=="")
            check(app.orubus.exwa.ui.screens.sharedActivity(activity,"12@lid",50000L)=="")
            check(app.orubus.exwa.ui.screens.sharedActivity(activity.put("last",20),"12@lid",50000L)!!.startsWith("last seen today at "))
            out.putString("presence","passed")
            val reader = HistoryReader(targetContext,file)
            val list = reader.chats()
            check(list.size == 2 && list.first().name == "Test name" && list.first().archived)
            check(list.first().phone == null && list.first().lastMessage == "Sticker")
            check(!list.last().hasContent && list.last().name == "Contact · 3456")
            check(HistoryReader.number("12025550122:8@s.whatsapp.net") == "+12025550122")
            check(HistoryReader.number("12025550122@lid") == null)
            check(reader.totals() == HistoryReader.Totals(2,205,1,1))
            val alias = mapOf(chat to "12025550122@s.whatsapp.net")
            check(reader.chats(alias).first().phone == "+12025550122")
            check(reader.chats(matches=alias).first().localMatch)
            check(HistoryReader.preview("text","sample",true,false) == "Deleted · sample")
            check(HistoryReader.preview("text","sample",true,true) == "Message deleted")
            out.putString("contacts","passed")
            check(reader.chats(alias).first().name=="Test name")
            SQLiteDatabase.openDatabase(file.path,null,SQLiteDatabase.OPEN_READWRITE).use{db->
                db.execSQL("INSERT INTO prefs VALUES('address:12025550122@s.whatsapp.net','Synced contact')")
                val ref=org.json.JSONObject().put("mediaKey","test").put("directPath","/test").put("digest","a".repeat(64)).toString()
                for(group in listOf("favorite","recent"))db.execSQL("INSERT INTO prefs VALUES(?,?)",arrayOf("pack:"+group+":sticker",ref))
            }
            check(reader.chats(alias).first().name=="Synced contact")
            check(reader.contacts().any{it.name=="Synced contact"})
            val statusBook=reader.statusContacts(app.orubus.exwa.data.ExwaPrefs.Options(),"[]","")
            val pn="12025550122@s.whatsapp.net"
            check(pn in StatusPrivacy().targets(statusBook))
            check(reader.statusContacts(app.orubus.exwa.data.ExwaPrefs.Options(),"[]","12025550122").none{it.id==pn})
            check(reader.statusContacts(app.orubus.exwa.data.ExwaPrefs.Options(),org.json.JSONArray(listOf(pn)).toString(),"").none{it.id==pn})
            val people=listOf(StatusContact(pn,"Saved",true),StatusContact("12025550123@s.whatsapp.net","Sender",false))
            check(StatusPrivacy.parse("").targets(people)==listOf(pn))
            check(StatusPrivacy("except",setOf(pn)).targets(people).isEmpty())
            val only=StatusPrivacy("only",setOf(people.last().id))
            check(StatusPrivacy.parse(only.encode()).targets(people)==listOf(people.last().id))
            check(only.targets(people.take(1)).isEmpty() && StatusPrivacy.parse("{").targets(people).isEmpty())
            out.putString("statusPrivacy","passed")
            SQLiteDatabase.openDatabase(file.path,null,SQLiteDatabase.OPEN_READWRITE).use{ db->
                db.beginTransaction()
                try{
                    repeat(204){index->
                        db.execSQL("INSERT INTO messages VALUES(?,'status@broadcast',0,?,'Post','status',0,0,'read','',?,0,'')",
                            arrayOf("story-test-"+index,100000000L-index,if(index==203)"12025550122@s.whatsapp.net" else "12025550123@s.whatsapp.net"))
                    }
                    db.setTransactionSuccessful()
                }finally{db.endTransaction()}
                val feed=reader.statusFeed(100000001L)
                check(feed.size==204 && feed.map{it.sender}.distinct().size==2)
                check(reader.statusFeed(186400001L).isEmpty())
                db.execSQL("DELETE FROM messages WHERE id LIKE 'story-test-%'")
            }
            check(app.orubus.exwa.ui.screens.statusConfirmation(0)=="Status posted.")
            check(app.orubus.exwa.ui.screens.statusConfirmation(1).endsWith("1 unavailable contact."))
            check(app.orubus.exwa.ui.screens.statusConfirmation(24).endsWith("24 unavailable contacts."))
            check(app.orubus.exwa.ui.screens.statusFailure("No reachable contacts").contains("Nothing was sent"))
            out.putString("partialStatusAudience","passed")
            check(app.orubus.exwa.ui.screens.statusFailure("Incomplete device list").contains("Nothing was sent"))
            check(app.orubus.exwa.ui.screens.statusFailure("Send unconfirmed").contains("Check My status"))
            out.putString("statusHistoryAndErrors","passed")
            val synced=reader.recentStickers(app.orubus.exwa.data.ExwaPrefs.Options(),"[]")
            check(synced.count{it.id.startsWith("pack:")}==1 && synced.first().id=="pack:favorite:sticker")
            SQLiteDatabase.openDatabase(file.path,null,SQLiteDatabase.OPEN_READWRITE).use{db->
                db.execSQL("DELETE FROM prefs WHERE k LIKE 'pack:%' OR k LIKE 'address:%'")
            }
            out.putString("transferredContactsAndStickers","passed")
            val first = reader.page(chat)
            val second = reader.page(chat,requireNotNull(first.older))
            val last = reader.page(chat,requireNotNull(second.older))
            check(last.older == null && (last.messages + second.messages + first.messages).map { it.id.toInt() } == (0..204).toList())
            out.putString("paging","passed")
            SQLiteDatabase.openDatabase(file.path,null,SQLiteDatabase.OPEN_READWRITE).use { db ->
                db.execSQL("UPDATE messages SET sender='2345678999:4@lid' WHERE id='0'")
                db.execSQL("INSERT INTO prefs VALUES('number:2345678999@lid','12025550122@s.whatsapp.net')")
            }
            val sender = reader.groupSenders(chat,emptyMap(),emptyMap(),emptyMap()).getValue(chat)
            check(sender.filter(Char::isDigit)=="12025550122" && sender.contains("Test name"))
            out.putString("groupLabels","passed")
            val sampleId="2345678999@lid"
            val friend="12025550122@s.whatsapp.net"
            val local=reader.groupSenders(chat,emptyMap(),emptyMap(),mapOf(friend to "Avery"))
            check(local.getValue(sampleId)=="Avery")
            SQLiteDatabase.openDatabase(file.path,null,SQLiteDatabase.OPEN_READWRITE).use{db->
                db.execSQL("INSERT OR REPLACE INTO prefs VALUES('address:12025550122@s.whatsapp.net','Casey')")
                db.execSQL("UPDATE messages SET from_me=1,status='read' WHERE id='204'")
            }
            val studio="fixture1@g.us"
            SQLiteDatabase.openDatabase(file.path,null,SQLiteDatabase.OPEN_READWRITE).use{db->
                db.execSQL("INSERT INTO chats VALUES(?, 'Studio team',0,0,0,0,0,0)",arrayOf(studio))
            }
            val mapped=reader.people(setOf("2345678999:4@lid",friend,"123456@lid",studio),ExwaPrefs(targetContext))
            check(mapped[studio]=="Studio team")
            check(reader.groupSenders(chat,emptyMap(),emptyMap(),emptyMap())[sampleId]=="Casey")
            out.putString("groupSubjectAndAddress","passed")
            val incomingVideo=app.orubus.exwa.data.Message("media",studio,false,1L,"","video",
                sender="2345678999:4@lid",senderName="Profile")
            val senderTable=reader.groupSenders(chat,emptyMap(),emptyMap(),emptyMap())
            fun viewerLabels(blocked:Set<String>?,group:String=studio)=ConversationAuthors(
                group,"Studio",senderTable,emptyMap(),mapOf(sampleId to friend),blocked,ExwaPrefs.Options())
            check(viewerLabels(emptySet()).label(incomingVideo)=="Casey")
            check(viewerLabels(emptySet()).label(incomingVideo.copy(fromMe=true))=="You")
            check(viewerLabels(emptySet(),friend).label(incomingVideo)=="Studio")
            check(viewerLabels(emptySet()).label(incomingVideo.copy(sender=studio))=="Participant")
            for(blocked in listOf(null,setOf(friend),setOf(sampleId)))check(viewerLabels(blocked).label(incomingVideo)=="Participant")
            out.putString("senderAcrossMediaAndReplies","passed")
            val protectedIds=ExwaPrefs.Options(JSONObject().put("$sampleId|locked","true").toString())
            val secondAlias="101010@lid"
            val pairedIds=mapOf(secondAlias to friend,sampleId to friend)
            val hiddenSet=setOf(friend,sampleId,secondAlias)
            check(protectedIds.privateAuthors("[]",pairedIds)==hiddenSet)
            check(ExwaPrefs.Options().privateAuthors(org.json.JSONArray().put(incomingVideo.sender).toString(),pairedIds)==hiddenSet)
            check(ExwaPrefs.Options().privateAuthors("[]",pairedIds)==emptySet<String>())
            check(ExwaPrefs.Options().privateAuthors("[]"){error("No alias read needed")}==emptySet<String>())
            check(protectedIds.privateAuthors("invalid",pairedIds)==null)
            out.putString("protectedSenderAliases","passed")
            SQLiteDatabase.openDatabase(file.path,null,SQLiteDatabase.OPEN_READWRITE).use{db->
                db.execSQL("INSERT INTO messages VALUES('group-preview',?,0,1,'Workshop','text',0,0,'read','','2345678999:4@lid',0,'')",arrayOf(studio))
                val author=requireNotNull(reader.chats().single{it.id==studio}.previewAuthor)
                val normal=ExwaPrefs.Options()
                check(author.label(studio,normal,emptySet(),emptyMap())=="Casey")
                check(author.label(studio,normal,emptySet(),mapOf(friend to "Avery"))=="Avery")
                check(author.label(studio,normal,setOf(friend),emptyMap())==null)
                check(author.label(studio,ExwaPrefs.Options(JSONObject().put("$studio|locked","true").toString()),emptySet(),emptyMap())==null)
                for(flag in listOf("deleted","view_once","from_me")){
                    db.execSQL("UPDATE messages SET $flag=1 WHERE id='group-preview'")
                    check(reader.chats().single{it.id==studio}.previewAuthor==null)
                    db.execSQL("UPDATE messages SET $flag=0 WHERE id='group-preview'")
                }
                db.execSQL("DELETE FROM messages WHERE id='group-preview'")
            }
            out.putString("inboxGroupAuthor","passed")
            check(mapped[sampleId]=="Casey" && mapped[friend]=="Casey" && mapped["123456@lid"]==null)
            check(!HistoryReader.usefulName("Contact · 1093") && HistoryReader.usefulName("Avery 🌱"))
            out.putString("crossScreenNames","passed")
            for(style in CollectionStyle.entries){
                check(CollectionStyle.find(style.key)==style)
                check(CollectionStyle.backdrop(style,"Default","","")==style)
                check(CollectionStyle.backdrop(style,"Default","Graphite","")==null)
                check(CollectionStyle.backdrop(style,"Default","Iris","content://test/photo")==null)
                check(CollectionStyle.backdrop(null,"Default",style.title,"")==style)
                check(ExwaPrefs.Options(org.json.JSONObject().put("|interface",style.key).toString()).composerKey()=="composer-"+style.key)
                targetContext.resources.openRawResource(style.image).use{check(it.read()!=-1)}
                for(dark in listOf(true,false)){
                    val palette=style.palette(dark)
                    for(bg in listOf(palette.bg,palette.surface,palette.bubbleIn,palette.bubbleOut,palette.pill)){
                        val x=palette.text.luminance()
                        val y=bg.luminance()
                        check((maxOf(x,y)+.05f)/(minOf(x,y)+.05f)>=4.5f)
                    }
                }
            }
            check(CollectionStyle.find("ios")==null && CollectionStyle.find("exwa")==null)
            out.putString("themeContrast","passed")
            out.putString("wallpaperPriority","passed")
            android.graphics.Bitmap.createBitmap(32,32,android.graphics.Bitmap.Config.ARGB_8888).also{b->
                b.eraseColor(0xff008000.toInt())
                check(codecPlaceholder(b))
                b.setPixel(16,16,android.graphics.Color.WHITE)
                check(!codecPlaceholder(b))
                b.eraseColor(android.graphics.Color.BLACK)
                check(!codecPlaceholder(b))
                b.recycle()
            }
            out.putString("codecPlaceholder","passed")
            check(reader.chats().first().previewReceipt=="read")
            check(previewTick("read",null,null)=="read" && previewTick("read","test",null)=="")
            check(previewTick("sent",null,"Queued")=="pending" && previewTick("",null,null)=="")
            check(previewTick("read",null,"Failed")=="")
            out.putString("inboxTicks","passed")
            val fixtureDir=java.io.File.createTempFile("story-test",".tmp",targetContext.cacheDir)
            check(fixtureDir.delete() && fixtureDir.mkdir())
            try{
                val time=System.currentTimeMillis()
                val story=Message("s1","status@broadcast",false,time-1000,"",kind="status",sender=friend)
                val replay=fixtureDir.resolve(StickerMedia.statusPrefix(story)+"a.jpg").apply{writeText("ok")}
                val stale=fixtureDir.resolve(StickerMedia.statusPrefix(story.copy(ts=time-86400001))+"b.jpg").apply{writeText("old")}
                val other=fixtureDir.resolve("other.jpg").apply{writeText("chat")}
                StickerMedia.pruneStories(fixtureDir,listOf(story),time)
                check(replay.exists() && !stale.exists() && other.exists())
                StickerMedia.pruneStories(fixtureDir,listOf(story.copy(deleted=true)),time)
                check(!replay.exists() && other.exists())
            }finally{fixtureDir.deleteRecursively()}
            out.putString("repeatStatus","passed")
            val nm = targetContext.getSystemService(android.app.NotificationManager::class.java)
            val settings = ExwaPrefs(targetContext)
            val head="OpusHead".toByteArray()+byteArrayOf(1,1,56,1,-128,-69,0,0,0,0,0)
            val tags="OpusTags".toByteArray()+ByteArray(8)
            val ogg=java.io.ByteArrayOutputStream()
            ogg.write(OpusNote.page(head,7,0,0,2))
            ogg.write(OpusNote.page(tags,7,1,0,0))
            repeat(400){i->ogg.write(OpusNote.page(byteArrayOf(-8,-1,-2),7,i+2,(i+1)*960L,if(i==399)4 else 0))}
            val bytes=ogg.toByteArray()
            val clip=OpusNote.normalize(bytes)
            check(clip.seconds==8 && OpusNote.normalize(clip.data).data.contentEquals(clip.data))
            check(runCatching { OpusNote.normalize(bytes.copyOf(bytes.size-2)) }.isFailure)
            bytes[bytes.lastIndex]=0
            check(runCatching { OpusNote.normalize(bytes) }.isFailure)
            val player=android.media.MediaPlayer()
            try {
                player.setDataSource(app.orubus.exwa.ui.screens.VoiceSource(clip.data))
                player.prepare()
                check(player.duration in 7800..8200)
                player.setVolume(0f,0f)
                player.start()
                kotlinx.coroutines.delay(800)
                check(player.currentPosition>0)
            } finally {player.release()}
            out.putString("opusPlayback","passed")
            val wave=java.io.File.createTempFile("wav-test",".wav",targetContext.cacheDir)
            try {
                app.orubus.exwa.ui.screens.writeWave(clip.data,wave)
                check(wave.length() in 740000L..780000L)
                check(wave.inputStream().use{it.read()==82})
                out.putString("wav","passed")
                check(app.orubus.exwa.ui.screens.OfflineSpeech.transcribe(targetContext,wave).isBlank())
                out.putString("offlineSpeech","passed")
                val sound=java.io.File.createTempFile("testclip",".mp4",targetContext.cacheDir)
                val art=android.graphics.Bitmap.createBitmap(64,64,android.graphics.Bitmap.Config.ARGB_8888)
                val probe=android.media.MediaMetadataRetriever()
                try {
                    app.orubus.exwa.features.makeSoundClip(art,wave,sound)
                    probe.setDataSource(sound.path)
                    check(probe.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO)=="yes")
                    check(probe.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)!!.toLong() in 7700..8400)
                    check(probe.frameAtTime!=null)
                    out.putString("soundClip","passed")
                } finally {probe.release();art.recycle();sound.delete()}
            } finally {wave.delete()}
            val caption="x".repeat(649)+"🌙".repeat(400)
            val split=app.orubus.exwa.ui.screens.statusChunks(caption)
            check(split.joinToString("")==caption && split.none{it.last().isHighSurrogate()})
            val input=android.graphics.Bitmap.createBitmap(16,12,android.graphics.Bitmap.Config.ARGB_8888)
            val double=app.orubus.exwa.features.composePicture(listOf(input),true)
            check(double.width==32 && double.height==24)
            val collage=app.orubus.exwa.features.composePicture(listOf(input,double,input),false)
            check(collage.width==1080 && collage.height==1920)
            collage.recycle();double.recycle();input.recycle()
            out.putString("studio","passed")
            val ids=listOf(7L to "12025550122@s.whatsapp.net")
            check(verifiedCallId(ids,"+12025550122")==7L && verifiedCallId(ids,"+12025550123")==null)
            check(verifiedCallId(ids+listOf(8L to "12025550122@s.whatsapp.net"),"+12025550122")==null)
            out.putString("callMatching","passed")
            val opts=ExwaPrefs.Options(org.json.JSONObject().put("$chat|pin:17","true")
                .put("$chat|book:14","Work").put("$chat|locked","true").toString())
            check(opts.concealed(chat) && opts.quiet(chat) && !opts.concealed("other"))
            check(reader.library(chat,"Pinned",opts).single().id=="17")
            check(reader.library(chat,"Collections",opts).single().id=="14")
            check(reader.library(chat,"Media",opts).single().id=="204")
            val firstKey="fixture-"+java.util.UUID.randomUUID()
            val otherKey=firstKey+"B"
            try {
                check(settings.stageReply(firstKey,"Original"))
                check(!settings.stageReply(firstKey,"New"))
                check(settings.chatDraft(firstKey).first()=="Original")
                check(settings.chatDraft(otherKey).first().isBlank())
                check(!settings.stageReply(otherKey," "))
                check(settings.draftPreviews.first()[firstKey]=="Original")
                settings.setChatDraft(otherKey,"one\ntwo")
                check(settings.draftPreviews.first()[otherKey]=="one two")
                settings.saveOption("mutedStatus","true",firstKey)
                check(settings.options.first().on("mutedStatus",firstKey))
                check(!settings.options.first().on("mutedStatus",otherKey))
                out.putString("statusDrafts","passed")
            }finally{
                settings.clearChatDraft(firstKey)
                settings.clearChatDraft(otherKey)
                settings.saveOption("mutedStatus","",firstKey)
            }
            out.putString("chatTools","passed")
            val automatic=ExwaPrefs.Options(org.json.JSONObject().put("$chat|keyword","hours")
                .put("$chat|response","Open weekdays").put("$chat|respond","true").toString())
            val rules=app.orubus.exwa.notify.BusinessRules
            check(rules.match(automatic,chat,"HOURS",345)!=null)
            check(rules.match(automatic,chat,"hours tomorrow",345)==null)
            check(rules.match(automatic,chat,"hours",60001)==null)
            check(rules.match(automatic,"other@lid","hours",345)==null)
            check(rules.match(opts,chat,"hours",345)==null)
            out.putString("rules","passed")
            var testId = java.util.UUID.randomUUID().toString()
            suspend fun emit(kind: String, payload: org.json.JSONObject) {
                NotificationEngine.handle(org.json.JSONObject().put("event",kind)
                    .put("data",payload.put("id",testId)),targetContext,settings)
                kotlinx.coroutines.delay(350)
            }
            fun active(tag: String) = nm.activeNotifications.any { it.tag == (if(tag=="msg") MessageAlerts.threadTag(chat) else "$tag-$testId") }
            try {
                emit("message.new",org.json.JSONObject().put("chatId",chat).put("muted",true))
                check(!active("msg"))
                emit("message.new",org.json.JSONObject().put("chatId",chat).put("body","Local notification test"))
                check(active("msg"))
                val card=nm.activeNotifications.first{it.tag==MessageAlerts.threadTag(chat)}.notification
                check(card.actions.orEmpty().map{it.title.toString()}==listOf("Reply","Mute"))
                check(card.actions[0].remoteInputs.single().resultKey=="text")
                check(card.group!=null && card.contentIntent!=null)
                out.putString("notificationActions","passed")
                emit("message.update",org.json.JSONObject().put("deleted",true))
                check(!active("msg"))
                emit("call.alert",org.json.JSONObject().put("ringing",true))
                check(active("call"))
                emit("call.alert",org.json.JSONObject().put("ringing",false))
                check(!active("call"))
                out.putString("alerts","passed")
                val selection=listOf("video","photo","clip")
                check(mediaOrder(toggleMedia(selection,"photo"))==mapOf("video" to 1,"clip" to 2))
                check(mediaOrder(toggleMedia(toggleMedia(selection,"video"),"video"))["video"]==3)
                check(mediaOrder((1..320).toList())[320]==320)
                check(toggleMedia(selection,"photo")==listOf("video","clip"))
                check(toggleMedia(toggleMedia(selection,"video"),"video")==listOf("photo","clip","video"))
                out.putString("orderedSelection","passed")
                val now=System.currentTimeMillis()
                for(n in listOf(30L,60L,120L,480L,13L))check(muteDeadline(now,n)==now+n*60000)
                settings.saveOption("muteUntil",(now+60000).toString(),chat)
                val timed=settings.options.first()
                check(timed.silenced(chat,now=now) && !timed.silenced(chat,now=now+60000))
                check(!timed.silenced(otherKey,now=now))
                testId=java.util.UUID.randomUUID().toString()
                emit("message.new",JSONObject().put("chatId",chat).put("body","Muted test"))
                check(!active("msg"))
                settings.saveOption("muteUntil","",chat)
                settings.saveOption("muteUntil",Long.MAX_VALUE.toString())
                check(settings.options.first().silenced(otherKey))
                settings.saveOption("muteUntil","")
                out.putString("muteDurations","passed")
                MessageAlerts.show(targetContext,"one",chat,"Test A","First","messages",false)
                MessageAlerts.show(targetContext,"two",chat,"Test A","Second","messages",false)
                MessageAlerts.show(targetContext,"two",chat,"Test A","Second","messages",false)
                kotlinx.coroutines.delay(350)
                MessageAlerts.show(targetContext,"three",otherKey,"Test B","Redacted","messages",true)
                kotlinx.coroutines.delay(500)
                val cards=nm.activeNotifications.filter{it.notification.group==card.group && it.id==2}
                check(cards.size==2 && cards.first{it.tag==MessageAlerts.threadTag(chat)}.notification.number==2)
                val privateCard=cards.first{it.tag==MessageAlerts.threadTag(otherKey)}.notification
                check(privateCard.actions.isNullOrEmpty() && privateCard.extras.getCharSequence(android.app.Notification.EXTRA_TEXT).toString()=="New message")
                val latest=cards.first{it.tag==MessageAlerts.threadTag(chat)}.notification
                check(latest.extras.getStringArray("messagesSeen")?.toList()==listOf("one","two"))
                MessageAlerts.replied(targetContext,MessageAlerts.threadTag(chat),"stale-action")
                check(nm.activeNotifications.any{it.id==3 && it.notification.group==card.group})
                MessageAlerts.cancel(targetContext,otherKey)
                kotlinx.coroutines.delay(350)
                check(nm.activeNotifications.any{it.tag==MessageAlerts.threadTag(chat)})
                check(nm.activeNotifications.none{it.tag==MessageAlerts.threadTag(otherKey)})
                out.putString("lastNotificationSurvives","passed")
                MessageAlerts.cancel(targetContext,"")
                out.putString("groupedAlerts","passed")
                verifyAlertAuthors(nm,out)
                out.putString("alertAuthors","passed")
                testId=java.util.UUID.randomUUID().toString()
                settings.option("locked",true,chat)
                emit("message.new",org.json.JSONObject().put("chatId",chat).put("body","Private test"))
                check(!active("msg"))
                settings.option("locked","",chat)
                settings.option("silentVoice",true)
                emit("call.alert",org.json.JSONObject().put("chatId",chat).put("ringing",true))
                check(!active("call"))
                settings.option("silentVoice","")
                settings.option("ghost",true)
                check(settings.deliveryPrivacy.first().let {it.hidePlayed && it.anonymous && it.hideReceipts && it.hideTyping && it.hideRecording && it.presence})
                settings.option("ghost","")
                out.putString("privacy","passed")
            } finally {
                nm.cancel(MessageAlerts.threadTag(chat),2)
                nm.cancel("call-$testId",2)
            }
            val key = ByteArray(32) { 9 }
            // Independently generated HKDF/AES-CBC/HMAC vector.
            val vector = android.util.Base64.decode("EmfjfFlQ/xO2lL/4dvJ0e6eW+eLG8kb1szE=",0)
            check(String(StickerMedia.open(key,vector)) == "test sticker")
            val audio = android.util.Base64.decode("S+w/+DVQIKgHwjCJOTxdzvSenNDL10LV2/Y=",0)
            check(String(StickerMedia.open(key,audio,true)) == "test audio")
            check(runCatching { StickerMedia.open(key,audio) }.isFailure)
            out.putString("audio","passed")
            val packed=java.io.File.createTempFile("encrypted",".bin",targetContext.cacheDir)
            val plain=java.io.File.createTempFile("decoded",".bin",targetContext.cacheDir)
            try{
                packed.writeBytes(vector)
                StickerMedia.unpackFile(key,packed,plain,"image")
                check(plain.readText()=="test sticker")
                check(runCatching{StickerMedia.unpackFile(key,packed,plain,"document")}.isFailure)
                out.putString("streamedFile","passed")
            }finally{packed.delete();plain.delete()}
            vector[4] = 1
            check(runCatching { StickerMedia.open(key,vector) }.isFailure)
            val dir = targetContext.filesDir.resolve("media").apply { mkdirs() }
            val webp = java.io.File.createTempFile("test", ".webp",dir)
            try {
                val bmp = android.graphics.Bitmap.createBitmap(64,64,android.graphics.Bitmap.Config.ARGB_8888)
                webp.outputStream().use { check(bmp.compress(android.graphics.Bitmap.CompressFormat.WEBP,90,it)) }
                val msg = first.messages.last().copy(meta = org.json.JSONObject().put("localPath",webp.path).toString())
                check(StickerMedia.load(targetContext,msg).intrinsicWidth > 0)
                check(runCatching { StickerMedia.load(targetContext,msg.copy(viewOnce=true)) }.isFailure)
                check(runCatching { StickerMedia.load(targetContext,msg.copy(deleted=true)) }.isFailure)
                val kept=msg.copy(fromMe=false,deleted=true)
                check(app.orubus.exwa.ui.screens.permanentBytes(targetContext,kept).contentEquals(webp.readBytes()))
                check(!app.orubus.exwa.ui.screens.permanentEligible(kept.copy(viewOnce=true)))
                check(!app.orubus.exwa.ui.screens.permanentEligible(kept.copy(fromMe=true)))
                check(app.orubus.exwa.ui.screens.permanentBytes(targetContext,kept.copy(kind="text",body="test")).decodeToString()=="test")
                out.putString("permanentCopy","passed")
                val large=targetContext.cacheDir.resolve("captures").apply{mkdirs()}.resolve("test-large.bin")
                try{
                    val len=80L*1024*1024+37
                    java.io.RandomAccessFile(large,"rw").use{it.setLength(len);it.seek(65534);it.writeInt(105);it.seek(len-1);it.write(47)}
                    val picked=androidx.core.content.FileProvider.getUriForFile(targetContext,targetContext.packageName+".fileprovider",large)
                    var progress=0L
                    val payload=Uploads.stage(targetContext,picked,force="document"){progress=it}
                    val file=requireNotNull(Outbox.file(targetContext,payload))
                    try{
                        check(file.length()==len && progress==len)
                        val original=app.orubus.exwa.ui.screens.StickerPack.fileId(large)
                        check(payload.getString("stagedHash")==original)
                        check(app.orubus.exwa.ui.screens.StickerPack.fileId(file)==original)
                        out.putString("originalFileIntegrity","passed")
                    }finally{file.delete()}
                    out.putString("largeFile80MiB","passed")
                }finally{large.delete()}
                out.putString("media","passed")
                val zip=java.io.ByteArrayOutputStream()
                check(app.orubus.exwa.ui.screens.saveBatch(targetContext,msg.chatId,listOf(msg),zip){_,_->}==1)
                java.util.zip.ZipInputStream(zip.toByteArray().inputStream()).use {
                    check(it.nextEntry.name=="exwa-001.webp")
                    check(it.readBytes().contentEquals(webp.readBytes()))
                }
                for(invalid in listOf(msg.copy(chatId="other"),msg.copy(deleted=true),msg.copy(viewOnce=true))) {
                    check(runCatching {app.orubus.exwa.ui.screens.saveBatch(targetContext,msg.chatId,listOf(invalid),zip){_,_->}}.isFailure)
                }
                out.putString("batch","passed")
            } finally { webp.delete() }
            val poll=app.orubus.exwa.ui.screens.ReplyPoll("Where?",listOf("Here","There"))
            check(app.orubus.exwa.ui.screens.ReplyPoll.parse(poll.encode())==poll)
            check(!poll.copy(choices=listOf("Yes","yes")).valid)
            SQLiteDatabase.openDatabase(file.path,null,SQLiteDatabase.OPEN_READWRITE).use {db->
                fun vote(n:Int,who:String,v:Int,group:String="12@g.us",quote:String="Q",deleted:Int=0){
                    db.execSQL("INSERT INTO messages VALUES(?,?,0,?,?,'text',?,0,'read',?,?,0,'')",arrayOf(
                        "vote"+n,group,n,v.toString(),deleted,org.json.JSONObject().put("quoted",org.json.JSONObject().put("stanzaId",quote)).toString(),who))
                }
                vote(1,"123@lid",1);vote(2,"123:1@lid",2);vote(3,"456@lid",2)
                vote(4,"789@lid",1,deleted=1);vote(5,"100@lid",1,group="13@g.us");vote(6,"100@lid",1,quote="R")
            }
            check(reader.votes("12@g.us","Q",2).contentEquals(intArrayOf(0,2)))
            out.putString("polls","passed")
            val clock=System.currentTimeMillis()
            val testSender="1234567901@s.whatsapp.net"
            val story=app.orubus.exwa.data.Message("testPost","status@broadcast",true,clock-30000,"Weekend","status")
            val answer=app.orubus.exwa.data.Message("testAnswer",testSender,false,clock-5000,"Nice")
            SQLiteDatabase.openDatabase(file.path,null,SQLiteDatabase.OPEN_READWRITE).use{db->
                db.execSQL("CREATE TABLE status_views(post text,viewer text,seen integer)")
                db.execSQL("CREATE TABLE edit_history(seq integer,mid text,chat text,body text,since_ms integer)")
                db.execSQL("INSERT INTO messages VALUES('testPost','status@broadcast',1,?,'Weekend','status',0,0,'read','{}','',0,'')",arrayOf(story.ts))
                val meta=org.json.JSONObject().put("quoted",org.json.JSONObject().put("status",true).put("stanzaId",story.id))
                db.execSQL("INSERT INTO messages VALUES('testAnswer',?,0,?,'Nice','text',0,0,'read',?,'',1,'')",arrayOf(testSender,answer.ts,meta.toString()))
                db.execSQL("INSERT INTO edit_history VALUES(1,'testAnswer',?,'Earlier',?)",arrayOf(testSender,clock-20000))
                db.execSQL("INSERT INTO status_views VALUES('testPost',?,?)",arrayOf(testSender,clock-21000))
                db.execSQL("INSERT INTO status_views VALUES('testPost','2345@lid',?)",arrayOf(clock-20000))
            }
            val policy=app.orubus.exwa.data.ExwaPrefs.Options()
            val activityRows=reader.activity(listOf(story),setOf("2345@lid"),policy,clock)[story.id]!!.single()
            check(activityRows.peer==testSender && activityRows.seen==clock-21000 && activityRows.replied==answer.ts)
            check(reader.activity(listOf(story),emptySet(),policy,clock+86400000L).isEmpty())
            out.putString("statusActivity","passed")
            check(activityRows.replies.single().preview=="Nice")
            SQLiteDatabase.openDatabase(file.path,null,SQLiteDatabase.OPEN_READWRITE).use{db->
                val meta=org.json.JSONObject().put("quoted",org.json.JSONObject().put("status",true).put("stanzaId",story.id))
                for((i,flags) in listOf("0,0","0,1","1,0").withIndex()){
                    db.execSQL("INSERT INTO messages VALUES(?,?,0,?,'Another','text',$flags,'read',?,'',0,'')",
                        arrayOf("more$i",testSender,clock-3000,meta.toString()))
                }
            }
            val sameViewer=reader.activity(listOf(story),setOf("2345@lid"),policy,clock)[story.id]!!.single()
            check(sameViewer.replies.map{it.preview}==listOf("Another","Nice") && sameViewer.seen==clock-21000)
            val hidden=reader.activity(listOf(story),setOf(testSender),policy,clock)[story.id].orEmpty()
            check(hidden.none{it.peer==testSender})
            out.putString("statusReplyRows","passed")
            SQLiteDatabase.openDatabase(file.path,null,SQLiteDatabase.OPEN_READWRITE).use{db->
                val refOnly=org.json.JSONObject().put("quoted",org.json.JSONObject().put("stanzaId",story.id))
                db.execSQL("INSERT INTO messages VALUES('stickerReply',?,0,?,'','sticker',0,0,'read',?,'',0,'')",
                    arrayOf(testSender,clock-2500,refOnly.toString()))
            }
            val unmarked=reader.activity(listOf(story),setOf("2345@lid"),policy,clock)[story.id]!!.single()
            check(unmarked.replies.first().preview=="Sticker" && unmarked.replies.size==3)
            check(reader.statusQuote(answer.copy(ts=clock-86400000L),story.id,clock)==null)
            out.putString("unmarkedStatusReply","passed")
            val ref=org.json.JSONObject().put("status",true).put("card",org.json.JSONObject()
                .put("kind","video").put("text","Hello").put("mediaKey","private"))
            val card=app.orubus.exwa.ui.screens.replyCard(answer,ref)!!
            check(card.body=="Hello" && card.fromMe && !card.meta.contains("private"))
            check(app.orubus.exwa.ui.screens.replyCard(answer.copy(viewOnce=true),ref)==null)
            check(app.orubus.exwa.ui.screens.replyCard(answer.copy(deleted=true),ref)==null)
            check(app.orubus.exwa.ui.screens.replyCard(answer,ref.put("status",false))==null)
            out.putString("statusReplyPreview","passed")
            val progressPrefs=app.orubus.exwa.ui.screens.StoryProgress(targetContext)
            val videoPost=story.copy(id="progress-"+clock,fromMe=false,sender="123@lid")
            val nextPost=videoPost.copy(id=videoPost.id+"2")
            val contact=nextPost.copy(sender="342@lid")
            val ownAndFriends=listOf(listOf(story),listOf(videoPost,nextPost),listOf(contact))
            val partial=mapOf(videoPost.storyKey() to true)
            val complete=partial+(nextPost.storyKey() to true)
            check(app.orubus.exwa.ui.screens.statusGroups(ownAndFriends,partial).second.isEmpty())
            val groups=app.orubus.exwa.ui.screens.statusGroups(ownAndFriends,complete)
            check(groups.first.single().single()==contact && groups.second.single().last()==nextPost)
            val later=story.copy(id="later",ts=clock-5000)
            check(app.orubus.exwa.ui.screens.storyStart(listOf(later,story),mapOf(story.storyKey() to true)){100L}==story)
            check(app.orubus.exwa.ui.screens.storyStart(listOf(videoPost,nextPost),partial){0L}==nextPost)
            check(app.orubus.exwa.ui.screens.storyStart(listOf(videoPost,nextPost),partial){if(it==videoPost)1300L else 0L}==videoPost)
            progressPrefs.audience(story,"except")
            check(progressPrefs.audience(story)=="except" && progressPrefs.audience(later)==null)
            out.putString("statusOldestFirst","passed")
            progressPrefs.viewed(videoPost)
            progressPrefs.save(videoPost,13000,17000)
            val back=app.orubus.exwa.ui.screens.StoryProgress(targetContext)
            check(back.position(videoPost)==13000L && back.position(nextPost)==0L)
            check(back.restore(listOf(videoPost,nextPost),clock)==partial.keys)
            progressPrefs.save(videoPost,16980,17000)
            check(back.position(videoPost)==0L)
            check(back.restore(listOf(videoPost,nextPost),clock+86400000L).isEmpty())
            out.putString("storyPosition","passed")
            out.putString("viewedGroups","passed")
            check(reader.statusQuote(answer,story.id,clock)?.body=="Weekend")
            check(reader.statusQuote(answer,story.id,clock+86400000L)==null && reader.statusQuote(answer.copy(fromMe=true),story.id,clock)==null)
            out.putString("statusQuote","passed")
            check(reader.versions(testSender,answer.id).single().body=="Earlier")
            check(reader.versions("333@lid",answer.id).isEmpty())
            out.putString("editHistory","passed")
            val source=java.io.File.createTempFile("source",".mp4",targetContext.cacheDir)
            val resized=java.io.File.createTempFile("output",".mp4",targetContext.cacheDir)
            try {
                context.assets.open("gradient.mp4").use {src->source.outputStream().use {src.copyTo(it)}}
                kotlinx.coroutines.withTimeout(45000) {
                    app.orubus.exwa.features.convertVideo(targetContext,android.net.Uri.fromFile(source),resized,false){}
                }
                val probe=android.media.MediaMetadataRetriever()
                try {
                    probe.setDataSource(resized.path)
                    check(probe.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)=="480")
                    check(probe.frameAtTime!=null)
                } finally {probe.release()}
                out.putString("video","passed")
                val helper=app.orubus.exwa.data.VideoUpload
                check(helper.needsConversion(true,138177863) && helper.needsConversion(false,1000) && !helper.needsConversion(true,1000))
                val staged=org.json.JSONObject().put("mime","video/mp4")
                helper.prepare(targetContext,resized,staged,false)
                check(staged.optInt("height")==480 && staged.optInt("width")>0 && staged.optInt("seconds")>0)
                check(staged.optString("thumbnail").isNotEmpty() && staged.optString("stagedHash").length==64)
                val atoms=String(resized.readBytes(),Charsets.ISO_8859_1)
                check(atoms.indexOf("moov") in 1 until atoms.indexOf("mdat"))
                check(!helper.fastStart(resized))
                val compact=resized.readBytes()
                java.io.DataOutputStream(java.io.FileOutputStream(resized,true)).use{stream->
                    stream.writeInt(4096)
                    stream.writeBytes("free")
                    stream.write(ByteArray(4088))
                }
                check(helper.fastStart(resized) && resized.readBytes().contentEquals(compact))
                out.putString("mp4Padding","passed")
                val hidden=org.json.JSONObject().put("mime","video/mp4").put("once",true)
                helper.prepare(targetContext,resized,hidden,false)
                check(!hidden.has("thumbnail") && hidden.optString("stagedHash")==staged.optString("stagedHash"))
                out.putString("videoCompatibility","passed")
                val sample=android.graphics.Bitmap.createBitmap(320,160,android.graphics.Bitmap.Config.ARGB_8888)
                sample.eraseColor(android.graphics.Color.BLUE)
                val edits=UploadEdit(cut=Cut(.25f,0f,.75f,1f),turns=1,muted=true,
                    ink=listOf(LineInk(listOf(0f to .5f,1f to .5f),android.graphics.Color.RED,.12f)),
                    layers=listOf(Decal("Happy",y=.25f)))
                val art=applyPhoto(sample,edits)
                check(art.width==160 && art.height==160 && art.getPixel(80,80)==android.graphics.Color.RED)
                check(sample.getPixel(80,80)==android.graphics.Color.BLUE)
                out.putString("editedPhoto","passed")
                val original=tempExport(targetContext,".mp4")
                val clip=tempExport(targetContext,".mp4")
                try{
                    source.copyTo(original,true)
                    kotlinx.coroutines.withTimeout(55000){
                        renderMovie(targetContext,exportUri(targetContext,original),true,edits.copy(cut=Cut(0f,.25f,1f,.75f),start=100,end=750),clip,false)
                    }
                    val retriever=android.media.MediaMetadataRetriever()
                    try{
                        retriever.setDataSource(clip.path)
                        val frame=checkNotNull(retriever.frameAtTime)
                        check(frame.height>frame.width)
                        val color=frame.getPixel(frame.width/2,frame.height/2)
                        check(android.graphics.Color.red(color)>180 && android.graphics.Color.green(color)<80)
                        check(retriever.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)!!.toLong() in 300..850)
                        check(retriever.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO)!="yes")
                    }finally{retriever.release()}
                    out.putString("editedVideo","passed")
                    val sound=tempExport(targetContext,".wav")
                    val still=tempExport(targetContext,".png")
                    val music=tempExport(targetContext,".mp4")
                    try{
                        val wave=java.nio.ByteBuffer.allocate(32044).order(java.nio.ByteOrder.LITTLE_ENDIAN)
                        wave.put("RIFF".toByteArray()).putInt(32036).put("WAVEfmt ".toByteArray()).putInt(16)
                            .putShort(1).putShort(1).putInt(16000).putInt(32000).putShort(2).putShort(16)
                            .put("data".toByteArray()).putInt(32000)
                        repeat(16000){wave.putShort((kotlin.math.sin(it*.12)*10000).toInt().toShort())}
                        sound.writeBytes(wave.array())
                        still.outputStream().use{art.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it)}
                        val other=tempExport(targetContext,".png")
                        try{
                            still.copyTo(other,true)
                            val a=exportUri(targetContext,still)
                            val b=exportUri(targetContext,other)
                            val batch=mapOf(a to UploadEdit(cut=Cut(0f,0f,.5f,1f)),b to UploadEdit(cut=Cut(0f,0f,1f,.5f)))
                            val notes=mapOf(a to "First",b to "Second")
                            for((index,u) in listOf(b,a).withIndex()){
                                val stagedPhoto=stageEdited(targetContext,u,batch[u],notes.getValue(u))
                                val renderedFile=requireNotNull(app.orubus.exwa.data.Outbox.file(targetContext,stagedPhoto))
                                try{
                                    val pic=android.graphics.BitmapFactory.decodeFile(renderedFile.path)
                                    check(stagedPhoto.getString("text")==if(index==0)"Second" else "First")
                                    check(if(index==0)pic.width==2*pic.height else pic.height==2*pic.width)
                                    pic.recycle()
                                }finally{renderedFile.delete()}
                            }
                            check(still.readBytes().contentEquals(other.readBytes()))
                            out.putString("mediaEditBatch","passed")
                        }finally{other.delete()}
                        val song=TrackPick(exportUri(targetContext,sound),"Tone","","",1000)
                        kotlinx.coroutines.withTimeout(60000){
                            renderMovie(targetContext,exportUri(targetContext,still),false,UploadEdit(track=song,photoMs=1500),music,false)
                        }
                        val result=android.media.MediaMetadataRetriever()
                        try{
                            result.setDataSource(music.path)
                            check(result.frameAtTime!=null && result.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO)=="yes")
                        }finally{result.release()}
                        out.putString("photoSoundtrack","passed")
                    }finally{sound.delete();still.delete();music.delete()}
                }finally{original.delete();clip.delete()}
                // Append a valid sparse free atom to exercise the exact upload size
                // reported in the field without bundling the original recording.
                val largeClip=java.io.File.createTempFile("send-",".tmp",targetContext.cacheDir)
                try{
                    source.copyTo(largeClip,overwrite=true)
                    java.io.RandomAccessFile(largeClip,"rw").use{raf->
                        val padding=138177863L-raf.length()
                        raf.seek(raf.length());raf.writeInt(padding.toInt());raf.writeBytes("free")
                        raf.setLength(138177863L)
                    }
                    val upload=org.json.JSONObject().put("mime","video/mp4")
                    helper.prepare(targetContext,largeClip,upload,true)
                    // This fixture exceeds the threshold solely due to a free atom.
                    // Compaction must preserve encoded samples and avoid transcoding.
                    check(!upload.optBoolean("converted") && upload.getInt("seconds")>0 && upload.getInt("width")>0)
                    check(largeClip.length() in 1..source.length())
                    helper.fastStart(source)
                    check(largeClip.readBytes().contentEquals(source.readBytes()))
                    check(upload.getString("thumbnail").isNotBlank())
                    out.putString("largeVideoPreparation","passed")
                }finally{largeClip.delete()}
            } finally {source.delete();resized.delete()}
        } finally { SQLiteDatabase.deleteDatabase(file) }
    }

    // Synthetic prompt. No capture, playout, user history or microphone grant.
    private suspend fun voiceFixture(host:Activity,out:Bundle)=kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main){
        check(host.packageName.endsWith(".checks64"))
        check(host.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO)!=android.content.pm.PackageManager.PERMISSION_GRANTED)
        var endedEarly=false
        val stream=OrubusLive(host,true,{
            if(it==LivePhase.Ended)endedEarly=true
            out.putString("voiceState",it.name)
        },{
            val kind=runCatching{org.json.JSONObject(it).optString("type")}.getOrNull()
            if(kind=="output_audio_buffer.started")out.putString("audioEvent","passed")
            if(kind=="error")out.putString("voiceEvent","rejected")
        })
        try{
            val prior=voiceHistory(listOf(Turn(true,"Hello"),Turn(false,"Welcome")),com.orubus.duckai.DuckModels.defaults.first().id)
            kotlinx.coroutines.withTimeout(55000){stream.connect(if(readOnly)"Hello from the reading test." else null,prior)}
            out.putString("voiceChannel","passed")
            if(!readOnly)stream.requestTestReply()
            kotlinx.coroutines.withTimeout(15500){
                while(stream.energy()<=0.000001)kotlinx.coroutines.delay(300)
            }
            check(!endedEarly)
            out.putString("voiceRoundTrip","passed")
            out.putString(if(readOnly)"voiceReadAloud" else "voiceWithContext","passed")
        }catch(e:com.orubus.duckai.DuckEngine.DuckException){
            out.putString("voiceHTTP",e.status.toString())
        }finally{stream.close()}
    }

    private suspend fun checkDeviceExports() {
        if(android.os.Build.VERSION.SDK_INT<29)return
        check(targetContext.packageName.endsWith(".checks64"))
        val resolver=targetContext.contentResolver
        val downloads=android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI
        val prefix="fixture-"+java.util.UUID.randomUUID()
        val target=app.orubus.exwa.data.DeviceFile("$prefix.txt","text/plain")
        val png=app.orubus.exwa.data.DeviceFile("$prefix.png","image/png")
        val marker="EXWA test".toByteArray()
        fun rows():List<Pair<android.net.Uri,String>>{
            val files=mutableListOf<Pair<android.net.Uri,String>>()
            requireNotNull(resolver.query(downloads,arrayOf("_id","relative_path"),"_display_name LIKE ?",arrayOf(prefix+"%"),null)).use { c->
                while(c.moveToNext()) files.add(android.content.ContentUris.withAppendedId(downloads,c.getLong(0)) to c.getString(1))
            }
            return files
        }
        try{
            check(rows().isEmpty())
            repeat(2){target.write(targetContext){it.write(marker)}}
            check(runCatching{target.write(targetContext){it.write(1);throw java.io.IOException("interrupted fixture")}}.isFailure)
            check(runCatching{app.orubus.exwa.data.DeviceFile("../$prefix.txt","text/plain").write(targetContext){it.write(1)}}.isFailure)
            val originals=rows()
            check(originals.size==2 && originals.all{it.second=="Download/EXWA/Documents/"})
            originals.forEach{(uri,_)->check(requireNotNull(resolver.openInputStream(uri)).use{it.readBytes()}.contentEquals(marker))}
            val bitmap=android.graphics.Bitmap.createBitmap(16,8,android.graphics.Bitmap.Config.ARGB_8888)
            try {png.write(targetContext){check(bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it))}}
            finally{bitmap.recycle()}
            val photo=rows().single{it.second=="Download/EXWA/Photos/"}
            requireNotNull(resolver.openInputStream(photo.first)).use {
                val copy=requireNotNull(android.graphics.BitmapFactory.decodeStream(it))
                check(copy.width==16 && copy.height==8)
                copy.recycle()
            }
            check(app.orubus.exwa.data.DeviceFile("status.mp4","video/mp4").path=="Download/EXWA/Status/")
            check(app.orubus.exwa.data.DeviceFile("voice.ogg","audio/ogg").path=="Download/EXWA/Voice notes/")
        }finally{
            rows().forEach{(uri,_)->resolver.delete(uri,null,null)}
        }
        check(rows().isEmpty())
    }

    override fun onStart() {
        val out = Bundle()
        try {
            if(videoUploadOnly){
                check(targetContext.packageName.endsWith(".checks64"))
                runBlocking { checkVideoUpload(out) }
                finish(Activity.RESULT_OK,out)
                return
            }
            if(chatPositionOnly){
                check(targetContext.packageName.endsWith(".checks64"))
                runBlocking { statusGapChecks(out) }
                finish(Activity.RESULT_OK,out)
                return
            }
            if(notePlaybackOnly){
                check(targetContext.packageName.endsWith(".checks64"))
                checkBackgroundNotePlayback(out)
                finish(Activity.RESULT_OK,out)
                return
            }
            if(silentPeers){
                check(targetContext.packageName.endsWith(".checks64"))
                check(targetContext.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO)!=android.content.pm.PackageManager.PERMISSION_GRANTED)
                check(targetContext.checkSelfPermission(android.Manifest.permission.CAMERA)!=android.content.pm.PackageManager.PERMISSION_GRANTED)
                runBlocking{
                    peerCheck(targetContext,false,true)
                    out.putString("audioNegotiation","passed")
                    peerCheck(targetContext,true,true)
                    out.putString("syntheticVideoRtp","passed")
                }
                finish(Activity.RESULT_OK,out)
                return
            }
            if(surfaceChecks){
                check(targetContext.packageName.endsWith(".checks64"))
                exerciseSurfaces(out,opticsOnly)
                finish(Activity.RESULT_OK,out)
                return
            }
            if(studioChecks){
                exerciseOrubus(out)
                finish(Activity.RESULT_OK,out)
                return
            }
            if(aiChecks){
                check(targetContext.packageName.endsWith(".checks64"))
                fun openFixture()=startActivitySync(android.content.Intent(targetContext, MainActivity::class.java)
                    .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
                var host=openFixture()
                runBlocking{
                    try{
                        voiceFixture(host,out)
                    }catch(e:Exception){out.putString("voiceFixture",e.javaClass.simpleName+" "+e.stackTrace.firstOrNull()?.let{it.fileName+"#"+it.lineNumber})}
                    if(voiceOnly)return@runBlocking
                    val bitmap=android.graphics.Bitmap.createBitmap(192,192,android.graphics.Bitmap.Config.ARGB_8888)
                    bitmap.eraseColor(android.graphics.Color.RED)
                    val output=java.io.ByteArrayOutputStream()
                    bitmap.compress(android.graphics.Bitmap.CompressFormat.JPEG,90,output)
                    bitmap.recycle()
                    for((job,question) in listOf(AiTask.Chat to "Reply with the single word ready",
                        AiTask.See to "What is the dominant color? Reply with one word",
                        promptTask(AiTask.Chat,"Generate an image of a blue cup") to "A simple blue ceramic cup on a white background")){
                        try{
                            kotlinx.coroutines.delay(3000)
                            if(host.isDestroyed || host.isFinishing) {
                                out.putString("restoredBefore"+job.name,"yes")
                                host=openFixture()
                            }
                            val answer=OrubusPlugin.ask(host,job,question,com.orubus.duckai.DuckModels.defaults.first().id,
                                if(job==AiTask.See)output.toByteArray() else null)
                            val ok=when(job){
                                AiTask.See->answer.text.contains("red",true)
                                AiTask.Chat->answer.text.contains("ready",true)
                                else->answer.image?.isNotEmpty()==true
                            }
                            out.putString(job.name,if(ok)"passed" else "unexpected response")
                        }catch(e:com.orubus.duckai.DuckEngine.DuckException){out.putString(job.name,"HTTP "+e.status)}
                        catch(e:Exception){out.putString(job.name,e.javaClass.simpleName+" at "+e.stackTrace.firstOrNull()?.let{it.fileName+"#"+it.lineNumber})}
                    }
                }
                runOnMainSync{host.finish()}
                val complete=(if(voiceOnly)listOf("voiceRoundTrip") else listOf("Chat","See","Create","voiceRoundTrip")).all{out.getString(it)=="passed"}
                finish(if(complete) Activity.RESULT_OK else Activity.RESULT_CANCELED,out)
                return
            }
            if (!counts) runBlocking {
                if(targetContext.packageName.endsWith(".checks64")){
                    if(android.os.Build.VERSION.SDK_INT>=29){
                        repeat(2){check(app.orubus.exwa.data.MediaDirs.ensure(targetContext))}
                        out.putString("deviceFolder","passed")
                        checkDeviceExports()
                        out.putString("deviceExports","passed")
                    }
                    val memory64=app.orubus.exwa.features.FeatureStore(targetContext)
                    try{
                        memory64.saveGuestHistory("fixtureA",List(64){(it%2==0) to "Turn $it"})
                        check(memory64.guestHistory("fixtureB").isEmpty())
                        val restored64=memory64.guestHistory("fixtureA").map{Turn(it.first,it.second)}
                        check(restored64.size==60 && restored64.first().text=="Turn 4")
                        check(guestPrompt("Question",restored64,false)=="Question")
                        check("Turn 63" in guestPrompt("Question",restored64,true))
                        check("Turn 50" !in guestPrompt("Question",restored64,true))
                        check(guestPrompt("x".repeat(4000),restored64,true).length==4000)
                    }finally{memory64.forgetGuestHistory()}
                    check(memory64.guestHistory("fixtureA").isEmpty())
                    out.putString("guestHistory","passed")
                    try{
                        memory64.saveGuestHistory("fixtureA",listOf(true to "Oranges",false to "Orange"))
                        check(memory64.switchThread("fixtureA",null).isEmpty())
                        val saved=memory64.archivedThreads("fixtureA").single()
                        check(memory64.archivedThreads("fixtureB").isEmpty())
                        check(memory64.switchThread("fixtureA",saved.id).first().second=="Oranges")
                        memory64.switchThread("fixtureA",null)
                        memory64.deleteThread("fixtureA",memory64.archivedThreads("fixtureA").single().id)
                        check(memory64.archivedThreads("fixtureA").isEmpty())
                    }finally{memory64.forgetGuestHistory()}
                    check(responseBlocks("Text\n```kt\nval a = 3\n```").last()==ResponseBlock("kt","val a = 3"))
                    out.putString("orubusThreads","passed")
                    try{
                        memory64.configureAssistant("A",listOf("Interviews","Brief","","Travel"))
                        check("Travel" in assistantPrelude(memory64.assistantSettings("A")))
                        check(assistantPrelude(memory64.assistantSettings("B")).isEmpty())
                    }finally{memory64.forgetAssistant()}
                    check(assistantPrelude(memory64.assistantSettings("A")).isEmpty())
                    out.putString("assistantProfile","passed")
                    check(importedPrompt("data".byteInputStream(),"ask")=="ask\n\ndata")
                    check(runCatching { importedPrompt("x".repeat(4001).byteInputStream(),"") }.isFailure)
                    check(runCatching { importedPrompt(byteArrayOf(0,1).inputStream(),"") }.isFailure)
                    check(orubusText("# Answer\n```kt\na ** b\n```").text=="Answer\na ** b")
                    out.putString("orubusText","passed")
                    val now64 = System.currentTimeMillis()
                    val proposal = """{"title":"Tea","minutes":10,"repeat":15,"theme":"","notify":true}"""
                    val reminder = LocalJob.proposal(proposal, now64)
                    check(reminder.after(now64) == reminder)
                    check(reminder.after(now64+40*60000L).due == now64+55*60000L)
                    check(!reminder.copy(every=0).after(reminder.due).enabled)
                    check(runCatching { LocalJob.proposal(proposal.replace("15","1"),now64) }.isFailure)
                    check(runCatching { LocalJob.proposal(proposal.replace("}", ""","send":true}"""),now64) }.isFailure)
                    val scheduled=reminder.copy(every=0,recipient="123456@lid",body="Check in")
                    check(LocalJob.decode(scheduled.encode())==scheduled && !scheduled.after(scheduled.due).enabled)
                    check(runCatching{scheduled.copy(every=20)}.isFailure)
                    check(runCatching{scheduled.copy(recipient="status@broadcast")}.isFailure)
                    check(runCatching{scheduled.copy(body="")}.isFailure)
                    out.putString("scheduledTextRules","passed")
                    memory64.saveJobs("A",listOf(reminder))
                    check(memory64.jobs("B").isEmpty() && memory64.jobs("A").single()==reminder)
                    memory64.saveJobs("A",emptyList())
                    out.putString("scheduledJobs","passed")
                    val settings=ExwaPrefs(targetContext)
                    val wrong=app.orubus.exwa.Accounts.Profile(1,"1111",true,"0".repeat(64))
                    check(settings.access(wrong).first()==null)
                    check(runCatching{settings.setAccountAccess(wrong,true)}.isFailure)
                    out.putString("accountAccessGuard","passed")
                    check(runCatching { settings.authorizeReplies(true) }.isFailure)
                    settings.authorizeReplies(false)
                    check(!settings.aiReplies.first() && settings.aiAudit.first().first().contains("revoked"))
                    out.putString("aiAccessGate","passed")
                    val sentinel=targetContext.filesDir.resolve("refresh-sentinel")
                    sentinel.writeText("retained")
                    settings.saveOption("refreshCheck","present")
                    check(refreshSession(targetContext,false))
                    check(sentinel.readText()=="retained" && settings.options.first().get("refreshCheck")=="present")
                    out.putString("safeRefresh","passed")
                }
                synthetic(out)
                if(android.os.Build.FINGERPRINT.contains("generic") || android.os.Build.HARDWARE.startsWith("ranchu")){
                    peerCheck(targetContext,false)
                    out.putString("voiceRTC","passed")
                    peerCheck(targetContext,true)
                    out.putString("videoRTC","passed")
                }
            }
            else {
                val file = targetContext.filesDir.resolve("exwa.db")
                val flags = SQLiteDatabase.OPEN_READONLY or SQLiteDatabase.NO_LOCALIZED_COLLATORS
                SQLiteDatabase.openDatabase(file.path, null, flags) { }.use { db ->
                    fun count(name: String, sql: String) {
                        db.rawQuery(sql, null).use { check(it.moveToFirst()); out.putLong(name, it.getLong(0)) }
                    }
                    val chats = " FROM chats WHERE jid != 'status@broadcast'"
                    count("conversations", "SELECT COUNT(*)" + chats)
                    count("archived", "SELECT COUNT(*)" + chats + " AND archived=1")
                    count("groupAuthors", "SELECT count(distinct sender) FROM messages WHERE chat_id LIKE '%@g.us' AND from_me=0 AND sender<>''")
                    count("groupPhones", "SELECT count(distinct sender) FROM messages WHERE chat_id LIKE '%@g.us' AND from_me=0 AND sender LIKE '%@s.whatsapp.net'")
                    count("groupMissing", "SELECT count(*) FROM messages WHERE chat_id LIKE '%@g.us' AND from_me=0 AND sender=''")
                    count("groupMapped", "SELECT count(distinct sender) FROM messages WHERE chat_id LIKE '%@g.us' AND from_me=0 AND sender LIKE '%@lid' AND EXISTS (SELECT 1 FROM prefs WHERE k='number:'||sender)")
                    count("groups", "SELECT COUNT(*)" + chats + " AND jid LIKE '%@g.us'")
                    count("phoneIds", "SELECT COUNT(*)" + chats + " AND jid LIKE '%@s.whatsapp.net'")
                    count("privateIds", "SELECT COUNT(*)" + chats + " AND jid LIKE '%@lid'")
                    count("unnamed", "SELECT COUNT(*)" + chats + " AND trim(name)=''")
                    count("noPreview", "SELECT COUNT(*)" + chats + " AND trim(last_message)=''")
                    val active = " AND EXISTS(SELECT 1 FROM messages WHERE chat_id=jid AND (trim(body)<>'' OR kind<>'text' OR deleted<>0 OR view_once<>0))"
                    count("activePhones", "SELECT COUNT(*)" + chats + active + " AND jid LIKE '%@s.whatsapp.net'")
                    count("activePrivate", "SELECT COUNT(*)" + chats + active + " AND jid LIKE '%@lid'")
                    count("unresolved", "SELECT COUNT(*)" + chats + active + " AND jid LIKE '%@lid' AND trim(name)='' AND NOT EXISTS(SELECT 1 FROM prefs WHERE k='contact:'||jid AND trim(v)<>'')")
                    count("numberMappings", "SELECT COUNT(*) FROM prefs WHERE k LIKE 'number:%@lid' AND v LIKE '%@s.whatsapp.net'")
                    count("numberContacts", "SELECT COUNT(*) FROM prefs WHERE k LIKE 'contact:%@s.whatsapp.net'")
                    count("privateContacts", "SELECT COUNT(*) FROM prefs WHERE k LIKE 'contact:%@lid'")
                    count("pairedNumbers", "SELECT COUNT(*) FROM prefs WHERE k LIKE 'contact:%@lid' AND v LIKE '%@s.whatsapp.net'")
                    count("inboxPhones", "SELECT COUNT(*)" + chats + active + " AND jid LIKE '%@s.whatsapp.net' AND archived=0")
                    count("inboxPrivate", "SELECT COUNT(*)" + chats + active + " AND jid LIKE '%@lid' AND archived=0")
                    count("deleted", "SELECT COUNT(*) FROM messages WHERE deleted<>0")
                    count("kept", "SELECT COUNT(*) FROM messages WHERE deleted<>0 AND trim(body)<>''")
                    count("noRows", "SELECT COUNT(*)" + chats + " AND NOT EXISTS(SELECT 1 FROM messages WHERE chat_id=jid)")
                    count("noVisibleRows", "SELECT COUNT(*)" + chats + " AND NOT EXISTS(SELECT 1 FROM messages WHERE chat_id=jid AND (trim(body)<>'' OR kind<>'text' OR deleted<>0 OR view_once<>0))")
                    count("over100", "SELECT COUNT(*)" + chats + " AND (SELECT COUNT(*) FROM messages WHERE chat_id=jid)>100")
                    count("rows", "SELECT COUNT(*) FROM messages")
                    count("status", "SELECT COUNT(*) FROM messages WHERE chat_id='status@broadcast'")
                    count("blankText", "SELECT COUNT(*) FROM messages WHERE kind='text' AND trim(body)=''")
                    count("voiceNotes", "SELECT COUNT(*) FROM messages WHERE kind IN ('ptt','audio')")
                    count("stickers", "SELECT COUNT(*) FROM messages WHERE kind='sticker'")
                    count("localStickers", "SELECT COUNT(*) FROM messages WHERE kind='sticker' AND meta LIKE '%localPath%'")
                    count("fetchableStickers", "SELECT COUNT(*) FROM messages WHERE kind='sticker' AND meta LIKE '%directPath%' AND meta LIKE '%mediaKey%'")
                    count("noChat", "SELECT COUNT(*) FROM messages WHERE NOT EXISTS(SELECT 1 FROM chats WHERE jid=chat_id)")
                    count("knownNames", "SELECT COUNT(*)" + chats + " AND EXISTS(SELECT 1 FROM prefs WHERE k='contact:'||jid AND trim(v)<>'')")
                }
                if (sampleMedia) {
                    // Use the same CDN and authenticated decoder as a visible sticker. Return counts only.
                    val metadata = SQLiteDatabase.openDatabase(file.path,null,flags) { }.use { db ->
                        db.rawQuery("""SELECT meta FROM messages WHERE kind='sticker' AND deleted=0 AND view_once=0
                            ORDER BY ts DESC LIMIT 3""", null).use { cursor ->
                            buildList { while (cursor.moveToNext()) add(cursor.getString(0)) }
                        }
                    }
                    val audio = SQLiteDatabase.openDatabase(file.path,null,flags) { }.use { db ->
                        db.rawQuery("""SELECT meta FROM messages WHERE kind IN ('ptt','audio') AND deleted=0
                            AND view_once=0 AND meta LIKE '%mediaKey%' ORDER BY ts DESC LIMIT 1""",null).use {
                            if (it.moveToFirst()) it.getString(0) else null
                        }
                    }
                    if(audio!=null) {
                        val msg = app.orubus.exwa.data.Message("", "",false,0,"","ptt",meta=audio)
                        val verified = runCatching { runBlocking { StickerMedia.mediaBytes(targetContext,msg).isNotEmpty() } }
                        out.putBoolean("audioVerified",verified.getOrDefault(false))
                    }
                    out.putInt("sampleSize",metadata.size)
                    runBlocking {
                        metadata.forEach { meta ->
                            val result = try {
                                val msg = app.orubus.exwa.data.Message("", "",false,0,"","sticker",meta=meta)
                                StickerMedia.load(targetContext,msg)
                                "decoded"
                            } catch (e: Exception) { e.javaClass.simpleName }
                            out.putInt(result,out.getInt(result)+1)
                        }
                    }
                }
                val reader = HistoryReader(targetContext)
                val labels = runBlocking { reader.chats() }
                out.putInt("activeNumbers", labels.count { it.hasContent && it.phone != null })
                out.putInt("savedNames", labels.count { it.hasContent && it.phone != null && !it.name.startsWith("+") })
                val totals = runBlocking { reader.totals() }
                out.putLong("displayable",totals.messages)
                out.putLong("visibleChats",totals.chats - totals.empty)
                val summary = runBlocking { ExwaPrefs(targetContext).syncSummary.first() }
                out.putString("transfer",when {
                    summary.startsWith("Partial") -> "partial"
                    summary.startsWith("Imported") -> "no_omission_reported"
                    else -> "unknown"
                })
            }
            val intent = android.content.Intent(targetContext, MainActivity::class.java)
                .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
            val checkHost=startActivitySync(intent)
            if(targetContext.packageName.endsWith(".checks64")){
                checkStatusTouches(checkHost)
                out.putString("statusTouchDispatch","passed")
            }
            val ping = runBlocking { app.orubus.exwa.data.CoreBus.request("ping") }
            check(ping.optBoolean("ok"))
            out.putString("ipc","passed")
            out.putBoolean("registered",ping.getJSONObject("result").optBoolean("registered"))
            finish(Activity.RESULT_OK,out)
        } catch (e: Throwable) {
            out.putString("error",e.javaClass.simpleName)
            if(!counts) android.util.Log.e("LabFixture","Synthetic failure",e)
            finish(Activity.RESULT_CANCELED,out)
        }
    }
}

private fun checkStoryOrder(a:Message,b:Message,c:Message){
    val own=b.copy(fromMe=true)
    val more=c.copy(id="another",ts=b.ts+10)
    val all=listOf(a,b,c,own)
    val batches=storyGroups(all)
    val seen=mutableMapOf<String,Boolean>()
    val session=storyOrder(a,batches,seen)
    seen[a.storyKey()]=true
    seen[b.storyKey()]=true
    val updated=c.copy(senderName="New name")
    check(session.resolve(listOf(more,updated,b,own,a))==listOf(a,b,updated))
    check(session.resolve(listOf(c,b.copy(deleted=true)))==listOf(c))
    check(storyOrder(a,listOf(listOf(a,b)),emptyMap()).resolve(all)==listOf(a,b))
    check(storyOrder(own,batches,seen).resolve(all)==listOf(own))
    check(storyOrder(c,batches,seen).resolve(all)==listOf(c))
    check(storyOrder(a,batches,seen).resolve(all)==listOf(a,b))
    val removed=b.copy(deleted=true)
    check(storyOrder(removed,batches,seen).resolve(all+removed)==listOf(removed))
    check(storyOrder(a,listOf(listOf(a,b),listOf(c,more)),mapOf(c.storyKey() to true))
        .resolve(all+more)==listOf(a,b,more))
}

private suspend fun android.app.Instrumentation.verifyAlertAuthors(nm:android.app.NotificationManager,out:Bundle){
    val group="fixture1@g.us"
    suspend fun post(id:String,author:String,body:String,hidden:Boolean=false):android.app.Notification{
        out.putString("authorStep",id)
        MessageAlerts.show(targetContext,id,group,if(hidden)"exwa" else author,body,"messages",hidden,"Studio team")
        return kotlinx.coroutines.withTimeout(2500){
            var result:android.app.Notification?=null
            while(result==null){
                kotlinx.coroutines.delay(100)
                result=nm.activeNotifications.firstOrNull{it.tag==MessageAlerts.threadTag(group) && it.notification.extras.getStringArray("messagesSeen")?.lastOrNull()==id}?.notification
            }
            result
        }
    }
    fun style(n:android.app.Notification)=requireNotNull(
        androidx.core.app.NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(n))
    try{
        val first=style(post("g1","Casey","First"))
        val second=style(post("g2","Morgan","Second"))
        check(second.isGroupConversation && second.conversationTitle.toString()=="Studio team")
        check(second.messages.map{it.person?.name.toString()}==listOf("Casey","Morgan"))
        check(second.messages.first().timestamp==first.messages.first().timestamp)
        val hidden=post("g3","","New message",true)
        check(hidden.actions.isNullOrEmpty() && !hidden.extras.containsKey(android.app.Notification.EXTRA_MESSAGES))
        val fresh=style(post("g4","Avery","Fourth"))
        check(fresh.messages.single().person?.name.toString()=="Avery")
    }finally{MessageAlerts.cancel(targetContext,group)}
}
