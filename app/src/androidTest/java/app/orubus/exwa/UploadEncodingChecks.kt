package app.orubus.exwa

import app.orubus.exwa.data.VideoUpload
import app.orubus.exwa.features.UploadEncoding

internal fun checkUploadEncoding(){
    val mb=1024L*1024
    val standard=UploadEncoding.forUpload(3840,2160,hd=false)
    val hd=UploadEncoding.forUpload(2160,3840,hd=true)
    check(standard.width==1280 && standard.height==720 && standard.bitrate==2_400_000)
    check(hd.width==1080 && hd.height==1920 && hd.bitrate==4_500_000)
    check(UploadEncoding.forUpload(1080,1920,false)==standard.copy(width=720,height=1280))
    val cropped=UploadEncoding.forUpload(641,359,false)
    check(cropped.width==640 && cropped.height==358 && cropped.bitrate<standard.bitrate)
    val legacy=UploadEncoding.forUpload(1920,1080,true,software=true)
    check(legacy.width<=864 && legacy.height<=480 && legacy.width%16==0 && legacy.height%16==0)

    // The same 300 MiB can be a camera recording or an already efficient long video.
    check(standard.worthEncoding(300*mb,240_000,true))
    check(hd.worthEncoding(300*mb,240_000,true))
    check(!standard.worthEncoding(300*mb,1_200_000,true))
    check(!VideoUpload.needsConversion(true,7*mb))
    check(VideoUpload.needsConversion(false,7*mb))
    check(VideoUpload.needsConversion(true,12*mb) && standard.worthEncoding(12*mb,12_000,true))
    check(standard.keepResult(300*mb,73*mb))
    check(!standard.keepResult(300*mb,299*mb))
    check(!standard.keepResult(300*mb,301*mb))
    check(!standard.keepResult(300*mb,0))
}
