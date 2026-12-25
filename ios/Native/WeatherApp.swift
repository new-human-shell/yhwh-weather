import UIKit
import WebKit
import CoreLocation
import UniformTypeIdentifiers

@main final class WeatherApp: UIResponder, UIApplicationDelegate {
    var window: UIWindow?
    func application(_ application: UIApplication, didFinishLaunchingWithOptions launchOptions: [UIApplication.LaunchOptionsKey: Any]? = nil) -> Bool {
        let window = UIWindow(frame: UIScreen.main.bounds)
        window.rootViewController = ForecastController()
        self.window = window
        window.makeKeyAndVisible()
        return true
    }
}

final class ForecastController: UIViewController, WKScriptMessageHandler, WKNavigationDelegate, WKUIDelegate, CLLocationManagerDelegate, UIDocumentPickerDelegate {
    private var web: WKWebView!
    private let locator = CLLocationManager()
    private var locationRequest: Int?
    private var timeout: Timer?
    private var geocoder = CLGeocoder()
    private var exportFile: URL?
    private lazy var plan = PlanBridge(appName: "YHWH Weather", presenter: self) { [weak self] detail in
        self?.send("plan-result", detail)
    }
    private var index: URL { Bundle.main.url(forResource: "index", withExtension: "html", subdirectory: "Forecast")! }

    override func viewDidLoad() {
        super.viewDidLoad()
        let config = WKWebViewConfiguration()
        let script = """
        const sendWeather = body => window.webkit.messageHandlers.weatherHost.postMessage(body);
        window.Plan = {command:(operation,payload)=>sendWeather({op:'plan',operation,payload})};
        window.Snippets = {importFile:()=>sendWeather({op:'import'}),exportFile:json=>sendWeather({op:'export',json})};
        """
        config.userContentController.addUserScript(WKUserScript(source: script, injectionTime: .atDocumentStart, forMainFrameOnly: true))
        config.userContentController.add(self, name: "weatherHost")
        web = WKWebView(frame: .zero, configuration: config)
        web.navigationDelegate = self
        web.uiDelegate = self
        web.isOpaque = false
        web.backgroundColor = UIColor(red: 0.09, green: 0.07, blue: 0.11, alpha: 1)
        view = web
        locator.delegate = self
        locator.desiredAccuracy = kCLLocationAccuracyKilometer
        web.loadFileURL(index, allowingReadAccessTo: index.deletingLastPathComponent())
    }

    override var preferredStatusBarStyle: UIStatusBarStyle { .lightContent }

    private func send(_ event: String, _ detail: [String: Any]) {
        web.callAsyncJavaScript("window.dispatchEvent(new CustomEvent(event, {detail: detail}));", arguments: ["event":event,"detail":detail], in: nil, in: .page) { _ in }
    }

    func webView(_ webView: WKWebView, decidePolicyFor action: WKNavigationAction, decisionHandler: @escaping (WKNavigationActionPolicy) -> Void) {
        let u = action.request.url
        if action.targetFrame?.isMainFrame == true && u?.standardizedFileURL == index.standardizedFileURL {
            decisionHandler(.allow)
        } else if action.targetFrame?.isMainFrame == false && (["about","blob"].contains(u?.scheme ?? "") || u?.standardizedFileURL == index.deletingLastPathComponent().appendingPathComponent("feature.html").standardizedFileURL) {
            decisionHandler(.allow)
        } else {
            if action.navigationType == .linkActivated, u?.absoluteString == "https://open-meteo.com/", let target = u {
                UIApplication.shared.open(target)
            }
            decisionHandler(.cancel)
        }
    }

    func userContentController(_ userContentController: WKUserContentController, didReceive message: WKScriptMessage) {
        guard message.frameInfo.isMainFrame, message.frameInfo.request.url?.standardizedFileURL == index.standardizedFileURL,
              let b = message.body as? [String: Any], let op = b["op"] as? String else { return }
        switch op {
        case "locate":
            guard let id = b["id"] as? Int else { return }
            if locationRequest != nil { finishLocation(nil) }
            locationRequest = id
            timeout = Timer.scheduledTimer(withTimeInterval: 12, repeats: false) { [weak self] _ in Task { @MainActor in self?.finishLocation(nil) } }
            if locator.authorizationStatus == .notDetermined { locator.requestWhenInUseAuthorization() }
            else { requestPosition() }
        case "plan":
            if let operation = b["operation"] as? String, let payload = b["payload"] as? String {
                plan.command(operation, payload: payload)
            }
        case "import","export":
            guard presentedViewController == nil else { return }
            do {
                let picker: UIDocumentPickerViewController
                if op == "export", let raw = b["json"] as? String, raw.utf8.count <= 1_450_000 {
                    let path = FileManager.default.temporaryDirectory.appendingPathComponent("YHWH-Weather-snippets.json")
                    try Data(raw.utf8).write(to: path, options: .atomic)
                    exportFile = path; picker = UIDocumentPickerViewController(forExporting: [path], asCopy: true)
                } else if op == "import" { picker = UIDocumentPickerViewController(forOpeningContentTypes: [.json], asCopy: true) }
                else { return }
                picker.delegate = self; present(picker, animated: true)
            } catch { send("snippet-file", ["message":"Could not open the file picker."]) }
        default: break
        }
    }

    func documentPicker(_ controller: UIDocumentPickerViewController, didPickDocumentsAt urls: [URL]) {
        if let file = exportFile { try? FileManager.default.removeItem(at: file); exportFile = nil; return }
        guard let url = urls.first, let size = try? url.resourceValues(forKeys: [.fileSizeKey]).fileSize,
              size <= 1_450_000, let data = try? String(contentsOf: url, encoding: .utf8) else {
            send("snippet-file", ["message":"Could not read the snippet file."]); return
        }
        send("snippet-file", ["json":data])
    }
    func documentPickerWasCancelled(_ controller: UIDocumentPickerViewController) {
        if let file = exportFile { try? FileManager.default.removeItem(at: file); exportFile = nil }
    }
    private func requestPosition() {
        guard locationRequest != nil else { return }
        switch locator.authorizationStatus {
        case .authorizedWhenInUse,.authorizedAlways: locator.requestLocation()
        case .denied,.restricted: finishLocation(nil)
        default: break
        }
    }
    func locationManagerDidChangeAuthorization(_ manager: CLLocationManager) { requestPosition() }
    func locationManager(_ manager: CLLocationManager, didFailWithError error: Error) { finishLocation(nil) }
    func locationManager(_ manager: CLLocationManager, didUpdateLocations locations: [CLLocation]) {
        guard let id = locationRequest, let loc = locations.last, loc.horizontalAccuracy >= 0, loc.horizontalAccuracy <= 20_000,
              abs(loc.timestamp.timeIntervalSinceNow) < 1800 else { finishLocation(nil); return }
        let lat = (loc.coordinate.latitude * 100).rounded()/100, lon = (loc.coordinate.longitude * 100).rounded()/100
        let fallback: [String: Any] = ["name":"Current location", "latitude":lat, "longitude":lon]
        timeout?.invalidate()
        timeout = Timer.scheduledTimer(withTimeInterval: 2, repeats: false) { [weak self] _ in Task { @MainActor in self?.finishLocation(fallback) } }
        geocoder.reverseGeocodeLocation(CLLocation(latitude: lat, longitude: lon)) { [weak self] marks, _ in
            guard let self = self, self.locationRequest == id else { return }
            var result = fallback
            if let mark = marks?.first {
                result["name"] = mark.locality ?? mark.subAdministrativeArea ?? "Current location"
                result["admin1"] = mark.administrativeArea; result["country"] = mark.country
            }
            self.finishLocation(result)
        }
    }
    private func finishLocation(_ place: [String: Any]?) {
        guard let id = locationRequest else { return }
        locationRequest = nil; timeout?.invalidate(); timeout = nil; geocoder.cancelGeocode(); locator.stopUpdatingLocation()
        var result: [String: Any] = ["id":id]; result["place"] = place
        send("weather-location", result)
    }
}
