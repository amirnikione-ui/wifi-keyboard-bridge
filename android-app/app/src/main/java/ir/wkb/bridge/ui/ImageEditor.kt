package ir.wkb.bridge.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.net.Uri
import android.os.Build
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Undo
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.io.ByteArrayOutputStream
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/** One annotation drawn over the picture, in normalised (0..1) image coordinates. */
sealed interface Mark {
    data class Stroke(val points: List<Offset>, val color: Color, val width: Float) : Mark
    data class Shape(
        val kind: ShapeKind,
        val start: Offset,
        val end: Offset,
        val color: Color,
        val width: Float,
    ) : Mark
}

enum class ShapeKind { ARROW, RECT, CIRCLE }

private enum class EditorTool { PEN, ARROW, RECT, CIRCLE }

private val MARK_COLORS = listOf(
    Color(0xFFFF3B30),
    Color(0xFFFFCC00),
    Color(0xFF34C759),
    Color(0xFF0A84FF),
    Color(0xFFFFFFFF),
    Color(0xFF111111),
)

/** Brush width as a fraction of the picture width. */
private val BRUSH_WIDTHS = listOf(0.004f, 0.009f, 0.018f)

/**
 * Shows the picked picture and lets the user draw on it (pen, arrow, box, circle)
 * before sending the annotated copy to the laptop.
 */
@Composable
fun ImageEditorScreen(
    bitmap: Bitmap,
    onCancel: () -> Unit,
    onSend: (ByteArray) -> Unit,
) {
    val strings = LocalStrings.current
    var marks by remember { mutableStateOf(listOf<Mark>()) }
    var current by remember { mutableStateOf<Mark?>(null) }
    var tool by remember { mutableStateOf(EditorTool.PEN) }
    var colorIndex by remember { mutableIntStateOf(0) }
    var widthIndex by remember { mutableIntStateOf(1) }
    val color = MARK_COLORS[colorIndex]
    val brush = BRUSH_WIDTHS[widthIndex]
    val image = remember(bitmap) { bitmap.asImageBitmap() }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .systemBarsPadding(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 14.dp, end = 6.dp, top = 6.dp, bottom = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                strings.editorTitle,
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.weight(1f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            IconButton(onClick = { marks = marks.dropLast(1); current = null }) {
                Icon(Icons.Rounded.Undo, contentDescription = strings.editorUndo)
            }
            IconButton(onClick = { marks = emptyList(); current = null }) {
                Icon(Icons.Rounded.Delete, contentDescription = strings.editorClear)
            }
            IconButton(onClick = onCancel) {
                Icon(Icons.Rounded.Close, contentDescription = strings.close)
            }
        }

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .padding(horizontal = 8.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(MaterialTheme.colorScheme.surfaceContainer),
        ) {
            Canvas(
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(tool, color, brush) {
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false)
                            val rect = fitRect(size.width.toFloat(), size.height.toFloat(), bitmap.width, bitmap.height)
                            val start = toNormalised(down.position, rect)
                            var last = start
                            var points = mutableListOf(start)
                            current = if (tool == EditorTool.PEN) {
                                Mark.Stroke(points, color, brush)
                            } else {
                                Mark.Shape(tool.toShape(), start, start, color, brush)
                            }
                            down.consume()
                            while (true) {
                                val event = awaitPointerEvent()
                                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                if (!change.pressed) break
                                val point = toNormalised(change.position, rect)
                                val active = current
                                current = when (active) {
                                    is Mark.Stroke -> {
                                        points.add(point)
                                        Mark.Stroke(points.toList(), color, brush)
                                    }
                                    is Mark.Shape -> active.copy(end = point)
                                    null -> null
                                }
                                last = point
                                change.consume()
                            }
                            current?.let { marks = marks + it }
                            current = null
                        }
                    },
            ) {
                drawImage(
                    image = image,
                    dstOffset = IntOffset(
                        ((size.width - bitmap.width.toFloat()) / 2f + 0f).roundToInt(),
                        ((size.height - bitmap.height.toFloat()) / 2f).roundToInt(),
                    ),
                    dstSize = IntSize(bitmap.width, bitmap.height),
                    alpha = 1f,
                )
                val rect = fitRect(size.width, size.height, bitmap.width, bitmap.height)
                drawMarks(marks, rect, size)
                current?.let { drawMarks(listOf(it), rect, size) }
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            FilterChip(selected = tool == EditorTool.PEN, onClick = { tool = EditorTool.PEN }, label = { Text(strings.toolPen, fontSize = 12.sp) })
            FilterChip(selected = tool == EditorTool.ARROW, onClick = { tool = EditorTool.ARROW }, label = { Text(strings.toolArrow, fontSize = 12.sp) })
            FilterChip(selected = tool == EditorTool.RECT, onClick = { tool = EditorTool.RECT }, label = { Text(strings.toolRect, fontSize = 12.sp) })
            FilterChip(selected = tool == EditorTool.CIRCLE, onClick = { tool = EditorTool.CIRCLE }, label = { Text(strings.toolCircle, fontSize = 12.sp) })
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            MARK_COLORS.forEachIndexed { index, swatch ->
                Box(
                    modifier = Modifier
                        .padding(end = 10.dp)
                        .size(if (index == colorIndex) 30.dp else 24.dp)
                        .clip(CircleShape)
                        .background(swatch)
                        .border(
                            width = if (index == colorIndex) 3.dp else 1.dp,
                            color = if (index == colorIndex) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
                            shape = CircleShape,
                        )
                        .clickable { colorIndex = index },
                )
            }
            Spacer(Modifier.weight(1f))
            listOf("•", "●", "⬤").forEachIndexed { index, glyph ->
                Surface(
                    shape = CircleShape,
                    color = if (index == widthIndex) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceContainerHigh,
                    modifier = Modifier
                        .padding(start = 6.dp)
                        .clip(CircleShape)
                        .clickable { widthIndex = index },
                ) {
                    Text(
                        glyph,
                        fontSize = 14.sp,
                        color = if (index == widthIndex) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    )
                }
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp)
                .navigationBarsPadding(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Button(
                onClick = onCancel,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.weight(1f).height(50.dp),
            ) { Text(strings.cancel) }
            Button(
                onClick = {
                    val png = renderAnnotated(bitmap, marks)
                    onSend(png)
                },
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.weight(1f).height(50.dp),
            ) { Text(strings.editorSend) }
        }
    }
}

private fun EditorTool.toShape(): ShapeKind = when (this) {
    EditorTool.ARROW -> ShapeKind.ARROW
    EditorTool.RECT -> ShapeKind.RECT
    EditorTool.CIRCLE -> ShapeKind.CIRCLE
    EditorTool.PEN -> ShapeKind.ARROW
}

/** The rectangle the picture occupies inside the canvas (fit & centre). */
private data class FitRect(val left: Float, val top: Float, val width: Float, val height: Float)

private fun fitRect(canvasW: Float, canvasH: Float, imageW: Int, imageH: Int): FitRect {
    val scale = min(canvasW / imageW, canvasH / imageH)
    val w = imageW * scale
    val h = imageH * scale
    return FitRect((canvasW - w) / 2f, (canvasH - h) / 2f, w, h)
}

private fun toNormalised(point: Offset, rect: FitRect): Offset =
    Offset(
        ((point.x - rect.left) / rect.width).coerceIn(0f, 1f),
        ((point.y - rect.top) / rect.height).coerceIn(0f, 1f),
    )

private fun DrawScope.drawMarks(marks: List<Mark>, rect: FitRect, canvas: Size) {
    fun map(p: Offset) = Offset(rect.left + p.x * rect.width, rect.top + p.y * rect.height)
    for (mark in marks) {
        when (mark) {
            is Mark.Stroke -> {
                if (mark.points.isEmpty()) continue
                val path = androidx.compose.ui.graphics.Path()
                val first = map(mark.points.first())
                path.moveTo(first.x, first.y)
                for (p in mark.points.drop(1)) {
                    val q = map(p)
                    path.lineTo(q.x, q.y)
                }
                if (mark.points.size == 1) path.lineTo(first.x + 1f, first.y + 1f)
                drawPath(
                    path,
                    color = mark.color,
                    style = Stroke(width = mark.width * rect.width, cap = androidx.compose.ui.graphics.StrokeCap.Round, join = androidx.compose.ui.graphics.StrokeJoin.Round),
                )
            }
            is Mark.Shape -> {
                val a = map(mark.start)
                val b = map(mark.end)
                val strokeWidth = mark.width * rect.width
                when (mark.kind) {
                    ShapeKind.ARROW -> {
                        drawLine(mark.color, a, b, strokeWidth = strokeWidth, cap = androidx.compose.ui.graphics.StrokeCap.Round)
                        val angle = atan2(b.y - a.y, b.x - a.x)
                        val head = (hypot(b.x - a.x, b.y - a.y) * 0.25f).coerceIn(strokeWidth * 3f, strokeWidth * 8f)
                        val spread = 0.5f
                        drawLine(mark.color, b, Offset(b.x - head * cos(angle - spread), b.y - head * sin(angle - spread)), strokeWidth, androidx.compose.ui.graphics.StrokeCap.Round)
                        drawLine(mark.color, b, Offset(b.x - head * cos(angle + spread), b.y - head * sin(angle + spread)), strokeWidth, androidx.compose.ui.graphics.StrokeCap.Round)
                    }
                    ShapeKind.RECT -> drawRect(
                        color = mark.color,
                        topLeft = Offset(kotlin.math.min(a.x, b.x), kotlin.math.min(a.y, b.y)),
                        size = Size(kotlin.math.abs(b.x - a.x), kotlin.math.abs(b.y - a.y)),
                        style = Stroke(width = strokeWidth),
                    )
                    ShapeKind.CIRCLE -> drawOval(
                        color = mark.color,
                        topLeft = Offset(kotlin.math.min(a.x, b.x), kotlin.math.min(a.y, b.y)),
                        size = Size(kotlin.math.abs(b.x - a.x), kotlin.math.abs(b.y - a.y)),
                        style = Stroke(width = strokeWidth),
                    )
                }
            }
        }
    }
}

/** Bakes the annotations into a PNG the laptop can paste. */
private fun renderAnnotated(source: Bitmap, marks: List<Mark>): ByteArray {
    val out = Bitmap.createBitmap(source.width, source.height, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(out)
    canvas.drawBitmap(source, 0f, 0f, null)
    val w = source.width.toFloat()
    val h = source.height.toFloat()
    for (mark in marks) {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        when (mark) {
            is Mark.Stroke -> {
                paint.color = mark.color.toArgb()
                paint.strokeWidth = mark.width * w
                val path = Path()
                mark.points.forEachIndexed { index, p ->
                    if (index == 0) path.moveTo(p.x * w, p.y * h) else path.lineTo(p.x * w, p.y * h)
                }
                canvas.drawPath(path, paint)
            }
            is Mark.Shape -> {
                paint.color = mark.color.toArgb()
                paint.strokeWidth = mark.width * w
                val ax = mark.start.x * w
                val ay = mark.start.y * h
                val bx = mark.end.x * w
                val by = mark.end.y * h
                when (mark.kind) {
                    ShapeKind.ARROW -> {
                        canvas.drawLine(ax, ay, bx, by, paint)
                        val angle = atan2((by - ay).toDouble(), (bx - ax).toDouble())
                        val head = (hypot((bx - ax).toDouble(), (by - ay).toDouble()) * 0.25)
                            .coerceIn((mark.width * w * 3f).toDouble(), (mark.width * w * 8f).toDouble())
                            .toFloat()
                        for (delta in listOf(-0.5, 0.5)) {
                            canvas.drawLine(
                                bx, by,
                                (bx - head * cos(angle + delta)).toFloat(),
                                (by - head * sin(angle + delta)).toFloat(),
                                paint,
                            )
                        }
                    }
                    ShapeKind.RECT -> canvas.drawRect(
                        min(ax, bx), min(ay, by), kotlin.math.max(ax, bx), kotlin.math.max(ay, by), paint,
                    )
                    ShapeKind.CIRCLE -> canvas.drawOval(
                        RectF(min(ax, bx), min(ay, by), kotlin.math.max(ax, bx), kotlin.math.max(ay, by)), paint,
                    )
                }
            }
        }
    }
    val bytes = ByteArrayOutputStream()
    out.compress(Bitmap.CompressFormat.PNG, 100, bytes)
    out.recycle()
    return bytes.toByteArray()
}

private fun Color.toArgb(): Int = android.graphics.Color.argb(
    (alpha * 255).roundToInt(),
    (red * 255).roundToInt(),
    (green * 255).roundToInt(),
    (blue * 255).roundToInt(),
)

/** Decodes a picked picture, downsampled so a phone photo fits comfortably in memory. */
fun decodePickedImage(context: Context, uri: Uri, maxSide: Int = 2200): Bitmap? {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        try {
            val source = android.graphics.ImageDecoder.createSource(context.contentResolver, uri)
            return android.graphics.ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                val w = info.size.width
                val h = info.size.height
                val longest = maxOf(w, h)
                if (longest > maxSide) {
                    val scale = maxSide.toFloat() / longest
                    decoder.setTargetSize((w * scale).roundToInt(), (h * scale).roundToInt())
                }
                decoder.allocator = android.graphics.ImageDecoder.ALLOCATOR_SOFTWARE
            }
        } catch (_: Exception) {
            // fall through to BitmapFactory
        }
    }
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
    var sample = 1
    while (maxOf(bounds.outWidth, bounds.outHeight) / sample > maxSide) sample *= 2
    val options = BitmapFactory.Options().apply { inSampleSize = sample }
    return context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
}
