package com.hmy0901.yuadl.ui.screens

import androidx.compose.foundation.BorderStroke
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
import androidx.compose.material.icons.filled.PhotoLibrary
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
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.hmy0901.yuadl.R
import com.hmy0901.yuadl.core.media.PhotoDimension
import com.hmy0901.yuadl.core.media.SlideshowPlanCalculator
import com.hmy0901.yuadl.core.model.AudioAsset
import com.hmy0901.yuadl.core.model.AuthContext
import com.hmy0901.yuadl.core.model.ImageVariant
import com.hmy0901.yuadl.core.model.MediaFormat
import com.hmy0901.yuadl.core.model.MediaItem
import com.hmy0901.yuadl.core.model.MusicLengthPolicy
import com.hmy0901.yuadl.core.model.PhotoAsset
import com.hmy0901.yuadl.core.model.Platform
import com.hmy0901.yuadl.core.model.SlideshowBitrateMode
import com.hmy0901.yuadl.core.model.SlideshowCanvasOrientation
import com.hmy0901.yuadl.core.model.SlideshowComposeOptions
import com.hmy0901.yuadl.core.model.SlideshowResolutionPreset
import com.hmy0901.yuadl.core.model.SlideshowVideoCodecPreference
import com.hmy0901.yuadl.core.model.ValueSource
import com.hmy0901.yuadl.media.DeviceEncoderCapabilities
import com.hmy0901.yuadl.ui.components.UiFormatters
import kotlin.math.roundToInt

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PhotoNoteCard(
    item: MediaItem,
    selectedPhotoIds: Set<String>,
    selectedPhotoVariantIds: Map<String, String>,
    selectedPlatformVideoFormat: MediaFormat?,
    onTogglePhotoSelect: (String) -> Unit,
    onSelectAllPhotos: () -> Unit,
    onClearPhotoSelection: () -> Unit,
    onOpenPhotoPreview: (Int) -> Unit,
    onDownloadPhotos: (List<PhotoAsset>) -> Unit,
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
                                // Original / GIF badge bottom-start
                                if (activeVariant?.isUnresizedOriginal == true || photo.isAnimatedGif) {
                                    Surface(
                                        color = MaterialTheme.colorScheme.primary.copy(alpha = 0.85f),
                                        shape = RoundedCornerShape(4.dp),
                                        modifier = Modifier
                                            .align(Alignment.BottomStart)
                                            .padding(4.dp)
                                    ) {
                                        Text(
                                            text = if (photo.isAnimatedGif) "GIF" else stringResource(R.string.media_badge_original_photo),
                                            color = MaterialTheme.colorScheme.onPrimary,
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

            // Primary photo download button (Download Selected or Download All)
            val targets = if (selectedPhotos.isNotEmpty()) selectedPhotos else photos
            Button(
                onClick = { onDownloadPhotos(targets) },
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
    onToggleSelect: (String) -> Unit,
    onSelectVariant: (photoId: String, variantId: String) -> Unit,
    onDownloadSingle: (PhotoAsset) -> Unit,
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

                // Swipeable HorizontalPager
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
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        if (!displayUrl.isNullOrBlank()) {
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
                                onClick = { onDownloadSingle(currentPhoto) },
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

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SlideshowComposerSheetContent(
    item: MediaItem,
    photos: List<PhotoAsset>,
    encoderCapabilities: DeviceEncoderCapabilities?,
    onStartCompose: (SlideshowComposeOptions) -> Unit,
    onDismiss: () -> Unit
) {
    val unknown = stringResource(R.string.meta_unknown)
    val hevcAvailable = encoderCapabilities?.supportsHevc ?: true
    var resolutionPreset by remember { mutableStateOf(SlideshowResolutionPreset.ORIGINAL_MAX) }
    var orientation by remember { mutableStateOf(SlideshowCanvasOrientation.AUTO_MATCH_PHOTOS) }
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

    val activeConstraint = remember(encoderCapabilities, videoCodec) {
        encoderCapabilities?.pickFor(videoCodec)
    }
    val maxSliderMbps = remember(activeConstraint) {
        val hwMax = ((activeConstraint?.maxBitrateBps ?: 100_000_000) / 1_000_000).coerceIn(10, 100)
        hwMax
    }

    val currentOptions = remember(
        resolutionPreset, orientation, videoCodec, fps, bitrateMode, manualMbps, secondsPerPhoto, musicPolicy
    ) {
        SlideshowComposeOptions(
            secondsPerPhoto = secondsPerPhoto,
            fps = fps,
            musicPolicy = musicPolicy,
            resolutionPreset = resolutionPreset,
            canvasOrientation = orientation,
            videoCodec = videoCodec,
            bitrateMode = bitrateMode,
            manualBitrateMbps = manualMbps.coerceIn(5, maxSliderMbps)
        )
    }

    val previewPlan = remember(photos, currentOptions, item.audioTrack?.durationMs, activeConstraint) {
        val dims = photos.map { PhotoDimension(it.effectiveWidth ?: 1080, it.effectiveHeight ?: 1440) }
        SlideshowPlanCalculator.buildPlan(
            photoDimensions = dims,
            options = currentOptions,
            audioDurationMs = item.audioTrack?.durationMs,
            encoderConstraint = activeConstraint
        )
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

        // 1. Output Resolution Preset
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
                    onClick = { resolutionPreset = preset },
                    label = { Text(label) }
                )
            }
        }

        // 2. Canvas Aspect / Orientation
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
                    onClick = { orientation = orient },
                    label = { Text(label) }
                )
            }
        }

        // 3. Video Codec (Hardware Capability Queried)
        Text(stringResource(R.string.slideshow_codec_label), style = MaterialTheme.typography.labelLarge)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(
                selected = videoCodec == SlideshowVideoCodecPreference.HEVC,
                onClick = { if (hevcAvailable) videoCodec = SlideshowVideoCodecPreference.HEVC },
                enabled = hevcAvailable,
                label = { Text("HEVC (H.265)") }
            )
            FilterChip(
                selected = videoCodec == SlideshowVideoCodecPreference.H264,
                onClick = { videoCodec = SlideshowVideoCodecPreference.H264 },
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

        // 4. Frame Rate (FPS)
        Text(stringResource(R.string.slideshow_fps_label), style = MaterialTheme.typography.labelLarge)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(24, 30, 60).forEach { f ->
                FilterChip(
                    selected = fps == f,
                    onClick = { fps = f },
                    label = { Text("$f FPS") }
                )
            }
        }

        // 5. Bitrate (Auto High vs Manual 5..100 Mbps clamped to hardware)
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

        // 6. Seconds per photo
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

        // 7. Music length policy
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

        // Live validated hardware preview summary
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
                        R.string.slideshow_preview_encoder,
                        activeConstraint?.codecName ?: codecDisplay,
                        UiFormatters.formatFileSize(previewPlan.estimatedFileSizeBytes, unknown)
                    ),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    text = stringResource(
                        R.string.slideshow_estimated_duration,
                        UiFormatters.formatDuration(previewPlan.totalDurationMs, unknown)
                    ),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        // Explicit non-silent hardware adjustment warnings
        if (previewPlan.adjustments.isNotEmpty()) {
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
                    previewPlan.adjustments.forEach { adj ->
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
