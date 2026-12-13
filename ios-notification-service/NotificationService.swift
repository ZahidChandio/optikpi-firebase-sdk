// OptiKPI push: iOS Notification Service Extension, shared by the Flutter and React Native SDKs.
// Copy this file into a Notification Service Extension target (see README.md).
//
// iOS draws a push that arrives while the app is in the background or closed, before any app
// code runs. This extension is the one place to change it: it adds the banner (or the picture)
// as an attachment, puts the timer or progress line under the body, and reports the
// impression. It follows contract/push-payload.md; field names match the other SDKs.

import Foundation
import UserNotifications

class NotificationService: UNNotificationServiceExtension {
  private static let version = "0.1.0"
  /// iOS gives an extension about 30 seconds; the attachment gets most of it.
  private static let imageTimeout: TimeInterval = 20
  private static let trackTimeout: TimeInterval = 8

  private var contentHandler: ((UNNotificationContent) -> Void)?
  private var content: UNMutableNotificationContent?

  override func didReceive(
    _ request: UNNotificationRequest,
    withContentHandler contentHandler: @escaping (UNNotificationContent) -> Void
  ) {
    guard let content = request.content.mutableCopy() as? UNMutableNotificationContent else {
      contentHandler(request.content)
      return
    }
    self.contentHandler = contentHandler
    self.content = content

    let data = OptikpiPushData(userInfo: content.userInfo)
    let isEnded = data.timerEnd.map { $0 <= Date() } ?? false
    if let line = data.styleLine {
      content.body = content.body.isEmpty ? line : "\(content.body)\n\(line)"
    }

    let group = DispatchGroup()
    // A timer push that arrives after its end isn't an impression. (Hiding it needs Apple's
    // notification filtering entitlement, so it's still shown.)
    if !isEnded, let trackingId = data.trackingId {
      group.enter()
      Self.track(trackingId: trackingId, status: "impression") { group.leave() }
    }
    if let url = data.attachmentUrl {
      group.enter()
      Self.attachment(from: url) { attachment in
        // On the main queue, where deliver() reads the content.
        DispatchQueue.main.async {
          if let attachment = attachment { content.attachments = [attachment] }
          group.leave()
        }
      }
    }
    group.notify(queue: .main) { [weak self] in self?.deliver() }
  }

  override func serviceExtensionTimeWillExpire() {
    deliver()
  }

  private func deliver() {
    guard let handler = contentHandler, let content = content else { return }
    contentHandler = nil
    handler(content)
  }

  /// Downloads the image into a file iOS can attach (it needs the file's extension).
  private static func attachment(
    from url: URL,
    completion: @escaping (UNNotificationAttachment?) -> Void
  ) {
    var request = URLRequest(url: url)
    request.timeoutInterval = imageTimeout
    URLSession.shared.downloadTask(with: request) { location, response, _ in
      guard let location = location,
        let http = response as? HTTPURLResponse, http.statusCode == 200
      else {
        completion(nil)
        return
      }
      let ext: String
      switch http.mimeType {
      case "image/png": ext = "png"
      case "image/gif": ext = "gif"
      case "image/webp": ext = "webp"
      default: ext = "jpg"
      }
      let file = FileManager.default.temporaryDirectory
        .appendingPathComponent("optikpi_push_\(UUID().uuidString).\(ext)")
      do {
        try FileManager.default.moveItem(at: location, to: file)
        completion(try UNNotificationAttachment(identifier: "optikpi_push_image", url: file))
      } catch {
        completion(nil)
      }
    }.resume()
  }

  /// Reports to the app's tracking URL (`OptikpiPushTrackUrl` in this extension's Info.plist).
  private static func track(trackingId: String, status: String, completion: @escaping () -> Void) {
    guard let value = Bundle.main.object(forInfoDictionaryKey: "OptikpiPushTrackUrl") as? String,
      let url = URL(string: value), url.scheme == "https" || url.scheme == "http"
    else {
      completion()
      return
    }
    var request = URLRequest(url: url)
    request.httpMethod = "POST"
    request.timeoutInterval = trackTimeout
    request.setValue("application/json", forHTTPHeaderField: "Content-Type")
    request.setValue("optikpi_push-ios-extension/\(version)", forHTTPHeaderField: "x-sdk-version")
    // The same headers the app passes as trackingHeaders, e.g. an API key your endpoint checks.
    let headers = Bundle.main.object(forInfoDictionaryKey: "OptikpiPushTrackHeaders") as? [String: String]
    for (name, value) in headers ?? [:] { request.setValue(value, forHTTPHeaderField: name) }
    request.httpBody = try? JSONSerialization.data(withJSONObject: [
      "trackingId": trackingId, "status": status, "platform": "ios",
    ])
    URLSession.shared.dataTask(with: request) { _, _, _ in completion() }.resume()
  }
}

/// The parts of contract/push-payload.md the extension needs. FCM data values are strings.
struct OptikpiPushData {
  private let values: [String: String]

  init(userInfo: [AnyHashable: Any]) {
    var values: [String: String] = [:]
    for (key, value) in userInfo {
      if let key = key as? String, let value = value as? String { values[key] = value }
    }
    self.values = values
  }

  func read(_ key: String) -> String? {
    guard let value = values[key]?.trimmingCharacters(in: .whitespacesAndNewlines),
      !value.isEmpty
    else { return nil }
    return value
  }

  var trackingId: String? {
    for key in [
      "analyticsLabel", "analytics_label", "google.analytics.label", "gcm.analytics_label",
      "trackingId", "notification_id",
    ] {
      if let value = read(key) { return value }
    }
    return nil
  }

  /// The banner, else the first carousel image, else the picture. http(s) only.
  var attachmentUrl: URL? {
    let candidates: [String?] = [
      read("bannerImageUrl"), carouselImages.first, read("imageUrl"), read("image"),
    ]
    for case let value? in candidates {
      if let url = Self.webUrl(value) { return url }
    }
    return nil
  }

  private var carouselImages: [String] {
    guard let raw = read("carousel"), let json = raw.data(using: .utf8),
      let object = try? JSONSerialization.jsonObject(with: json) as? [String: Any],
      let images = object["images"] as? [Any]
    else { return [] }
    return images.compactMap { ($0 as? String)?.trimmingCharacters(in: .whitespaces) }
      .filter { Self.webUrl($0) != nil }
  }

  private var style: String? { read("style")?.lowercased() }

  /// `timerEndsAt` on a timer push: epoch seconds (fewer than 12 digits) or milliseconds.
  var timerEnd: Date? {
    guard style == "timer", let end = read("timerEndsAt"), end.count <= 13,
      end.allSatisfy({ $0.isASCII && $0.isNumber }), let value = Double(end)
    else { return nil }
    return Date(timeIntervalSince1970: end.count < 12 ? value : value / 1000)
  }

  /// The line under the body: the timer label, or the progress text bar.
  var styleLine: String? {
    if let end = timerEnd, let label = read("timerLabel") {
      let formatter = DateFormatter()
      formatter.timeStyle = .short
      formatter.dateStyle = .none
      return label.replacingOccurrences(of: "{time}", with: formatter.string(from: end))
    }
    guard style == "progress", let value = Self.number(read("progressValue")) else { return nil }
    let rawMax = read("progressMax")
    guard let max = rawMax == nil ? 100 : Self.number(rawMax), max > 0 else { return nil }
    return Self.progressText(value: Swift.min(max, Swift.max(0, value)), max: max)
  }

  /// `▰▰▰▰▰▰▱▱▱▱ 60%`, as in the contract.
  static func progressText(value: Double, max: Double) -> String {
    let ratio = Swift.min(1, Swift.max(0, value / max))
    let filled = Int((ratio * 10).rounded())
    let cells = (0..<10).map { $0 < filled ? "\u{25B0}" : "\u{25B1}" }.joined()
    return "\(cells) \(Int((ratio * 100).rounded()))%"
  }

  private static func number(_ value: String?) -> Double? {
    guard let value = value,
      value.range(of: #"^-?\d+(\.\d+)?$"#, options: .regularExpression) != nil
    else { return nil }
    return Double(value)
  }

  private static func webUrl(_ value: String) -> URL? {
    guard let url = URL(string: value), let scheme = url.scheme?.lowercased(),
      scheme == "http" || scheme == "https", let host = url.host, !host.isEmpty
    else { return nil }
    return url
  }
}
