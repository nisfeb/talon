package io.nisfeb.talon.ui

/**
 * What the empty right pane says in each section that has a list and no chat
 * open. Home, Mail, Calendar and Tasks take the whole area and never reach
 * the pane, so they give the chat line as a safe default.
 */
fun emptyPaneLine(tab: RailTab): String = when (tab) {
    RailTab.Statuses -> "Pick someone to see their profile"
    RailTab.Bookmarks -> "Pick a bookmark to open it in its chat"
    RailTab.Activity -> "Pick something to open where it happened"
    RailTab.Chats, RailTab.Home, RailTab.Mail, RailTab.Calendar, RailTab.Tasks -> "Select a chat to begin"
}
