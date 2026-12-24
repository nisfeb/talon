package io.nisfeb.talon.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import io.nisfeb.talon.data.AppDatabase
import io.nisfeb.talon.ui.ReactionPalette

/**
 * The desktop menu's reactions: six, then the emoji browser, on one line.
 * Six 32 dp targets and the 28 dp browser are 220 dp, inside the menu's
 * width, so the last never wraps. The chat's menu and the thread's both
 * draw it as the header of [DesktopMenuBody]. The phone has [TouchReactions].
 */
@Composable
internal fun QuickReactions(db: AppDatabase, onPick: (String) -> Unit, onBrowse: () -> Unit) {
    Row(
        modifier = Modifier.padding(horizontal = 2.dp),
        horizontalArrangement = Arrangement.spacedBy(0.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        rememberSuggestedReactions(db, 6).forEach { code ->
            Box(
                Modifier.size(32.dp).clip(RoundedCornerShape(8.dp)).clickable { onPick(code) },
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    ReactionPalette.display(code),
                    fontFamily = io.nisfeb.talon.ui.EmojiFontFamily,
                    style = MaterialTheme.typography.titleMedium,
                )
            }
        }
        io.nisfeb.talon.ui.IconButton(tip = "Browse emojis", onClick = onBrowse, modifier = Modifier.size(28.dp)) {
            Icon(Icons.Filled.Search, contentDescription = "Browse emojis", modifier = Modifier.size(16.dp))
        }
    }
}
