package com.prism.music.ui.player

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.ColorUtils
import com.prism.music.R
import com.prism.music.data.local.LocalLossless
import com.prism.music.data.local.LocalQuality
import com.prism.music.data.prefs.PlayerBackground
import com.prism.music.ui.theme.rememberHaptics
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

/** Whether the rendered backdrop directly behind the player scrubber/badge is bright enough for dark/black icons. */
val LocalPlayerBackdropBright = compositionLocalOf { false }

private val DarkInkColor = Color(0xFF111111)
private const val BRIGHT_LUMINANCE_THRESHOLD = 0.34

/**
 * Resolves the single high-quality local tier ([LocalQuality.ATMOS] or [LocalQuality.LOSSLESS]) to display
 * as a standalone borderless logo when only one of the two is available for the current song.
 * Returns null when both exist (the two-dot swipeable pager is shown instead) or when neither is active.
 */
fun singleQualityFor(
    qualities: LocalLossless.SongQualities,
    active: LocalQuality?,
    videoMode: Boolean,
    skipping: Boolean = false,
): LocalQuality? {
    if (videoMode || skipping || qualities.hasBothAtmosAndLossless) return null
    return when {
        active == LocalQuality.ATMOS -> LocalQuality.ATMOS
        active == LocalQuality.LOSSLESS -> LocalQuality.LOSSLESS
        active == null && qualities.atmos != null && qualities.lossless == null -> LocalQuality.ATMOS
        active == null && qualities.lossless != null && qualities.atmos == null -> LocalQuality.LOSSLESS
        else -> null
    }
}

/** Label text beside the Lossless wave logo: `"Hi-Res Lossless"` for 24-bit+ lossless, `"Lossless"` for 16-bit. */
fun losslessBadgeText(hiRes: Boolean): String = if (hiRes) "Hi-Res Lossless" else "Lossless"

/**
 * Estimates whether the rendered player backdrop behind the scrubber and quality badge is bright,
 * factoring in the active [PlayerBackground], artwork bitmap pixels in the lower-center zone,
 * scrim darkening, and blackout veil.
 */
@Composable
fun rememberBackdropIsBright(
    playerBg: PlayerBackground,
    blurImage: ImageBitmap?,
    sharpImage: ImageBitmap?,
    mesh: ArtworkMesh?,
    coverGradient: CoverGradient?,
    backdropShow: Float,
    gradientDepth: Float,
    fullBlur: Float,
    canvasBehind: Boolean,
    videoBehind: Boolean,
): Boolean = remember(
    playerBg, blurImage, sharpImage, mesh, coverGradient,
    backdropShow, gradientDepth, fullBlur >= 0.5f, canvasBehind, videoBehind,
) {
    if (fullBlur >= 0.5f || canvasBehind || videoBehind) return@remember false
    when (playerBg) {
        PlayerBackground.WHITE -> true
        PlayerBackground.BLACK, PlayerBackground.THEME, PlayerBackground.FOLLOW_PHONE -> false
        PlayerBackground.BLUR -> {
            val img = sharpImage ?: blurImage ?: return@remember false
            val scrim = 1.3f - 0.95f * backdropShow.coerceAtLeast(0f)
            val scrimAlpha = (0.56f * scrim).coerceIn(0f, 0.90f)
            val blackout = backdropBlackout(backdropShow)
            val combinedBlack = 1f - (1f - scrimAlpha) * (1f - blackout)
            sampleRegionLuminance(img, combinedBlack) >= BRIGHT_LUMINANCE_THRESHOLD
        }
        PlayerBackground.MESH -> {
            val img = mesh?.image ?: return@remember false
            sampleRegionLuminance(img, darkOverlayAlpha = 0.30f) >= BRIGHT_LUMINANCE_THRESHOLD
        }
        PlayerBackground.GRADIENT, PlayerBackground.ONE_COLOR -> {
            val g = coverGradient ?: return@remember false
            val base = if (playerBg == PlayerBackground.ONE_COLOR) g.lead else g.second
            val scale = (1f - gradientDepth.coerceIn(0f, 1f) * 0.65f).coerceIn(0.2f, 1f)
            val r = (((base shr 16) and 0xFF) * scale).roundToInt().coerceIn(0, 255)
            val gr = (((base shr 8) and 0xFF) * scale).roundToInt().coerceIn(0, 255)
            val b = ((base and 0xFF) * scale).roundToInt().coerceIn(0, 255)
            val argb = (0xFF shl 24) or (r shl 16) or (gr shl 8) or b
            ColorUtils.calculateLuminance(argb) >= BRIGHT_LUMINANCE_THRESHOLD
        }
        PlayerBackground.APPEARANCE -> false
    }
}

private fun sampleRegionLuminance(image: ImageBitmap, darkOverlayAlpha: Float): Double = runCatching {
    val bmp = image.asAndroidBitmap()
    val w = bmp.width
    val h = bmp.height
    if (w < 1 || h < 1) return@runCatching 0.0
    val keep = (1f - darkOverlayAlpha.coerceIn(0f, 1f))
    var totalLum = 0.0
    var count = 0
    for (yi in 0..3) {
        val y = ((0.62f + yi * 0.08f) * (h - 1)).roundToInt().coerceIn(0, h - 1)
        for (xi in 0..5) {
            val x = ((0.18f + xi * 0.128f) * (w - 1)).roundToInt().coerceIn(0, w - 1)
            val p = bmp.getPixel(x, y)
            val r = (((p shr 16) and 0xFF) * keep).roundToInt().coerceIn(0, 255)
            val g = (((p shr 8) and 0xFF) * keep).roundToInt().coerceIn(0, 255)
            val b = ((p and 0xFF) * keep).roundToInt().coerceIn(0, 255)
            totalLum += ColorUtils.calculateLuminance((0xFF shl 24) or (r shl 16) or (g shl 8) or b)
            count++
        }
    }
    if (count > 0) totalLum / count else 0.0
}.getOrDefault(0.0)

/**
 * Renders the bare Dolby Atmos, 16-bit Lossless, or 24-bit Hi-Res Lossless logo with zero bars,
 * borders, pills, or backgrounds — matching Apple Music's clean typography directly on the backdrop.
 */
@Composable
private fun QualityLogoContent(
    quality: LocalQuality,
    hiResLossless: Boolean,
    useDarkIcons: Boolean,
    alpha: Float,
    compact: Boolean,
    modifier: Modifier = Modifier,
) {
    val inkColor = if (useDarkIcons) DarkInkColor else Color.White
    when (quality) {
        LocalQuality.ATMOS -> {
            Icon(
                painter = painterResource(
                    if (useDarkIcons) R.drawable.ic_dolby_atmos_logo_dark else R.drawable.ic_dolby_atmos_logo,
                ),
                contentDescription = "Dolby Atmos",
                tint = Color.Unspecified,
                modifier = modifier
                    .graphicsLayer { this.alpha = alpha }
                    .size(
                        width = if (compact) 90.dp else 104.dp,
                        height = if (compact) 12.8.dp else 14.8.dp,
                    ),
            )
        }
        LocalQuality.LOSSLESS -> {
            Row(
                modifier = modifier,
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    painter = painterResource(
                        if (useDarkIcons) R.drawable.ic_lossless_logo_dark else R.drawable.ic_lossless_logo,
                    ),
                    contentDescription = null,
                    tint = Color.Unspecified,
                    modifier = Modifier
                        .graphicsLayer { this.alpha = alpha }
                        .size(
                            width = if (compact) 18.dp else 21.dp,
                            height = if (compact) 10.8.dp else 12.6.dp,
                        ),
                )
                Spacer(Modifier.width(if (compact) 4.5.dp else 5.5.dp))
                Text(
                    text = losslessBadgeText(hiResLossless),
                    style = MaterialTheme.typography.labelMedium.copy(
                        fontSize = if (compact) 12.sp else 13.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        letterSpacing = (-0.1).sp,
                    ),
                    color = inkColor.copy(alpha = alpha),
                    maxLines = 1,
                )
            }
        }
        LocalQuality.LOSSY -> Unit
    }
}

/**
 * Minimalist borderless quality bar right beneath the seek bar:
 * - When BOTH Dolby Atmos and Lossless files exist: shows a swipeable & tappable horizontal pager
 *   displaying the active logo (`Dolby Atmos` / `Lossless` for 16-bit / `Hi-Res Lossless` for 24-bit)
 *   with two clean dots (`• •`) centered underneath. Long-pressing opens Stats for Nerds.
 * - When ONLY ONE quality file (Atmos or Lossless/Hi-Res Lossless) exists: shows ONLY the standalone
 *   logo with NO dots and NO bars/borders around it. Tapping opens Stats for Nerds.
 * - When neither exists (e.g. AAC or YouTube stream): collapses away completely.
 */
@Composable
fun LocalQualityBar(
    songKey: String,
    qualities: LocalLossless.SongQualities,
    active: LocalQuality?,
    switching: Boolean,
    videoMode: Boolean,
    skipping: Boolean = false,
    statsSelected: Boolean = false,
    compact: Boolean = false,
    modifier: Modifier = Modifier,
    onSelect: (LocalQuality) -> Unit,
    onOpenStats: () -> Unit,
) {
    val showPager = qualities.hasBothAtmosAndLossless && !videoMode && !skipping
    val singleQuality = singleQualityFor(qualities, active, videoMode, skipping)
    val visible = showPager || singleQuality != null
    val hiResLossless = qualities.lossless?.isHiResLossless == true
    val preferred = com.prism.music.ui.theme.LocalContainer.current.localLossless.preferredQuality.value
    val effectiveActive = active ?: preferred

    AnimatedVisibility(
        visible = visible,
        modifier = modifier,
        enter = expandVertically(tween(240), expandFrom = Alignment.Top) + fadeIn(tween(200)),
        exit = shrinkVertically(tween(200), shrinkTowards = Alignment.Top) + fadeOut(tween(160)),
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .padding(top = 0.dp, bottom = if (compact) 2.dp else 4.dp),
            contentAlignment = Alignment.Center,
        ) {
            if (showPager) {
                key(songKey) {
                    LocalQualityPager(
                        active = effectiveActive,
                        hiResLossless = hiResLossless,
                        switching = switching,
                        compact = compact,
                        onSelect = onSelect,
                        onOpenStats = onOpenStats,
                    )
                }
            } else if (singleQuality != null) {
                SingleQualityBadge(
                    quality = singleQuality,
                    hiResLossless = hiResLossless,
                    selected = statsSelected,
                    compact = compact,
                    onClick = onOpenStats,
                )
            }
        }
    }
}

/** Standalone bare Dolby Atmos, 16-bit Lossless, or 24-bit Hi-Res Lossless logo with no dots or bars. */
@Composable
fun SingleQualityBadge(
    quality: LocalQuality,
    hiResLossless: Boolean = false,
    selected: Boolean = false,
    compact: Boolean = false,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    if (quality != LocalQuality.ATMOS && quality != LocalQuality.LOSSLESS) return
    val brightBackdrop = LocalPlayerBackdropBright.current
    val useDarkIcons = brightBackdrop && !PlayerInk.light
    val alpha = if (selected) 1f else 0.92f
    val label = if (quality == LocalQuality.ATMOS) "Dolby Atmos" else losslessBadgeText(hiResLossless)
    val tag = when {
        quality == LocalQuality.ATMOS -> "singleQualityBadge/atmos"
        hiResLossless -> "singleQualityBadge/hiresLossless"
        else -> "singleQualityBadge/lossless"
    }

    Box(
        modifier
            .testTag(tag)
            .semantics {
                contentDescription = label
                role = Role.Button
            }
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick,
            )
            .padding(horizontal = 10.dp, vertical = 4.dp),
        contentAlignment = Alignment.Center,
    ) {
        QualityLogoContent(
            quality = quality,
            hiResLossless = hiResLossless,
            useDarkIcons = useDarkIcons,
            alpha = alpha,
            compact = compact,
        )
    }
}

/**
 * Swipeable and tappable 2-page quality switcher (Dolby Atmos ↔ Lossless / Hi-Res Lossless)
 * with two minimal pagination dots directly underneath.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun LocalQualityPager(
    active: LocalQuality?,
    hiResLossless: Boolean,
    switching: Boolean,
    compact: Boolean = false,
    modifier: Modifier = Modifier,
    onSelect: (LocalQuality) -> Unit,
    onOpenStats: () -> Unit = {},
) {
    val haptics = rememberHaptics()
    val scope = rememberCoroutineScope()
    val brightBackdrop = LocalPlayerBackdropBright.current
    // When PlayerInk.light is true (White player background), .inked() inverts white drawables/dots to crisp black.
    val useDarkIcons = brightBackdrop && !PlayerInk.light
    val inkColor = if (useDarkIcons) DarkInkColor else Color.White

    val targetPage = if (active == LocalQuality.LOSSLESS) 1 else 0
    val pagerState = rememberPagerState(initialPage = targetPage, pageCount = { 2 })
    val latestActive by rememberUpdatedState(active)
    val latestOnSelect by rememberUpdatedState(onSelect)
    var syncingProgrammatically by remember { mutableStateOf(false) }

    // Keep pager aligned when the active quality changes externally (e.g. initial load or fallback).
    LaunchedEffect(targetPage) {
        if (pagerState.currentPage != targetPage && !pagerState.isScrollInProgress) {
            syncingProgrammatically = true
            try {
                pagerState.animateScrollToPage(targetPage)
            } finally {
                syncingProgrammatically = false
            }
        }
    }

    // Fire quality switch when the user finishes swiping to the other page.
    LaunchedEffect(pagerState) {
        snapshotFlow { pagerState.settledPage to pagerState.isScrollInProgress }
            .distinctUntilChanged()
            .collect { (settled, scrolling) ->
                if (!scrolling && !syncingProgrammatically) {
                    val settledQuality = if (settled == 0) LocalQuality.ATMOS else LocalQuality.LOSSLESS
                    if (latestActive != settledQuality) {
                        haptics.tick()
                        latestOnSelect(settledQuality)
                    }
                }
            }
    }

    fun selectPage(page: Int) {
        if (switching) return
        val nextQuality = if (page == 0) LocalQuality.ATMOS else LocalQuality.LOSSLESS
        if (latestActive == nextQuality && pagerState.currentPage == page) return
        haptics.tick()
        latestOnSelect(nextQuality)
        scope.launch {
            syncingProgrammatically = true
            try {
                pagerState.animateScrollToPage(page)
            } finally {
                syncingProgrammatically = false
            }
        }
    }

    val logoAlpha = if (switching) 0.65f else 0.96f

    Column(
        modifier = modifier.testTag("localQualityToggle"),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        HorizontalPager(
            state = pagerState,
            userScrollEnabled = !switching,
            beyondViewportPageCount = 1,
            modifier = Modifier
                .width(if (compact) 208.dp else 236.dp)
                .height(if (compact) 24.dp else 28.dp),
        ) { page ->
            val pageQuality = if (page == 0) LocalQuality.ATMOS else LocalQuality.LOSSLESS
            val pageOffset = abs((pagerState.currentPage - page) + pagerState.currentPageOffsetFraction).coerceIn(0f, 1f)
            val pageAlpha = logoAlpha * (1f - 0.55f * pageOffset)
            val pageScale = 1f - 0.06f * pageOffset
            val pageLabel = if (page == 0) "Dolby Atmos" else losslessBadgeText(hiResLossless)

            Box(
                Modifier
                    .fillMaxSize()
                    .testTag(if (page == 0) "qualityToggle/atmos" else "qualityToggle/lossless")
                    .semantics {
                        contentDescription = pageLabel
                        role = Role.Tab
                        selected = pagerState.currentPage == page
                    }
                    .combinedClickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        enabled = !switching,
                        onClick = { selectPage(1 - page) },
                        onLongClick = {
                            haptics.tick()
                            onOpenStats()
                        },
                    )
                    .graphicsLayer {
                        scaleX = pageScale
                        scaleY = pageScale
                    },
                contentAlignment = Alignment.Center,
            ) {
                QualityLogoContent(
                    quality = pageQuality,
                    hiResLossless = hiResLossless,
                    useDarkIcons = useDarkIcons,
                    alpha = pageAlpha,
                    compact = compact,
                )
            }
        }

        Spacer(Modifier.height(if (compact) 4.dp else 6.dp))

        // Two minimal pagination dots under the logo (Atmos = left dot, Lossless / Hi-Res Lossless = right dot).
        Row(
            horizontalArrangement = Arrangement.spacedBy(if (compact) 5.dp else 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val dotSize = if (compact) 5.dp else 5.5.dp
            for (i in 0..1) {
                val dist = abs((pagerState.currentPage + pagerState.currentPageOffsetFraction) - i).coerceIn(0f, 1f)
                val dotAlpha = 0.96f - 0.58f * dist
                Box(
                    Modifier
                        .size(dotSize)
                        .clip(CircleShape)
                        .background(inkColor.copy(alpha = dotAlpha))
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            enabled = !switching,
                        ) { selectPage(i) },
                )
            }
        }
    }
}
