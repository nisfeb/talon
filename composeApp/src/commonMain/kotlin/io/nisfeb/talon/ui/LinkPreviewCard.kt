package io.nisfeb.talon.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import io.nisfeb.talon.urbit.LinkPreviewCache

/**
 * Card attached to a message showing the first URL's OpenGraph metadata.
 * Renders nothing while loading and nothing when the URL has no OG tags,
 * so plain-link messages stay visually clean.
 */
@Composable
fun LinkPreviewCard(
    url: String,
    http: io.ktor.client.HttpClient,
    onOpen: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    var preview by remember(url) { mutableStateOf<LinkPreviewCache.Preview?>(null) }

    LaunchedEffect(url) {
        preview = LinkPreviewCache.await(http, url)
    }

    val p = preview ?: return
    Row(
        modifier = modifier
            .fillMaxWidth()
            .widthIn(max = 360.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .clickable { onOpen(p.url) }
            .padding(8.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.Top,
    ) {
        if (!p.imageUrl.isNullOrBlank()) {
            AsyncImage(
                model = p.imageUrl,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                filterQuality = androidx.compose.ui.graphics.FilterQuality.High,
                modifier = Modifier
                    .widthIn(max = 96.dp)
                    .height(72.dp)
                    .clip(RoundedCornerShape(6.dp)),
            )
        }
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                p.domain,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (!p.title.isNullOrBlank()) {
                Text(
                    p.title,
                    style = MaterialTheme.typography.bodyMedium
                        .copy(fontWeight = FontWeight.SemiBold),
                    maxLines = 2,
                )
            }
            if (!p.description.isNullOrBlank()) {
                Text(
                    p.description,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                )
            }
        }
    }
}

/**
 * The first URL in [parts] that the story doesn't already preview
 * itself — the one the client-side [LinkPreviewCard] should render.
 *
 * Tlon's server enriches some links into a `block.link`
 * ([io.nisfeb.talon.urbit.StoryPart.LinkPreview]) that the story
 * renderer already shows inline. The client card must skip those, or a
 * server-previewed URL renders TWO previews — the story's plus the
 * card below it. URLs with no server preview still get a card. Returns
 * null when there's nothing left to preview.
 */
fun firstLinkUrl(parts: List<io.nisfeb.talon.urbit.StoryPart>): String? {
    // URLs the story already previews. Trailing slash normalized so the
    // server's echoed url and the typed url match (`example.com/` vs
    // `example.com`).
    val previewed = parts.asSequence()
        .filterIsInstance<io.nisfeb.talon.urbit.StoryPart.LinkPreview>()
        .mapTo(HashSet()) { it.url.trimEnd('/') }
    for (p in parts) {
        if (p is io.nisfeb.talon.urbit.StoryPart.Text) {
            val anns = p.text.getStringAnnotations(
                tag = io.nisfeb.talon.urbit.URL_TAG,
                start = 0,
                end = p.text.length,
            )
            for (ann in anns) {
                // urb:// links get their own unfurl card (firstUrbUrl);
                // don't feed them to the OpenGraph previewer.
                if (ann.item.startsWith(io.nisfeb.talon.urbit.UrbLink.SCHEME)) continue
                // Furum's own card reads it through the ship (firstFurumLink).
                if (io.nisfeb.talon.urbit.FurumLink.parse(ann.item) != null) continue
                if (ann.item.trimEnd('/') !in previewed) return ann.item
            }
        }
    }
    return null
}

/**
 * The URL a gallery post should fetch its own preview for: a link
 * block whose `meta` came back empty (every Talon post until now, and
 * sites that block the poster's fetch), or a legacy inline link from
 * before Tlon adopted the link block. Null when the story already
 * carries a usable preview or has no URL at all.
 */
fun galleryPreviewUrl(parts: List<io.nisfeb.talon.urbit.StoryPart>): String? {
    val link = parts.firstOrNull { it is io.nisfeb.talon.urbit.StoryPart.LinkPreview }
        as? io.nisfeb.talon.urbit.StoryPart.LinkPreview
    if (link != null) {
        return if (link.title.isNullOrBlank() && link.imageUrl.isNullOrBlank()) link.url else null
    }
    return firstLinkUrl(parts)
}

/** The first urb:// link in [parts], for the [UrbUnfurlCard]. */
fun firstUrbUrl(parts: List<io.nisfeb.talon.urbit.StoryPart>): String? {
    for (p in parts) {
        if (p is io.nisfeb.talon.urbit.StoryPart.Text) {
            val anns = p.text.getStringAnnotations(
                tag = io.nisfeb.talon.urbit.URL_TAG,
                start = 0,
                end = p.text.length,
            )
            for (ann in anns) {
                // A Glurff is not a page lattice could preview.
                if (io.nisfeb.talon.urbit.GlurffLink.parse(ann.item) != null) continue
                if (ann.item.startsWith(io.nisfeb.talon.urbit.UrbLink.SCHEME)) return ann.item
            }
        }
    }
    return null
}

/** The first furum board or post in [parts], a page URL or the f/ shorthand, for the [FurumCard]. */
fun firstFurumLink(parts: List<io.nisfeb.talon.urbit.StoryPart>): String? =
    parts.asSequence()
        .filterIsInstance<io.nisfeb.talon.urbit.StoryPart.Text>()
        .flatMap { p -> p.text.getStringAnnotations(tag = io.nisfeb.talon.urbit.URL_TAG, start = 0, end = p.text.length).asSequence() }
        .map { it.item }
        .firstOrNull { io.nisfeb.talon.urbit.FurumLink.parse(it) != null }
