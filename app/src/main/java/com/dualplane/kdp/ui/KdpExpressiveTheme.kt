package com.dualplane.kdp.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.GenericShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/**
 * Yuma Material 3 Expressive design system for DualPlane KDP Pulse v4.1:
 * - Deep matte obsidian canvas (#0E0F13) with a subtle geometric constellation backdrop (zero neon glows)
 * - Borderless translucent smoked obsidian segmented card stacks (#202126 @ ~86% alpha)
 *   with 26dp outer / 4dp inner corners and tight 2.5dp gaps
 * - Real custom organic MaterialShapes (Clover, 10-sided Cookie/Scallop, Arch/Ghost, Tilted Oval, Flower)
 *   filled with harmonized Yuma tonal pastels and crisp deep-obsidian vector glyphs
 * - Split-weight fintech numerals with tabular alignment ("tnum")
 */
object KdpExpressive {
    // Smoked Obsidian Surface Ramp (neutral charcoal, zero blue/purple wash)
    val CanvasBg = Color(0xFF0E0F13)
    val CardSurface = Color(0xDB202126)          // ~86% alpha smoked obsidian
    val CardSurfaceElevated = Color(0xEB292B32)  // ~92% alpha elevated step
    val CardSurfaceSoft = Color(0xE615161B)      // chrome / top bar surface
    val NavBarGlass = Color(0xEB1B1C22)          // frosted floating pill nav
    val BorderHairline = Color(0x18FFFFFF)       // subtle 9% white hairline for floating chrome only
    val BorderSubtle = Color(0x10FFFFFF)

    // Ink hierarchy (WCAG >= 4.5:1)
    val InkPrimary = Color(0xFFF3F4F6)
    val InkSecondary = Color(0xFFA2A5B0)
    val InkMuted = Color(0xFF6E717D)
    val InkOnPastel = Color(0xFF131419)

    // Yuma Harmonized Tonal Pastel Containers
    val PastelSky = Color(0xFF9BB6FF)       // Yuma primaryContainer periwinkle
    val PastelSlate = Color(0xFFB8C7E8)     // Yuma secondaryContainer slate-blue
    val PastelRose = Color(0xFFE8B8C8)      // Yuma tertiaryContainer dusty-rose
    val PastelMint = Color(0xFFB6E6CC)      // Sage mint for settled INR / live sync
    val PastelPeach = Color(0xFFF5CFA8)     // Warm sand for FX / caution
    val PastelLavender = Color(0xFFD5C4FA)  // Soft lilac for Agentic AI
    val PastelButter = Color(0xFFF4E4AE)    // Soft butter for pending states

    // Semantic foregrounds on smoked obsidian
    val AccentMint = Color(0xFF7BE3B5)
    val AccentSky = Color(0xFF9BB6FF)
    val AccentPeach = Color(0xFFF5BA82)
    val AccentLavender = Color(0xFFCBB6FA)
    val AccentRose = Color(0xFFF29AA8)
    val AccentAmber = Color(0xFFF3D27A)

    val TabularStyle = TextStyle(fontFeatureSettings = "tnum")
    val MonoFamily = FontFamily.Monospace
}

enum class StackPos { Single, Top, Middle, Bottom }

fun expressiveStackShape(pos: StackPos): Shape = when (pos) {
    StackPos.Single -> RoundedCornerShape(26.dp)
    StackPos.Top -> RoundedCornerShape(topStart = 26.dp, topEnd = 26.dp, bottomStart = 4.dp, bottomEnd = 4.dp)
    StackPos.Middle -> RoundedCornerShape(4.dp)
    StackPos.Bottom -> RoundedCornerShape(topStart = 4.dp, topEnd = 4.dp, bottomStart = 26.dp, bottomEnd = 26.dp)
}

/**
 * Authentic Material 3 Expressive organic shapes matching YumaPlayer's MaterialShapes tokens.
 */
enum class ExpressiveGlyphShape {
    Clover,
    Scallop,
    Arch,
    TiltedOval,
    Flower,
    Squircle
}

private fun polarCurveShape(lobes: Int, amplitude: Float, phaseRad: Double = 0.0): Shape =
    GenericShape { size, _ ->
        val cx = size.width / 2f
        val cy = size.height / 2f
        val rBase = min(size.width, size.height) / 2f
        val steps = 96
        for (i in 0..steps) {
            val theta = (2.0 * PI * i / steps)
            val mod = (1.0 - amplitude) + amplitude * cos(lobes * theta + phaseRad)
            val r = (rBase * mod).toFloat()
            val x = cx + r * cos(theta).toFloat()
            val y = cy + r * sin(theta).toFloat()
            if (i == 0) moveTo(x, y) else lineTo(x, y)
        }
        close()
    }

val CloverShape: Shape = polarCurveShape(lobes = 4, amplitude = 0.14f, phaseRad = PI / 4.0)
val CookieScallopShape: Shape = polarCurveShape(lobes = 10, amplitude = 0.08f, phaseRad = 0.0)
val FlowerBurstShape: Shape = polarCurveShape(lobes = 6, amplitude = 0.11f, phaseRad = 0.0)

val ArchGhostShape: Shape = GenericShape { size, _ ->
    val w = size.width
    val h = size.height
    val path = Path().apply {
        moveTo(w * 0.12f, h * 0.88f)
        lineTo(w * 0.12f, h * 0.48f)
        cubicTo(w * 0.12f, h * 0.08f, w * 0.88f, h * 0.08f, w * 0.88f, h * 0.48f)
        lineTo(w * 0.88f, h * 0.88f)
        cubicTo(w * 0.88f, h * 0.96f, w * 0.78f, h * 0.96f, w * 0.70f, h * 0.92f)
        cubicTo(w * 0.58f, h * 0.86f, w * 0.42f, h * 0.86f, w * 0.30f, h * 0.92f)
        cubicTo(w * 0.22f, h * 0.96f, w * 0.12f, h * 0.96f, w * 0.12f, h * 0.88f)
        close()
    }
    addPath(path)
}

val TiltedOvalShape: Shape = GenericShape { size, _ ->
    val cx = size.width / 2f
    val cy = size.height / 2f
    val rx = size.width * 0.49f
    val ry = size.height * 0.37f
    val rot = -0.38 // ~ -22 deg
    val cosR = cos(rot).toFloat()
    val sinR = sin(rot).toFloat()
    val steps = 72
    for (i in 0..steps) {
        val t = (2.0 * PI * i / steps)
        val px = rx * cos(t).toFloat()
        val py = ry * sin(t).toFloat()
        val x = cx + px * cosR - py * sinR
        val y = cy + px * sinR + py * cosR
        if (i == 0) moveTo(x, y) else lineTo(x, y)
    }
    close()
}

fun glyphShapeFor(kind: ExpressiveGlyphShape): Shape = when (kind) {
    ExpressiveGlyphShape.Clover -> CloverShape
    ExpressiveGlyphShape.Scallop -> CookieScallopShape
    ExpressiveGlyphShape.Arch -> ArchGhostShape
    ExpressiveGlyphShape.TiltedOval -> TiltedOvalShape
    ExpressiveGlyphShape.Flower -> FlowerBurstShape
    ExpressiveGlyphShape.Squircle -> RoundedCornerShape(14.dp)
}

/**
 * Quiet low-contrast geometric constellation / architectural mesh backdrop over matte #0E0F13.
 * Zero neon radial glow blobs — lets translucent smoked obsidian cards read cleanly.
 */
@Composable
fun ObsidianMeshBackdrop(modifier: Modifier = Modifier) {
    Canvas(modifier = modifier.fillMaxSize().background(KdpExpressive.CanvasBg)) {
        val w = size.width
        val h = size.height
        val lineColor = Color(0x0BFFFFFF)
        val nodeColor = Color(0x15FFFFFF)

        // Deterministic architectural constellation vertices (normalized coordinates)
        val pts = listOf(
            Offset(w * 0.08f, h * 0.06f),
            Offset(w * 0.36f, h * 0.04f),
            Offset(w * 0.72f, h * 0.09f),
            Offset(w * 0.94f, h * 0.05f),
            Offset(w * 0.18f, h * 0.22f),
            Offset(w * 0.54f, h * 0.19f),
            Offset(w * 0.86f, h * 0.26f),
            Offset(w * 0.06f, h * 0.42f),
            Offset(w * 0.41f, h * 0.38f),
            Offset(w * 0.76f, h * 0.46f),
            Offset(w * 0.24f, h * 0.62f),
            Offset(w * 0.63f, h * 0.66f),
            Offset(w * 0.92f, h * 0.58f),
            Offset(w * 0.14f, h * 0.84f),
            Offset(w * 0.51f, h * 0.88f),
            Offset(w * 0.84f, h * 0.82f)
        )
        val edges = listOf(
            0 to 1, 1 to 2, 2 to 3, 0 to 4, 1 to 4, 1 to 5, 2 to 5, 2 to 6, 3 to 6,
            4 to 5, 5 to 6, 4 to 7, 4 to 8, 5 to 8, 5 to 9, 6 to 9,
            7 to 8, 8 to 9, 7 to 10, 8 to 10, 8 to 11, 9 to 11, 9 to 12,
            10 to 11, 11 to 12, 10 to 13, 10 to 14, 11 to 14, 11 to 15, 12 to 15,
            13 to 14, 14 to 15
        )
        edges.forEach { (a, b) ->
            drawLine(color = lineColor, start = pts[a], end = pts[b], strokeWidth = 1f)
        }
        pts.forEach { p ->
            drawCircle(color = nodeColor, radius = 2.1f, center = p)
        }
    }
}

/**
 * Borderless translucent smoked-obsidian segmented card (Yuma M3 Expressive standard).
 */
@Composable
fun ExpressiveCard(
    modifier: Modifier = Modifier,
    position: StackPos = StackPos.Single,
    containerColor: Color = KdpExpressive.CardSurface,
    padding: PaddingValues = PaddingValues(18.dp),
    onClick: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    val shape = expressiveStackShape(position)
    val base = modifier
        .fillMaxWidth()
        .clip(shape)
        .background(containerColor)
        .let { if (onClick != null) it.clickable { onClick() } else it }
        .padding(padding)

    Column(modifier = base, content = content)
}

@Composable
fun PastelIconBadge(
    icon: ImageVector,
    tintBg: Color,
    size: Dp = 42.dp,
    iconSize: Dp = 19.dp,
    glyphShape: ExpressiveGlyphShape = ExpressiveGlyphShape.Clover
) {
    Box(
        modifier = Modifier
            .size(size)
            .clip(glyphShapeFor(glyphShape))
            .background(tintBg),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = KdpExpressive.InkOnPastel,
            modifier = Modifier.size(iconSize)
        )
    }
}

/**
 * Split-weight fintech currency numeral (e.g., light ₹ symbol + bold integer + quiet fractional cents).
 */
@Composable
fun ExpressiveMoneyText(
    formatted: String,
    mainSize: TextUnit = 40.sp,
    mainColor: Color = KdpExpressive.InkPrimary,
    secondaryColor: Color = KdpExpressive.InkSecondary,
    modifier: Modifier = Modifier
) {
    val annotated = buildAnnotatedString {
        val trimmed = formatted.trim()
        val hasPrefix = trimmed.startsWith("\u20B9") || trimmed.startsWith("$") || trimmed.startsWith("\u20AC") || trimmed.startsWith("\u00A3")
        val body = if (hasPrefix) trimmed.substring(1) else trimmed
        if (hasPrefix) {
            withStyle(
                SpanStyle(
                    color = secondaryColor,
                    fontSize = (mainSize.value * 0.64f).sp,
                    fontWeight = FontWeight.Medium
                )
            ) {
                append(trimmed.substring(0, 1))
            }
        }
        val dotIdx = body.lastIndexOf('.')
        if (dotIdx > 0 && dotIdx < body.length - 1) {
            withStyle(
                SpanStyle(
                    color = mainColor,
                    fontSize = mainSize,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = (-1.4).sp
                )
            ) {
                append(body.substring(0, dotIdx))
            }
            withStyle(
                SpanStyle(
                    color = secondaryColor,
                    fontSize = (mainSize.value * 0.56f).sp,
                    fontWeight = FontWeight.Medium
                )
            ) {
                append(body.substring(dotIdx))
            }
        } else {
            withStyle(
                SpanStyle(
                    color = mainColor,
                    fontSize = mainSize,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = (-1.2).sp
                )
            ) {
                append(body)
            }
        }
    }
    Text(
        text = annotated,
        style = KdpExpressive.TabularStyle,
        modifier = modifier
    )
}

@Composable
fun ExpressiveSectionHeader(
    title: String,
    subtitle: String? = null,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 20.dp, bottom = 10.dp, start = 4.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                color = KdpExpressive.InkPrimary,
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = (-0.2).sp
            )
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    color = KdpExpressive.InkMuted,
                    fontSize = 11.sp,
                    modifier = Modifier.padding(top = 1.dp)
                )
            }
        }
        if (actionLabel != null && onAction != null) {
            AiSparkChip(label = actionLabel, onClick = onAction)
        }
    }
}

@Composable
fun AiSparkChip(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(999.dp))
            .background(KdpExpressive.PastelLavender.copy(alpha = 0.16f))
            .clickable { onClick() }
            .padding(horizontal = 12.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = Icons.Rounded.AutoAwesome,
            contentDescription = label,
            tint = KdpExpressive.PastelLavender,
            modifier = Modifier.size(13.dp)
        )
        Spacer(Modifier.width(5.dp))
        Text(
            text = label,
            color = KdpExpressive.PastelLavender,
            fontSize = 11.sp,
            fontWeight = FontWeight.Medium
        )
    }
}
