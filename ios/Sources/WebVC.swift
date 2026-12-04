import UIKit
import WebKit
import Photos
import PhotosUI
import UniformTypeIdentifiers

/// Hosts the same editor page as the Android app. The page talks to `window.Android`;
/// on iOS that object is a small shim whose calls arrive here through `prompt()`,
/// so every call keeps the same synchronous shape it has on Android.
final class WebVC: UIViewController, WKUIDelegate, WKNavigationDelegate, WKScriptMessageHandler, PHPickerViewControllerDelegate {
    private var web: WKWebView!
    private let scheme = AppScheme()

    private static let shim = """
    (function(){
      function call(m,a){var r=prompt("cbm:"+JSON.stringify({m:m,a:a||[]}));return r==null?"":r}
      function post(m,a){try{window.webkit.messageHandlers.cbm.postMessage({m:m,a:a||[]})}catch(e){}}
      window.Android={
        pickImages:function(){post("pickImages")},
        saveImage:function(b,n){return call("saveImage",[b,n])},
        saveVideo:function(b,m){return call("saveVideo",[b,m])},
        galleryPermission:function(){return call("galleryPermission")},
        requestGallery:function(){post("requestGallery")},
        galleryPage:function(o,l,f){return call("galleryPage",[o,l,f])},
        haptic:function(k){post("haptic",[k])},
        version:function(){return call("version")}
      };
    })();
    """

    override func loadView() {
        let cfg = WKWebViewConfiguration()
        cfg.setURLSchemeHandler(scheme, forURLScheme: "cbm")
        cfg.allowsInlineMediaPlayback = true
        cfg.mediaTypesRequiringUserActionForPlayback = []
        let ucc = WKUserContentController()
        ucc.addUserScript(WKUserScript(source: WebVC.shim, injectionTime: .atDocumentStart, forMainFrameOnly: true))
        ucc.add(WeakHandler(self), name: "cbm")
        cfg.userContentController = ucc
        web = WKWebView(frame: .zero, configuration: cfg)
        web.uiDelegate = self
        web.navigationDelegate = self
        web.isOpaque = false
        web.backgroundColor = .black
        web.scrollView.backgroundColor = .black
        web.scrollView.contentInsetAdjustmentBehavior = .never
        web.scrollView.bounces = false
        web.allowsBackForwardNavigationGestures = false
        if #available(iOS 16.4, *) { web.isInspectable = true }
        view = web
    }

    override func viewDidLoad() {
        super.viewDidLoad()
        web.load(URLRequest(url: URL(string: "cbm://app/assets/index.html")!))
    }

    override var preferredStatusBarStyle: UIStatusBarStyle { .lightContent }

    private func js(_ s: String) {
        DispatchQueue.main.async { self.web.evaluateJavaScript(s, completionHandler: nil) }
    }

    // MARK: async calls (no return value)
    func userContentController(_ u: WKUserContentController, didReceive message: WKScriptMessage) {
        guard let body = message.body as? [String: Any], let m = body["m"] as? String else { return }
        let a = body["a"] as? [Any] ?? []
        switch m {
        case "haptic":
            if (a.first as? String) == "tick" { UISelectionFeedbackGenerator().selectionChanged() }
            else { UINotificationFeedbackGenerator().notificationOccurred(.success) }
        case "pickImages":
            presentPicker()
        case "requestGallery":
            PhotoStore.request(from: self) { p in self.js("window.cbmGalleryReady&&cbmGalleryReady('\(p)')") }
        default: break
        }
    }

    // MARK: sync calls through prompt()
    func webView(_ webView: WKWebView, runJavaScriptTextInputPanelWithPrompt prompt: String, defaultText: String?,
                 initiatedByFrame frame: WKFrameInfo, completionHandler: @escaping (String?) -> Void) {
        guard prompt.hasPrefix("cbm:"),
              let data = String(prompt.dropFirst(4)).data(using: .utf8),
              let obj = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any],
              let m = obj["m"] as? String else { completionHandler(nil); return }
        let a = obj["a"] as? [Any] ?? []
        func num(_ i: Int) -> Int { i < a.count ? ((a[i] as? NSNumber)?.intValue ?? 0) : 0 }
        func str(_ i: Int) -> String { i < a.count ? (a[i] as? String ?? "") : "" }
        switch m {
        case "galleryPermission":
            completionHandler(PhotoStore.permission())
        case "galleryPage":
            completionHandler(PhotoStore.page(offset: num(0), limit: num(1), filter: str(2)))
        case "saveImage":
            guard let d = Data(base64Encoded: str(0)) else { completionHandler(""); return }
            PhotoStore.save(data: d, videoExt: nil) { ok in completionHandler(ok ? "ok" : "") }
        case "saveVideo":
            guard let d = Data(base64Encoded: str(0)) else { completionHandler(""); return }
            PhotoStore.save(data: d, videoExt: str(1).contains("mp4") ? "mp4" : "mov") { ok in completionHandler(ok ? "ok" : "") }
        case "version":
            completionHandler(Bundle.main.infoDictionary?["CFBundleShortVersionString"] as? String ?? "")
        default:
            completionHandler(nil)
        }
    }

    // MARK: photo picker (works without gallery permission)
    private func presentPicker() {
        var c = PHPickerConfiguration()
        c.selectionLimit = 40
        c.filter = .images
        let p = PHPickerViewController(configuration: c)
        p.delegate = self
        present(p, animated: true)
    }

    func picker(_ picker: PHPickerViewController, didFinishPicking results: [PHPickerResult]) {
        picker.dismiss(animated: true)
        guard !results.isEmpty else { return }
        let dir = AppScheme.sharedDir
        try? FileManager.default.removeItem(at: dir)
        try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        let group = DispatchGroup()
        let lock = NSLock()
        var outputs: [Int: Data] = [:]
        for (i, r) in results.enumerated() {
            group.enter()
            r.itemProvider.loadFileRepresentation(forTypeIdentifier: UTType.image.identifier) { url, _ in
                if let url = url, let jpg = ImageUtil.jpeg(from: url, maxSide: 4000) {
                    lock.lock(); outputs[i] = jpg; lock.unlock()
                }
                group.leave()
            }
        }
        group.notify(queue: .main) {
            var n = 0
            for i in outputs.keys.sorted() {
                try? outputs[i]?.write(to: dir.appendingPathComponent("\(n).jpg"))
                n += 1
            }
            if n > 0 { self.js("window.cbmFiles&&cbmFiles(\(n))") }
        }
    }
}

/// Avoids the retain cycle between WKUserContentController and the view controller.
final class WeakHandler: NSObject, WKScriptMessageHandler {
    weak var target: WKScriptMessageHandler?
    init(_ t: WKScriptMessageHandler) { target = t }
    func userContentController(_ u: WKUserContentController, didReceive message: WKScriptMessage) {
        target?.userContentController(u, didReceive: message)
    }
}
