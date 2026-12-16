import CryptoKit
import Foundation
import ImageIO
import Intents
import UniformTypeIdentifiers
import UserNotifications

/// Enriches incoming chat APNs alerts (`mutable-content: 1`) with iOS
/// Communication Notifications (`INSendMessageIntent`) so the banner
/// renders the sender's circular profile photo and live nickname.
///
/// The ship (%trunk or relay) resolves `title` (nickname / mnemonym),
/// `author` (@p) and `avatar` (HTTPS URL) live from %contacts on every
/// push. Caching avatars by URL SHA-256 with a short ETag revalidation
/// window means any nickname or profile-image change on Urbit or in the
/// app shows up on the very next notification.
final class NotificationService: UNNotificationServiceExtension {

    private var contentHandler: ((UNNotificationContent) -> Void)?
    private var bestAttemptContent: UNMutableNotificationContent?
    private var activeTask: URLSessionDataTask?

    private static let maxAvatarBytes = 5 * 1024 * 1024
    private static let maxAvatarPixels = 256
    private static let revalidateAfterSeconds: TimeInterval = 10 * 60
    private static let fetchTimeoutSeconds: TimeInterval = 6
    private static let maxCachedFiles = 64

    override func didReceive(
        _ request: UNNotificationRequest,
        withContentHandler contentHandler: @escaping (UNNotificationContent) -> Void
    ) {
        self.contentHandler = contentHandler
        guard let content = request.content.mutableCopy() as? UNMutableNotificationContent else {
            contentHandler(request.content)
            return
        }
        self.bestAttemptContent = content

        let info = content.userInfo
        let event = info["event"] as? String
        guard event == nil || event == "new-message" else {
            finish(with: content)
            return
        }

        let whom = (info["whom"] as? String)?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        let author = (info["author"] as? String)?.trimmingCharacters(in: .whitespacesAndNewlines)
            .nilIfEmpty
            ?? (whom.hasPrefix("~") ? whom : nil)

        guard let senderId = author else {
            finish(with: content)
            return
        }

        let displayName = content.title.trimmingCharacters(in: .whitespacesAndNewlines).nilIfEmpty ?? senderId
        let conversationId = whom.isEmpty ? senderId : whom
        let avatarUrl = (info["avatar"] as? String)
            .flatMap { URL(string: $0) }
            .flatMap { $0.scheme?.lowercased() == "https" ? $0 : nil }

        guard let url = avatarUrl else {
            deliverCommunicationNotification(
                base: content,
                senderId: senderId,
                displayName: displayName,
                conversationId: conversationId,
                avatarData: nil
            )
            return
        }

        loadAvatar(from: url) { [weak self] data in
            guard let self = self else { return }
            self.deliverCommunicationNotification(
                base: content,
                senderId: senderId,
                displayName: displayName,
                conversationId: conversationId,
                avatarData: data
            )
        }
    }

    override func serviceExtensionTimeWillExpire() {
        activeTask?.cancel()
        activeTask = nil
        if let content = bestAttemptContent {
            finish(with: content)
        }
    }

    private func finish(with content: UNNotificationContent) {
        guard let handler = contentHandler else { return }
        contentHandler = nil
        bestAttemptContent = nil
        handler(content)
    }

    private func deliverCommunicationNotification(
        base: UNMutableNotificationContent,
        senderId: String,
        displayName: String,
        conversationId: String,
        avatarData: Data?
    ) {
        let handle = INPersonHandle(value: senderId, type: .unknown)
        let image = avatarData.map { INImage(imageData: $0) }
        let sender = INPerson(
            personHandle: handle,
            nameComponents: nil,
            displayName: displayName,
            image: image,
            contactIdentifier: nil,
            customIdentifier: senderId,
            isMe: false,
            suggestionType: .none
        )
        let intent = INSendMessageIntent(
            recipients: nil,
            outgoingMessageType: .outgoingMessageText,
            content: base.body,
            speakableGroupName: nil,
            conversationIdentifier: conversationId,
            serviceName: nil,
            sender: sender,
            attachments: nil
        )
        let interaction = INInteraction(intent: intent, response: nil)
        interaction.direction = .incoming
        interaction.donate { _ in
            do {
                let updated = try base.updating(from: intent)
                self.finish(with: updated)
            } catch {
                self.finish(with: base)
            }
        }
    }

    // MARK: - Avatar cache & downsampling

    private func loadAvatar(from url: URL, completion: @escaping (Data?) -> Void) {
        let dir = Self.cacheDirectory()
        let key = Self.sha256Hex(url.absoluteString)
        let dataFile = dir?.appendingPathComponent("\(key).png")
        let etagFile = dir?.appendingPathComponent("\(key).etag")

        let cachedData = dataFile.flatMap { try? Data(contentsOf: $0) }
        if let data = cachedData, let file = dataFile, Self.isFresh(file) {
            completion(data)
            return
        }

        var req = URLRequest(url: url, cachePolicy: .reloadIgnoringLocalCacheData, timeoutInterval: Self.fetchTimeoutSeconds)
        if let etag = etagFile.flatMap({ try? String(contentsOf: $0, encoding: .utf8) })?.trimmingCharacters(in: .whitespacesAndNewlines),
           !etag.isEmpty,
           cachedData != nil {
            req.setValue(etag, forHTTPHeaderField: "If-None-Match")
        }

        let config = URLSessionConfiguration.ephemeral
        config.timeoutIntervalForRequest = Self.fetchTimeoutSeconds
        config.timeoutIntervalForResource = Self.fetchTimeoutSeconds
        let session = URLSession(configuration: config)

        let task = session.dataTask(with: req) { [weak self] data, response, error in
            defer { session.finishTasksAndInvalidate() }
            guard let self = self else { return }
            self.activeTask = nil

            guard error == nil, let http = response as? HTTPURLResponse else {
                completion(cachedData)
                return
            }
            if http.statusCode == 304, let cached = cachedData {
                if let file = dataFile { Self.touch(file) }
                completion(cached)
                return
            }
            guard (200...299).contains(http.statusCode),
                  let raw = data,
                  !raw.isEmpty,
                  raw.count <= Self.maxAvatarBytes,
                  let png = Self.downsampleToPng(raw, maxPixels: Self.maxAvatarPixels) else {
                completion(cachedData)
                return
            }

            if let dir = dir, let file = dataFile {
                try? png.write(to: file, options: .atomic)
                if let etag = http.value(forHTTPHeaderField: "ETag"), let ef = etagFile {
                    try? etag.write(to: ef, atomically: true, encoding: .utf8)
                }
                Self.pruneCache(in: dir)
            }
            completion(png)
        }
        activeTask = task
        task.resume()
    }

    /// Downsample via ImageIO without decoding the full-resolution bitmap
    /// into RAM, keeping memory well inside iOS's 24 MB NSE ceiling.
    private static func downsampleToPng(_ data: Data, maxPixels: Int) -> Data? {
        guard let source = CGImageSourceCreateWithData(data as CFData, nil) else { return nil }
        let options: [CFString: Any] = [
            kCGImageSourceCreateThumbnailFromImageAlways: true,
            kCGImageSourceShouldCacheImmediately: true,
            kCGImageSourceCreateThumbnailWithTransform: true,
            kCGImageSourceThumbnailMaxPixelSize: maxPixels,
        ]
        guard let cgImage = CGImageSourceCreateThumbnailAtIndex(source, 0, options as CFDictionary) else {
            return nil
        }
        let out = NSMutableData()
        guard let dest = CGImageDestinationCreateWithData(out, UTType.png.identifier as CFString, 1, nil) else {
            return nil
        }
        CGImageDestinationAddImage(dest, cgImage, nil)
        guard CGImageDestinationFinalize(dest) else { return nil }
        return out as Data
    }

    private static func cacheDirectory() -> URL? {
        guard let base = FileManager.default.urls(for: .cachesDirectory, in: .userDomainMask).first else {
            return nil
        }
        let dir = base.appendingPathComponent("avatars", isDirectory: true)
        try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        return dir
    }

    private static func isFresh(_ url: URL) -> Bool {
        guard let attrs = try? FileManager.default.attributesOfItem(atPath: url.path),
              let mtime = attrs[.modificationDate] as? Date else {
            return false
        }
        return Date().timeIntervalSince(mtime) < revalidateAfterSeconds
    }

    private static func touch(_ url: URL) {
        try? FileManager.default.setAttributes([.modificationDate: Date()], ofItemAtPath: url.path)
    }

    private static func pruneCache(in dir: URL) {
        let fm = FileManager.default
        guard let files = try? fm.contentsOfDirectory(
            at: dir,
            includingPropertiesForKeys: [.contentModificationDateKey],
            options: [.skipsHiddenFiles]
        ) else { return }
        let pngs = files.filter { $0.pathExtension == "png" }
        guard pngs.count > maxCachedFiles else { return }
        let sorted = pngs.sorted { a, b in
            let da = (try? a.resourceValues(forKeys: [.contentModificationDateKey]).contentModificationDate) ?? .distantPast
            let db = (try? b.resourceValues(forKeys: [.contentModificationDateKey]).contentModificationDate) ?? .distantPast
            return da < db
        }
        for old in sorted.prefix(pngs.count - maxCachedFiles) {
            try? fm.removeItem(at: old)
            let etag = old.deletingPathExtension().appendingPathExtension("etag")
            try? fm.removeItem(at: etag)
        }
    }

    private static func sha256Hex(_ text: String) -> String {
        let digest = SHA256.hash(data: Data(text.utf8))
        return digest.map { String(format: "%02x", $0) }.joined()
    }
}

private extension String {
    var nilIfEmpty: String? { isEmpty ? nil : self }
}
