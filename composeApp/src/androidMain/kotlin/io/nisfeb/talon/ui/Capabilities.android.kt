package io.nisfeb.talon.ui

actual val isVoiceMessagesSupported: Boolean = true
actual val isOnDeviceAiSupported: Boolean = true
actual val isAssistantSupported: Boolean = true
actual val isLoopsSupported: Boolean = true
actual val isBackgroundSchedulingSupported: Boolean = true
actual val isQrScanSupported: Boolean = true
actual val isLocalTriageSupported: Boolean = true
actual val isLocalCometSupported: Boolean = false
actual val isLocalMcpSupported: Boolean = false
actual val isMcpOAuthSupported: Boolean = true
actual val isTouchSwipeNavSupported: Boolean = true
actual val hasSoftKeyboard: Boolean = true
actual val isDictationSupported: Boolean = true
actual val isDesktopMicPickerSupported: Boolean = false
actual val isQuickDictationSupported: Boolean = true
actual val isTapToOpenMenuSupported: Boolean = true

actual val platformLabel: String = "Android ${android.os.Build.VERSION.RELEASE}"

actual val iosDeviceName: String = "iPhone"

actual fun isOnDeviceAiFeatureSupported(
    feature: io.nisfeb.talon.ai.AiSettings.Feature,
): Boolean = true

// Trunkline calls: libwebrtc via getstream build (AndroidCallEngine).
actual val isCallsSupported: Boolean = true
actual val isCallRecordingSupported: Boolean = true
actual val isWindowFullScreenSupported: Boolean = false
actual val isWholeWindowZoom: Boolean = false

// UnifiedPush wakes the process, so a ring lands with the app closed.
actual val isBackgroundCallRingSupported: Boolean = true
// Only with push: without it the activity's controller is the only ear.
actual val needsPushForBackgroundRing: Boolean = true

actual val isVideoCallsSupported: Boolean = true
actual val isPartyVideoSupported: Boolean = true
// Android: port pending (MediaProjection behind a foreground service).
actual val isScreenShareSupported: Boolean = false
actual val isCameraSwitchSupported: Boolean = true

// The system back gesture already owns the left edge here.
actual val isEdgeSwipeBackSupported: Boolean = false

// Android draws colour emoji in the default family already.
actual val needsEmojiFontSpans: Boolean = false

// Handled by the field's content receiver.
actual val needsManualImagePaste: Boolean = false
actual val isImmersiveCallSupported: Boolean = true
actual val isUrbWebViewSupported: Boolean = true
actual val isLiveMapSupported: Boolean = true

/** A phone has no room for a rail; the drawer is the way to every section. */
actual val isDrawerNavigation: Boolean = true
actual val isTouchPrimary: Boolean = true

actual val isLocationSharingSupported: Boolean = true
actual val isHealthSharingSupported: Boolean = true

/** Nothing here forbids an outside checkout. */
actual val isArmillaryPurchaseSupported: Boolean = true

actual val isRelayNotificationSetupNeeded: Boolean = false

actual val isAppIconBadgeSupported: Boolean = false
actual val isShipNoticeSupported: Boolean = true

/** Brave for Android has no Bring your own model form (brave-browser#59722). */
actual val isBraveLeoSupported: Boolean = false

/** A tel: link opens the dialer. */
actual val isPhoneDialSupported: Boolean = true

// Port pending: READ_CONTACTS + ContactsContract query.
actual val isDeviceContactsImportSupported: Boolean = false
