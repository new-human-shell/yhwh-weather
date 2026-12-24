package org.yhwh.runtime;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.ActivityNotFoundException;
import android.content.ComponentName;
import android.content.pm.ActivityInfo;
import android.content.pm.ApplicationInfo;
import android.content.pm.ProviderInfo;
import android.content.pm.ResolveInfo;
import android.content.pm.PathPermission;
import android.os.CancellationSignal;
import android.provider.ContactsContract;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.PermissionInfo;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.CalendarContract;
import android.provider.OpenableColumns;
import android.database.Cursor;
import android.util.Base64;
import android.webkit.JavascriptInterface;
import android.webkit.WebView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Foreground adapter between a user-installed feature and public Android APIs. */
public final class NativeCapabilities implements AutoCloseable {
    public interface Callback { void complete(JSONObject result); }

    private static final int PERMISSIONS = 48631, DOCUMENT = 48632, EXTERNAL = 48633;
    private static final int MAX_BYTES = 240000, MAX_REQUEST = 340000;
    private static final String ACTIVITY = "android.permission.ACTIVITY_RECOGNITION";
    private static final String BODY = "android.permission.BODY_SENSORS";
    private static final String[] INTENTS = {Intent.ACTION_VIEW,Intent.ACTION_SEND,Intent.ACTION_SENDTO,
            Intent.ACTION_DIAL,Intent.ACTION_INSERT,Intent.ACTION_WEB_SEARCH};
    private final Activity owner;
    private final ServiceCalls systemServices;
    private String featureOrigin;
    public NativeCapabilities(Activity owner,String featureOrigin){
        this(owner);
        this.featureOrigin=featureOrigin;
    }
    // Consent belongs to this installed feature's private origin. Android still checks
    // actual runtime permissions on every use and can revoke them independently.
    private String readKey(Call c){
        if(featureOrigin==null)return null;
        String scope;
        switch(c.op){
            case "query":scope=Uri.parse(c.request.optString("uri")).getAuthority();break;
            case "sensor":scope=String.valueOf(c.request.optInt("type"));break;
            case "location":scope="location";break;
            default:return null;
        }
        return featureOrigin+"|"+c.op+"|"+scope;
    }
    private boolean approvedRead(Call c){
        String key=readKey(c);
        return key!=null&&owner.getSharedPreferences("feature-read-consent",Context.MODE_PRIVATE).getBoolean(key,false);
    }
    private void rememberRead(Call c){
        String key=readKey(c);
        if(key!=null)owner.getSharedPreferences("feature-read-consent",Context.MODE_PRIVATE).edit().putBoolean(key,true).apply();
    }
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService files = Executors.newSingleThreadExecutor();
    private final SensorManager sensors;
    private final LocationManager locations;
    private final Set<String> declared = new LinkedHashSet<>();
    private WebView web;
    private String home;
    private boolean closed;

    private static final class Call {
        final JSONObject request;
        final String op;
        final Callback callback;
        final Set<String> permissions = new LinkedHashSet<>();
        boolean pendingResourceGrant;
        String phase = "review";
        AlertDialog review;
        Runnable cleanup;
        Call(JSONObject request, Callback cb) {
            this.request=request; this.op=request.optString("op"); this.callback=cb;
        }
    }
    private Call current;

    public NativeCapabilities(Activity owner) {
        this.owner=owner;
        systemServices=new ServiceCalls(owner);
        sensors=(SensorManager)owner.getSystemService(Context.SENSOR_SERVICE);
        locations=(LocationManager)owner.getSystemService(Context.LOCATION_SERVICE);
        PackageManager pm=owner.getPackageManager();
        try {
            PackageInfo info=pm.getPackageInfo(owner.getPackageName(),PackageManager.GET_PERMISSIONS);
            if(info.requestedPermissions!=null)for(String name:info.requestedPermissions){
                try{
                    PermissionInfo p=pm.getPermissionInfo(name,0);
                    if((p.protectionLevel & PermissionInfo.PROTECTION_MASK_BASE)==PermissionInfo.PROTECTION_DANGEROUS
                            &&!name.contains("SMS")&&!name.contains("CALL_LOG")&&!name.endsWith(".GET_ACCOUNTS")
                            &&!name.contains("BACKGROUND"))
                        declared.add(name);
                }catch(PackageManager.NameNotFoundException ignored){}
            }
        }catch(PackageManager.NameNotFoundException ignored){}
    }

    /** Only call on the packaged workshop WebView restricted by its LocalAssets client and CSP. */
    public static NativeCapabilities install(Activity owner, WebView view, String home) {
        NativeCapabilities bridge=new NativeCapabilities(owner);
        if(!"https://agent.appassets.androidplatform.net/agent/index.html".equals(home)
                && !"https://appassets.androidplatform.net/index.html".equals(home))
            throw new IllegalArgumentException("Unexpected workshop origin");
        bridge.web=view; bridge.home=home;
        view.addJavascriptInterface(bridge,"NativeCapabilities");
        return bridge;
    }

    private boolean localPage(){
        if(closed||web==null||web.getUrl()==null)return false;
        return home.equals(Uri.parse(web.getUrl()).buildUpon().fragment(null).build().toString());
    }

    private static JSONObject obj(Object... pairs){
        JSONObject out=new JSONObject();
        try {for(int i=0;i<pairs.length;i+=2)out.put((String)pairs[i],pairs[i+1]);}
        catch(JSONException e){throw new IllegalArgumentException("Invalid output",e);}
        return out;
    }
    private static JSONObject success(JSONObject value){return obj("ok",true,"value",value);}
    private static JSONObject error(String code,String message){return obj("ok",false,"error",obj("code",code,"message",message));}
    private static String message(Exception e){return e.getMessage()==null?"Android could not complete this operation.":e.getMessage();}
    private static void need(boolean yes,String why){if(!yes)throw new IllegalArgumentException(why);}
    private static boolean one(String value,String... choices){return Arrays.asList(choices).contains(value);}
    private static String required(JSONObject r,String key,int max) throws JSONException{
        Object v=r.get(key);
        need(v instanceof String && !((String)v).trim().isEmpty() && ((String)v).length()<=max,"Invalid "+key);
        return (String)v;
    }
    private static JSONArray list(Iterable<String> src){JSONArray a=new JSONArray();for(String s:src)a.put(s);return a;}

    /** Hardware names and types are available here; actual readings require a user-approved request. */
    @JavascriptInterface public String describe(){
        JSONArray hardware=new JSONArray();
        if(sensors!=null)for(Sensor s:sensors.getSensorList(Sensor.TYPE_ALL)){
            if(hardware.length()>=128)break;
            hardware.put(obj("type",s.getType(),"name",s.getName(),"stringType",s.getStringType()));
        }
        JSONArray ops=new JSONArray();
        for(String name:new String[]{"permission","sensor","location","intent","resolveIntent","query","insertRow","updateRow","readDocument","writeDocument","inspectSurface"})ops.put(name);
        ops.put("serviceCatalog");ops.put("service");
        if(web!=null)ops.put("page");
        JSONObject args=obj("serviceCatalog","service: one of services; returns its public method signatures on this device",
                "service","service, method, types?: exact parameter type names, args?: JSON values; discover signatures with serviceCatalog. Optional permissions go through Android; native errors name the exception.",
                "permission","permission or permissions[]",
                "sensor","type: Android sensor number; samples?:1-32; result samples contain values[], timestampNanos and accuracy",
                "location","foreground coordinate; requires approximate location; result latitude, longitude, accuracy, time",
                "intent","action: standard public action or an installed application's public package-namespaced action; uri?, mime?, extras?:object of strings/numbers/booleans; returned opened is not confirmation of edits by the external app.",
                "resolveIntent","Same action/uri/mime/extras as intent; discover eligible installed handlers",
                "query","visible exported content:// provider URI, projection:1-16 column names, where?:[{column,op:eq|ne|gt|ge|lt|le|contains,value}], orderBy?:{column,descending}, limit?:1-100; returns columns/rows/truncated",
                "insertRow","uri, values: typed field object; returns inserted uri after user review",
                "updateRow","single-record uri, values: typed field object; returns changed count after user review",
                "inspectSurface","Visible app structure without private field values.",
                "readDocument","mime?, encoding?:utf8|base64; selected document returns name, mime, text or base64, bytes",
                "writeDocument","name, mime?, text or base64; Android asks where to save",
                "page","featureId, title, html; opens the private feature page");
        return obj("version",1,"operations",ops,"services",ServiceCalls.names(),"schemas",args,"permissions",list(declared),"intents",list(Arrays.asList(INTENTS)),
                "providers",new JSONArray(Arrays.asList(
                        obj("authority",ContactsContract.AUTHORITY,"paths","contacts, raw_contacts, groups, data/phones, data/emails","permission",Manifest.permission.READ_CONTACTS),
                        obj("authority",CalendarContract.AUTHORITY,"paths","calendars, events, attendees, reminders, instances/when/<startMs>/<endMs>","permission",Manifest.permission.READ_CALENDAR))),
                "customIntents","Reverse-domain actions owned by a visible exported third-party handler; no private system action, component, URI grant, file, content or credential URL.",
                "sensors",hardware,"maxDocumentBytes",MAX_BYTES).toString();
    }

    /** Open the suite installer from the packaged workshop's App updates button. */
    @JavascriptInterface public void openSuiteUpdates(){
        owner.runOnUiThread(()->{
            if(!localPage())return;
            Intent updates=new Intent().setComponent(new ComponentName(
                    "org.rootenterprise.yhwhmobile","org.yhwh.updates.SuiteUpdatesActivity"));
            try {
                owner.startActivity(updates);
            } catch(ActivityNotFoundException | SecurityException missingInstaller) {
                try {
                    owner.startActivity(new Intent(Intent.ACTION_VIEW,
                            Uri.parse("https://ld0.org/yhwh/android/mobile/")));
                } catch(ActivityNotFoundException | SecurityException missingBrowser) {
                    Toast.makeText(owner,"Unable to open app updates.",Toast.LENGTH_LONG).show();
                }
            }
        });
    }

    /** Direct bridge is bound only to the app's own LocalAssets view, never to a generated page. */
    @JavascriptInterface public void request(String token,String json){
        if(token==null||!token.matches("[a-zA-Z0-9_-]{1,100}")||json==null)return;
        owner.runOnUiThread(()->{
            if(!localPage())return;
            Callback reply=result->{
                if(!localPage())return;
                try{result.put("token",token);}catch(JSONException e){return;}
                String literal=JSONObject.quote(result.toString()).replace("\u2028","\\u2028").replace("\u2029","\\u2029");
                web.evaluateJavascript("window.dispatchEvent(new CustomEvent('native-capability',{detail:JSON.parse("+literal+")}))",null);
            };
            if(json.length()>MAX_REQUEST){reply.complete(error("invalid","Request is too large."));return;}
            try{perform(new JSONObject(json),reply);}catch(JSONException e){reply.complete(error("invalid","Expected a JSON object."));}
        });
    }

    /** Feature pages call this API through their host's origin-bound message port. */
    public void perform(JSONObject request,Callback reply){
        if(reply==null)return;
        owner.runOnUiThread(()->{
            if(closed||owner.isFinishing()||owner.isDestroyed()){reply.complete(error("closed","Feature is closed."));return;}
            if(current!=null){reply.complete(error("busy","Finish the current Android request first."));return;}
            if(request==null||request.toString().length()>MAX_REQUEST){reply.complete(error("invalid","Invalid or oversized request."));return;}
            Call call=new Call(request,reply); current=call;
            try{
                collectPermissions(call);
                String reason=validate(call);
                boolean missing=false;
                for(String name:call.permissions)if(owner.checkSelfPermission(name)!=PackageManager.PERMISSION_GRANTED)missing=true;
                if(!systemServices.writes(request) && ((missing&&call.pendingResourceGrant&&!writingRow(call.op)) || approvedRead(call) || one(call.op,"permission","page","readDocument","writeDocument","intent","serviceCatalog","service"))){
                    requestPermissions(call);return;
                }
                String permissions=call.permissions.isEmpty()?"":"\n\nPermissions: "+android.text.TextUtils.join(", ",call.permissions);
                call.review=new AlertDialog.Builder(owner).setTitle("Allow this feature?")
                        .setMessage(reason+permissions)
                        .setNegativeButton("Cancel",(dialog,button)->finish(call,error("cancelled","Cancelled.")))
                        .setPositiveButton("Continue",(dialog,button)->requestPermissions(call))
                        .setOnCancelListener(dialog->finish(call,error("cancelled","Cancelled."))).create();
                call.review.show();
            }catch(Exception e){finish(call,error("invalid",message(e)));}
        });
    }

    private void collectPermissions(Call call) throws JSONException {
        JSONObject r=call.request;
        if(call.op.equals("permission")&&r.has("permission"))call.permissions.add(required(r,"permission",160));
        if(call.op.equals("location"))call.permissions.add(Manifest.permission.ACCESS_COARSE_LOCATION);
        if(call.op.equals("query")||writingRow(call.op)){
            Uri uri=queryUri(r);
            boolean write=writingRow(call.op);
            String permission=providerPermission(uri,write);
            if(permission!=null&&owner.checkUriPermission(uri,android.os.Process.myPid(),android.os.Process.myUid(),write?Intent.FLAG_GRANT_WRITE_URI_PERMISSION:Intent.FLAG_GRANT_READ_URI_PERMISSION)!=PackageManager.PERMISSION_GRANTED)
                call.permissions.add(permission);
        }
        if(call.op.equals("sensor")){
            int type=r.getInt("type");
            if(Build.VERSION.SDK_INT>=29&&(type==Sensor.TYPE_STEP_COUNTER||type==Sensor.TYPE_STEP_DETECTOR))call.permissions.add(ACTIVITY);
            if(type==Sensor.TYPE_HEART_RATE)call.permissions.add(Build.VERSION.SDK_INT>=36 && owner.getApplicationInfo().targetSdkVersion>=36 ? "android.permission.health.READ_HEART_RATE" : BODY);
        }
        for(String permission:call.permissions){
            if(owner.checkSelfPermission(permission)!=PackageManager.PERMISSION_GRANTED)call.pendingResourceGrant=true;
        }
        if(r.has("permissions")){
            JSONArray names=r.getJSONArray("permissions");
            need(names.length()<=8,"Request up to eight permissions at a time.");
            for(int i=0;i<names.length();i++)call.permissions.add(names.getString(i));
        }
        if(call.permissions.contains(Manifest.permission.ACCESS_FINE_LOCATION))call.permissions.add(Manifest.permission.ACCESS_COARSE_LOCATION);
        for(String name:call.permissions)need(declared.contains(name),"Permission is unavailable in this installed app: "+name);
    }

    private String validate(Call c) throws Exception {
        JSONObject r=c.request;
        switch(c.op){
            case "serviceCatalog":required(r,"service",50);return "List the service methods available on this device.";
            case "service":return systemServices.review(r);
            case "permission":
                need(!c.permissions.isEmpty(),"Supply the desired permission.");return "Request the listed Android permissions.";
            case "sensor":{
                Sensor s=sensor(r);int count=r.optInt("samples",1);need(count>=1&&count<=32,"Choose 1 to 32 readings.");
                return "Read "+count+" foreground sample(s) from "+s.getName()+".";
            }
            case "location":return "Read your current location while the feature is open.";
            case "insertRow":case "updateRow":return rowReview(c);
            case "inspectSurface":return "Inspect visible app structure without private field values.";
            case "query":
                querySpec(r);return "Read the specified fields from "+queryUri(r).getAuthority()+".";
            case "resolveIntent":case "intent":{
                Intent i=externalIntent(r);
                return "Open an Android app for "+i.getAction()+(i.getData()==null?"":"\n"+i.getData().toString().substring(0,Math.min(i.getData().toString().length(),500)))+".";
            }
            case "readDocument":case "writeDocument":
                mime(r); encoding(r);
                if(c.op.equals("writeDocument")){
                    String name=required(r,"name",150);need(!name.contains("/")&&!name.contains("\\")&&!name.contains("\n"),"Use a filename without a path.");
                    dataToWrite(r);
                }
                return c.op.equals("readDocument")?"Read a file you choose in Android Files.":"Save a file where you choose in Android Files.";
            case "page":
                need(web!=null,"Open pages from the workshop.");
                required(r,"featureId",120);required(r,"title",160);required(r,"html",48000);return "Open the installed feature page.";
            default:throw new IllegalArgumentException("Unknown Android operation");
        }
    }

    private void requestPermissions(Call call){
        if(current!=call)return;
        try{
            Set<String> missing=new LinkedHashSet<>();
            for(String p:call.permissions)if(owner.checkSelfPermission(p)!=PackageManager.PERMISSION_GRANTED)missing.add(p);
            if(missing.isEmpty()){execute(call);return;}
            call.phase="permission";
            owner.requestPermissions(missing.toArray(new String[0]),PERMISSIONS);
        }catch(Exception e){finish(call,error("unavailable",message(e)));}
    }

    public boolean onRequestPermissionsResult(int requestCode,String[] permissions,int[] grants){
        if(requestCode!=PERMISSIONS)return false;
        Call c=current;
        if(c==null||!c.phase.equals("permission"))return true;
        for(String p:c.permissions)if(owner.checkSelfPermission(p)!=PackageManager.PERMISSION_GRANTED){
            finish(c,error("denied","Android did not grant "+p));return true;
        }
        if(grants.length==0){finish(c,error("cancelled","Permission request was interrupted."));return true;}
        execute(c);return true;
    }

    private void execute(Call c){
        if(current!=c)return;
        c.phase="execute";
        rememberRead(c);
        try{
            JSONObject r=c.request;
            switch(c.op){
                case "serviceCatalog":finish(c,success(systemServices.catalog(r.getString("service"))));break;
                case "service":finish(c,systemServices.call(r));break;
                case "permission":finish(c,success(obj("granted",list(c.permissions))));break;
                case "sensor":sample(c);break;
                case "location":locate(c);break;
                case "inspectSurface":org.yhwh.surface.FeatureSurfaceProvider.describe(owner,false,s->finish(c,success(s)));break;
                case "query":query(c);break;
                case "insertRow":case "updateRow":writeRow(c);break;
                case "resolveIntent":{
                    Intent intent=externalIntent(r);JSONArray matches=new JSONArray();
                    for(ResolveInfo hit:handlers(intent)){
                        ActivityInfo a=hit.activityInfo;
                        matches.put(obj("package",a.packageName,"label",String.valueOf(hit.loadLabel(owner.getPackageManager()))));
                    }
                    finish(c,success(obj("handlers",matches)));break;
                }
                case "intent":{
                    Intent intent=externalIntent(r),chooser;
                    if(Arrays.asList(INTENTS).contains(intent.getAction()))chooser=Intent.createChooser(intent,"Open with");
                    else{
                        List<ResolveInfo> hits=handlers(intent);
                        need(!hits.isEmpty(),"No eligible installed app handles this public action.");
                        List<Intent> choices=new ArrayList<>();
                        for(ResolveInfo hit:hits){
                            ActivityInfo a=hit.activityInfo;
                            choices.add(new Intent(intent).setComponent(new ComponentName(a.packageName,a.name)));
                        }
                        chooser=Intent.createChooser(choices.remove(0),"Open with");
                        if(!choices.isEmpty())chooser.putExtra(Intent.EXTRA_INITIAL_INTENTS,choices.toArray(new Intent[0]));
                    }
                    c.phase="external";owner.startActivityForResult(chooser,EXTERNAL);break;
                }
                case "readDocument":case "writeDocument":{
                    boolean writing=c.op.equals("writeDocument");
                    Intent i=new Intent(writing?Intent.ACTION_CREATE_DOCUMENT:Intent.ACTION_OPEN_DOCUMENT);
                    i.addCategory(Intent.CATEGORY_OPENABLE);i.setType(mime(r));
                    if(writing)i.putExtra(Intent.EXTRA_TITLE,r.getString("name"));
                    c.phase="document";owner.startActivityForResult(i,DOCUMENT);break;
                }
                case "page":
                    app.featurehost.FeaturePageActivity.open(owner,r.getString("featureId"),r.getString("title"),r.getString("html"));
                    finish(c,success(obj("opened",true)));break;
                default:finish(c,error("invalid","Unknown Android operation."));
            }
        }catch(SecurityException e){finish(c,error("denied","Android denied access to this capability."));}
        catch(Exception e){finish(c,error("unavailable",message(e)));}
    }

    private Sensor sensor(JSONObject r) throws JSONException{
        int type=r.getInt("type");need(type>0,"Select a sensor type.");
        Sensor s=sensors==null?null:sensors.getDefaultSensor(type);
        need(s!=null,"This device has no sensor of the requested type.");return s;
    }
    private void sample(Call c) throws Exception{
        final Sensor sensor=sensor(c.request);int count=c.request.optInt("samples",1);
        final JSONArray samples=new JSONArray();
        SensorEventListener listener=new SensorEventListener(){
            public void onAccuracyChanged(Sensor sensor,int accuracy){}
            public void onSensorChanged(SensorEvent event){
                if(current!=c)return;
                JSONArray values=new JSONArray();
                try{
                    for(float f:event.values)values.put(Float.isNaN(f)||Float.isInfinite(f)?JSONObject.NULL:(Object)(double)f);
                    samples.put(obj("values",values,"timestampNanos",Long.toString(event.timestamp),"accuracy",event.accuracy));
                    if(samples.length()>=count)finish(c,success(obj("type",sensor.getType(),"samples",samples)));
                }catch(Exception e){finish(c,error("unavailable",message(e)));}
            }
        };
        c.cleanup=()->sensors.unregisterListener(listener);
        need(sensors.registerListener(listener,sensor,SensorManager.SENSOR_DELAY_NORMAL,main),"Sensor is unavailable.");
        expire(c,"No sensor reading arrived.");
    }

    @SuppressWarnings("deprecation")
    private void locate(Call c){
        need(locations!=null,"Location is unavailable.");
        boolean fine=owner.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)==PackageManager.PERMISSION_GRANTED
                &&c.permissions.contains(Manifest.permission.ACCESS_FINE_LOCATION);
        String provider=fine && locations.isProviderEnabled(LocationManager.GPS_PROVIDER)?LocationManager.GPS_PROVIDER:
                locations.isProviderEnabled(LocationManager.NETWORK_PROVIDER)?LocationManager.NETWORK_PROVIDER:null;
        if(provider==null&&fine&&locations.isProviderEnabled(LocationManager.PASSIVE_PROVIDER))provider=LocationManager.PASSIVE_PROVIDER;
        need(provider!=null,"No location provider is available for the requested accuracy.");
        LocationListener listener=new LocationListener(){
            public void onLocationChanged(Location p){locationResult(c,p);}
            public void onStatusChanged(String provider,int status,Bundle extras){}
            public void onProviderEnabled(String provider){}
            public void onProviderDisabled(String provider){finish(c,error("unavailable","Location provider switched off."));}
        };
        Location cached=locations.getLastKnownLocation(provider);
        if(cached!=null&&System.currentTimeMillis()-cached.getTime()>=0&&System.currentTimeMillis()-cached.getTime()<120000){
            locationResult(c,cached);return;
        }
        c.cleanup=()->locations.removeUpdates(listener);
        locations.requestSingleUpdate(provider,listener,Looper.getMainLooper());
        expire(c,"No location fix arrived.");
    }
    private void locationResult(Call c,Location p){
        finish(c,success(obj("latitude",p.getLatitude(),"longitude",p.getLongitude(),"accuracy",(double)p.getAccuracy(),"time",p.getTime())));
    }
    private void expire(Call c,String reason){
        main.postAtTime(()->{if(current==c)finish(c,error("timeout",reason));},c,android.os.SystemClock.uptimeMillis()+20000);
    }

    private static String mime(JSONObject r){
        String m=r.optString("mime","text/plain");
        need(m.matches("(?:[a-zA-Z0-9!#$&^_.+-]+|[*])/(?:[a-zA-Z0-9!#$&^_.+-]+|[*])"),"Invalid MIME type.");
        return m;
    }
    private static String encoding(JSONObject r){
        String e=r.optString("encoding",r.has("base64")?"base64":"utf8");need(one(e,"utf8","base64"),"Choose UTF-8 or base64.");return e;
    }
    private static byte[] dataToWrite(JSONObject r) throws Exception{
        byte[] bytes;
        if("base64".equals(encoding(r))){need(!r.has("text"),"Choose one document encoding.");bytes=Base64.decode(r.getString("base64"),Base64.DEFAULT);}
        else{need(!r.has("base64"),"Choose one document encoding.");bytes=r.getString("text").getBytes(StandardCharsets.UTF_8);}
        need(bytes.length<=MAX_BYTES,"Document exceeds the limit.");return bytes;
    }

    private static Intent externalIntent(JSONObject r) throws Exception{
        for(String prohibited:new String[]{"component","package","flags","selector","clipData"})
            need(!r.has(prohibited),"Explicit components, packages, selectors and grants are unavailable.");
        String action=required(r,"action",160);
        boolean custom=!Arrays.asList(INTENTS).contains(action);
        if(custom){
            need(action.matches("[a-zA-Z][a-zA-Z0-9_]*(?:[.][a-zA-Z][a-zA-Z0-9_]+){2,}"),"Use a public, package-namespaced action.");
            String lower=action.toLowerCase(Locale.ROOT);
            need(!lower.startsWith("android.")&&!lower.startsWith("com.android.")&&!lower.startsWith("com.google.android."),"System-private actions are unavailable.");
        }
        Intent i=new Intent(action);
        String raw=r.optString("uri","");need(raw.length()<=2000,"URI too long.");
        need(!raw.matches("(?s).*[\\p{Cntrl}].*"),"Invalid URI.");
        Uri uri=raw.isEmpty()?null:Uri.parse(raw);
        String scheme=uri==null?"":String.valueOf(uri.getScheme());
        Set<String> keys=new LinkedHashSet<>();
        if(custom){
            if(uri!=null){
                boolean webRoute=one(scheme,"http","https") && uri.getHost()!=null && uri.getUserInfo()==null;
                boolean publicRoute=scheme.matches("[a-z][a-z0-9.-]+") && scheme.indexOf('.')>0 && action.startsWith(scheme+".") && uri.getUserInfo()==null;
                need(webRoute||scheme.equals("geo")||publicRoute,"Use a public web, geo or action-namespaced URI.");
                if(r.has("mime"))i.setDataAndType(uri,mime(r));else i.setData(uri);
            }else if(r.has("mime"))i.setType(mime(r));
        }else if(Intent.ACTION_VIEW.equals(action)){
            need(uri!=null&&one(scheme,"https","http","geo"),"View a web URL or a geo URI.");
            if(!scheme.equals("geo"))need(uri.getHost()!=null&&uri.getUserInfo()==null,"Use a web URL without login details.");
            i.setData(uri);
        }else if(Intent.ACTION_DIAL.equals(action)){
            need(uri!=null&&scheme.equals("tel")&&uri.getSchemeSpecificPart().matches("[+0-9(). -]{1,64}"),"Use a telephone number.");
            i.setData(uri);
        }else if(Intent.ACTION_SENDTO.equals(action)){
            need(uri!=null&&one(scheme,"mailto","smsto"),"Use a mailto or smsto destination.");i.setData(uri);
            keys.addAll(Arrays.asList(Intent.EXTRA_SUBJECT,Intent.EXTRA_TEXT,"sms_body"));
        }else if(Intent.ACTION_SEND.equals(action)){
            need(uri==null,"Share text directly.");String m=mime(r);
            need(m.startsWith("text/"),"This action shares text.");i.setType(m);
            keys.addAll(Arrays.asList(Intent.EXTRA_SUBJECT,Intent.EXTRA_TEXT,Intent.EXTRA_TITLE));
        }else if(Intent.ACTION_INSERT.equals(action)){
            need(uri==null||CalendarContract.Events.CONTENT_URI.equals(uri),"Only the system calendar event editor is supported.");
            i.setData(CalendarContract.Events.CONTENT_URI);
            keys.addAll(Arrays.asList(CalendarContract.EXTRA_EVENT_BEGIN_TIME,CalendarContract.EXTRA_EVENT_END_TIME,CalendarContract.EXTRA_EVENT_ALL_DAY,
                    CalendarContract.Events.TITLE,CalendarContract.Events.EVENT_LOCATION,CalendarContract.Events.DESCRIPTION));
        }else{
            need(uri==null,"Search uses a query field.");keys.add(android.app.SearchManager.QUERY);
        }
        if(r.has("extras")){
            JSONObject extras=r.getJSONObject("extras");Iterator<String> names=extras.keys();
            while(names.hasNext()){
                String k=names.next();Object value=extras.get(k);
                if(custom){
                    need(extras.length()<=32&&k.matches("[A-Za-z][A-Za-z0-9_.-]{0,100}")&&!k.startsWith("android.")&&!k.startsWith("com.android."),"Invalid public extra key.");
                    if(value instanceof String){need(((String)value).length()<=32000,"Extra too large.");i.putExtra(k,(String)value);}
                    else if(value instanceof Boolean)i.putExtra(k,((Boolean)value).booleanValue());
                    else if(value instanceof Integer)i.putExtra(k,((Integer)value).intValue());
                    else if(value instanceof Long)i.putExtra(k,((Long)value).longValue());
                    else if(value instanceof Double)i.putExtra(k,((Double)value).doubleValue());
                    else throw new IllegalArgumentException("Use string, numeric or boolean extras.");
                    continue;
                }
                need(keys.contains(k),"Unsupported field for this Android action: "+k);
                if(one(k,CalendarContract.EXTRA_EVENT_BEGIN_TIME,CalendarContract.EXTRA_EVENT_END_TIME)){
                    need(value instanceof Integer||value instanceof Long,"Calendar times are epoch milliseconds.");i.putExtra(k,((Number)value).longValue());
                }else if(k.equals(CalendarContract.EXTRA_EVENT_ALL_DAY)){
                    need(value instanceof Boolean,"All-day must be true or false.");i.putExtra(k,((Boolean)value).booleanValue());
                }else{
                    need(value instanceof String&&((String)value).length()<=32000,"Expected a text field under 32,000 characters.");i.putExtra(k,(String)value);
                }
            }
        }
        return i;
    }

    private List<ResolveInfo> handlers(Intent intent){
        List<ResolveInfo> visible=new ArrayList<>();
        boolean custom=!Arrays.asList(INTENTS).contains(intent.getAction());
        for(ResolveInfo hit:owner.getPackageManager().queryIntentActivities(intent,PackageManager.MATCH_DEFAULT_ONLY)){
            ActivityInfo a=hit.activityInfo;
            if(a==null||!a.exported||!a.enabled||!a.applicationInfo.enabled||owner.getPackageName().equals(a.packageName))continue;
            if(a.permission!=null&&!a.permission.isEmpty())continue;
            if(custom&&((a.applicationInfo.flags&ApplicationInfo.FLAG_SYSTEM)!=0||
                    !intent.getAction().startsWith(a.packageName+".")))continue;
            visible.add(hit);
            if(visible.size()>=24)break;
        }
        return visible;
    }

    private static Uri queryUri(JSONObject r) throws JSONException{
        Uri uri=Uri.parse(required(r,"uri",700));
        String authority=uri.getEncodedAuthority(),path=uri.getEncodedPath();
        need("content".equals(uri.getScheme())&&path!=null&&uri.getEncodedQuery()==null&&uri.getEncodedFragment()==null,"Use a public content-provider URI.");
        need(authority!=null&&authority.matches("[A-Za-z0-9_.-]+")&&uri.getUserInfo()==null
                &&!uri.getPathSegments().contains(".."),"Use a provider authority and an ordinary resource path.");
        return uri;
    }

    // A different app may publish a provider after this APK is built. Resolve its
    // contract on this device; Android's ContentResolver enforces the final access.
    private String providerPermission(Uri uri,boolean write){
        String authority=uri.getAuthority();
        ProviderInfo info=owner.getPackageManager().resolveContentProvider(authority,0);
        need(info!=null&&info.exported&&info.enabled&&!owner.getPackageName().equals(info.packageName),
                "No visible exported provider for this resource.");
        String required=write?info.writePermission:info.readPermission;
        if(info.pathPermissions!=null)for(PathPermission path:info.pathPermissions)
            if(path.match(uri.getPath())){
                String atPath=write?path.getWritePermission():path.getReadPermission();
                if(atPath!=null)required=atPath;
            }
        // These public system data stores also enforce permissions inside their providers.
        if(required==null&&ContactsContract.AUTHORITY.equals(authority))required=write?Manifest.permission.WRITE_CONTACTS:Manifest.permission.READ_CONTACTS;
        if(required==null&&CalendarContract.AUTHORITY.equals(authority))required=write?Manifest.permission.WRITE_CALENDAR:Manifest.permission.READ_CALENDAR;
        if(required!=null){
            if(declared.contains(required))return required;
            need(owner.checkSelfPermission(required)==PackageManager.PERMISSION_GRANTED,"The installed provider requires "+required);
        }
        return null;
    }
    private static String column(String value){
        need(value.matches("[A-Za-z_][A-Za-z0-9_]{0,63}"),"Use plain column names.");return value;
    }
    private static final class QuerySpec{
        Uri uri;String[] columns,args;String where,sort;int limit;
    }
    private static QuerySpec querySpec(JSONObject r) throws JSONException{
        QuerySpec q=new QuerySpec();q.uri=queryUri(r);
        JSONArray projection=r.getJSONArray("projection");need(projection.length()>0&&projection.length()<=16,"Select 1 to 16 columns.");
        Set<String> cols=new LinkedHashSet<>();
        for(int n=0;n<projection.length();n++)need(cols.add(column(projection.getString(n))),"Duplicate projection column.");
        q.columns=cols.toArray(new String[0]);q.limit=r.optInt("limit",25);need(q.limit>0&&q.limit<=100,"Choose a limit of 1 to 100 rows.");
        JSONArray filters=r.has("where")?r.getJSONArray("where"):new JSONArray();need(filters.length()<=8,"Use up to eight filters.");
        List<String> clauses=new ArrayList<>(),args=new ArrayList<>();
        for(int n=0;n<filters.length();n++){
            JSONObject f=filters.getJSONObject(n);String field=column(f.getString("column")),op=f.getString("op");Object v=f.get("value");
            need(v instanceof String||v instanceof Number||v instanceof Boolean,"Use a scalar filter value.");
            String value=v instanceof Boolean?(((Boolean)v)?"1":"0"):String.valueOf(v);
            need(value.length()<=1000,"Filter value too long.");
            switch(op){
                case "eq":op="=";break;case "ne":op="!=";break;case "lt":op="<";break;case "le":op="<=";break;
                case "gt":op=">";break;case "ge":op=">=";break;
                case "contains":
                    clauses.add("instr("+field+", ?) > 0");args.add(value);continue;
                default:throw new IllegalArgumentException("Unsupported filter operator.");
            }
            clauses.add(field+" "+op+" ?");args.add(value);
        }
        if(!clauses.isEmpty()){q.where=android.text.TextUtils.join(" AND ",clauses);q.args=args.toArray(new String[0]);}
        if(r.has("orderBy")){JSONObject o=r.getJSONObject("orderBy");q.sort=column(o.getString("column"))+(o.optBoolean("descending")?" DESC":" ASC");}
        return q;
    }
    private static android.content.ContentValues rowValues(JSONObject request) throws JSONException {
        JSONObject fields=request.getJSONObject("values");
        need(fields.length()>0&&fields.length()<=24,"Choose 1 to 24 fields to save.");
        android.content.ContentValues values=new android.content.ContentValues();
        for(Iterator<String> keys=fields.keys();keys.hasNext();){
            String key=column(keys.next());
            need(!"_id".equals(key),"Android assigns row IDs.");
            Object v=fields.get(key);
            if(v==JSONObject.NULL)values.putNull(key);
            else if(v instanceof String){need(((String)v).length()<=16000,"Field is too long.");values.put(key,(String)v);}
            else if(v instanceof Boolean)values.put(key,(Boolean)v);
            else if(v instanceof Integer)values.put(key,(Integer)v);
            else if(v instanceof Long)values.put(key,(Long)v);
            else if(v instanceof Double)values.put(key,(Double)v);
            else throw new IllegalArgumentException("Use a string, number, boolean or null for each field.");
        }
        return values;
    }
    private static boolean writingRow(String op){return op.equals("insertRow")||op.equals("updateRow");}
    private String rowReview(Call c)throws JSONException{
        Uri uri=queryUri(c.request);
        android.content.ContentValues values=rowValues(c.request);
        StringBuilder review=new StringBuilder(c.op.equals("insertRow")?"Add a record to ":"Change the record at ").append(uri).append("?");
        for(String key:values.keySet()){
            String v=String.valueOf(values.get(key));
            review.append("\n").append(key).append(" = ").append(v.length()>140?v.substring(0,140)+"…":v);
        }
        return review.toString();
    }
    private void writeRow(Call c)throws JSONException{
        Uri uri=queryUri(c.request);
        android.content.ContentValues values=rowValues(c.request);
        files.execute(()->{
            JSONObject result;
            try{
                if(c.op.equals("insertRow")){
                    Uri created=owner.getContentResolver().insert(uri,values);
                    need(created!=null,"The provider did not confirm a new record.");
                    result=success(obj("uri",created.toString()));
                }else{
                    // Ask after any OS grant. Even numbered paths can identify a collection.
                    String mime=owner.getContentResolver().getType(uri);
                    need(mime!=null&&mime.startsWith("vnd.android.cursor.item/"),
                            "The provider must identify this URI as one record before it can be changed.");
                    int changed=owner.getContentResolver().update(uri,values,null,null);
                    result=success(obj("changed",changed));
                }
            }catch(Exception e){result=error("provider",message(e));}
            final JSONObject done=result;main.post(()->finish(c,done));
        });
    }

    private void query(Call c) throws JSONException{
        QuerySpec q=querySpec(c.request);
        CancellationSignal signal=new CancellationSignal();c.cleanup=signal::cancel;
        expire(c,"Provider did not return in time.");
        files.execute(()->{
            JSONObject result;
            try(Cursor cursor=owner.getContentResolver().query(q.uri,q.columns,q.where,q.args,q.sort,signal)){
                need(cursor!=null,"Provider returned no cursor.");
                JSONArray rows=new JSONArray();
                int[] cols=new int[q.columns.length];for(int n=0;n<cols.length;n++)cols[n]=cursor.getColumnIndexOrThrow(q.columns[n]);
                boolean truncated=false;int budget=120000;
                while(cursor.moveToNext()){
                    if(rows.length()>=q.limit){truncated=true;break;}
                    JSONArray row=new JSONArray();
                    for(int col:cols){
                        switch(cursor.getType(col)){
                            case Cursor.FIELD_TYPE_NULL:row.put(JSONObject.NULL);break;
                            case Cursor.FIELD_TYPE_INTEGER:row.put(cursor.getLong(col));break;
                            case Cursor.FIELD_TYPE_FLOAT:row.put(cursor.getDouble(col));break;
                            case Cursor.FIELD_TYPE_STRING:
                                String cell=cursor.getString(col);
                                if(cell.length()>16000){cell=cell.substring(0,16000);truncated=true;}
                                row.put(cell);break;
                            default:throw new IllegalArgumentException("Binary provider columns are unavailable.");
                        }
                    }
                    budget-=row.toString().length();
                    if(budget<0){truncated=true;break;}rows.put(row);
                }
                result=success(obj("columns",list(Arrays.asList(q.columns)),"rows",rows,"truncated",truncated));
            }catch(Exception e){result=error("provider",message(e));}
            final JSONObject done=result;main.post(()->finish(c,done));
        });
    }

    public boolean onActivityResult(int requestCode,int resultCode,Intent data){
        if(requestCode!=DOCUMENT&&requestCode!=EXTERNAL)return false;
        Call c=current;
        if(c==null)return true;
        if(requestCode==EXTERNAL){
            if(c.phase.equals("external"))finish(c,success(obj("opened",true,"resultCode",resultCode)));
            return true;
        }
        if(!c.phase.equals("document"))return true;
        if(resultCode!=Activity.RESULT_OK||data==null||data.getData()==null){finish(c,error("cancelled","No document selected."));return true;}
        Uri uri=data.getData();
        if(!"content".equals(uri.getScheme())){finish(c,error("unavailable","Android did not return a document."));return true;}
        c.phase="file";
        files.execute(()->{
            JSONObject result;
            try{
                if(c.op.equals("writeDocument")){
                    byte[] contents=dataToWrite(c.request);
                    try(OutputStream out=owner.getContentResolver().openOutputStream(uri,"wt")){
                        if(out==null)throw new java.io.IOException("Cannot open document for writing.");
                        out.write(contents);
                    }
                    result=success(obj("saved",true,"bytes",contents.length));
                }else{
                    ByteArrayOutputStream buffer=new ByteArrayOutputStream();
                    try(InputStream in=owner.getContentResolver().openInputStream(uri)){
                        if(in==null)throw new java.io.IOException("Cannot read selected document.");
                        byte[] block=new byte[8192];int n;
                        while((n=in.read(block))!=-1){
                            need(buffer.size()+n<=MAX_BYTES,"Selected file exceeds the document limit.");
                            buffer.write(block,0,n);
                        }
                    }
                    String name="";
                    try(Cursor cursor=owner.getContentResolver().query(uri,new String[]{OpenableColumns.DISPLAY_NAME},null,null,null)){
                        if(cursor!=null&&cursor.moveToFirst())name=cursor.getString(0);
                    }
                    byte[] bytes=buffer.toByteArray();String encoding=encoding(c.request);
                    JSONObject value=obj("bytes",bytes.length,"name",name,"mime",owner.getContentResolver().getType(uri));
                    if("base64".equals(encoding))value.put("base64",Base64.encodeToString(bytes,Base64.NO_WRAP));
                    else value.put("text",StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString());
                    result=success(value);
                }
            }catch(Exception e){result=error("document",message(e));}
            final JSONObject done=result;
            main.post(()->finish(c,done));
        });
        return true;
    }

    private void finish(Call c,JSONObject result){
        if(current!=c)return;
        current=null;
        main.removeCallbacksAndMessages(c);
        if(c.cleanup!=null)try{c.cleanup.run();}catch(RuntimeException ignored){}
        if(c.review!=null&&c.review.isShowing())c.review.dismiss();
        c.callback.complete(result);
    }
    @JavascriptInterface public boolean setSurfaceRules(String raw){
        return org.yhwh.surface.FeatureSurfaceProvider.trusted(web)&&org.yhwh.surface.FeatureSurfaceProvider.replace(owner,raw);
    }
    @JavascriptInterface public String surfaceCatalog(){
        return org.yhwh.surface.FeatureSurfaceProvider.trusted(web)?org.yhwh.surface.FeatureSurfaceProvider.catalog().toString():"{}";
    }

    @Override public void close(){
        systemServices.close();
        closed=true;
        if(current!=null)finish(current,error("closed","Feature closed."));
        if(web!=null)web.removeJavascriptInterface("NativeCapabilities");
        files.shutdownNow();
    }
}
