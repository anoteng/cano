package no.noteng.cano.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.FileProvider
import coil.compose.AsyncImage
import no.noteng.cano.R
import no.noteng.cano.data.Commons
import no.noteng.cano.data.CommonsImage
import no.noteng.cano.format.ImageDto
import java.io.File

/** Images the AI named on Wikimedia Commons, with author and licence as the licence requires. */
@Composable
fun CommonsImages(images: List<ImageDto>) {
    val urls = images.mapNotNull { it.url }.filter { Commons.fileTitle(it) != null }.take(6)
    if (urls.isEmpty()) return
    val resolved = remember(urls) { mutableStateMapOf<String, CommonsImage?>() }
    LaunchedEffect(urls) { urls.forEach { u -> resolved[u] = Commons.lookup(u) } }
    val shown = urls.mapNotNull { u -> resolved[u]?.let { u to it } }
    if (shown.isEmpty()) return
    val context = LocalContext.current
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        shown.forEach { (url, img) ->
            val caption = images.firstOrNull { it.url == url }?.caption
            Column(Modifier.width(280.dp)) {
                AsyncImage(
                    model = img.thumbUrl,
                    contentDescription = caption,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxWidth().height(180.dp).clip(RoundedCornerShape(12.dp))
                        .clickable { openUrl(context, img.pageUrl) },
                )
                Text(
                    listOfNotNull(caption, listOfNotNull(img.author, img.license).joinToString(", ").ifEmpty { null })
                        .joinToString(" · ") + " · Wikimedia Commons",
                    style = MaterialTheme.typography.labelSmall,
                    maxLines = 2,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 2.dp).clickable { openUrl(context, img.pageUrl) },
                )
            }
        }
    }
}

/** The travellers' own photos of an item, with buttons to take or pick more. */
@Composable
fun PhotoSection(photos: List<PhotoUi>, error: String?, onAdd: (Uri) -> Unit, onDelete: (String) -> Unit) {
    val context = LocalContext.current
    var cameraUri by rememberSaveable { mutableStateOf<String?>(null) }
    var open by remember { mutableStateOf<PhotoUi?>(null) }

    val takePicture = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
        val uri = cameraUri?.let(Uri::parse)
        if (ok && uri != null) onAdd(uri)
    }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(10)) { uris ->
        uris.forEach(onAdd)
    }

    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(R.string.photos), style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
        IconButton(onClick = {
            val dir = File(context.cacheDir, "camera").apply { mkdirs() }
            val file = File(dir, "capture-${System.currentTimeMillis()}.jpg")
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", file)
            cameraUri = uri.toString()
            takePicture.launch(uri)
        }) { Icon(Icons.Outlined.PhotoCamera, stringResource(R.string.take_photo)) }
        IconButton(onClick = {
            pick.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
        }) { Icon(Icons.Outlined.AddPhotoAlternate, stringResource(R.string.add_photos)) }
    }
    val ready = photos.filter { it.file != null }
    val waiting = photos.size - ready.size
    if (ready.isEmpty() && waiting == 0) {
        Text(stringResource(R.string.no_photos), style = MaterialTheme.typography.bodySmall)
    }
    if (ready.isNotEmpty()) {
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ready.forEach { p ->
                Column(Modifier.width(120.dp)) {
                    AsyncImage(
                        model = p.file,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.size(120.dp).clip(RoundedCornerShape(10.dp)).clickable { open = p },
                    )
                    p.author?.let { a -> Text(a, style = MaterialTheme.typography.labelSmall, maxLines = 1) }
                }
            }
        }
    }
    if (waiting > 0) Text(stringResource(R.string.photos_downloading, waiting), style = MaterialTheme.typography.bodySmall)
    error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }

    open?.let { p ->
        Dialog(onDismissRequest = { open = null }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
            Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.scrim) {
                Box {
                    AsyncImage(
                        model = p.file,
                        contentDescription = null,
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.fillMaxSize().clickable { open = null },
                    )
                    Row(Modifier.align(Alignment.BottomCenter).padding(24.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        if (p.canDelete) {
                            FilledTonalButton(onClick = { onDelete(p.photo.id); open = null }) {
                                Icon(Icons.Outlined.Delete, null); Spacer(Modifier.width(6.dp))
                                Text(stringResource(R.string.delete_photo))
                            }
                        }
                        FilledTonalButton(onClick = { open = null }) { Text(stringResource(R.string.close)) }
                    }
                }
            }
        }
    }
}
