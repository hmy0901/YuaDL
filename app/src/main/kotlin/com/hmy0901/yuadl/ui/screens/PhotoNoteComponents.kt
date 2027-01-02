package com.hmy0901.yuadl.ui.screens

import android.graphics.Bitmap
import android.net.Uri
import android.widget.VideoView
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.MovieCreation
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.hmy0901.yuadl.R
import com.hmy0901.yuadl.core.media.DecodedGifSequence
import com.hmy0901.yuadl.core.media.EncoderConstraint
import com.hmy0901.yuadl.core.media.GifFrameDecoder
import com.hmy0901.yuadl.core.media.PhotoDimension
import com.hmy0901.yuadl.core.media.SizeUnsupportedReason
import com.hmy0901.yuadl.core.media.SlideSourceKind
import com.hmy0901.yuadl.core.media.SlideshowPlan
import com.hmy0901.yuadl.core.model.AudioAsset
import com.hmy0901.yuadl.core.model.AuthContext
import com.hmy0901.yuadl.core.model.ImageVariant
import com.hmy0901.yuadl.core.model.MediaFormat
import com.hmy0901.yuadl.core.model.MediaItem
import com.hmy0901.yuadl.core.model.MotionAssetType
import com.hmy0901.yuadl.core.model.MotionAudioPolicy
import com.hmy0901.yuadl.core.model.MotionDownloadMode
import com.hmy0901.yuadl.core.model.MotionPhotoOutputMode
import com.hmy0901.yuadl.core.model.MotionSlideshowPolicy
import com.hmy0901.yuadl.core.model.MusicLengthPolicy
import com.hmy0901.yuadl.core.model.PhotoAsset
import com.hmy0901.yuadl.core.model.Platform
import com.hmy0901.yuadl.core.model.SlideshowAutoAspectStrategy
import com.hmy0901.yuadl.core.model.SlideshowBitrateMode
import com.hmy0901.yuadl.core.model.SlideshowCanvasFitMode
import com.hmy0901.yuadl.core.model.SlideshowCanvasOrientation
import com.hmy0901.yuadl.core.model.SlideshowComposeOptions
import com.hmy0901.yuadl.core.model.SlideshowResolutionPreset
import com.hmy0901.yuadl.core.model.SlideshowVideoCodecPreference
import com.hmy0901.yuadl.core.model.ValueSource
import com.hmy0901.yuadl.core.network.YuaHttpClientFactory
import com.hmy0901.yuadl.media.DeviceEncoderCapabilities
import com.hmy0901.yuadl.media.RealEncoderProbeResult
import com.hmy0901.yuadl.ui.components.UiFormatters
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.util.Locale
import kotlin.math.roundToInt

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PhotoNoteCard(
    item: MediaItem,
    selectedPhotoIds: Set<String>,
    selectedPhotoVariantIds: Map<String, String>,
    selectedPlatformVideoFormat: MediaFormat?,
    defaultMotionDownloadMode: MotionDownloadMode,
    defaultMotionOutputMode: MotionPhotoOutputMode,
    onTogglePhotoSelect: (String) -> Unit,
    onSelectAllPhotos: () -> Unit,
    onClearPhotoSelection: () -> Unit,
    onOpenPhotoPreview: (Int) -> Unit,
    onDownloadPhotos: (List<PhotoAsset>, MotionDownloadMode?) -> Unit,
    onDownloadAudio: (AudioAsset) -> Unit,
    onCopyAudioUrl: (AudioAsset) -> Unit,
    onOpenPlatformVideoPicker: () -> Unit,
    onDownloadPlatformVideo: () -> Unit,
    onOpenSlideshowComposer: (List<PhotoAsset>) -> Unit,
    onCopyFullCaption: () -> Unit
) {
    val context = LocalContext.current
    val unknown = stringResource(R.string.meta_unknown)
    val photos = item.photos
    val motionCount = item.motionPhotoCount
    var selectedMotionMode by remember(item.id, defaultMotionDownloadMode) {
        mutableStateOf(defaultMotionDownloadMode)
    }
    val selectedPhotos = remember(photos, selectedPhotoIds) {
        if (selectedPhotoIds.isEmpty()) emptyList() else photos.filter { it.id in selectedPhotoIds }
    }
    val referer = when (item.platform) {
        Platform.WEIBO -> "https://weibo.com/"
        Platform.DOUYIN -> "https://www.douyin.com/"
        Platform.UNKNOWN -> ""
    }

    ElevatedCard(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            // Header pills + title + author (NEVER shows unknown video specs!)
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                NotePill(
                    text = when (item.platform) {
                        Platform.DOUYIN -> stringResource(R.string.platform_douyin)
                        Platform.WEIBO -> stringResource(R.string.platform_weibo)
                        Platform.UNKNOWN -> stringResource(R.string.platform_unknown)
                    },
                    primary = false
                )
                NotePill(
                    text = stringResource(R.string.media_type_photo_note, photos.size),
                    primary = true
                )
                if (motionCount > 0) {
                    NotePill(
                        text = stringResource(R.string.motion_count_pill, motionCount),
                        primary = true
                    )
                }
                NotePill(
                    text = when (item.authContext) {
                        AuthContext.ANONYMOUS -> stringResource(R.string.auth_anonymous)
                        AuthContext.AUTHENTICATED -> stringResource(R.string.auth_authenticated)
                    },
                    primary = false
                )
                if (item.audioTrack != null) {
                    NotePill(text = stringResource(R.string.media_badge_has_music), primary = false)
                }
                NotePill(
                    text = if (item.formats.isNotEmpty()) {
                        stringResource(R.string.media_badge_has_platform_video)
                    } else {
                        stringResource(R.string.media_badge_no_platform_video)
                    },
                    primary = false
                )
            }

            Text(
                text = item.title,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = item.authorName.ifBlank { unknown },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            // Complete original copy (expandable, SelectionContainer partial select, one-tap Copy All)
            val fullCopy = item.description.ifBlank { item.title }
            if (fullCopy.isNotBlank()) {
                ExpandableCopySection(
                    copyText = fullCopy,
                    initiallyExpanded = false,
                    onCopied = onCopyFullCaption
                )
            }

            // Selection toolbar
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    Icon(Icons.Default.PhotoLibrary, contentDescription = null, modifier = Modifier.size(16.dp))
                    Text(
                        text = if (selectedPhotos.isNotEmpty()) {
                            stringResource(R.string.photo_selected_count, selectedPhotos.size, photos.size)
                        } else {
                            stringResource(R.string.media_type_photo_note, photos.size)
                        },
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Medium
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    TextButton(
                        onClick = onSelectAllPhotos,
                        enabled = selectedPhotos.size < photos.size
                    ) {
                        Text(stringResource(R.string.photo_select_all))
                    }
                    if (selectedPhotos.isNotEmpty()) {
                        TextButton(onClick = onClearPhotoSelection) {
                            Text(stringResource(R.string.photo_clear_selection))
                        }
                    }
                }
            }

            // Horizontal scrollable photo strip (tap image for swipeable lightbox, tap checkbox to multi-select)
            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                contentPadding = PaddingValues(vertical = 2.dp)
            ) {
                itemsIndexed(photos, key = { _, p -> p.id }) { idx, photo ->
                    val isSelected = photo.id in selectedPhotoIds
                    val activeVariant = selectedPhotoVariantIds[photo.id]?.let { vid ->
                        photo.variants.firstOrNull { it.id == vid }
                    } ?: photo.bestVariant
                    val dimText = activeVariant?.resolutionText
                        ?: if (photo.width != null && photo.height != null) "${photo.width}x${photo.height}" else null
                    val fmtText = (activeVariant?.format ?: "").uppercase().let { if (it == "JPEG") "JPG" else it }

                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        border = if (isSelected) BorderStroke(2.dp, MaterialTheme.colorScheme.primary) else null,
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        modifier = Modifier
                            .width(116.dp)
                            .clickable { onOpenPhotoPreview(idx) }
                    ) {
                        Column {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(132.dp)
                            ) {
                                val thumbUrl = photo.previewUrl
                                if (!thumbUrl.isNullOrBlank()) {
                                    val req = remember(thumbUrl, referer) {
                                        ImageRequest.Builder(context)
                                            .data(thumbUrl)
                                            .apply { if (referer.isNotBlank()) addHeader("Referer", referer) }
                                            .crossfade(true)
                                            .build()
                                    }
                                    AsyncImage(
                                        model = req,
                                        contentDescription = "#${photo.index + 1}",
                                        modifier = Modifier.fillMaxSize(),
                                        contentScale = ContentScale.Crop
                                    )
                                }
                                // Index badge top-left
                                Surface(
                                    color = Color.Black.copy(alpha = 0.65f),
                                    shape = RoundedCornerShape(6.dp),
                                    modifier = Modifier
                                        .align(Alignment.TopStart)
                                        .padding(4.dp)
                                ) {
                                    Text(
                                        text = "#${photo.index + 1}",
                                        color = Color.White,
                                        style = MaterialTheme.typography.labelSmall,
                                        modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp)
                                    )
                                }
                                // Selection toggle top-right
                                Box(
                                    modifier = Modifier
                                        .align(Alignment.TopEnd)
                                        .padding(4.dp)
                                        .size(26.dp)
                                        .clip(CircleShape)
                                        .background(Color.Black.copy(alpha = 0.45f))
                                        .clickable { onTogglePhotoSelect(photo.id) },
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        imageVector = if (isSelected) Icons.Default.CheckCircle else Icons.Default.RadioButtonUnchecked,
                                        contentDescription = null,
                                        tint = if (isSelected) MaterialTheme.colorScheme.primary else Color.White,
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                                // Motion / GIF / Original badge bottom-start
                                val bottomBadge = when {
                                    photo.motionType == MotionAssetType.LIVE_PHOTO_PAIR -> stringResource(R.string.motion_photo_badge)
                                    photo.isSingleAnimatedImage -> if (photo.isAnimatedGif) "GIF" else stringResource(R.string.motion_animated_badge)
                                    photo.isMotionUnavailable -> stringResource(R.string.motion_unavailable_badge)
                                    activeVariant?.isUnresizedOriginal == true -> stringResource(R.string.media_badge_original_photo)
                                    else -> null
                                }
                                if (bottomBadge != null) {
                                    Surface(
                                        color = when {
                                            photo.isMotionUnavailable -> MaterialTheme.colorScheme.error.copy(alpha = 0.85f)
                                            photo.isMotionAsset -> MaterialTheme.colorScheme.tertiary.copy(alpha = 0.9f)
                                            else -> MaterialTheme.colorScheme.primary.copy(alpha = 0.85f)
                                        },
                                        shape = RoundedCornerShape(4.dp),
                                        modifier = Modifier
                                            .align(Alignment.BottomStart)
                                            .padding(4.dp)
                                    ) {
                                        Text(
                                            text = bottomBadge,
                                            color = Color.White,
                                            style = MaterialTheme.typography.labelSmall,
                                            modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp)
                                        )
                                    }
                                }
                            }
                            Text(
                                text = listOfNotNull(dimText, fmtText.takeIf { it.isNotBlank() })
                                    .joinToString(" · ")
                                    .ifBlank { unknown },
                                style = MaterialTheme.typography.labelSmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 4.dp)
                            )
                        }
                    }
                }
            }

            // Motion download mode picker when post contains motion / live photos
            if (motionCount > 0) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = stringResource(R.string.motion_download_mode_label),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        listOf(
                            MotionDownloadMode.COMPLETE_MOTION_PHOTO to R.string.motion_mode_complete,
                            MotionDownloadMode.STATIC_IMAGE_ONLY to R.string.motion_mode_static_only,
                            MotionDownloadMode.MOTION_VIDEO_ONLY to R.string.motion_mode_video_only,
                            MotionDownloadMode.ORIGINAL_ANIMATED_FILE to R.string.motion_mode_original_animated
                        ).forEach { (mode, resId) ->
                            FilterChip(
                                selected = selectedMotionMode == mode,
                                onClick = { selectedMotionMode = mode },
                                label = { Text(stringResource(resId)) }
                            )
                        }
                    }
                    if (selectedMotionMode == MotionDownloadMode.COMPLETE_MOTION_PHOTO &&
                        defaultMotionOutputMode == MotionPhotoOutputMode.EXPERIMENTAL_SINGLE_FILE_MOTION_PHOTO
                    ) {
                        Text(
                            text = stringResource(R.string.motion_output_experimental_hint),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.secondary
                        )
                    }
                }
            }

            // Primary photo download button (Download Selected or Download All)
            val targets = if (selectedPhotos.isNotEmpty()) selectedPhotos else photos
            Button(
                onClick = { onDownloadPhotos(targets, if (motionCount > 0) selectedMotionMode else null) },
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(
                    if (selectedPhotos.isNotEmpty()) {
                        stringResource(R.string.photo_download_selected, selectedPhotos.size)
                    } else {
                        stringResource(R.string.photo_download_all, photos.size)
                    }
                )
            }

            // Background music section (independent download!)
            item.audioTrack?.let { audio ->
                HorizontalDivider()
                Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Icon(Icons.Default.MusicNote, contentDescription = null, modifier = Modifier.size(18.dp))
                            Text(
                                text = "${stringResource(R.string.audio_section_title)} · ${audio.title.ifBlank { unknown }}",
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                        }
                        val metaLine = buildList {
                            if (audio.author.isNotBlank()) add(audio.author)
                            audio.durationMs?.takeIf { it > 0 }?.let { add(UiFormatters.formatDuration(it, unknown)) }
                            if (audio.audioCodec.name != "UNKNOWN") add(audio.audioCodec.displayName)
                            audio.container?.takeIf { it.isNotBlank() }?.let { add(it.uppercase()) }
                            audio.bitrateBps?.takeIf { it > 0 }?.let { add(UiFormatters.formatBitrate(it, unknown)) }
                            audio.fileSizeBytes?.takeIf { it > 0 }?.let { add(UiFormatters.formatFileSize(it, unknown)) }
                        }.joinToString(" · ")
                        if (metaLine.isNotBlank()) {
                            Text(
                                text = metaLine,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            FilledTonalButton(
                                onClick = { onDownloadAudio(audio) },
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text(stringResource(R.string.audio_download))
                            }
                            TextButton(onClick = { onCopyAudioUrl(audio) }) {
                                Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text(stringResource(R.string.action_copy_direct_url))
                            }
                        }
                    }
                }
            }

            // Platform video section (if present) OR clear no-platform-video indicator + optional local composer
            if (item.formats.isNotEmpty() && selectedPlatformVideoFormat != null) {
                HorizontalDivider()
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = onOpenPlatformVideoPicker,
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Default.Tune, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("${stringResource(R.string.action_choose_quality)} (${item.formats.size})")
                    }
                    FilledTonalButton(
                        onClick = onDownloadPlatformVideo,
                        modifier = Modifier.weight(1.1f)
                    ) {
                        Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(stringResource(R.string.action_download_platform_video))
                    }
                }
            } else {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(8.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(Icons.Default.Info, contentDescription = null, modifier = Modifier.size(16.dp))
                        Text(
                            text = stringResource(R.string.photo_no_platform_video_hint),
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                }
            }

            // Explicit optional local slideshow composer button (clearly labeled as local re-encoding)
            OutlinedButton(
                onClick = { onOpenSlideshowComposer(targets) },
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(Icons.Default.MovieCreation, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.slideshow_open_composer))
            }

            // Extra extraction notices (excluding generic no-platform-video already displayed above)
            item.notices
                .filter { it.code != com.hmy0901.yuadl.core.model.ExtractionNoticeCode.PHOTO_POST_NO_PLATFORM_VIDEO }
                .forEach { notice ->
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(8.dp),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(Icons.Default.Info, contentDescription = null, modifier = Modifier.size(16.dp))
                            Text(text = localizeExtractionNotice(notice), style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PhotoLightboxDialog(
    item: MediaItem,
    initialIndex: Int,
    selectedPhotoIds: Set<String>,
    selectedPhotoVariantIds: Map<String, String>,
    defaultMotionDownloadMode: MotionDownloadMode,
    onToggleSelect: (String) -> Unit,
    onSelectVariant: (photoId: String, variantId: String) -> Unit,
    onDownloadSingle: (PhotoAsset, MotionDownloadMode?) -> Unit,
    onCopyPhotoUrl: (ImageVariant) -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val photos = item.photos
    if (photos.isEmpty()) return
    val pagerState = rememberPagerState(
        initialPage = initialIndex.coerceIn(0, photos.lastIndex),
        pageCount = { photos.size }
    )
    val currentPhoto = photos[pagerState.currentPage]
    val isSelected = currentPhoto.id in selectedPhotoIds
    val activeVariant = selectedPhotoVariantIds[currentPhoto.id]?.let { vid ->
        currentPhoto.variants.firstOrNull { it.id == vid }
    } ?: currentPhoto.bestVariant
    val referer = when (item.platform) {
        Platform.WEIBO -> "https://weibo.com/"
        Platform.DOUYIN -> "https://www.douyin.com/"
        Platform.UNKNOWN -> ""
    }
    var playLiveMotion by remember(pagerState.currentPage) { mutableStateOf(currentPhoto.hasMotionVideo) }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = Color.Black
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                // Top bar
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Default.Close, contentDescription = stringResource(R.string.action_back), tint = Color.White)
                    }
                    Text(
                        text = stringResource(R.string.photo_lightbox_counter, pagerState.currentPage + 1, photos.size),
                        color = Color.White,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    IconButton(onClick = { onToggleSelect(currentPhoto.id) }) {
                        Icon(
                            imageVector = if (isSelected) Icons.Default.CheckCircle else Icons.Default.RadioButtonUnchecked,
                            contentDescription = null,
                            tint = if (isSelected) MaterialTheme.colorScheme.primary else Color.White
                        )
                    }
                }

                // Swipeable HorizontalPager (with real Live Photo MP4 & Animated GIF playback!)
                HorizontalPager(
                    state = pagerState,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                ) { page ->
                    val p = photos[page]
                    val pv = selectedPhotoVariantIds[p.id]?.let { vid ->
                        p.variants.firstOrNull { it.id == vid }
                    } ?: p.bestVariant
                    val displayUrl = pv?.url ?: p.previewUrl
                    val isCurrentPage = page == pagerState.currentPage
                    val motionUrl = p.effectiveMotionVideoUrl
                    val motionHeaders = p.bestMotionVariant?.httpHeaders?.takeIf { it.isNotEmpty() }
                        ?: p.livePhotoHeaders.ifEmpty {
                            buildMap {
                                put("User-Agent", YuaHttpClientFactory.MOBILE_SAFARI_UA)
                                if (referer.isNotBlank()) put("Referer", referer)
                            }
                        }

                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        if (isCurrentPage && playLiveMotion && !motionUrl.isNullOrBlank()) {
                            LivePhotoVideoPreviewPlayer(
                                videoUrl = motionUrl,
                                headers = motionHeaders,
                                modifier = Modifier.fillMaxSize()
                            )
                        } else if (isCurrentPage && p.isAnimatedGif && !displayUrl.isNullOrBlank()) {
                            AnimatedGifPreviewPlayer(
                                gifUrl = displayUrl,
                                referer = referer,
                                modifier = Modifier.fillMaxSize()
                            )
                        } else if (!displayUrl.isNullOrBlank()) {
                            val req = remember(displayUrl, referer) {
                                ImageRequest.Builder(context)
                                    .data(displayUrl)
                                    .apply { if (referer.isNotBlank()) addHeader("Referer", referer) }
                                    .crossfade(true)
                                    .build()
                            }
                            AsyncImage(
                                model = req,
                                contentDescription = "#${p.index + 1}",
                                modifier = Modifier.fillMaxSize(),
                                contentScale = ContentScale.Fit
                            )
                        }
                    }
                }

                // Bottom metadata & download controls
                Surface(
                    color = MaterialTheme.colorScheme.surface.copy(alpha = 0.94f),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        if (currentPhoto.hasMotionVideo || currentPhoto.isSingleAnimatedImage || currentPhoto.isMotionUnavailable) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                val motionSummary = when {
                                    currentPhoto.isMotionUnavailable -> currentPhoto.motionUnavailableReason ?: stringResource(R.string.motion_unavailable_badge)
                                    currentPhoto.hasMotionVideo -> {
                                        val bm = currentPhoto.bestMotionVariant
                                        buildList {
                                            add(stringResource(R.string.motion_photo_badge))
                                            bm?.resolutionText?.let { add(it) }
                                            bm?.fps?.let { add("${it.roundToInt()}fps") }
                                            bm?.videoCodec?.takeIf { it.name != "UNKNOWN" }?.let { add(it.displayName) }
                                            bm?.durationMs?.takeIf { it > 0 }?.let { add(UiFormatters.formatDurationPrecise(it, "")) }
                                        }.joinToString(" · ")
                                    }
                                    else -> buildList {
                                        add(stringResource(R.string.motion_animated_badge))
                                        currentPhoto.animationFrameCount?.let { add("${it}f") }
                                        currentPhoto.animationDurationMs?.takeIf { it > 0 }?.let { add(UiFormatters.formatDurationPrecise(it, "")) }
                                    }.joinToString(" · ")
                                }
                                Text(
                                    text = motionSummary,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = if (currentPhoto.isMotionUnavailable) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.weight(1f)
                                )
                                if (currentPhoto.hasMotionVideo) {
                                    FilledTonalButton(onClick = { playLiveMotion = !playLiveMotion }) {
                                        Icon(
                                            if (playLiveMotion) Icons.Default.Pause else Icons.Default.PlayArrow,
                                            contentDescription = null,
                                            modifier = Modifier.size(16.dp)
                                        )
                                        Spacer(Modifier.width(4.dp))
                                        Text(
                                            if (playLiveMotion) stringResource(R.string.motion_lightbox_pause_live)
                                            else stringResource(R.string.motion_lightbox_play_live)
                                        )
                                    }
                                }
                            }
                        }
                        val srcLabel = when (activeVariant?.resolutionSource) {
                            ValueSource.PROBED -> stringResource(R.string.meta_probed)
                            ValueSource.DECLARED -> stringResource(R.string.meta_declared)
                            else -> stringResource(R.string.meta_unknown)
                        }
                        val infoLine = buildList {
                            activeVariant?.resolutionText?.let { add("$it ($srcLabel)") }
                            activeVariant?.format?.uppercase()?.let { add(it) }
                            activeVariant?.fileSizeBytes?.takeIf { it > 0 }?.let {
                                add(UiFormatters.formatFileSize(it, ""))
                            }
                        }.joinToString(" · ")
                        if (infoLine.isNotBlank()) {
                            Text(
                                text = infoLine,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        if (currentPhoto.variants.size > 1) {
                            Text(
                                text = stringResource(R.string.photo_variant_label),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                currentPhoto.variants.forEach { variant ->
                                    FilterChip(
                                        selected = activeVariant?.id == variant.id,
                                        onClick = { onSelectVariant(currentPhoto.id, variant.id) },
                                        label = { Text(variant.label) }
                                    )
                                }
                            }
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            if (activeVariant != null) {
                                OutlinedButton(
                                    onClick = { onCopyPhotoUrl(activeVariant) },
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text(stringResource(R.string.action_copy_direct_url))
                                }
                            }
                            Button(
                                onClick = {
                                    onDownloadSingle(
                                        currentPhoto,
                                        if (currentPhoto.isMotionAsset) defaultMotionDownloadMode else null
                                    )
                                },
                                modifier = Modifier.weight(1.2f)
                            ) {
                                Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text(stringResource(R.string.photo_download_single))
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun LivePhotoVideoPreviewPlayer(
    videoUrl: String,
    headers: Map<String, String>,
    modifier: Modifier = Modifier
) {
    var activeView by remember { mutableStateOf<VideoView?>(null) }
    DisposableEffect(videoUrl) {
        onDispose {
            runCatching { activeView?.stopPlayback() }
            activeView = null
        }
    }
    Box(modifier = modifier, contentAlignment = Alignment.Center) {
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { ctx ->
                VideoView(ctx).apply {
                    activeView = this
                    setOnPreparedListener { mp ->
                        mp.isLooping = true
                        start()
                    }
                    setOnErrorListener { _, _, _ -> true }
                    setVideoURI(Uri.parse(videoUrl), headers)
                }
            },
            update = { view ->
                activeView = view
            }
        )
    }
}

@Composable
private fun AnimatedGifPreviewPlayer(
    gifUrl: String,
    referer: String,
    modifier: Modifier = Modifier
) {
    var sequence by remember(gifUrl) { mutableStateOf<DecodedGifSequence?>(null) }
    var frameIndex by remember(gifUrl) { mutableIntStateOf(0) }

    LaunchedEffect(gifUrl) {
        sequence = withContext(Dispatchers.IO) {
            runCatching {
                val client = YuaHttpClientFactory.createDefaultClient()
                val req = Request.Builder()
                    .url(gifUrl)
                    .header("User-Agent", YuaHttpClientFactory.DESKTOP_CHROME_UA)
                    .apply { if (referer.isNotBlank()) header("Referer", referer) }
                    .get()
                    .build()
                client.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@use null
                    val bytes = resp.body?.bytes() ?: return@use null
                    GifFrameDecoder.decodeBytes(bytes)
                }
            }.getOrNull()
        }
    }

    LaunchedEffect(sequence) {
        val seq = sequence ?: return@LaunchedEffect
        if (seq.frames.size <= 1) return@LaunchedEffect
        var idx = 0
        while (true) {
            frameIndex = idx
            val delayMs = seq.frames[idx].delayMs.coerceIn(30, 2000).toLong()
            delay(delayMs)
            idx = (idx + 1) % seq.frames.size
        }
    }

    val seq = sequence
    if (seq != null && seq.frames.isNotEmpty()) {
        val frame = seq.frames[frameIndex.coerceIn(0, seq.frames.lastIndex)]
        val imageBmp = remember(frame) {
            Bitmap.createBitmap(frame.argbPixels, frame.width, frame.height, Bitmap.Config.ARGB_8888).asImageBitmap()
        }
        Image(
            bitmap = imageBmp,
            contentDescription = null,
            modifier = modifier,
            contentScale = ContentScale.Fit
        )
    } else {
        val context = LocalContext.current
        val req = remember(gifUrl, referer) {
            ImageRequest.Builder(context)
                .data(gifUrl)
                .apply { if (referer.isNotBlank()) addHeader("Referer", referer) }
                .crossfade(true)
                .build()
        }
        AsyncImage(
            model = req,
            contentDescription = null,
            modifier = modifier,
            contentScale = ContentScale.Fit
        )
    }
}

private sealed class LiveEncoderProbeUiState {
    data object Idle : LiveEncoderProbeUiState()
    data object Checking : LiveEncoderProbeUiState()
    data class Verified(val result: RealEncoderProbeResult) : LiveEncoderProbeUiState()
    data class Rejected(val result: RealEncoderProbeResult) : LiveEncoderProbeUiState()
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SlideshowComposerSheetContent(
    item: MediaItem,
    photos: List<PhotoAsset>,
    selectedPhotoVariantIds: Map<String, String>,
    initialFitMode: SlideshowCanvasFitMode,
    initialAutoAspectStrategy: SlideshowAutoAspectStrategy = SlideshowAutoAspectStrategy.SMART_DOMINANT_RATIO,
    encoderCapabilities: DeviceEncoderCapabilities?,
    onFitModeSelected: (SlideshowCanvasFitMode) -> Unit,
    onAutoAspectStrategySelected: (SlideshowAutoAspectStrategy) -> Unit = {},
    onBuildPreviewPlan: (List<PhotoDimension>, SlideshowComposeOptions, Long?, Triple<Int, Int, String>?) -> SlideshowPlan,
    onProbeRealEncoder: suspend (EncoderConstraint, Int, Int, Int, Int) -> RealEncoderProbeResult,
    onStartCompose: (SlideshowComposeOptions) -> Unit,
    onDismiss: () -> Unit
) {
    val unknown = stringResource(R.string.meta_unknown)
    val hevcAvailable = encoderCapabilities?.supportsHevc ?: true
    val hasMotionAssets = remember(photos) { photos.any { it.isMotionAsset } }
    var resolutionPreset by remember { mutableStateOf(SlideshowResolutionPreset.ORIGINAL_MAX) }
    var canvasFitMode by remember(initialFitMode) { mutableStateOf(initialFitMode) }
    var orientation by remember { mutableStateOf(SlideshowCanvasOrientation.AUTO_MATCH_PHOTOS) }
    var autoAspectStrategy by remember(initialAutoAspectStrategy) { mutableStateOf(initialAutoAspectStrategy) }
    var videoCodec by remember(hevcAvailable) {
        mutableStateOf(if (hevcAvailable) SlideshowVideoCodecPreference.HEVC else SlideshowVideoCodecPreference.H264)
    }
    var fps by remember { mutableIntStateOf(30) }
    var bitrateMode by remember { mutableStateOf(SlideshowBitrateMode.AUTO_HIGH) }
    var manualMbps by remember { mutableIntStateOf(24) }
    var secondsPerPhoto by remember { mutableDoubleStateOf(3.0) }
    val hasMusic = item.audioTrack != null
    var musicPolicy by remember(hasMusic) {
        mutableStateOf(
            if (hasMusic) MusicLengthPolicy.MATCH_PHOTOS_TRIM_OR_LOOP else MusicLengthPolicy.NO_AUDIO
        )
    }
    var motionPolicy by remember { mutableStateOf(MotionSlideshowPolicy.LOOP_OR_TRIM_TO_SLIDE_DURATION) }
    var motionAudioPolicy by remember { mutableStateOf(MotionAudioPolicy.MUTE_MOTION_KEEP_BGM) }
    var allowDownscaleFallback by remember { mutableStateOf(false) }
    var approvedFallbackSize by remember { mutableStateOf<Pair<Int, Int>?>(null) }
    var rejectedRealProbeSize by remember { mutableStateOf<Triple<Int, Int, String>?>(null) }
    var probeUiState by remember { mutableStateOf<LiveEncoderProbeUiState>(LiveEncoderProbeUiState.Idle) }

    fun resetApprovalAndProbe() {
        allowDownscaleFallback = false
        approvedFallbackSize = null
        rejectedRealProbeSize = null
    }

    val activeConstraint = remember(encoderCapabilities, videoCodec) {
        encoderCapabilities?.pickFor(videoCodec)
    }
    val maxSliderMbps = remember(activeConstraint) {
        ((activeConstraint?.maxBitrateBps ?: 100_000_000) / 1_000_000).coerceIn(10, 150)
    }

    val photoDims = remember(photos, selectedPhotoVariantIds, motionPolicy) {
        val playMotion = motionPolicy == MotionSlideshowPolicy.LOOP_OR_TRIM_TO_SLIDE_DURATION
        photos.map { p ->
            val v = selectedPhotoVariantIds[p.id]?.let { vid -> p.variants.firstOrNull { it.id == vid } } ?: p.bestVariant
            val bm = if (playMotion && p.motionType == MotionAssetType.LIVE_PHOTO_PAIR) p.bestMotionVariant else null
            if (bm != null && (bm.width ?: 0) > 0 && (bm.height ?: 0) > 0) {
                PhotoDimension(
                    width = bm.width!!.coerceAtLeast(1),
                    height = bm.height!!.coerceAtLeast(1),
                    sourceKind = SlideSourceKind.LIVE_PHOTO_VIDEO
                )
            } else {
                val w = (v?.width ?: p.effectiveWidth ?: 1080).coerceAtLeast(1)
                val h = (v?.height ?: p.effectiveHeight ?: 1440).coerceAtLeast(1)
                val kind = if (playMotion && p.isAnimatedGif) SlideSourceKind.ANIMATED_GIF else SlideSourceKind.STATIC_IMAGE
                PhotoDimension(w, h, sourceKind = kind)
            }
        }
    }

    val currentOptions = remember(
        resolutionPreset, canvasFitMode, orientation, autoAspectStrategy, videoCodec, fps, bitrateMode, manualMbps,
        secondsPerPhoto, musicPolicy, motionPolicy, motionAudioPolicy,
        allowDownscaleFallback, approvedFallbackSize, maxSliderMbps
    ) {
        SlideshowComposeOptions(
            secondsPerPhoto = secondsPerPhoto,
            fps = fps,
            musicPolicy = musicPolicy,
            resolutionPreset = resolutionPreset,
            canvasFitMode = canvasFitMode,
            canvasOrientation = orientation,
            autoAspectStrategy = autoAspectStrategy,
            videoCodec = videoCodec,
            bitrateMode = bitrateMode,
            manualBitrateMbps = manualMbps.coerceIn(5, maxSliderMbps),
            allowDownscaleFallback = allowDownscaleFallback,
            approvedFallbackCanvasWidth = approvedFallbackSize?.first,
            approvedFallbackCanvasHeight = approvedFallbackSize?.second,
            motionPolicy = motionPolicy,
            motionAudioPolicy = motionAudioPolicy
        )
    }

    val previewPlan = remember(photoDims, currentOptions, item.audioTrack?.durationMs, encoderCapabilities, rejectedRealProbeSize) {
        onBuildPreviewPlan(photoDims, currentOptions, item.audioTrack?.durationMs, rejectedRealProbeSize)
    }

    // Real-time async MediaCodec configure/start validation for the currently planned canvas
    LaunchedEffect(
        activeConstraint?.codecName,
        previewPlan.canvasWidth,
        previewPlan.canvasHeight,
        previewPlan.fps,
        previewPlan.videoBitrateBps,
        previewPlan.isBlockedByHardware
    ) {
        val constraint = activeConstraint
        if (constraint == null || previewPlan.isBlockedByHardware) {
            probeUiState = LiveEncoderProbeUiState.Idle
            return@LaunchedEffect
        }
        probeUiState = LiveEncoderProbeUiState.Checking
        val probe = onProbeRealEncoder(
            constraint,
            previewPlan.canvasWidth,
            previewPlan.canvasHeight,
            previewPlan.fps,
            previewPlan.videoBitrateBps
        )
        if (probe.supported) {
            probeUiState = LiveEncoderProbeUiState.Verified(probe)
        } else {
            probeUiState = LiveEncoderProbeUiState.Rejected(probe)
            // Feed rejection back into planner so candidate flow activates without silent downgrade!
            if (rejectedRealProbeSize?.first != probe.width || rejectedRealProbeSize?.second != probe.height) {
                allowDownscaleFallback = false
                approvedFallbackSize = null
                rejectedRealProbeSize = Triple(probe.width, probe.height, "${probe.stage}: ${probe.detail}")
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(
            text = stringResource(R.string.slideshow_sheet_title),
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold
        )
        Surface(
            color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.6f),
            shape = RoundedCornerShape(10.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                modifier = Modifier.padding(10.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.Top
            ) {
                Icon(Icons.Default.Info, contentDescription = null, modifier = Modifier.size(18.dp))
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = stringResource(R.string.slideshow_disclaimer),
                        style = MaterialTheme.typography.bodySmall
                    )
                    Text(
                        text = stringResource(R.string.slideshow_honest_note),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
        Text(
            text = stringResource(R.string.slideshow_photo_scope, photos.size),
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Medium
        )

        // 1. Output Resolution Preset (mutually consistent with Canvas Fit Mode!)
        Text(stringResource(R.string.slideshow_resolution_label), style = MaterialTheme.typography.labelLarge)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            listOf(
                SlideshowResolutionPreset.ORIGINAL_MAX to stringResource(R.string.slideshow_res_original_max),
                SlideshowResolutionPreset.UHD_4K to "4K",
                SlideshowResolutionPreset.QHD_2K to "2K",
                SlideshowResolutionPreset.FHD_1080P to "1080p",
                SlideshowResolutionPreset.HD_720P to "720p"
            ).forEach { (preset, label) ->
                FilterChip(
                    selected = resolutionPreset == preset,
                    onClick = {
                        resolutionPreset = preset
                        canvasFitMode = if (preset == SlideshowResolutionPreset.ORIGINAL_MAX) {
                            initialFitMode.takeIf {
                                it == SlideshowCanvasFitMode.PRESERVE_QUALITY_UNIFIED_DISPLAY ||
                                    it == SlideshowCanvasFitMode.PRESERVE_ORIGINAL_PIXELS
                            } ?: SlideshowCanvasFitMode.PRESERVE_QUALITY_UNIFIED_DISPLAY
                        } else if (canvasFitMode == SlideshowCanvasFitMode.PRESERVE_ORIGINAL_PIXELS ||
                            canvasFitMode == SlideshowCanvasFitMode.PRESERVE_QUALITY_UNIFIED_DISPLAY
                        ) {
                            SlideshowCanvasFitMode.FIT_CANVAS
                        } else {
                            canvasFitMode
                        }
                        resetApprovalAndProbe()
                    },
                    label = { Text(label) }
                )
            }
        }
        if (resolutionPreset != SlideshowResolutionPreset.ORIGINAL_MAX) {
            Text(
                text = stringResource(R.string.slideshow_fixed_preset_rule_note),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        // 2. Canvas Fit Mode (Unified Display Default vs Strict 1:1 vs Fit vs Explicit Fill-Crop)
        Text(stringResource(R.string.slideshow_fit_mode_label), style = MaterialTheme.typography.labelLarge)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            FilterChip(
                selected = canvasFitMode == SlideshowCanvasFitMode.PRESERVE_QUALITY_UNIFIED_DISPLAY,
                onClick = {
                    resolutionPreset = SlideshowResolutionPreset.ORIGINAL_MAX
                    canvasFitMode = SlideshowCanvasFitMode.PRESERVE_QUALITY_UNIFIED_DISPLAY
                    onFitModeSelected(SlideshowCanvasFitMode.PRESERVE_QUALITY_UNIFIED_DISPLAY)
                    resetApprovalAndProbe()
                },
                label = { Text(stringResource(R.string.slideshow_fit_unified_display)) }
            )
            FilterChip(
                selected = canvasFitMode == SlideshowCanvasFitMode.PRESERVE_ORIGINAL_PIXELS,
                onClick = {
                    resolutionPreset = SlideshowResolutionPreset.ORIGINAL_MAX
                    canvasFitMode = SlideshowCanvasFitMode.PRESERVE_ORIGINAL_PIXELS
                    onFitModeSelected(SlideshowCanvasFitMode.PRESERVE_ORIGINAL_PIXELS)
                    resetApprovalAndProbe()
                },
                label = { Text(stringResource(R.string.slideshow_fit_preserve_original)) }
            )
            FilterChip(
                selected = canvasFitMode == SlideshowCanvasFitMode.FIT_CANVAS,
                onClick = {
                    canvasFitMode = SlideshowCanvasFitMode.FIT_CANVAS
                    onFitModeSelected(SlideshowCanvasFitMode.FIT_CANVAS)
                    resetApprovalAndProbe()
                },
                label = { Text(stringResource(R.string.slideshow_fit_canvas)) }
            )
            FilterChip(
                selected = canvasFitMode == SlideshowCanvasFitMode.FILL_CANVAS_CROP,
                onClick = {
                    canvasFitMode = SlideshowCanvasFitMode.FILL_CANVAS_CROP
                    onFitModeSelected(SlideshowCanvasFitMode.FILL_CANVAS_CROP)
                    resetApprovalAndProbe()
                },
                label = { Text(stringResource(R.string.slideshow_fit_fill_crop)) }
            )
        }
        Text(
            text = when (canvasFitMode) {
                SlideshowCanvasFitMode.PRESERVE_QUALITY_UNIFIED_DISPLAY -> stringResource(R.string.slideshow_fit_unified_desc)
                SlideshowCanvasFitMode.PRESERVE_ORIGINAL_PIXELS -> stringResource(R.string.slideshow_fit_preserve_desc)
                SlideshowCanvasFitMode.FIT_CANVAS -> stringResource(R.string.slideshow_fit_canvas_desc)
                SlideshowCanvasFitMode.FILL_CANVAS_CROP -> stringResource(R.string.slideshow_fit_fill_crop_desc)
            },
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        // 3. Canvas Aspect / Orientation
        Text(stringResource(R.string.slideshow_orientation_label), style = MaterialTheme.typography.labelLarge)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            listOf(
                SlideshowCanvasOrientation.AUTO_MATCH_PHOTOS to stringResource(R.string.slideshow_orient_auto),
                SlideshowCanvasOrientation.PORTRAIT_9_16 to "9:16",
                SlideshowCanvasOrientation.PORTRAIT_3_4 to "3:4",
                SlideshowCanvasOrientation.LANDSCAPE_16_9 to "16:9",
                SlideshowCanvasOrientation.LANDSCAPE_3_2 to "3:2",
                SlideshowCanvasOrientation.SQUARE_1_1 to "1:1"
            ).forEach { (orient, label) ->
                FilterChip(
                    selected = orientation == orient,
                    onClick = {
                        orientation = orient
                        resetApprovalAndProbe()
                    },
                    label = { Text(label) }
                )
            }
        }
        if (orientation == SlideshowCanvasOrientation.AUTO_MATCH_PHOTOS &&
            canvasFitMode == SlideshowCanvasFitMode.PRESERVE_ORIGINAL_PIXELS
        ) {
            Text(
                text = stringResource(R.string.slideshow_auto_aspect_1to1_note),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        } else if (orientation == SlideshowCanvasOrientation.AUTO_MATCH_PHOTOS) {
            Text(stringResource(R.string.slideshow_auto_strategy_label), style = MaterialTheme.typography.labelMedium)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                FilterChip(
                    selected = autoAspectStrategy == SlideshowAutoAspectStrategy.SMART_DOMINANT_RATIO,
                    onClick = {
                        autoAspectStrategy = SlideshowAutoAspectStrategy.SMART_DOMINANT_RATIO
                        onAutoAspectStrategySelected(SlideshowAutoAspectStrategy.SMART_DOMINANT_RATIO)
                        resetApprovalAndProbe()
                    },
                    label = { Text(stringResource(R.string.slideshow_auto_strategy_smart)) }
                )
                FilterChip(
                    selected = autoAspectStrategy == SlideshowAutoAspectStrategy.LEGACY_MIN_ENCLOSING,
                    onClick = {
                        autoAspectStrategy = SlideshowAutoAspectStrategy.LEGACY_MIN_ENCLOSING
                        onAutoAspectStrategySelected(SlideshowAutoAspectStrategy.LEGACY_MIN_ENCLOSING)
                        resetApprovalAndProbe()
                    },
                    label = { Text(stringResource(R.string.slideshow_auto_strategy_legacy)) }
                )
            }
            Text(
                text = if (autoAspectStrategy == SlideshowAutoAspectStrategy.SMART_DOMINANT_RATIO) {
                    stringResource(R.string.slideshow_auto_strategy_smart_desc)
                } else {
                    stringResource(R.string.slideshow_auto_strategy_legacy_desc)
                },
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        // 4. Video Codec (Hardware Capability Queried)
        Text(stringResource(R.string.slideshow_codec_label), style = MaterialTheme.typography.labelLarge)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(
                selected = videoCodec == SlideshowVideoCodecPreference.HEVC,
                onClick = {
                    if (hevcAvailable) {
                        videoCodec = SlideshowVideoCodecPreference.HEVC
                        resetApprovalAndProbe()
                    }
                },
                enabled = hevcAvailable,
                label = { Text("HEVC (H.265)") }
            )
            FilterChip(
                selected = videoCodec == SlideshowVideoCodecPreference.H264,
                onClick = {
                    videoCodec = SlideshowVideoCodecPreference.H264
                    resetApprovalAndProbe()
                },
                label = { Text("H.264 (AVC)") }
            )
        }
        if (!hevcAvailable) {
            Text(
                text = stringResource(R.string.slideshow_codec_hevc_unavailable),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.secondary
            )
        }

        // 5. Frame Rate (FPS)
        Text(stringResource(R.string.slideshow_fps_label), style = MaterialTheme.typography.labelLarge)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(24, 30, 60).forEach { f ->
                FilterChip(
                    selected = fps == f,
                    onClick = {
                        fps = f
                        resetApprovalAndProbe()
                    },
                    label = { Text("$f FPS") }
                )
            }
        }

        // 6. Bitrate (Auto High vs Manual clamped to hardware)
        Text(stringResource(R.string.slideshow_bitrate_label), style = MaterialTheme.typography.labelLarge)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(
                selected = bitrateMode == SlideshowBitrateMode.AUTO_HIGH,
                onClick = { bitrateMode = SlideshowBitrateMode.AUTO_HIGH },
                label = { Text(stringResource(R.string.slideshow_bitrate_auto)) }
            )
            FilterChip(
                selected = bitrateMode == SlideshowBitrateMode.MANUAL,
                onClick = { bitrateMode = SlideshowBitrateMode.MANUAL },
                label = { Text(stringResource(R.string.slideshow_bitrate_manual, manualMbps.coerceIn(5, maxSliderMbps))) }
            )
        }
        if (bitrateMode == SlideshowBitrateMode.MANUAL) {
            Slider(
                value = manualMbps.coerceIn(5, maxSliderMbps).toFloat(),
                onValueChange = { manualMbps = it.roundToInt() },
                valueRange = 5f..maxSliderMbps.toFloat()
            )
        }

        // 7. Seconds per photo
        if (musicPolicy != MusicLengthPolicy.MATCH_MUSIC_DURATION) {
            Text(
                text = stringResource(R.string.slideshow_duration_label),
                style = MaterialTheme.typography.labelLarge
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(1.5, 2.0, 3.0, 5.0).forEach { sec ->
                    val label = if (sec % 1.0 == 0.0) sec.toInt().toString() else sec.toString()
                    FilterChip(
                        selected = secondsPerPhoto == sec,
                        onClick = { secondsPerPhoto = sec },
                        label = { Text(stringResource(R.string.slideshow_seconds_option, label)) }
                    )
                }
            }
        }

        // 8. Music length policy
        if (hasMusic) {
            Text(
                text = stringResource(R.string.slideshow_music_policy_label),
                style = MaterialTheme.typography.labelLarge
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                listOf(
                    MusicLengthPolicy.MATCH_PHOTOS_TRIM_OR_LOOP to R.string.slideshow_music_match_photos,
                    MusicLengthPolicy.MATCH_MUSIC_DURATION to R.string.slideshow_music_match_music,
                    MusicLengthPolicy.NO_AUDIO to R.string.slideshow_music_none
                ).forEach { (policy, resId) ->
                    FilterChip(
                        selected = musicPolicy == policy,
                        onClick = { musicPolicy = policy },
                        label = { Text(stringResource(resId)) }
                    )
                }
            }
        }

        // 8b. Motion photos policy (when album contains live/animated photos)
        if (hasMotionAssets) {
            Text(
                text = stringResource(R.string.slideshow_motion_policy_label),
                style = MaterialTheme.typography.labelLarge
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                FilterChip(
                    selected = motionPolicy == MotionSlideshowPolicy.LOOP_OR_TRIM_TO_SLIDE_DURATION,
                    onClick = { motionPolicy = MotionSlideshowPolicy.LOOP_OR_TRIM_TO_SLIDE_DURATION },
                    label = { Text(stringResource(R.string.slideshow_motion_policy_play)) }
                )
                FilterChip(
                    selected = motionPolicy == MotionSlideshowPolicy.USE_STILL_FRAME_ONLY,
                    onClick = { motionPolicy = MotionSlideshowPolicy.USE_STILL_FRAME_ONLY },
                    label = { Text(stringResource(R.string.slideshow_motion_policy_static)) }
                )
            }
            if (motionPolicy == MotionSlideshowPolicy.LOOP_OR_TRIM_TO_SLIDE_DURATION) {
                Text(
                    text = stringResource(R.string.slideshow_motion_audio_label),
                    style = MaterialTheme.typography.labelLarge
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    FilterChip(
                        selected = motionAudioPolicy == MotionAudioPolicy.MUTE_MOTION_KEEP_BGM,
                        onClick = { motionAudioPolicy = MotionAudioPolicy.MUTE_MOTION_KEEP_BGM },
                        label = { Text(stringResource(R.string.slideshow_motion_audio_mute)) }
                    )
                    FilterChip(
                        selected = motionAudioPolicy == MotionAudioPolicy.KEEP_MOTION_AUDIO_WHEN_NO_BGM,
                        onClick = { motionAudioPolicy = MotionAudioPolicy.KEEP_MOTION_AUDIO_WHEN_NO_BGM },
                        label = { Text(stringResource(R.string.slideshow_motion_audio_keep_no_bgm)) }
                    )
                }
            }
        }

        // Live validated hardware preview summary (planned canvas, max source, rendered range, scale/crop, encoder, duration, bitrate & size)
        Surface(
            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f),
            shape = RoundedCornerShape(10.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(10.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                val codecDisplay = if (previewPlan.videoCodec == SlideshowVideoCodecPreference.HEVC) "HEVC" else "H.264"
                Text(
                    text = stringResource(
                        R.string.slideshow_preview_specs,
                        previewPlan.canvasWidth,
                        previewPlan.canvasHeight,
                        codecDisplay,
                        previewPlan.fps,
                        UiFormatters.formatBitrate(previewPlan.videoBitrateBps.toLong(), unknown)
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = stringResource(
                        R.string.slideshow_preview_max_source,
                        previewPlan.maxSourceWidth,
                        previewPlan.maxSourceHeight
                    ),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                previewPlan.autoAspectAnalysis?.let { analysis ->
                    val totalSlots = (analysis.fullBleedSlotCount + analysis.letterboxedSlotCount).coerceAtLeast(1)
                    if (analysis.strategyUsed == SlideshowAutoAspectStrategy.SMART_DOMINANT_RATIO &&
                        canvasFitMode != SlideshowCanvasFitMode.PRESERVE_ORIGINAL_PIXELS
                    ) {
                        Text(
                            text = stringResource(
                                R.string.slideshow_preview_auto_ratio,
                                analysis.selectedLabel,
                                analysis.fullBleedSlotCount,
                                totalSlots,
                                fmtPercent(analysis.avgVisibleAreaRatio)
                            ),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                            fontWeight = FontWeight.Medium
                        )
                    } else if (canvasFitMode != SlideshowCanvasFitMode.PRESERVE_ORIGINAL_PIXELS) {
                        Text(
                            text = stringResource(
                                R.string.slideshow_preview_auto_legacy,
                                fmtPercent(analysis.avgVisibleAreaRatio)
                            ),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    if (analysis.clusters.isNotEmpty()) {
                        val clusterSummary = analysis.clusters.take(4).joinToString(" · ") { c -> "${c.label} (${c.slotCount})" }
                        Text(
                            text = stringResource(R.string.slideshow_preview_auto_clusters, clusterSummary),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Text(
                        text = if (analysis.letterboxedSlotCount == 0) {
                            stringResource(R.string.slideshow_preview_auto_full_bleed_all, totalSlots)
                        } else {
                            stringResource(R.string.slideshow_preview_auto_letterbox_note, analysis.letterboxedSlotCount)
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if ((analysis.isTie || analysis.hasNoClearMajority) &&
                        analysis.strategyUsed == SlideshowAutoAspectStrategy.SMART_DOMINANT_RATIO &&
                        canvasFitMode != SlideshowCanvasFitMode.PRESERVE_ORIGINAL_PIXELS
                    ) {
                        val quickOptions = analysis.recommendedCandidates.filter { it.orientationPreset != null }.take(4)
                        if (quickOptions.size > 1) {
                            Text(
                                text = stringResource(R.string.slideshow_preview_auto_tie_hint),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.secondary
                            )
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                quickOptions.forEach { cand ->
                                    FilterChip(
                                        selected = false,
                                        onClick = {
                                            cand.orientationPreset?.let { preset ->
                                                orientation = preset
                                                resetApprovalAndProbe()
                                            }
                                        },
                                        label = {
                                            Text(
                                                "${cand.label} (${cand.matchingSlotCount}/${cand.totalSlotCount} · ${fmtPercent(cand.avgVisibleAreaRatio)})",
                                                style = MaterialTheme.typography.labelSmall
                                            )
                                        }
                                    )
                                }
                            }
                        }
                    }
                }
                val renderedText = if (previewPlan.minRenderedWidth == previewPlan.maxRenderedWidth &&
                    previewPlan.minRenderedHeight == previewPlan.maxRenderedHeight
                ) {
                    stringResource(
                        R.string.slideshow_preview_rendered_single,
                        previewPlan.minRenderedWidth,
                        previewPlan.minRenderedHeight
                    )
                } else {
                    stringResource(
                        R.string.slideshow_preview_rendered_range,
                        previewPlan.minRenderedWidth,
                        previewPlan.minRenderedHeight,
                        previewPlan.maxRenderedWidth,
                        previewPlan.maxRenderedHeight
                    )
                }
                Text(
                    text = renderedText,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                val scaleText = when {
                    previewPlan.allExact1To1 -> stringResource(R.string.slideshow_preview_scale_1to1)
                    previewPlan.allOriginalResolutionPreserved && previewPlan.anyScaledUp -> stringResource(
                        R.string.slideshow_preview_scale_unified_upscaled,
                        String.format(Locale.US, "%.2fx", previewPlan.minEffectiveScale),
                        String.format(Locale.US, "%.2fx", previewPlan.maxEffectiveScale)
                    )
                    previewPlan.anyCropped -> stringResource(
                        R.string.slideshow_preview_scale_cropped,
                        fmtPercent(previewPlan.minEffectiveScale),
                        fmtPercent(previewPlan.minPixelRetentionRatio)
                    )
                    else -> stringResource(
                        R.string.slideshow_preview_scale_scaled,
                        fmtPercent(previewPlan.minEffectiveScale),
                        fmtPercent(previewPlan.maxEffectiveScale),
                        fmtPercent(previewPlan.minPixelRetentionRatio)
                    )
                }
                Text(
                    text = scaleText,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (previewPlan.allOriginalResolutionPreserved) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    fontWeight = if (previewPlan.allOriginalResolutionPreserved) FontWeight.Medium else FontWeight.Normal
                )
                val hwTag = when {
                    activeConstraint == null -> ""
                    activeConstraint.isHardwareAccelerated -> " (${stringResource(R.string.slideshow_encoder_hw_tag)})"
                    else -> " (${stringResource(R.string.slideshow_encoder_sw_tag)})"
                }
                Text(
                    text = stringResource(
                        R.string.slideshow_preview_encoder,
                        "${activeConstraint?.codecName ?: codecDisplay}$hwTag",
                        UiFormatters.formatFileSize(previewPlan.estimatedFileSizeBytes, unknown)
                    ),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                val glLimits = encoderCapabilities?.glLimits
                if (glLimits != null && glLimits.probed) {
                    Text(
                        text = stringResource(
                            R.string.slideshow_preview_gl_limits,
                            glLimits.maxTextureSize,
                            glLimits.maxViewportWidth,
                            glLimits.maxViewportHeight
                        ),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                when (val ps = probeUiState) {
                    is LiveEncoderProbeUiState.Checking -> Text(
                        text = stringResource(R.string.slideshow_preview_probe_checking),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.secondary
                    )
                    is LiveEncoderProbeUiState.Verified -> Text(
                        text = stringResource(R.string.slideshow_preview_probe_passed),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                    is LiveEncoderProbeUiState.Rejected -> Text(
                        text = stringResource(R.string.slideshow_preview_probe_rejected, ps.result.detail),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.error
                    )
                    LiveEncoderProbeUiState.Idle -> Unit
                }
                Text(
                    text = stringResource(
                        R.string.slideshow_estimated_duration,
                        UiFormatters.formatDurationPrecise(previewPlan.totalDurationMs, unknown)
                    ),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        // Approved downscale consent banner (when user explicitly selected a fallback candidate)
        if (previewPlan.usedApprovedDownscaleFallback) {
            Surface(
                color = MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.75f),
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = stringResource(
                            R.string.slideshow_approved_downscale_banner,
                            "${previewPlan.requestedCanvasWidth}x${previewPlan.requestedCanvasHeight}",
                            "${previewPlan.canvasWidth}x${previewPlan.canvasHeight}",
                            fmtPercent(previewPlan.minEffectiveScale),
                            fmtPercent(previewPlan.minPixelRetentionRatio)
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.Medium
                    )
                    TextButton(onClick = { resetApprovalAndProbe() }) {
                        Text(stringResource(R.string.slideshow_revoke_downscale_approval))
                    }
                }
            }
        }

        // Non-silent hardware unsupported block + alternatives + capability-checked downscale candidates
        val block = previewPlan.blockInfo
        if (previewPlan.isBlockedByHardware && block != null) {
            Surface(
                color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.55f),
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Icon(Icons.Default.Warning, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.error)
                        Text(
                            text = stringResource(R.string.slideshow_block_title),
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                    Text(
                        text = stringResource(
                            R.string.slideshow_block_requested_size,
                            "${block.requestedCanvasWidth}x${block.requestedCanvasHeight}",
                            localizeUnsupportedReason(block.reason)
                        ),
                        style = MaterialTheme.typography.bodySmall
                    )
                    if (block.detail.isNotBlank()) {
                        Text(
                            text = block.detail,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }

                    // Beta.9: Prioritize quality-preserving hardware-supported ratio/strategy alternatives BEFORE downscale!
                    val ratioAlts = block.qualityPreservingRatioAlternatives.filter {
                        it.hardwareSupported && (it.orientationPreset != null || it.isLegacyMinEnclosing)
                    }
                    if (ratioAlts.isNotEmpty()) {
                        Text(
                            text = stringResource(R.string.slideshow_block_keep_quality_ratio_suggestions),
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            ratioAlts.take(3).forEach { alt ->
                                FilledTonalButton(
                                    onClick = {
                                        if (alt.isLegacyMinEnclosing) {
                                            orientation = SlideshowCanvasOrientation.AUTO_MATCH_PHOTOS
                                            autoAspectStrategy = SlideshowAutoAspectStrategy.LEGACY_MIN_ENCLOSING
                                            onAutoAspectStrategySelected(SlideshowAutoAspectStrategy.LEGACY_MIN_ENCLOSING)
                                        } else {
                                            alt.orientationPreset?.let { orientation = it }
                                        }
                                        resetApprovalAndProbe()
                                    },
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Text(
                                        text = if (alt.isLegacyMinEnclosing) {
                                            stringResource(
                                                R.string.slideshow_block_switch_legacy_auto,
                                                alt.canvasWidth.toInt(),
                                                alt.canvasHeight.toInt()
                                            )
                                        } else {
                                            stringResource(
                                                R.string.slideshow_block_switch_ratio_alt,
                                                alt.label,
                                                alt.canvasWidth.toInt(),
                                                alt.canvasHeight.toInt(),
                                                fmtPercent(alt.avgVisibleAreaRatio)
                                            )
                                        },
                                        style = MaterialTheme.typography.labelSmall
                                    )
                                }
                            }
                        }
                    }

                    // 1:1 preserving alternatives (Auto aspect / lower FPS / other codec)
                    if (block.autoAspectCanvasIfSupported != null ||
                        block.suggestedLowerFps != null ||
                        block.suggestedOtherCodec != null
                    ) {
                        Text(
                            text = stringResource(R.string.slideshow_block_keep_1to1_suggestions),
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold
                        )
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            block.autoAspectCanvasIfSupported?.let { (aw, ah) ->
                                FilledTonalButton(
                                    onClick = {
                                        orientation = SlideshowCanvasOrientation.AUTO_MATCH_PHOTOS
                                        resetApprovalAndProbe()
                                    }
                                ) {
                                    Text(stringResource(R.string.slideshow_block_switch_auto_aspect, aw, ah))
                                }
                            }
                            block.suggestedLowerFps?.let { lowerFps ->
                                FilledTonalButton(
                                    onClick = {
                                        fps = lowerFps
                                        resetApprovalAndProbe()
                                    }
                                ) {
                                    Text(stringResource(R.string.slideshow_block_switch_fps, lowerFps))
                                }
                            }
                            block.suggestedOtherCodec?.let { altCodec ->
                                FilledTonalButton(
                                    onClick = {
                                        videoCodec = altCodec
                                        resetApprovalAndProbe()
                                    }
                                ) {
                                    val cName = if (altCodec == SlideshowVideoCodecPreference.HEVC) "HEVC" else "H.264"
                                    Text(stringResource(R.string.slideshow_block_switch_codec, cName))
                                }
                            }
                        }
                    }

                    // Explicit-consent downscale candidates
                    if (block.candidates.isNotEmpty()) {
                        Text(
                            text = stringResource(R.string.slideshow_block_candidates_title),
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold
                        )
                        block.candidates.forEach { cand ->
                            OutlinedButton(
                                onClick = {
                                    allowDownscaleFallback = true
                                    approvedFallbackSize = cand.canvasWidth to cand.canvasHeight
                                },
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(
                                    text = stringResource(
                                        R.string.slideshow_block_candidate_item,
                                        cand.canvasWidth,
                                        cand.canvasHeight,
                                        fmtPercent(cand.minEffectiveScale),
                                        fmtPercent(cand.minPixelRetentionRatio),
                                        UiFormatters.formatFileSize(cand.estimatedFileSizeBytes, unknown)
                                    ),
                                    style = MaterialTheme.typography.labelSmall
                                )
                            }
                        }
                        Text(
                            text = stringResource(R.string.slideshow_block_candidate_disclaimer),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    } else {
                        Text(
                            text = stringResource(R.string.slideshow_block_no_candidates),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                }
            }
        }

        // Explicit non-silent adjustment notices (non-blocking)
        val nonBlockAdjustments = previewPlan.adjustments.filter {
            it.code != com.hmy0901.yuadl.core.media.PlanAdjustmentCode.CANVAS_BLOCKED_HARDWARE_UNSUPPORTED &&
                it.code != com.hmy0901.yuadl.core.media.PlanAdjustmentCode.USER_APPROVED_DOWNSCALE_FALLBACK
        }
        if (nonBlockAdjustments.isNotEmpty()) {
            Surface(
                color = MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.65f),
                shape = RoundedCornerShape(8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(8.dp),
                    verticalArrangement = Arrangement.spacedBy(3.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        Icon(Icons.Default.Warning, null, Modifier.size(16.dp))
                        Text(
                            text = stringResource(R.string.slideshow_adjustment_prefix),
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                    nonBlockAdjustments.forEach { adj ->
                        Text(
                            text = "• ${adj.requested} → ${adj.actual} (${adj.code.name})",
                            style = MaterialTheme.typography.labelSmall
                        )
                    }
                }
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedButton(
                onClick = onDismiss,
                modifier = Modifier.weight(1f)
            ) {
                Text(stringResource(R.string.action_cancel))
            }
            Button(
                onClick = { onStartCompose(currentOptions) },
                enabled = !previewPlan.isBlockedByHardware && probeUiState !is LiveEncoderProbeUiState.Checking,
                modifier = Modifier.weight(1.4f)
            ) {
                Icon(Icons.Default.MovieCreation, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.slideshow_start_action))
            }
        }
    }
}

@Composable
private fun localizeUnsupportedReason(reason: SizeUnsupportedReason): String = when (reason) {
    SizeUnsupportedReason.EXCEEDS_WIDTH_RANGE -> stringResource(R.string.slideshow_block_reason_width)
    SizeUnsupportedReason.EXCEEDS_HEIGHT_RANGE -> stringResource(R.string.slideshow_block_reason_height)
    SizeUnsupportedReason.ALIGNMENT_MISMATCH -> stringResource(R.string.slideshow_block_reason_alignment)
    SizeUnsupportedReason.EXCEEDS_SIZE_OR_RATE_LIMIT -> stringResource(R.string.slideshow_block_reason_rate)
    SizeUnsupportedReason.EXCEEDS_GL_VIEWPORT_LIMIT -> stringResource(R.string.slideshow_block_reason_gl)
    SizeUnsupportedReason.DIMENSION_OVERFLOW -> stringResource(R.string.slideshow_block_reason_overflow)
    SizeUnsupportedReason.CODEC_CONFIGURE_REJECTED -> stringResource(R.string.slideshow_block_reason_configure)
    else -> stringResource(R.string.slideshow_block_reason_generic)
}

private fun fmtPercent(ratio: Double): String = String.format(Locale.US, "%.1f%%", ratio * 100.0)

@Composable
private fun NotePill(text: String, primary: Boolean) {
    Surface(
        color = if (primary) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.secondaryContainer,
        shape = RoundedCornerShape(6.dp)
    ) {
        Text(
            text = text,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
            style = MaterialTheme.typography.labelSmall,
            color = if (primary) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSecondaryContainer
        )
    }
}
