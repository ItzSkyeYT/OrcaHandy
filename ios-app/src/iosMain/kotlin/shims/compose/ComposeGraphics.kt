// Android's Bitmap <-> ImageBitmap bridges, on iOS's Bitmap stand-in (AndroidGraphics.kt).
package androidx.compose.ui.graphics

fun ImageBitmap.asAndroidBitmap(): android.graphics.Bitmap = android.graphics.Bitmap(this)

fun android.graphics.Bitmap.asImageBitmap(): ImageBitmap = image
