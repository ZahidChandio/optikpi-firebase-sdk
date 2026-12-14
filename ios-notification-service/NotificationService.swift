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
    // Only OptiKPI's pushes (a tracking id or optikpiKey); the app's own pass through unchanged.
    guard OptikpiPushData(userInfo: request.content.userInfo).isOptikpiPush,
      let content = request.content.mutableCopy() as? UNMutableNotificationContent
    else {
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
      // iOS picks the image type from the file's extension. Servers often send
      // application/octet-stream, so the file's first bytes decide, then the MIME type and the URL.
      let ext =
        imageExtension(of: location) ?? imageExtension(mimeType: http.mimeType)
        ?? imageExtension(mimeType: "image/\(url.pathExtension.lowercased())") ?? "jpg"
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

  /// The extension for an image file's first bytes: PNG, GIF, JPEG or WebP. Nil when unknown.
  static func imageExtension(of file: URL) -> String? {
    guard let handle = try? FileHandle(forReadingFrom: file) else { return nil }
    defer { try? handle.close() }
    return imageExtension(header: [UInt8](handle.readData(ofLength: 12)))
  }

  static func imageExtension(header bytes: [UInt8]) -> String? {
    if bytes.starts(with: [0x89, 0x50, 0x4E, 0x47]) { return "png" }
    if bytes.starts(with: [0x47, 0x49, 0x46, 0x38]) { return "gif" }
    if bytes.starts(with: [0xFF, 0xD8, 0xFF]) { return "jpg" }
    // "RIFF", four size bytes, "WEBP".
    if bytes.count >= 12, bytes.starts(with: [0x52, 0x49, 0x46, 0x46]),
      Array(bytes[8..<12]) == [0x57, 0x45, 0x42, 0x50]
    {
      return "webp"
    }
    return nil
  }

  static func imageExtension(mimeType: String?) -> String? {
    switch mimeType?.lowercased() {
    case "image/png": return "png"
    case "image/gif": return "gif"
    case "image/jpeg", "image/jpg": return "jpg"
    case "image/webp": return "webp"
    default: return nil
    }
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

  /// True for a push OptiKPI sent: it has a tracking id or `optikpiKey`.
  var isOptikpiPush: Bool { trackingId != nil || read("optikpiKey") != nil }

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

  /// The style OptiKPI asked for: `notification_type` (`timer`, `progress_bar`), else `style`.
  private var style: String? {
    for key in ["notification_type", "style"] {
      switch read(key)?.lowercased() {
      case "timer": return "timer"
      case "progress", "progress_bar": return "progress"
      case let other?: if key == "style" { return other }
      case nil: continue
      }
    }
    return nil
  }

  /// The end of a timer push: `timer_end_at`, else `timerEndsAt`.
  var timerEnd: Date? {
    guard style == "timer" else { return nil }
    return Self.parseTimerEnd(read("timer_end_at") ?? read("timerEndsAt"))
  }

  /// Epoch seconds (fewer than 12 digits) or milliseconds (at most 13), or an ISO 8601 time with
  /// `Z` or an offset (as contract/push-payload.md describes). Else nil.
  static func parseTimerEnd(_ end: String?) -> Date? {
    guard let end = end else { return nil }
    if end.allSatisfy({ $0.isASCII && $0.isNumber }) {
      guard end.count <= 13, let value = Double(end) else { return nil }
      return Date(timeIntervalSince1970: end.count < 12 ? value : value / 1000)
    }
    let pattern =
      #"^(\d{4})-(\d{2})-(\d{2})T(\d{2}):(\d{2})(?::(\d{2})(?:\.(\d{1,9}))?)?(Z|z|([+-])(\d{2}):?(\d{2}))$"#
    guard let regex = try? NSRegularExpression(pattern: pattern),
      let match = regex.firstMatch(in: end, range: NSRange(end.startIndex..., in: end))
    else { return nil }
    func group(_ index: Int) -> String? {
      guard let range = Range(match.range(at: index), in: end) else { return nil }
      return String(end[range])
    }
    func number(_ index: Int) -> Int { group(index).flatMap { Int($0) } ?? 0 }
    let (year, month, day) = (number(1), number(2), number(3))
    let (hour, minute, second) = (number(4), number(5), number(6))
    let millis = group(7).map { Int(String(($0 + "00").prefix(3))) ?? 0 } ?? 0
    var offsetMinutes = 0
    if let sign = group(9) {
      let (offsetHours, offsetMins) = (number(10), number(11))
      guard offsetHours <= 18, offsetMins <= 59 else { return nil }
      offsetMinutes = (sign == "-" ? -1 : 1) * (offsetHours * 60 + offsetMins)
    }
    guard (1...12).contains(month), hour <= 23, minute <= 59, second <= 59 else { return nil }
    var calendar = Calendar(identifier: .gregorian)
    guard let utc = TimeZone(identifier: "UTC") else { return nil }
    calendar.timeZone = utc
    let components = DateComponents(
      year: year, month: month, day: day, hour: hour, minute: minute, second: second)
    // An impossible day (February 30) isn't a time.
    guard let date = calendar.date(from: components),
      calendar.component(.month, from: date) == month, calendar.component(.day, from: date) == day
    else { return nil }
    return date.addingTimeInterval(Double(millis) / 1000 - Double(offsetMinutes * 60))
  }

  /// The line under the body: the timer label, or the progress text bar.
  var styleLine: String? {
    if let end = timerEnd, let label = read("timerLabel") {
      let formatter = DateFormatter()
      formatter.timeStyle = .short
      formatter.dateStyle = .none
      return label.replacingOccurrences(of: "{time}", with: formatter.string(from: end))
    }
    guard style == "progress",
      let value = Self.number(read("progress_current") ?? read("progressValue"))
    else { return nil }
    let rawMax = read("progress_max") ?? read("progressMax")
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
