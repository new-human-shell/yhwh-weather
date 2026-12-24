package app.optagent;

import android.content.res.AssetManager;
import android.net.Uri;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.HashMap;
import java.util.Map;

/** One local origin for storage, no remote pages, subframes or user-supplied assets.
 * Only code packaged in the APK can call the settings and account bridges. */
final class LocalAssets extends WebViewClient {
    @Override public void onPageStarted(WebView view,String url,android.graphics.Bitmap icon){
        org.yhwh.surface.FeatureSurfaceProvider.navigation(view,url,HOME);
        super.onPageStarted(view,url,icon);
    }

    private static final String HOST = "agent.appassets.androidplatform.net";
    static final String HOME = "https://" + HOST + "/agent/index.html";
    private final AssetManager assets;

    LocalAssets(AssetManager assets) {
        this.assets = assets;
    }

    @Override public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
        return !request.isForMainFrame() || !HOME.equals(request.getUrl().toString());
    }

    @Override public boolean shouldOverrideUrlLoading(WebView view, String url) {
        return !HOME.equals(url);
    }

    @Override public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
        Uri url = request.getUrl();
        String path = url.getEncodedPath();
        if (!"GET".equals(request.getMethod()) || !"https".equals(url.getScheme())
                || !HOST.equals(url.getEncodedAuthority()) || path == null
                || url.getEncodedQuery() != null || url.getEncodedFragment() != null
                || (request.isForMainFrame() && !HOME.equals(url.toString()))) return missing();
        String type;
        if ("/agent/index.html".equals(path)) type = "text/html";
        else if (path.matches("/agent/[a-zA-Z0-9_-]+\\.js")) type = "application/javascript";
        else if (path.matches("/agent/[a-zA-Z0-9_-]+\\.css")) type = "text/css";
        else return missing();

        try {
            InputStream data = assets.open(path.substring(1), AssetManager.ACCESS_STREAMING);
            Map<String, String> headers = new HashMap<>();
            headers.put("Cache-Control", "no-store");
            headers.put("X-Content-Type-Options", "nosniff");
            headers.put("Content-Security-Policy", "default-src 'none'; script-src 'self'; "
                + "style-src 'self'; img-src 'self' data:; connect-src 'none'; worker-src blob:; "
                + "frame-ancestors 'none'; base-uri 'none'; form-action 'none'");
            return new WebResourceResponse(type, type.startsWith("image/") ? null : "UTF-8",
                200, "OK", headers, data);
        } catch (IOException e) {
            return missing();
        }
    }

    private static WebResourceResponse missing() {
        return new WebResourceResponse("text/plain", "UTF-8", 404, "Not Found",
            null, new ByteArrayInputStream(new byte[0]));
    }
}
