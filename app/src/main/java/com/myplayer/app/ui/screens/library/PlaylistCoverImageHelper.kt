package com.myplayer.app.ui.screens.library

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Decodes, EXIF-orients, interactively crops to an exact 1:1 square aspect ratio,
 * and persists custom playlist cover images inside internal app storage (`filesDir/playlist_covers`)
 * so covers survive app restarts and render crisply on Liquid Glass cards.
 */
object PlaylistCoverImageHelper {
    private const val COVER_DIR_NAME = "playlist_covers"
    private const val MAX_DECODE_DIM = 1440
    private const val OUTPUT_SQUARE_PX = 720

    suspend fun loadOrientedBitmap(context: Context, uri: Uri): Bitmap? = withContext(Dispatchers.IO) {
        try {
            val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            context.contentResolver.openInputStream(uri)?.use { stream ->
                BitmapFactory.decodeStream(stream, null, boundsOpts)
            }
            if (boundsOpts.outWidth <= 0 || boundsOpts.outHeight <= 0) return@withContext null

            var sampleSize = 1
            while ((boundsOpts.outWidth / sampleSize) > MAX_DECODE_DIM * 2 ||
                (boundsOpts.outHeight / sampleSize) > MAX_DECODE_DIM * 2
            ) {
                sampleSize *= 2
            }

            val decodeOpts = BitmapFactory.Options().apply {
                inSampleSize = sampleSize
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            val rawBitmap = context.contentResolver.openInputStream(uri)?.use { stream ->
                BitmapFactory.decodeStream(stream, null, decodeOpts)
            } ?: return@withContext null

            val exifRotation = runCatching {
                context.contentResolver.openInputStream(uri)?.use { stream ->
                    val exif = ExifInterface(stream)
                    when (exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
                        ExifInterface.ORIENTATION_ROTATE_90 -> 90f
                        ExifInterface.ORIENTATION_ROTATE_180 -> 180f
                        ExifInterface.ORIENTATION_ROTATE_270 -> 270f
                        else -> 0f
                    }
                } ?: 0f
            }.getOrDefault(0f)

            if (exifRotation == 0f) {
                rawBitmap
            } else {
                val matrix = Matrix().apply { postRotate(exifRotation) }
                val rotated = Bitmap.createBitmap(rawBitmap, 0, 0, rawBitmap.width, rawBitmap.height, matrix, true)
                if (rotated !== rawBitmap) rawBitmap.recycle()
                rotated
            }
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Crops [source] to an exact 1:1 square according to the user's pan/zoom in the crop box
     * (or center-crops if [zoom] == 1f and [panFractionX]/[panFractionY] == 0f), scales to 720x720,
     * writes to `filesDir/playlist_covers/playlist_<id>_<ts>.jpg`, and cleans up older cover files.
     */
    suspend fun saveSquarePlaylistCover(
        context: Context,
        playlistId: Long,
        source: Bitmap,
        zoom: Float = 1f,
        panX: Float = 0f,
        panY: Float = 0f,
        viewportSizePx: Float = 1f
    ): String? = withContext(Dispatchers.IO) {
        try {
            val bw = source.width.toFloat()
            val bh = source.height.toFloat()
            if (bw <= 0f || bh <= 0f) return@withContext null

            val safeZoom = zoom.coerceIn(1f, 4f)
            val safeViewport = viewportSizePx.coerceAtLeast(1f)

            // ContentScale.Crop base scale fills the 1:1 square viewport with the shorter side
            val baseScale = max(safeViewport / bw, safeViewport / bh)
            val totalScale = baseScale * safeZoom

            val cropSideInBitmap = (safeViewport / totalScale).coerceIn(1f, min(bw, bh))
            val centerXInBitmap = (bw / 2f) - (panX / totalScale)
            val centerYInBitmap = (bh / 2f) - (panY / totalScale)

            val sideInt = cropSideInBitmap.roundToInt().coerceIn(1, min(source.width, source.height))
            val left = (centerXInBitmap - sideInt / 2f).roundToInt().coerceIn(0, (source.width - sideInt).coerceAtLeast(0))
            val top = (centerYInBitmap - sideInt / 2f).roundToInt().coerceIn(0, (source.height - sideInt).coerceAtLeast(0))

            val cropped = Bitmap.createBitmap(source, left, top, sideInt, sideInt)
            val finalSquare = if (cropped.width != OUTPUT_SQUARE_PX) {
                Bitmap.createScaledBitmap(cropped, OUTPUT_SQUARE_PX, OUTPUT_SQUARE_PX, true).also {
                    if (it !== cropped) cropped.recycle()
                }
            } else {
                cropped
            }

            val dir = File(context.filesDir, COVER_DIR_NAME)
            if (!dir.exists()) dir.mkdirs()

            // Remove previous cover files for this playlist ID
            dir.listFiles()?.forEach { existing ->
                if (existing.name.startsWith("playlist_${playlistId}_")) {
                    runCatching { existing.delete() }
                }
            }

            val outFile = File(dir, "playlist_${playlistId}_${System.currentTimeMillis()}.jpg")
            FileOutputStream(outFile).use { fos ->
                finalSquare.compress(Bitmap.CompressFormat.JPEG, 90, fos)
                fos.flush()
            }
            finalSquare.recycle()
            outFile.absolutePath
        } catch (_: Exception) {
            null
        }
    }

    suspend fun deletePlaylistCoverFiles(context: Context, playlistId: Long) = withContext(Dispatchers.IO) {
        runCatching {
            val dir = File(context.filesDir, COVER_DIR_NAME)
            dir.listFiles()?.forEach { f ->
                if (f.name.startsWith("playlist_${playlistId}_")) {
                    f.delete()
                }
            }
        }
    }
}

/**
 * Interactive 1:1 Aspect Ratio Square Crop Dialog for Custom Playlist Covers.
 * Supports pinch-to-zoom and drag-to-position inside a sleek Liquid Glass modal.
 */
@Composable
fun PlaylistCoverCropDialog(
    bitmap: Bitmap,
    onDismiss: () -> Unit,
    onConfirmCrop: (zoom: Float, panX: Float, panY: Float, viewportPx: Float) -> Unit
) {
    var zoom by remember(bitmap) { mutableFloatStateOf(1f) }
    var panOffset by remember(bitmap) { mutableStateOf(Offset.Zero) }
    var boxSize by remember { mutableStateOf(IntSize.Zero) }

    fun clampPan(offset: Offset, currentZoom: Float, size: IntSize): Offset {
        if (size.width <= 0 || size.height <= 0) return Offset.Zero
        val vp = size.width.toFloat()
        val bw = bitmap.width.toFloat().coerceAtLeast(1f)
        val bh = bitmap.height.toFloat().coerceAtLeast(1f)
        val baseScale = max(vp / bw, vp / bh)
        val drawnW = bw * baseScale * currentZoom
        val drawnH = bh * baseScale * currentZoom
        val maxX = ((drawnW - vp) / 2f).coerceAtLeast(0f)
        val maxY = ((drawnH - vp) / 2f).coerceAtLeast(0f)
        return Offset(
            x = offset.x.coerceIn(-maxX, maxX),
            y = offset.y.coerceIn(-maxY, maxY)
        )
    }

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = RoundedCornerShape(26.dp),
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            tonalElevation = 8.dp,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(20.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(
                    text = "Crop Playlist Cover (1:1)",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = "Drag or pinch to adjust your square cover",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(16.dp))

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio(1f)
                        .clip(RoundedCornerShape(22.dp))
                        .clipToBounds()
                        .background(Color.Black)
                        .border(1.5.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.7f), RoundedCornerShape(22.dp))
                        .onSizeChanged {
                            boxSize = it
                            panOffset = clampPan(panOffset, zoom, it)
                        }
                        .pointerInput(bitmap) {
                            detectTransformGestures { _, pan, gestureZoom, _ ->
                                val newZoom = (zoom * gestureZoom).coerceIn(1f, 4f)
                                zoom = newZoom
                                panOffset = clampPan(panOffset + pan, newZoom, boxSize)
                            }
                        },
                    contentAlignment = Alignment.Center
                ) {
                    val imageBitmap = remember(bitmap) { bitmap.asImageBitmap() }
                    Image(
                        bitmap = imageBitmap,
                        contentDescription = "Playlist Cover Preview",
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .fillMaxSize()
                            .graphicsLayer {
                                scaleX = zoom
                                scaleY = zoom
                                translationX = panOffset.x
                                translationY = panOffset.y
                            }
                    )

                    // Subtle 3x3 1:1 rule-of-thirds composition grid overlay
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        val gridColor = Color.White.copy(alpha = 0.22f)
                        val thirdW = size.width / 3f
                        val thirdH = size.height / 3f
                        drawLine(gridColor, Offset(thirdW, 0f), Offset(thirdW, size.height), strokeWidth = 1.dp.toPx())
                        drawLine(gridColor, Offset(thirdW * 2f, 0f), Offset(thirdW * 2f, size.height), strokeWidth = 1.dp.toPx())
                        drawLine(gridColor, Offset(0f, thirdH), Offset(size.width, thirdH), strokeWidth = 1.dp.toPx())
                        drawLine(gridColor, Offset(0f, thirdH * 2f), Offset(size.width, thirdH * 2f), strokeWidth = 1.dp.toPx())
                        drawRoundRect(
                            color = Color.White.copy(alpha = 0.28f),
                            style = Stroke(width = 1.dp.toPx())
                        )
                    }
                }

                Spacer(Modifier.height(18.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    OutlinedButton(
                        onClick = onDismiss,
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("Cancel", fontWeight = FontWeight.SemiBold)
                    }
                    Button(
                        onClick = {
                            onConfirmCrop(
                                zoom,
                                panOffset.x,
                                panOffset.y,
                                boxSize.width.toFloat().coerceAtLeast(1f)
                            )
                        },
                        shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.primary,
                            contentColor = MaterialTheme.colorScheme.onPrimary
                        ),
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("Save Cover", fontWeight = FontWeight.Bold, fontSize = 14.sp)
                    }
                }
            }
        }
    }
}
