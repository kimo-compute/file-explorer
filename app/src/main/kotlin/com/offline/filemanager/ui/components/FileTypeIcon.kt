package com.offline.filemanager.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import uniffi.rust_core.FileCategory

/**
 * Lightweight monochrome file-type glyphs drawn directly on Canvas.
 * Avoids pulling in a large icon pack and keeps the APK small.
 */
@Composable
fun FileTypeIcon(
    category: FileCategory,
    modifier: Modifier = Modifier,
    tint: Color = LocalContentColor.current,
) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val strokeWidth = 1.6.dp.toPx()
        val stroke = Stroke(width = strokeWidth, cap = StrokeCap.Round, join = StrokeJoin.Round)

        if (category == FileCategory.FOLDER) {
            val folder = Path().apply {
                moveTo(0.12f * w, 0.30f * h)
                lineTo(0.12f * w, 0.78f * h)
                quadraticBezierTo(0.12f * w, 0.86f * h, 0.20f * w, 0.86f * h)
                lineTo(0.80f * w, 0.86f * h)
                quadraticBezierTo(0.88f * w, 0.86f * h, 0.88f * w, 0.78f * h)
                lineTo(0.88f * w, 0.38f * h)
                quadraticBezierTo(0.88f * w, 0.30f * h, 0.80f * w, 0.30f * h)
                lineTo(0.48f * w, 0.30f * h)
                lineTo(0.40f * w, 0.20f * h)
                lineTo(0.20f * w, 0.20f * h)
                quadraticBezierTo(0.12f * w, 0.20f * h, 0.12f * w, 0.30f * h)
                close()
            }
            drawPath(folder, color = tint.copy(alpha = 0.20f))
            drawPath(folder, color = tint, style = stroke)
            return@Canvas
        }

        val page = Path().apply {
            moveTo(0.24f * w, 0.10f * h)
            lineTo(0.58f * w, 0.10f * h)
            lineTo(0.78f * w, 0.30f * h)
            lineTo(0.78f * w, 0.90f * h)
            lineTo(0.24f * w, 0.90f * h)
            close()
        }
        drawPath(page, color = tint.copy(alpha = 0.08f))
        drawPath(page, color = tint, style = stroke)
        drawLine(
            color = tint,
            start = Offset(0.58f * w, 0.10f * h),
            end = Offset(0.58f * w, 0.30f * h),
            strokeWidth = strokeWidth,
            cap = StrokeCap.Round,
        )
        drawLine(
            color = tint,
            start = Offset(0.58f * w, 0.30f * h),
            end = Offset(0.78f * w, 0.30f * h),
            strokeWidth = strokeWidth,
            cap = StrokeCap.Round,
        )

        when (category) {
            FileCategory.IMAGE -> {
                drawCircle(tint, radius = 0.045f * w, center = Offset(0.40f * w, 0.50f * h))
                val mountains = Path().apply {
                    moveTo(0.31f * w, 0.78f * h)
                    lineTo(0.44f * w, 0.62f * h)
                    lineTo(0.52f * w, 0.70f * h)
                    lineTo(0.61f * w, 0.57f * h)
                    lineTo(0.72f * w, 0.78f * h)
                }
                drawPath(mountains, color = tint, style = stroke)
            }

            FileCategory.AUDIO -> {
                drawCircle(tint, radius = 0.050f * w, center = Offset(0.38f * w, 0.74f * h))
                drawLine(tint, Offset(0.43f * w, 0.72f * h), Offset(0.43f * w, 0.44f * h), strokeWidth, StrokeCap.Round)
                drawLine(tint, Offset(0.43f * w, 0.44f * h), Offset(0.64f * w, 0.40f * h), strokeWidth, StrokeCap.Round)
                drawLine(tint, Offset(0.64f * w, 0.40f * h), Offset(0.64f * w, 0.68f * h), strokeWidth, StrokeCap.Round)
                drawCircle(tint, radius = 0.050f * w, center = Offset(0.59f * w, 0.70f * h))
            }

            FileCategory.VIDEO -> {
                val play = Path().apply {
                    moveTo(0.41f * w, 0.45f * h)
                    lineTo(0.68f * w, 0.58f * h)
                    lineTo(0.41f * w, 0.71f * h)
                    close()
                }
                drawPath(play, color = tint)
            }

            FileCategory.ARCHIVE -> {
                drawLine(tint, Offset(0.34f * w, 0.50f * h), Offset(0.68f * w, 0.50f * h), strokeWidth, StrokeCap.Round)
                drawLine(tint, Offset(0.34f * w, 0.62f * h), Offset(0.68f * w, 0.62f * h), strokeWidth, StrokeCap.Round)
                drawLine(tint, Offset(0.34f * w, 0.74f * h), Offset(0.68f * w, 0.74f * h), strokeWidth, StrokeCap.Round)
                drawLine(tint, Offset(0.51f * w, 0.42f * h), Offset(0.51f * w, 0.58f * h), strokeWidth, StrokeCap.Round)
                drawLine(tint, Offset(0.51f * w, 0.66f * h), Offset(0.51f * w, 0.80f * h), strokeWidth, StrokeCap.Round)
            }

            FileCategory.SOURCE -> {
                val left = Path().apply {
                    moveTo(0.44f * w, 0.47f * h)
                    lineTo(0.34f * w, 0.58f * h)
                    lineTo(0.44f * w, 0.69f * h)
                }
                val right = Path().apply {
                    moveTo(0.58f * w, 0.47f * h)
                    lineTo(0.68f * w, 0.58f * h)
                    lineTo(0.58f * w, 0.69f * h)
                }
                drawPath(left, color = tint, style = stroke)
                drawPath(right, color = tint, style = stroke)
                drawLine(tint, Offset(0.54f * w, 0.45f * h), Offset(0.48f * w, 0.72f * h), strokeWidth, StrokeCap.Round)
            }

            FileCategory.TEXT -> {
                drawLine(tint, Offset(0.34f * w, 0.48f * h), Offset(0.68f * w, 0.48f * h), strokeWidth, StrokeCap.Round)
                drawLine(tint, Offset(0.34f * w, 0.59f * h), Offset(0.68f * w, 0.59f * h), strokeWidth, StrokeCap.Round)
                drawLine(tint, Offset(0.34f * w, 0.70f * h), Offset(0.58f * w, 0.70f * h), strokeWidth, StrokeCap.Round)
            }

            FileCategory.DOCUMENT -> {
                drawLine(tint, Offset(0.34f * w, 0.45f * h), Offset(0.68f * w, 0.45f * h), strokeWidth, StrokeCap.Round)
                drawLine(tint, Offset(0.34f * w, 0.55f * h), Offset(0.68f * w, 0.55f * h), strokeWidth, StrokeCap.Round)
                drawLine(tint, Offset(0.34f * w, 0.65f * h), Offset(0.68f * w, 0.65f * h), strokeWidth, StrokeCap.Round)
                drawLine(tint, Offset(0.34f * w, 0.75f * h), Offset(0.54f * w, 0.75f * h), strokeWidth, StrokeCap.Round)
            }

            FileCategory.ANDROID_PACKAGE -> {
                drawRoundRect(
                    color = tint,
                    topLeft = Offset(0.34f * w, 0.44f * h),
                    size = Size(0.34f * w, 0.34f * h),
                    cornerRadius = CornerRadius(0.05f * w, 0.05f * w),
                    style = stroke,
                )
                drawCircle(tint, radius = 0.025f * w, center = Offset(0.44f * w, 0.57f * h))
                drawCircle(tint, radius = 0.025f * w, center = Offset(0.58f * w, 0.57f * h))
                drawLine(tint, Offset(0.46f * w, 0.67f * h), Offset(0.56f * w, 0.67f * h), strokeWidth, StrokeCap.Round)
            }

            FileCategory.UNKNOWN -> {
                drawLine(tint, Offset(0.36f * w, 0.54f * h), Offset(0.66f * w, 0.54f * h), strokeWidth, StrokeCap.Round)
                drawLine(tint, Offset(0.36f * w, 0.66f * h), Offset(0.58f * w, 0.66f * h), strokeWidth, StrokeCap.Round)
            }

            FileCategory.FOLDER -> Unit
        }
    }
}
