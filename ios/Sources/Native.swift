import UIKit
import WebKit
import Photos
import ImageIO
import UniformTypeIdentifiers

enum ImageUtil {
    /// Decodes any photo iOS can read (HEIC, JPEG, DNG), applies its orientation, caps the long side.
    static func jpeg(from url: URL, maxSide: Int) -> Data? {
        guard let src = CGImageSourceCreateWithURL(url as CFURL, nil) else { return nil }
        return jpeg(src: src, maxSide: maxSide)
    }
    static func jpeg(data: Data, maxSide: Int) -> Data? {
        guard let src = CGImageSourceCreateWithData(data as CFData, nil) else { return nil }
        return jpeg(src: src, maxSide: maxSide)
    }
    static func jpeg(src: CGImageSource, maxSide: Int) -> Data? {
        let opts: [CFString: Any] = [
            kCGImageSourceCreateThumbnailFromImageAlways: true,
            kCGImageSourceCreateThumbnailWithTransform: true,
            kCGImageSourceThumbnailMaxPixelSize: maxSide,
            kCGImageSourceShouldCacheImmediately: true,
        ]
        guard let cg = CGImageSourceCreateThumbnailAtIndex(src, 0, opts as CFDictionary) else { return nil }
        let out = NSMutableData()
        guard let dst = CGImageDestinationCreateWithData(out, UTType.jpeg.identifier as CFString, 1, nil) else { return nil }
        CGImageDestinationAddImage(dst, cg, [kCGImageDestinationLossyCompressionQuality: 0.95] as CFDictionary)
        return CGImageDestinationFinalize(dst) ? out as Data : nil
    }
}

enum PhotoStore {
    static let albumName = "ColorbyMUSTAFAGUMUS"
    private static var cache: [String: PHFetchResult<PHAsset>] = [:]
    private static let q = DispatchQueue(label: "cbm.photos")

    static func permission() -> String {
        switch PHPhotoLibrary.authorizationStatus(for: .readWrite) {
        case .authorized: return "full"
        case .limited: return "partial"
        default: return "none"
        }
    }

    static func request(from vc: UIViewController, done: @escaping (String) -> Void) {
        let st = PHPhotoLibrary.authorizationStatus(for: .readWrite)
        if st == .limited {
            PHPhotoLibrary.shared().presentLimitedLibraryPicker(from: vc)
            q.sync { cache.removeAll() }
            DispatchQueue.main.asyncAfter(deadline: .now() + 0.6) { done(permission()) }
            return
        }
        if st == .denied || st == .restricted {
            if let u = URL(string: UIApplication.openSettingsURLString) { UIApplication.shared.open(u) }
            done(permission())
            return
        }
        PHPhotoLibrary.requestAuthorization(for: .readWrite) { _ in
            q.sync { cache.removeAll() }
            DispatchQueue.main.async { done(permission()) }
        }
    }

    private static func fetch(_ filter: String) -> PHFetchResult<PHAsset> {
        if let f = cache[filter] { return f }
        let o = PHFetchOptions()
        o.sortDescriptors = [NSSortDescriptor(key: "creationDate", ascending: false)]
        let r: PHFetchResult<PHAsset>
        if filter == "edited" {
            if let album = album() { r = PHAsset.fetchAssets(in: album, options: o) }
            else { let none = PHFetchOptions(); none.predicate = NSPredicate(value: false); r = PHAsset.fetchAssets(with: .image, options: none) }
        } else {
            r = PHAsset.fetchAssets(with: .image, options: o)
        }
        cache[filter] = r
        return r
    }

    /// One page of photos, newest first, as JSON: [{id, date, w, h}]
    static func page(offset: Int, limit: Int, filter: String) -> String {
        var arr: [[String: Any]] = []
        q.sync {
            if offset == 0 { cache[filter] = nil }
            let r = fetch(filter)
            if offset < r.count {
                let end = min(r.count, offset + max(1, limit))
                for i in offset..<end {
                    let a = r.object(at: i)
                    arr.append(["id": encode(a.localIdentifier),
                                "date": Int((a.creationDate ?? Date()).timeIntervalSince1970 * 1000),
                                "w": a.pixelWidth, "h": a.pixelHeight])
                }
            }
        }
        guard let d = try? JSONSerialization.data(withJSONObject: arr), let s = String(data: d, encoding: .utf8) else { return "[]" }
        return s
    }

    // localIdentifier contains "/", so it travels through URLs as base64url
    static func encode(_ s: String) -> String {
        Data(s.utf8).base64EncodedString()
            .replacingOccurrences(of: "+", with: "-").replacingOccurrences(of: "/", with: "_").replacingOccurrences(of: "=", with: "")
    }
    static func decode(_ s: String) -> String? {
        var b = s.replacingOccurrences(of: "-", with: "+").replacingOccurrences(of: "_", with: "/")
        while b.count % 4 != 0 { b += "=" }
        guard let d = Data(base64Encoded: b) else { return nil }
        return String(data: d, encoding: .utf8)
    }
    static func asset(_ id: String) -> PHAsset? {
        guard let lid = decode(id) else { return nil }
        return PHAsset.fetchAssets(withLocalIdentifiers: [lid], options: nil).firstObject
    }

    private static func album() -> PHAssetCollection? {
        let o = PHFetchOptions()
        o.predicate = NSPredicate(format: "title = %@", albumName)
        return PHAssetCollection.fetchAssetCollections(with: .album, subtype: .any, options: o).firstObject
    }

    /// Saves a JPEG (videoExt == nil) or a video into the library and, when allowed, into our album.
    static func save(data: Data, videoExt: String?, done: @escaping (Bool) -> Void) {
        DispatchQueue.global(qos: .userInitiated).async {
            let full = PHPhotoLibrary.authorizationStatus(for: .readWrite)
            var canWrite = full == .authorized || full == .limited
            if !canWrite {
                let add = PHPhotoLibrary.authorizationStatus(for: .addOnly)
                if add == .notDetermined {
                    let sem = DispatchSemaphore(value: 0)
                    PHPhotoLibrary.requestAuthorization(for: .addOnly) { _ in sem.signal() }
                    sem.wait()
                }
                guard PHPhotoLibrary.authorizationStatus(for: .addOnly) == .authorized else { DispatchQueue.main.async { done(false) }; return }
            }
            if full == .authorized && album() == nil {
                try? PHPhotoLibrary.shared().performChangesAndWait {
                    PHAssetCollectionChangeRequest.creationRequestForAssetCollection(withTitle: albumName)
                }
            }
            canWrite = full == .authorized
            var tmp: URL? = nil
            if let ext = videoExt {
                let u = FileManager.default.temporaryDirectory.appendingPathComponent("cbm_\(Int(Date().timeIntervalSince1970)).\(ext)")
                try? data.write(to: u)
                tmp = u
            }
            let target = canWrite ? album() : nil
            PHPhotoLibrary.shared().performChanges({
                let req = PHAssetCreationRequest.forAsset()
                if let u = tmp { req.addResource(with: .video, fileURL: u, options: nil) }
                else { req.addResource(with: .photo, data: data, options: nil) }
                if let alb = target, let ph = req.placeholderForCreatedAsset,
                   let ch = PHAssetCollectionChangeRequest(for: alb) {
                    ch.addAssets([ph] as NSArray)
                }
            }) { ok, _ in
                if let u = tmp { try? FileManager.default.removeItem(at: u) }
                q.sync { cache["edited"] = nil }
                DispatchQueue.main.async { done(ok) }
            }
        }
    }
}

/// Serves the page and the photos to the web view under cbm://app/…
///   /assets/…  the bundled editor   /shared/n.jpg  picked photos
///   /thumb/id  gallery thumbnails   /photo/id      full photo for editing
final class AppScheme: NSObject, WKURLSchemeHandler {
    static let sharedDir = FileManager.default.temporaryDirectory.appendingPathComponent("shared", isDirectory: true)
    private var stopped = Set<ObjectIdentifier>()
    private let lock = NSLock()

    func webView(_ webView: WKWebView, start task: WKURLSchemeTask) {
        guard let url = task.request.url else { fail(task); return }
        let path = url.path
        if path.hasPrefix("/assets/"), let base = Bundle.main.resourceURL {
            respond(task, file: base.appendingPathComponent(String(path.dropFirst())))
        } else if path.hasPrefix("/shared/") {
            respond(task, file: AppScheme.sharedDir.appendingPathComponent(url.lastPathComponent))
        } else if path.hasPrefix("/thumb/") || path.hasPrefix("/photo/") {
            let id = (url.lastPathComponent as NSString).deletingPathExtension
            guard let asset = PhotoStore.asset(id) else { fail(task); return }
            if path.hasPrefix("/thumb/") {
                let o = PHImageRequestOptions()
                o.deliveryMode = .highQualityFormat
                o.resizeMode = .fast
                o.isNetworkAccessAllowed = true
                PHImageManager.default().requestImage(for: asset, targetSize: CGSize(width: 420, height: 420),
                                                      contentMode: .aspectFill, options: o) { img, _ in
                    guard let d = img?.jpegData(compressionQuality: 0.82) else { self.fail(task); return }
                    self.respond(task, data: d, mime: "image/jpeg")
                }
            } else {
                let o = PHImageRequestOptions()
                o.isNetworkAccessAllowed = true
                o.version = .current
                o.deliveryMode = .highQualityFormat
                PHImageManager.default().requestImageDataAndOrientation(for: asset, options: o) { data, _, _, _ in
                    DispatchQueue.global(qos: .userInitiated).async {
                        guard let data = data, let jpg = ImageUtil.jpeg(data: data, maxSide: 4000) else { self.fail(task); return }
                        self.respond(task, data: jpg, mime: "image/jpeg")
                    }
                }
            }
        } else {
            fail(task)
        }
    }

    func webView(_ webView: WKWebView, stop task: WKURLSchemeTask) {
        lock.lock(); stopped.insert(ObjectIdentifier(task)); lock.unlock()
    }

    private func alive(_ task: WKURLSchemeTask) -> Bool {
        lock.lock(); defer { lock.unlock() }
        return !stopped.contains(ObjectIdentifier(task))
    }

    private func respond(_ task: WKURLSchemeTask, file: URL) {
        guard let d = try? Data(contentsOf: file) else { fail(task); return }
        let ext = file.pathExtension.lowercased()
        let mime = ext == "html" ? "text/html; charset=utf-8" : ext == "js" ? "text/javascript" : ext == "css" ? "text/css" : "image/jpeg"
        respond(task, data: d, mime: mime)
    }

    private func respond(_ task: WKURLSchemeTask, data: Data, mime: String) {
        DispatchQueue.main.async {
            guard self.alive(task), let url = task.request.url,
                  let r = HTTPURLResponse(url: url, statusCode: 200, httpVersion: "HTTP/1.1",
                                          headerFields: ["Content-Type": mime, "Content-Length": "\(data.count)", "Cache-Control": "no-cache"]) else { return }
            task.didReceive(r)
            task.didReceive(data)
            task.didFinish()
        }
    }

    private func fail(_ task: WKURLSchemeTask) {
        DispatchQueue.main.async {
            guard self.alive(task) else { return }
            task.didFailWithError(NSError(domain: "cbm", code: 404))
        }
    }
}
