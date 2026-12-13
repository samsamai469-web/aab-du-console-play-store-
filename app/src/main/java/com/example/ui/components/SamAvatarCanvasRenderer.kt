package com.example.ui.components

import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import kotlin.math.max
import kotlin.math.min

private data class LeafSpec(val cx: Float, val cy: Float, val rx: Float, val ry: Float, val angleDeg: Float, val isLight: Boolean)

private val BG_LEAVES = listOf(
    LeafSpec(40f, 110f, 46f, 22f, -30f, false),
    LeafSpec(70f, 190f, 50f, 22f, 20f, false),
    LeafSpec(30f, 270f, 46f, 21f, -15f, false),
    LeafSpec(80f, 350f, 48f, 21f, 25f, false),
    LeafSpec(90f, 70f, 40f, 18f, 30f, true),
    LeafSpec(20f, 190f, 38f, 17f, -40f, true),
    LeafSpec(60f, 300f, 40f, 18f, -25f, true)
)

private val SHIRT_STRIPES = listOf(
    62f to 10f, 84f to 5f, 100f to 8f, 124f to 4f, 140f to 9f, 168f to 5f,
    236f to 5f, 252f to 9f, 276f to 4f, 292f to 8f, 312f to 5f, 330f to 10f
)

private val LOWER_STRIPES = listOf(188f to 3f, 206f to 3f)

internal class SamAvatarCanvasResources {
    val wallBrush = Brush.verticalGradient(listOf(Color(0xFFF3E4BE), Color(0xFFE3CB9A)), 0f, 500f)
    val doorBrush = Brush.horizontalGradient(listOf(Color(0xFF3D4045), Color(0xFF5A5E65)), 352f, 400f)
    val leafABrush = Brush.verticalGradient(listOf(Color(0xFF64B04A), Color(0xFF3A7A2C)), 0f, 400f)
    val leafBBrush = Brush.verticalGradient(listOf(Color(0xFF86D25C), Color(0xFF58A63D)), 0f, 400f)
    val neckBrush = Brush.verticalGradient(
        0f to Color(0xFF281409), 0.32f to Color(0xFF5E3921), 1f to Color(0xFF6B4225),
        startY = 236f, endY = 327f
    )
    val armBrush = Brush.horizontalGradient(
        0f to Color(0xFF5B361F), 0.5f to Color(0xFF7C4D2D), 1f to Color(0xFF54311B),
        startX = 74f, endX = 326f
    )
    val skinHandColor = Color(0xFF7C4D2D)
    val skinHandShadowColor = Color(0xFF4D2B17)
    val skinHandHighlightColor = Color(0xFF9A643F)
    val handPalmBrush = Brush.radialGradient(
        0f to Color(0xFF96613D),
        0.55f to Color(0xFF7A4B2C),
        1f to Color(0xFF522F1A),
        center = Offset(0f, -12f),
        radius = 22f
    )
    val shirtShadeBrush = Brush.horizontalGradient(
        0f to Color(0x75000000), 0.28f to Color.Transparent, 0.72f to Color.Transparent, 1f to Color(0x75000000),
        startX = 40f, endX = 360f
    )
    val earLeftBrush = Brush.horizontalGradient(listOf(Color(0xFF7A4C2D), Color(0xFF4E2C18)), 121f, 142f)
    val earRightBrush = Brush.horizontalGradient(listOf(Color(0xFF7A4C2D), Color(0xFF4E2C18)), 258f, 279f)
    val faceBrush = Brush.radialGradient(
        0f to Color(0xFFA56F49), 0.42f to Color(0xFF855332), 0.78f to Color(0xFF663C22), 1f to Color(0xFF4B2915),
        center = Offset(192f, 160f), radius = 140f
    )
    val beardBrush = Brush.radialGradient(
        0.4f to Color(0x001E0E06), 0.85f to Color(0x291A0C05), 1f to Color(0x47140803),
        center = Offset(200f, 251f), radius = 94f
    )
    val hairBrush = Brush.radialGradient(
        0f to Color(0xFF2C2723), 0.55f to Color(0xFF171411), 1f to Color(0xFF080706),
        center = Offset(192f, 112f), radius = 108f
    )
    val scleraLBrush = Brush.radialGradient(
        0f to Color(0xFFF6EFE8), 0.72f to Color(0xFFEAE0D4), 1f to Color(0xFFCBB8A6),
        center = Offset(172f, 175f), radius = 21f
    )
    val scleraRBrush = Brush.radialGradient(
        0f to Color(0xFFF6EFE8), 0.72f to Color(0xFFEAE0D4), 1f to Color(0xFFCBB8A6),
        center = Offset(228f, 175f), radius = 21f
    )
    val lidLBrush = Brush.verticalGradient(
        0f to Color(0xFF6F4326), 0.75f to Color(0xFF5A341C), 1f to Color(0xFF3C2010),
        startY = 160f, endY = 191f
    )
    val lidRBrush = Brush.verticalGradient(
        0f to Color(0xFF6F4326), 0.75f to Color(0xFF5A341C), 1f to Color(0xFF3C2010),
        startY = 160f, endY = 191f
    )
    val oralCavBrush = Brush.verticalGradient(
        0f to Color(0xFF160404), 0.55f to Color(0xFF2C0B0A), 1f to Color(0xFF1A0505),
        startY = 236f, endY = 270f
    )
    val teethBrush = Brush.verticalGradient(
        0f to Color(0xFFC9BFB4), 0.28f to Color(0xFFF3EEE6), 1f to Color(0xFFE7E0D6),
        startY = 240f, endY = 256f
    )
    val tongueBrush = Brush.verticalGradient(
        0f to Color(0xFF944248), 0.45f to Color(0xFFBC6268), 1f to Color(0xFF9A484E),
        startY = 246f, endY = 264f
    )
    val upperLipBrush = Brush.verticalGradient(
        0f to Color(0xFF532A22), 0.7f to Color(0xFF65352C), 1f to Color(0xFF48211B),
        startY = 236f, endY = 249f
    )
    val lowerLipBrush = Brush.verticalGradient(
        0f to Color(0xFF81473D), 0.45f to Color(0xFF99594E), 1f to Color(0xFF6B372E),
        startY = 246f, endY = 276f
    )
    val vignetteBrush = Brush.radialGradient(
        0.58f to Color.Transparent, 1f to Color(0x38000000),
        center = Offset(200f, 225f), radius = 375f
    )

    val shirtClipPath = Path().apply {
        moveTo(58f, 374f); lineTo(106f, 328f)
        quadraticTo(138f, 308f, 168f, 300f)
        quadraticTo(200f, 316f, 232f, 300f)
        quadraticTo(262f, 308f, 294f, 328f)
        lineTo(342f, 374f); lineTo(322f, 420f); lineTo(302f, 404f)
        lineTo(306f, 500f); lineTo(94f, 500f); lineTo(98f, 404f); lineTo(78f, 420f); close()
    }
    val faceClipPath = Path().apply {
        moveTo(132f, 176f)
        cubicTo(132f, 123f, 158f, 99f, 200f, 99f)
        cubicTo(242f, 99f, 268f, 123f, 268f, 176f)
        cubicTo(268f, 225f, 245f, 268f, 200f, 278f)
        cubicTo(155f, 268f, 132f, 225f, 132f, 176f)
        close()
    }
    val hairClipPath = Path().apply {
        moveTo(128f, 176f)
        quadraticTo(118f, 89f, 200f, 87f)
        quadraticTo(282f, 89f, 272f, 176f)
        quadraticTo(266f, 138f, 238f, 126f)
        quadraticTo(200f, 119f, 162f, 126f)
        quadraticTo(134f, 138f, 128f, 176f)
        close()
    }
    val eyeLeftClipPath = Path().apply {
        moveTo(155f, 177f); quadraticTo(172f, 164f, 189f, 177f); quadraticTo(172f, 188f, 155f, 177f); close()
    }
    val eyeRightClipPath = Path().apply {
        moveTo(211f, 177f); quadraticTo(228f, 164f, 245f, 177f); quadraticTo(228f, 188f, 211f, 177f); close()
    }
    val neckPath = Path().apply {
        moveTo(170f, 236f); quadraticTo(177f, 270f, 165f, 293f); quadraticTo(138f, 305f, 106f, 327f)
        lineTo(294f, 327f); quadraticTo(262f, 305f, 235f, 293f); quadraticTo(223f, 270f, 230f, 236f); close()
    }
    val neckVPath = Path().apply {
        moveTo(192f, 309f); lineTo(200f, 342f); lineTo(208f, 309f); close()
    }
    val collarPath = Path().apply { moveTo(168f, 300f); quadraticTo(200f, 316f, 232f, 300f) }
    val collarStitchPath = Path().apply { moveTo(170f, 305f); quadraticTo(200f, 321f, 230f, 305f) }
    val shirtEmbroideryPath = Path().apply {
        moveTo(200f, 342f); lineTo(200f, 372f)
        moveTo(200f, 372f); lineTo(222f, 394f); lineTo(200f, 416f); lineTo(178f, 394f); close()
        moveTo(200f, 380f); lineTo(214f, 394f); lineTo(200f, 408f); lineTo(186f, 394f); close()
        moveTo(262f, 400f); lineTo(302f, 400f)
    }
    val browLeftPath = Path().apply {
        moveTo(153f, 157f); quadraticTo(171f, 146f, 189f, 152f); lineTo(188f, 156.2f)
        quadraticTo(171f, 151.5f, 156f, 160.5f); close()
    }
    val browRightPath = Path().apply {
        moveTo(211f, 152f); quadraticTo(229f, 146f, 247f, 157f); lineTo(244f, 160.5f)
        quadraticTo(229f, 151.5f, 212f, 156.2f); close()
    }

    // Mutable reusable paths for animated mouth/eyelids (called purely on single UI DrawScope thread)
    val upperLipPath = Path()
    val lowerLipPath = Path()
    val lipShinePath = Path()
    val mouthCavPath = Path()
    val seamPath = Path()
    val furrowPath = Path()
    val lidLeftPath = Path()
    val lidRightPath = Path()
    val lashLeftPath = Path()
    val lashRightPath = Path()
}

private fun DrawScope.drawSoftEllipse(cx: Float, cy: Float, rx: Float, ry: Float, color: Color, alpha: Float) {
    scale(scaleX = 1f, scaleY = ry / rx, pivot = Offset(cx, cy)) {
        drawCircle(
            brush = Brush.radialGradient(
                0f to color.copy(alpha = alpha),
                1f to Color.Transparent,
                center = Offset(cx, cy),
                radius = rx
            ),
            radius = rx,
            center = Offset(cx, cy)
        )
    }
}

private fun DrawScope.drawIrisEye(cx: Float, cy: Float) {
    drawCircle(
        brush = Brush.radialGradient(
            0f to Color(0xFF040201),
            0.32f to Color(0xFF040201),
            0.37f to Color(0xFF6C4121),
            0.68f to Color(0xFF3A1C0B),
            0.9f to Color(0xFF1B0B04),
            1f to Color(0xFF0B0401),
            center = Offset(cx, cy),
            radius = 7.5f
        ),
        radius = 7.5f,
        center = Offset(cx, cy)
    )
}

internal fun DrawScope.drawSamAvatarFrame(
    res: SamAvatarCanvasResources,
    pose: AvatarArticulationPose
) {
    clipRect(0f, 0f, size.width, size.height) {
        val scaleFactor = max(size.width / 400f, size.height / 500f)
        val tx = (size.width - 400f * scaleFactor) * 0.5f
        val ty = (size.height - 500f * scaleFactor) * 0.5f

        translate(left = tx, top = ty) {
            scale(scaleX = scaleFactor, scaleY = scaleFactor, pivot = Offset.Zero) {
                clipRect(0f, 0f, 400f, 500f) {
                    // 1. Arrière-plan exact
                    drawRect(brush = res.wallBrush, topLeft = Offset.Zero, size = Size(400f, 500f))
                    drawRect(color = Color(0xFF3B3D40), topLeft = Offset(0f, 440f), size = Size(400f, 60f))
                    drawRect(color = Color(0xFF2A2C2E), topLeft = Offset(0f, 440f), size = Size(400f, 3f))
                    drawRect(brush = res.doorBrush, topLeft = Offset(352f, 0f), size = Size(48f, 500f))
                    drawRect(color = Color(0xFF2A2C2E), topLeft = Offset(352f, 0f), size = Size(3f, 500f))
                    drawRoundRect(
                        color = Color(0xFFC9A24A),
                        topLeft = Offset(384f, 150f),
                        size = Size(6f, 40f),
                        cornerRadius = CornerRadius(3f, 3f)
                    )
                    for (leaf in BG_LEAVES) {
                        rotate(degrees = leaf.angleDeg, pivot = Offset(leaf.cx, leaf.cy)) {
                            drawOval(
                                brush = if (leaf.isLight) res.leafBBrush else res.leafABrush,
                                topLeft = Offset(leaf.cx - leaf.rx, leaf.cy - leaf.ry),
                                size = Size(leaf.rx * 2f, leaf.ry * 2f),
                                alpha = 0.92f
                            )
                            drawLine(
                                color = Color(0xFF1F4D14),
                                start = Offset(leaf.cx - leaf.rx + 4f, leaf.cy),
                                end = Offset(leaf.cx + leaf.rx - 4f, leaf.cy),
                                strokeWidth = 1.6f,
                                alpha = 0.30f
                            )
                        }
                    }

                    // 2. Buste, cou, hauts des bras et chemise (y = 236..500)
                    translate(left = pose.bodyX, top = pose.bodyY) {
                        rotate(degrees = pose.bodyTiltDeg, pivot = Offset(200f, 440f)) {
                            drawPath(path = res.neckPath, brush = res.neckBrush)
                            drawLine(Color(0x3D1E0E06), Offset(167f, 248f), Offset(195f, 304f), strokeWidth = 3.5f, cap = StrokeCap.Round)
                            drawLine(Color(0x3D1E0E06), Offset(233f, 248f), Offset(205f, 304f), strokeWidth = 3.5f, cap = StrokeCap.Round)
                            drawLine(Color(0x3DD9A06A), Offset(178f, 303f), Offset(138f, 316f), strokeWidth = 2.2f, cap = StrokeCap.Round)
                            drawLine(Color(0x3DD9A06A), Offset(222f, 303f), Offset(262f, 316f), strokeWidth = 2.2f, cap = StrokeCap.Round)

                            // Hauts des bras sortant naturellement des manches
                            drawUpperArm(
                                res = res,
                                shoulder = Offset(pose.leftShoulderX - pose.bodyX, pose.leftShoulderY - pose.bodyY),
                                elbow = Offset(pose.leftElbowX - pose.bodyX, pose.leftElbowY - pose.bodyY)
                            )
                            drawUpperArm(
                                res = res,
                                shoulder = Offset(pose.rightShoulderX - pose.bodyX, pose.rightShoulderY - pose.bodyY),
                                elbow = Offset(pose.rightElbowX - pose.bodyX, pose.rightElbowY - pose.bodyY)
                            )

                            clipPath(res.shirtClipPath) {
                                drawRect(Color(0xFF14110F), Offset(40f, 294f), Size(320f, 206f))
                                for ((sx, sw) in SHIRT_STRIPES) {
                                    drawRect(Color(0xFFF4F1EC), Offset(sx, 294f), Size(sw, 206f))
                                }
                                for ((sx, sw) in LOWER_STRIPES) {
                                    drawRect(Color(0xFFF4F1EC), Offset(sx, 420f), Size(sw, 80f))
                                }
                                drawRect(res.shirtShadeBrush, Offset(40f, 294f), Size(320f, 206f))
                                drawSoftEllipse(200f, 306f, 52f, 12f, Color(0xFF190B04), 0.46f)
                            }
                            drawPath(res.neckVPath, color = Color(0xFF4E2E18))
                            drawPath(res.collarPath, color = Color(0xFF14110F), style = Stroke(9f, cap = StrokeCap.Round))
                            drawPath(res.collarPath, color = Color(0xFFF4F1EC), style = Stroke(2.1f))
                            drawPath(res.collarStitchPath, color = Color(0xFFF4F1EC), style = Stroke(1.5f))
                            drawPath(res.shirtEmbroideryPath, color = Color(0xFFF4F1EC), style = Stroke(1.9f, join = StrokeJoin.Miter))
                        }
                    }

                    // 2b. Avant-bras et mains articulés (devant le buste, toujours derrière le visage)
                    drawForearmAndHand(
                        res = res,
                        elbow = Offset(pose.leftElbowX, pose.leftElbowY),
                        wrist = Offset(pose.leftHandX, pose.leftHandY),
                        handRotDeg = pose.leftHandRotDeg,
                        handOpen = pose.leftHandOpen,
                        mirrorX = false
                    )
                    drawForearmAndHand(
                        res = res,
                        elbow = Offset(pose.rightElbowX, pose.rightElbowY),
                        wrist = Offset(pose.rightHandX, pose.rightHandY),
                        handRotDeg = pose.rightHandRotDeg,
                        handOpen = pose.rightHandOpen,
                        mirrorX = true
                    )

                    // 3. Tête complète
                    translate(left = pose.headLeanX, top = pose.headNodY) {
                        rotate(degrees = pose.headSwayDeg, pivot = Offset(200f, 280f)) {
                            drawSoftEllipse(200f, 281f, 44f, 10f, Color(0xFF190B04), 0.46f)

                            // Oreilles
                            drawOval(res.earLeftBrush, Offset(121f, 171.5f), Size(21f, 41f))
                            drawArc(Color(0x9E2A1509), 115f, 130f, false, Offset(124f, 178f), Size(10f, 28f), style = Stroke(2f))
                            drawOval(res.earRightBrush, Offset(258f, 171.5f), Size(21f, 41f))
                            drawArc(Color(0x9E2A1509), -65f, 130f, false, Offset(266f, 178f), Size(10f, 28f), style = Stroke(2f))

                            // Base crâne + visage
                            drawOval(Color(0xFF0D0B0A), Offset(129.5f, 83.5f), Size(141f, 129f))
                            drawPath(res.faceClipPath, brush = res.faceBrush)
                            drawPath(res.faceClipPath, brush = res.beardBrush)

                            clipPath(res.faceClipPath) {
                                drawSoftEllipse(139f, 220f, 18f, 46f, Color(0xFF1B0C05), 0.34f)
                                drawSoftEllipse(261f, 220f, 18f, 46f, Color(0xFF1B0C05), 0.34f)
                                drawSoftEllipse(138f, 148f, 13f, 30f, Color(0xFF1B0C05), 0.34f)
                                drawSoftEllipse(262f, 148f, 13f, 30f, Color(0xFF1B0C05), 0.34f)
                                drawSoftEllipse(198f, 130f, 38f, 15f, Color(0xFFE5AF79), 0.22f)
                                drawSoftEllipse(161f, 204f, 20f, 13f, Color(0xFFD99A64), 0.22f)
                                drawSoftEllipse(239f, 204f, 20f, 13f, Color(0xFFD99A64), 0.22f)
                                drawSoftEllipse(172f, 177f, 22f, 14f, Color(0xFF1D0E06), 0.28f)
                                drawSoftEllipse(228f, 177f, 22f, 14f, Color(0xFF1D0E06), 0.28f)
                            }

                            // Cheveux propres et sculptés
                            drawPath(res.hairClipPath, brush = res.hairBrush)
                            clipPath(res.hairClipPath) {
                                drawSoftEllipse(195f, 99f, 52f, 14f, Color.White, 0.11f)
                                val curlStroke = Stroke(1.6f, cap = StrokeCap.Round)
                                val curlPath = Path().apply {
                                    moveTo(150f, 112f); quadraticTo(164f, 103f, 180f, 110f); quadraticTo(196f, 101f, 214f, 109f); quadraticTo(232f, 102f, 248f, 113f)
                                    moveTo(140f, 124f); quadraticTo(158f, 114f, 176f, 121f); quadraticTo(198f, 112f, 220f, 120f); quadraticTo(242f, 114f, 258f, 125f)
                                    moveTo(164f, 98f); quadraticTo(182f, 91f, 200f, 97f); quadraticTo(218f, 91f, 236f, 99f)
                                }
                                drawPath(curlPath, color = Color(0x522E2924), style = curlStroke)
                            }

                            // Sourcils
                            translate(left = 0f, top = pose.browLiftY) {
                                drawPath(res.browLeftPath, color = Color(0xFF0D0A08))
                                drawPath(res.browRightPath, color = Color(0xFF0D0A08))
                            }

                            // Yeux + clignement naturel
                            val closedAmt = 1f - pose.eyeLidOpen
                            val lidBotY = 162f + closedAmt * 25.5f
                            val lidCurveY = 165f + closedAmt * 25.5f
                            val lashDrop = closedAmt * 18.5f

                            drawPath(res.eyeLeftClipPath, brush = res.scleraLBrush)
                            clipPath(res.eyeLeftClipPath) {
                                drawOval(Color(0x8CB47166), Offset(183.8f, 175f), Size(6.4f, 4.4f))
                                drawIrisEye(172f + pose.gazeX, 176f + pose.gazeY)
                                drawCircle(Color(0xF2FFFFFF), 2.1f, Offset(174.4f + pose.gazeX, 173.4f + pose.gazeY))
                                drawCircle(Color(0x73FFFFFF), 0.9f, Offset(169.8f + pose.gazeX, 178.4f + pose.gazeY))
                                res.lidLeftPath.apply {
                                    reset(); moveTo(153f, 160f); lineTo(191f, 160f); lineTo(191f, lidBotY)
                                    quadraticTo(172f, lidCurveY, 153f, lidBotY); close()
                                }
                                drawPath(res.lidLeftPath, brush = res.lidLBrush)
                            }

                            drawPath(res.eyeRightClipPath, brush = res.scleraRBrush)
                            clipPath(res.eyeRightClipPath) {
                                drawOval(Color(0x8CB47166), Offset(209.8f, 175f), Size(6.4f, 4.4f))
                                drawIrisEye(228f + pose.gazeX, 176f + pose.gazeY)
                                drawCircle(Color(0xF2FFFFFF), 2.1f, Offset(230.4f + pose.gazeX, 173.4f + pose.gazeY))
                                drawCircle(Color(0x73FFFFFF), 0.9f, Offset(225.8f + pose.gazeX, 178.4f + pose.gazeY))
                                res.lidRightPath.apply {
                                    reset(); moveTo(209f, 160f); lineTo(247f, 160f); lineTo(247f, lidBotY)
                                    quadraticTo(228f, lidCurveY, 209f, lidBotY); close()
                                }
                                drawPath(res.lidRightPath, brush = res.lidRBrush)
                            }

                            res.lashLeftPath.apply {
                                reset(); moveTo(154f, 177f); quadraticTo(172f, 163f + lashDrop, 190f, 177f)
                            }
                            res.lashRightPath.apply {
                                reset(); moveTo(210f, 177f); quadraticTo(228f, 163f + lashDrop, 246f, 177f)
                            }
                            drawPath(res.lashLeftPath, color = Color(0xFF0B0705), style = Stroke(2.6f, cap = StrokeCap.Round))
                            drawPath(res.lashRightPath, color = Color(0xFF0B0705), style = Stroke(2.6f, cap = StrokeCap.Round))

                            // Nez & menton
                            drawSoftEllipse(189.5f, 189f, 5f, 23f, Color(0xFF1E0E06), 0.28f)
                            drawSoftEllipse(210.5f, 189f, 5f, 23f, Color(0xFF1E0E06), 0.21f)
                            drawLine(Color(0x38E5AD7C), Offset(199.5f, 178f), Offset(199.2f, 204f), strokeWidth = 2.6f, cap = StrokeCap.Round)
                            drawSoftEllipse(200f, 204.5f, 7.5f, 5.5f, Color(0xFFE8B282), 0.38f)
                            drawSoftEllipse(186f, 211f, 6.5f, 6.5f, Color(0xFF1E0E06), 0.28f)
                            drawSoftEllipse(214f, 211f, 6.5f, 6.5f, Color(0xFF1E0E06), 0.28f)
                            drawSoftEllipse(200f, 218f, 14f, 4f, Color(0xFF1E0E06), 0.28f)
                            drawSoftEllipse(200f, 263f + pose.open * 3.4f, 16f, 5f, Color(0xFF1E0E06), 0.28f)
                            drawSoftEllipse(200f, 269f + pose.open * 3.4f, 11f, 5f, Color(0xFFD99A64), 0.22f)
                            drawOval(Color(0xE61D0B05), Offset(190.1f, 212.7f), Size(6.8f, 3.8f))
                            drawOval(Color(0xE61D0B05), Offset(203.1f, 212.7f), Size(6.8f, 3.8f))

                            // Bouche 5 articulateurs
                            drawMouthArticulation(res, pose)
                        }
                    }

                    // 4. Vignettage subtil
                    drawRect(brush = res.vignetteBrush, topLeft = Offset.Zero, size = Size(400f, 500f))
                }
            }
        }
    }
}

private fun DrawScope.drawMouthArticulation(res: SamAvatarCanvasResources, pose: AvatarArticulationPose) {
    val o = pose.open
    val wScale = pose.width
    val pk = pose.pucker
    val lp = pose.lipPress
    val bt = pose.bite
    val tg = pose.tongueLift
    val sm = pose.smile

    val w = (19.2f * wScale - pk * 4.8f + o * 3.2f + sm * 2.3f) * (1f - lp * 0.04f)
    val cx = 200f
    val cy = 246.2f - sm * 1.3f + bt * 0.6f
    val effOpen = max(0f, o * (1f - lp * 0.95f) * (1f - bt * 0.58f))
    val topLift = effOpen * 2.4f
    val botDrop = effOpen * 21.0f + sm * 1.4f
    val innerTop = cy - 0.6f - topLift + bt * 1.8f
    val innerBot = cy + 0.6f + botDrop

    val cupY = cy - 6.4f - topLift * 0.75f - pk * 1.4f
    val cupDip = cy - 4.6f - topLift * 0.75f - pk * 1.1f
    val lowOuterY = cy + 8.0f + botDrop + pk * 2.1f + sm * 2.0f - bt * 1.8f
    val xL = cx - w
    val xR = cx + w

    res.upperLipPath.apply {
        reset()
        moveTo(xL - 1.5f, cy)
        quadraticTo(cx - w * 0.55f, cupY - 0.8f, cx - 4.2f, cupY)
        quadraticTo(cx, cupDip, cx + 4.2f, cupY)
        quadraticTo(cx + w * 0.55f, cupY - 0.8f, xR + 1.5f, cy)
        quadraticTo(cx, innerTop + 0.4f, xL - 1.5f, cy)
        close()
    }
    res.lowerLipPath.apply {
        reset()
        moveTo(xL - 1.5f, cy)
        quadraticTo(cx, innerBot - 0.4f, xR + 1.5f, cy)
        quadraticTo(cx + w * 0.58f, lowOuterY - 1.0f, cx, lowOuterY)
        quadraticTo(cx - w * 0.58f, lowOuterY - 1.0f, xL - 1.5f, cy)
        close()
    }
    res.mouthCavPath.apply {
        reset()
        moveTo(xL, cy)
        quadraticTo(cx, innerTop, xR, cy)
        quadraticTo(cx, innerBot, xL, cy)
        close()
    }

    drawPath(res.upperLipPath, brush = res.upperLipBrush)
    drawPath(res.lowerLipPath, brush = res.lowerLipBrush)

    val shineY = (innerBot + lowOuterY) * 0.49f
    val shineW = max(4f, w * 0.42f)
    res.lipShinePath.apply {
        reset()
        moveTo(cx - shineW, shineY)
        quadraticTo(cx, shineY + 2.0f, cx + shineW, shineY)
        quadraticTo(cx, shineY + 0.6f, cx - shineW, shineY)
        close()
    }
    drawPath(res.lipShinePath, color = Color(0x52D89D8E))
    drawPath(res.mouthCavPath, brush = res.oralCavBrush)

    clipPath(res.mouthCavPath) {
        val tgShow = if (effOpen > 0.28f) min(5.8f, effOpen * 5.4f + tg * 1.8f) else 0f
        if (tgShow > 0.1f) {
            val tgCy = innerBot - 1.6f - tg * 3.8f
            val tgRx = max(6f, w * 0.54f)
            drawOval(res.tongueBrush, Offset(cx - tgRx, tgCy - tgShow), Size(tgRx * 2f, tgShow * 2f))
            if (tgShow > 1.8f) {
                res.furrowPath.apply {
                    reset()
                    moveTo(cx, tgCy - tgShow * 0.4f)
                    lineTo(cx, tgCy + tgShow * 0.6f)
                }
                drawPath(res.furrowPath, Color(0x737B3238), style = Stroke(1.2f, cap = StrokeCap.Round))
            }
        }
        val showTopTeeth = effOpen > 0.13f || bt > 0.35f
        val th = if (showTopTeeth) min(6.4f, effOpen * 7.0f + bt * 3.4f) else 0f
        if (th > 0.1f) {
            drawRoundRect(
                brush = res.teethBrush,
                topLeft = Offset(cx - w * 0.74f, innerTop - 0.5f),
                size = Size(w * 1.48f, th),
                cornerRadius = CornerRadius(2.5f, 2.5f)
            )
        }
        val bh = if (effOpen > 0.52f) min(3.4f, (effOpen - 0.52f) * 6.5f) else 0f
        if (bh > 0.1f) {
            drawRoundRect(
                color = Color(0xD1E2DBD0),
                topLeft = Offset(cx - w * 0.60f, innerBot - bh + 0.5f),
                size = Size(w * 1.20f, bh),
                cornerRadius = CornerRadius(2.0f, 2.0f)
            )
        }
    }

    drawPath(res.mouthCavPath, color = Color(0xFF3C1712), style = Stroke(1.45f, join = StrokeJoin.Round, cap = StrokeCap.Round))
    res.seamPath.apply {
        reset()
        moveTo(xL + 1.2f, cy)
        quadraticTo(cx, cy + 0.4f - sm * 0.6f, xR - 1.2f, cy)
    }
    drawPath(
        res.seamPath,
        color = Color(0xFF2F110C).copy(alpha = if (effOpen < 0.14f) 0.68f else 0.15f),
        style = Stroke(1.35f, cap = StrokeCap.Round)
    )
}

private fun DrawScope.drawUpperArm(
    res: SamAvatarCanvasResources,
    shoulder: Offset,
    elbow: Offset
) {
    drawLine(
        color = res.skinHandShadowColor,
        start = shoulder,
        end = elbow,
        strokeWidth = 25f,
        cap = StrokeCap.Round
    )
    drawLine(
        color = res.skinHandColor,
        start = shoulder,
        end = elbow,
        strokeWidth = 21f,
        cap = StrokeCap.Round
    )
    drawLine(
        color = res.skinHandHighlightColor.copy(alpha = 0.45f),
        start = Offset(shoulder.x + 1.5f, shoulder.y),
        end = Offset(elbow.x + 1.5f, elbow.y),
        strokeWidth = 7f,
        cap = StrokeCap.Round
    )
}

private fun DrawScope.drawForearmAndHand(
    res: SamAvatarCanvasResources,
    elbow: Offset,
    wrist: Offset,
    handRotDeg: Float,
    handOpen: Float,
    mirrorX: Boolean
) {
    val openNorm = handOpen.coerceIn(0f, 1f)
    // Ombre douce sur la chemise sous l'avant-bras
    drawLine(
        color = Color(0x36000000),
        start = Offset(elbow.x + 2f, elbow.y + 4f),
        end = Offset(wrist.x + 2f, wrist.y + 4f),
        strokeWidth = 21f,
        cap = StrokeCap.Round
    )
    // Avant-bras modelé du coude vers le poignet
    drawLine(
        color = res.skinHandShadowColor,
        start = elbow,
        end = wrist,
        strokeWidth = 20.5f,
        cap = StrokeCap.Round
    )
    drawLine(
        color = res.skinHandColor,
        start = elbow,
        end = wrist,
        strokeWidth = 16.5f,
        cap = StrokeCap.Round
    )
    drawLine(
        color = res.skinHandHighlightColor.copy(alpha = 0.42f),
        start = Offset(elbow.x, elbow.y - 1.5f),
        end = Offset(wrist.x, wrist.y - 1.5f),
        strokeWidth = 5.5f,
        cap = StrokeCap.Round
    )

    // Main articulée (paume + pouce + 4 doigts)
    translate(left = wrist.x, top = wrist.y) {
        rotate(degrees = handRotDeg, pivot = Offset.Zero) {
            scale(scaleX = if (mirrorX) -1f else 1f, scaleY = 1f, pivot = Offset.Zero) {
                // Ombre douce sous la main
                drawOval(
                    color = Color(0x30000000),
                    topLeft = Offset(-10f, -22f),
                    size = Size(24f, 27f)
                )

                // Pouce opposable côté intérieur (+X)
                val thumbAngle = 24f + openNorm * 16f
                val thumbLen = 13.5f + openNorm * 2.5f
                rotate(degrees = thumbAngle, pivot = Offset(7.5f, -7.5f)) {
                    drawLine(
                        color = res.skinHandShadowColor,
                        start = Offset(7.5f, -7.5f),
                        end = Offset(7.5f, -7.5f - thumbLen),
                        strokeWidth = 6.0f,
                        cap = StrokeCap.Round
                    )
                    drawLine(
                        color = res.skinHandColor,
                        start = Offset(7.5f, -7.5f),
                        end = Offset(7.5f, -7.5f - thumbLen),
                        strokeWidth = 4.6f,
                        cap = StrokeCap.Round
                    )
                }

                // 4 doigts articulés (index, majeur, annulaire, auriculaire)
                val fingerBaseX = floatArrayOf(6.8f, 2.2f, -2.5f, -7.0f)
                val fingerMaxLen = floatArrayOf(18.5f, 21.0f, 19.0f, 15.0f)
                val fingerSpread = floatArrayOf(5.5f, 1.2f, -3.0f, -7.5f)
                val lengthScale = 0.56f + openNorm * 0.44f
                for (f in 0 until 4) {
                    val fx = fingerBaseX[f]
                    val fLen = fingerMaxLen[f] * lengthScale
                    val fAngle = fingerSpread[f] * (0.35f + openNorm * 0.65f)
                    rotate(degrees = fAngle, pivot = Offset(fx, -19.5f)) {
                        drawLine(
                            color = res.skinHandShadowColor,
                            start = Offset(fx, -19.5f),
                            end = Offset(fx, -19.5f - fLen),
                            strokeWidth = 5.4f,
                            cap = StrokeCap.Round
                        )
                        drawLine(
                            color = res.skinHandColor,
                            start = Offset(fx, -19.5f),
                            end = Offset(fx, -19.5f - fLen),
                            strokeWidth = 4.0f,
                            cap = StrokeCap.Round
                        )
                        drawLine(
                            color = res.skinHandHighlightColor.copy(alpha = 0.35f),
                            start = Offset(fx, -21f),
                            end = Offset(fx, -19.5f - fLen * 0.72f),
                            strokeWidth = 1.6f,
                            cap = StrokeCap.Round
                        )
                    }
                }

                // Paume modelée par-dessus les racines des doigts
                drawOval(
                    color = res.skinHandShadowColor,
                    topLeft = Offset(-11.2f, -23.5f),
                    size = Size(22.4f, 25.5f)
                )
                drawOval(
                    brush = res.handPalmBrush,
                    topLeft = Offset(-10.0f, -22.5f),
                    size = Size(20.0f, 23.5f)
                )
                // Plis naturels discrets de la paume quand les doigts fléchissent
                drawArc(
                    color = res.skinHandShadowColor.copy(alpha = 0.42f - openNorm * 0.14f),
                    startAngle = 200f,
                    sweepAngle = 140f,
                    useCenter = false,
                    topLeft = Offset(-6.5f, -16f),
                    size = Size(13f, 8f),
                    style = Stroke(1.3f, cap = StrokeCap.Round)
                )
            }
        }
    }
}
