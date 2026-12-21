package app.orubus.exwa

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import androidx.compose.ui.geometry.Offset
import app.orubus.exwa.ui.screens.*
import kotlin.math.abs

internal fun checkUploadLayers() {
    checkForwarding()
    checkUploadEncoding()
    // Pinch around an off-centre point, rotate, and translate at the same time.
    val original = Decal("Long label here", x = .4f, y = .25f)
    val transformed = original.transformAt(Offset(300f, 100f), Offset(50f, 25f), 2f, 90f, 1000, 400)
    check(abs(transformed.x - .35f) < .001f && abs(transformed.y - .8125f) < .001f)
    check(transformed.scale == 2f && transformed.angle == 90f)
    check(original.transformAt(Offset.Zero, Offset.Zero, Float.NaN, 0f, 20, 10) == original)
    val shape = DecalLayout(original)
    check(shape.hit(original, Offset(350f, 100f), 1000, 400, 0f))
    check(!shape.hit(original.copy(angle = 90f), Offset(350f, 100f), 1000, 400, 0f))
    check(shape.hit(original.copy(angle = 90f), Offset(400f, 150f), 1000, 400, 0f))
    val long = DecalLayout(Decal("🎧 متن طويل 一段话 ".repeat(15)))
    val extent = long.size(720f, 1f)
    check(extent.width in 1f..720f && extent.height in 100f..720f)
    val photo = Bitmap.createBitmap(720, 360, Bitmap.Config.ARGB_8888)
    val preview = Bitmap.createBitmap(360, 720, Bitmap.Config.ARGB_8888)
    val badge = Bitmap.createBitmap(120, 72, Bitmap.Config.ARGB_8888)
    badge.eraseColor(Color.RED)
    val edit = UploadEdit(turns = 1, mirror = true, layers = listOf(
        original.copy(text = "One\nTwo", angle = 27f, font = 2, backing = 1),
        Decal(sticker = badge, x = .65f, y = .75f, angle = 30f)
    ))
    val rendered = applyPhoto(photo, edit)
    try {
        paintEdits(Canvas(preview), edit, preview.width, preview.height)
        check(rendered.sameAs(preview))
        check(rendered.getPixel(234, 540) == Color.RED)
        check(Color.alpha(rendered.getPixel(144, 180)) > 0)
    } finally {
        photo.recycle()
        preview.recycle()
        badge.recycle()
        rendered.recycle()
    }
}
