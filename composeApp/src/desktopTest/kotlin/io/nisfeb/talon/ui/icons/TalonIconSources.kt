package io.nisfeb.talon.ui.icons

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.automirrored.filled.Logout
import androidx.compose.material.icons.automirrored.filled.Forward
import androidx.compose.material.icons.automirrored.filled.Reply
import androidx.compose.material.icons.automirrored.filled.ScreenShare
import androidx.compose.material.icons.automirrored.filled.StopScreenShare
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.AcUnit
import androidx.compose.material.icons.filled.Air
import androidx.compose.material.icons.filled.Archive
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.BrokenImage
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.CalendarToday
import androidx.compose.material.icons.filled.CallEnd
import androidx.compose.material.icons.filled.Checklist
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.CloudDone
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.CloudSync
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.DragHandle
import androidx.compose.material.icons.filled.EmojiEmotions
import androidx.compose.material.icons.automirrored.filled.Article
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Flag
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.FormatQuote
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.FullscreenExit
import androidx.compose.material.icons.filled.OpenInFull
import androidx.compose.material.icons.filled.Gif
import androidx.compose.material.icons.filled.Grain
import androidx.compose.material.icons.filled.GroupAdd
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Inbox
import androidx.compose.material.icons.filled.Label
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.NotificationsOff
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.People
import androidx.compose.material.icons.filled.PersonAdd
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Thunderstorm
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material.icons.filled.VideocamOff
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.filled.WaterDrop
import androidx.compose.ui.graphics.vector.ImageVector

/**
 * The icons Talon takes from the extended Material set, by the name
 * TalonIcons gives each. This is the one place the extended library
 * is still named: it is a desktop TEST dependency now, so the
 * generator can read these and the fidelity test can compare against
 * them, while the app itself links only the core set.
 */
object TalonIconSources {
    val all: List<Pair<String, ImageVector>> = listOf(
        "AcUnit" to Icons.Filled.AcUnit,
        "Air" to Icons.Filled.Air,
        "Archive" to Icons.Filled.Archive,
        "AttachFile" to Icons.Filled.AttachFile,
        "AutoAwesome" to Icons.Filled.AutoAwesome,
        "BrokenImage" to Icons.Filled.BrokenImage,
        "CalendarMonth" to Icons.Filled.CalendarMonth,
        "CalendarToday" to Icons.Filled.CalendarToday,
        "CallEnd" to Icons.Filled.CallEnd,
        "Checklist" to Icons.Filled.Checklist,
        "Cloud" to Icons.Filled.Cloud,
        "CloudDone" to Icons.Filled.CloudDone,
        "CloudOff" to Icons.Filled.CloudOff,
        "CloudSync" to Icons.Filled.CloudSync,
        "ContentCopy" to Icons.Filled.ContentCopy,
        "ContentPaste" to Icons.Filled.ContentPaste,
        "Description" to Icons.Filled.Description,
        "Download" to Icons.Filled.Download,
        "DragHandle" to Icons.Filled.DragHandle,
        "EmojiEmotions" to Icons.Filled.EmojiEmotions,
        "ErrorOutline" to Icons.Filled.ErrorOutline,
        "ExpandLess" to Icons.Filled.ExpandLess,
        "ExpandMore" to Icons.Filled.ExpandMore,
        "Folder" to Icons.Filled.Folder,
        "Fullscreen" to Icons.Filled.Fullscreen,
        "FullscreenExit" to Icons.Filled.FullscreenExit,
        "OpenInFull" to Icons.Filled.OpenInFull,
        "Gif" to Icons.Filled.Gif,
        "Grain" to Icons.Filled.Grain,
        "GroupAdd" to Icons.Filled.GroupAdd,
        "Groups" to Icons.Filled.Groups,
        "Image" to Icons.Filled.Image,
        "Inbox" to Icons.Filled.Inbox,
        "Label" to Icons.Filled.Label,
        "Link" to Icons.Filled.Link,
        "Mic" to Icons.Filled.Mic,
        "MicOff" to Icons.Filled.MicOff,
        "MusicNote" to Icons.Filled.MusicNote,
        "NotificationsOff" to Icons.Filled.NotificationsOff,
        "Pause" to Icons.Filled.Pause,
        "People" to Icons.Filled.People,
        "PersonAdd" to Icons.Filled.PersonAdd,
        "Public" to Icons.Filled.Public,
        "PushPin" to Icons.Filled.PushPin,
        "QrCodeScanner" to Icons.Filled.QrCodeScanner,
        "Schedule" to Icons.Filled.Schedule,
        "Stop" to Icons.Filled.Stop,
        "Thunderstorm" to Icons.Filled.Thunderstorm,
        "Tune" to Icons.Filled.Tune,
        "Videocam" to Icons.Filled.Videocam,
        "VideocamOff" to Icons.Filled.VideocamOff,
        "Visibility" to Icons.Filled.Visibility,
        "VisibilityOff" to Icons.Filled.VisibilityOff,
        "WaterDrop" to Icons.Filled.WaterDrop,
        "Chat" to Icons.AutoMirrored.Filled.Chat,
        "Logout" to Icons.AutoMirrored.Filled.Logout,
        "Reply" to Icons.AutoMirrored.Filled.Reply,
        "Forward" to Icons.AutoMirrored.Filled.Forward,
        "ScreenShare" to Icons.AutoMirrored.Filled.ScreenShare,
        "StopScreenShare" to Icons.AutoMirrored.Filled.StopScreenShare,
        "Flag" to Icons.Filled.Flag,
        "FormatQuote" to Icons.Filled.FormatQuote,
        "Article" to Icons.AutoMirrored.Filled.Article,
        "VolumeUp" to Icons.AutoMirrored.Filled.VolumeUp,
    )
}
