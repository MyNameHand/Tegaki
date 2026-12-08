package eu.kanade.presentation.reader

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.asMangaCover

/**
 * Tegaki: the manga's cover, shown when a foldable is folded shut mid-chapter and the reader carries
 * on on the outer screen, so the closed phone looks like a closed book. Tapping opens it again at
 * the same page.
 */
@Composable
fun FoldCover(
    visible: Boolean,
    manga: Manga?,
    onOpen: () -> Unit,
) {
    AnimatedVisibility(
        visible = visible && manga != null,
        enter = fadeIn(),
        exit = fadeOut(),
    ) {
        val cover = manga?.asMangaCover() ?: return@AnimatedVisibility
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black)
                .clickable(interactionSource = null, indication = null, onClick = onOpen),
            contentAlignment = Alignment.Center,
        ) {
            // The outer screen is far narrower than a cover, so the cover itself fills it blurred
            // behind, and sits whole on top.
            AsyncImage(
                model = cover,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .fillMaxSize()
                    .blur(32.dp)
                    .alpha(0.45f),
            )
            AsyncImage(
                model = cover,
                contentDescription = manga.title,
                contentScale = ContentScale.Fit,
                modifier = Modifier
                    .systemBarsPadding()
                    .padding(20.dp)
                    .clip(RoundedCornerShape(6.dp)),
            )
        }
    }
}
