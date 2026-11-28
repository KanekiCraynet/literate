package com.literate.novel.ui.components

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.literate.novel.ui.theme.BgDark
import com.literate.novel.ui.theme.CardDark
import com.literate.novel.ui.theme.TextSecondary
import java.io.File
import java.io.FileOutputStream
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

@Composable
fun ImageCropDialog(
    imageUri: Uri,
    isAvatar: Boolean,
    onDismiss: () -> Unit,
    onCropped: (String) -> Unit,
    onError: (String) -> Unit
) {
    val context = LocalContext.current
    val sourceBitmap = remember(imageUri) {
        try {
            val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            context.contentResolver.openInputStream(imageUri)?.use {
                BitmapFactory.decodeStream(it, null, boundsOpts)
            }
            var sampleSize = 1
            val maxDim = max(boundsOpts.outWidth, boundsOpts.outHeight)
            while (maxDim / sampleSize > 1600) {
                sampleSize *= 2
            }
            val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sampleSize }
            context.contentResolver.openInputStream(imageUri)?.use {
                BitmapFactory.decodeStream(it, null, decodeOpts)
            }
        } catch (_: Exception) {
            null
        }
    }

    if (sourceBitmap == null) {
        LaunchedEffect(imageUri) {
            onError("Gagal membuka gambar.")
            onDismiss()
        }
        return
    }

    var containerSize by remember { mutableStateOf(IntSize.Zero) }
    var scale by remember { mutableFloatStateOf(1f) }
    var offsetX by remember { mutableFloatStateOf(0f) }
    var offsetY by remember { mutableFloatStateOf(0f) }

    val targetAspect = if (isAvatar) 1f else 2.2f

    fun cropRectFor(size: IntSize): Rect {
        val w = size.width.toFloat()
        val h = size.height.toFloat()
        val maxCropW = w * 0.86f
        val maxCropH = h * 0.82f
        var cropW = maxCropW
        var cropH = cropW / targetAspect
        if (cropH > maxCropH) {
            cropH = maxCropH
            cropW = cropH * targetAspect
        }
        val left = (w - cropW) / 2f
        val top = (h - cropH) / 2f
        return Rect(left, top, left + cropW, top + cropH)
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(BgDark)
                .padding(16.dp)
        ) {
            // Header
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                TextButton(onClick = onDismiss) {
                    Text("Batal", color = TextSecondary, fontSize = 14.sp)
                }
                Text(
                    text = if (isAvatar) "Pangkas Foto Profil" else "Pangkas Latar Belakang",
                    color = Color.White,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold
                )
                Button(
                    onClick = {
                        if (containerSize.width <= 0 || containerSize.height <= 0) return@Button
                        val cropRect = cropRectFor(containerSize)
                        val cw = containerSize.width.toFloat()
                        val ch = containerSize.height.toFloat()
                        val bw = sourceBitmap.width.toFloat()
                        val bh = sourceBitmap.height.toFloat()

                        // Base fit scale (ContentScale.Fit)
                        val fitScale = min(cw / bw, ch / bh)
                        val dispW = bw * fitScale * scale
                        val dispH = bh * fitScale * scale

                        val imgLeft = (cw - dispW) / 2f + offsetX
                        val imgTop = (ch - dispH) / 2f + offsetY

                        val totalScale = fitScale * scale
                        val srcX = ((cropRect.left - imgLeft) / totalScale).roundToInt().coerceIn(0, sourceBitmap.width - 1)
                        val srcY = ((cropRect.top - imgTop) / totalScale).roundToInt().coerceIn(0, sourceBitmap.height - 1)
                        val srcW = (cropRect.width / totalScale).roundToInt().coerceIn(1, sourceBitmap.width - srcX)
                        val srcH = (cropRect.height / totalScale).roundToInt().coerceIn(1, sourceBitmap.height - srcY)

                        val savedPath = try {
                            val cropped = Bitmap.createBitmap(sourceBitmap, srcX, srcY, srcW, srcH)
                            val prefix = if (isAvatar) "profile_avatar" else "profile_banner"
                            val outFile = File(context.filesDir, "${prefix}_${System.currentTimeMillis()}.jpg")
                            FileOutputStream(outFile).use { fos ->
                                cropped.compress(Bitmap.CompressFormat.JPEG, 92, fos)
                            }
                            if (cropped !== sourceBitmap) cropped.recycle()
                            outFile.absolutePath
                        } catch (_: Exception) {
                            null
                        }

                        if (savedPath != null) {
                            onCropped(savedPath)
                        } else {
                            onError("Gagal memangkas gambar.")
                            onDismiss()
                        }
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = Color.White,
                        contentColor = Color.Black
                    ),
                    shape = RoundedCornerShape(50),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                    modifier = Modifier.height(34.dp)
                ) {
                    Text("Pasang", fontSize = 13.sp, fontWeight = FontWeight.Bold)
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            // Crop viewport
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .clipToBounds()
                    .background(Color.Black)
                    .onSizeChanged { containerSize = it }
                    .pointerInput(Unit) {
                        detectTransformGestures { _, pan, zoom, _ ->
                            scale = (scale * zoom).coerceIn(1f, 4f)
                            offsetX += pan.x
                            offsetY += pan.y
                        }
                    },
                contentAlignment = Alignment.Center
            ) {
                Image(
                    bitmap = sourceBitmap.asImageBitmap(),
                    contentDescription = null,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            scaleX = scale
                            scaleY = scale
                            translationX = offsetX
                            translationY = offsetY
                        }
                )

                // Dimmed overlay with clear cutout for crop area
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val cropRect = cropRectFor(IntSize(size.width.toInt(), size.height.toInt()))
                    val cutout = Path().apply {
                        if (isAvatar) {
                            addOval(cropRect)
                        } else {
                            addRoundRect(
                                androidx.compose.ui.geometry.RoundRect(
                                    rect = cropRect,
                                    cornerRadius = CornerRadius(12.dp.toPx(), 12.dp.toPx())
                                )
                            )
                        }
                    }
                    clipPath(cutout, clipOp = ClipOp.Difference) {
                        drawRect(color = Color(0xAA000000))
                    }
                    if (isAvatar) {
                        drawOval(
                            color = Color.White,
                            topLeft = Offset(cropRect.left, cropRect.top),
                            size = Size(cropRect.width, cropRect.height),
                            style = Stroke(width = 2.dp.toPx())
                        )
                    } else {
                        drawRoundRect(
                            color = Color.White,
                            topLeft = Offset(cropRect.left, cropRect.top),
                            size = Size(cropRect.width, cropRect.height),
                            cornerRadius = CornerRadius(12.dp.toPx(), 12.dp.toPx()),
                            style = Stroke(width = 2.dp.toPx())
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            // Zoom slider + hint (handy for both touch & emulator mouse)
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
                color = CardDark
            ) {
                Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text("Geser gambar & atur zoom", color = TextSecondary, fontSize = 12.sp)
                        Text("${String.format("%.1f", scale)}x", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    }
                    Slider(
                        value = scale,
                        onValueChange = { scale = it },
                        valueRange = 1f..4f,
                        colors = SliderDefaults.colors(
                            thumbColor = Color.White,
                            activeTrackColor = Color.White,
                            inactiveTrackColor = Color(0xFF3A3F4B)
                        )
                    )
                }
            }
        }
    }
}
