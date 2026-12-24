package app.optagent;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.Fragment;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.webkit.JavascriptInterface;
import android.webkit.WebView;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;

/** Platform adapter. A generated program never sees the WebView or any Java object. */
@SuppressWarnings("deprecation")
public final class DeviceTools extends Fragment implements LocationListener {
    private static final int PICK=31, SAVE=32, LOCATION=33, SETTINGS=34;
    private static final String COARSE=Manifest.permission.ACCESS_COARSE_LOCATION;
    private static final String TAG="local-plugin-access";
    private final Handler main=new Handler(Looper.getMainLooper());
    private WebView view;
    private String pending, contents;
    private LocationManager manager;
    private boolean waiting;
    private final Runnable timeout=()->finish("Location unavailable. Try again outdoors or use a saved place.",null);

    public static void install(Activity owner,WebView web) {
        DeviceTools tools=(DeviceTools)owner.getFragmentManager().findFragmentByTag(TAG);
        if(tools==null){
            tools=new DeviceTools();
            owner.getFragmentManager().beginTransaction().add(tools,TAG).commit();
        }
        tools.view=web;
        // Expose only request(), never the Fragment lifecycle.
        web.addJavascriptInterface(tools.new Gate(),"DeviceTools");
    }

    public final class Gate {
        @JavascriptInterface public void request(String token,String operation,String value,String name) {
            if(token==null || !token.matches("[a-f0-9]{32}") || operation==null || name==null || value==null)return;
            main.post(()->begin(token,operation,value,name));
        }
    }

    private void emit(String token,String reason,JSONObject data) {
        if(view==null || token==null || !isAdded())return;
        try {
            JSONObject event=new JSONObject().put("token",token).put("error",reason).put("value",data);
            view.evaluateJavascript("window.dispatchEvent(new CustomEvent('tool-result',{detail:JSON.parse("+
                JSONObject.quote(event.toString())+")}))",null);
        } catch(Exception ignored){}
    }

    private void finish(String reason,JSONObject data) {
        stopFix();
        String token=pending;
        pending=null;contents=null;
        emit(token,reason,data);
    }

    private void begin(String token,String op,String value,String name) {
        if(!isResumed() || pending!=null) {emit(token,"Wait for the current request to finish.",null);return;}
        pending=token;
        try {
            if(value.length()>240000){finish("Choose less than 240,000 characters.",null);return;}
            switch(op){
                case "readText":
                    startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT).setType("*/*")
                            .addCategory(Intent.CATEGORY_OPENABLE),PICK);return;
                case "saveText":
                    contents=value;
                    String file=name.replaceAll("[^a-zA-Z0-9._ -]","_").trim();
                    if(file.isEmpty()||file.length()>90||file.startsWith("."))file="notes.txt";
                    startActivityForResult(new Intent(Intent.ACTION_CREATE_DOCUMENT).setType("text/plain")
                            .addCategory(Intent.CATEGORY_OPENABLE).putExtra(Intent.EXTRA_TITLE,file),SAVE);return;
                case "location":locate(true);return;
                case "shareText":
                    // Show exactly what is about to be shared before opening Android's chooser.
                    new AlertDialog.Builder(getActivity()).setTitle("Share this text?").setMessage(value)
                        .setNegativeButton("Cancel",(d,w)->finish("Cancelled.",null))
                        .setOnCancelListener(d->finish("Cancelled.",null))
                        .setPositiveButton("Choose app",(d,w)->{
                            try {
                                startActivity(Intent.createChooser(new Intent(Intent.ACTION_SEND)
                                    .setType("text/plain").putExtra(Intent.EXTRA_TEXT,value),"Share text"));
                                finish(null,new JSONObject());
                            }catch(RuntimeException e){finish("No sharing app available.",null);}
                        }).show();return;
                default:finish("Unsupported phone request.",null);
            }
        }catch(RuntimeException e){finish("Android could not open this action. Check Settings and try again.",null);}
    }

    private void offerSettings(boolean permission) {
        if(!isAdded())return;
        new AlertDialog.Builder(getActivity()).setTitle(permission?"Allow approximate location":"Turn on Location")
                .setMessage(permission?"This tool needs your approximate location. Open Permissions and allow location while using the app.":"Location is off on this phone.")
                .setNegativeButton("Cancel",(d,w)->finish("Location unavailable.",null))
                .setOnCancelListener(d->finish("Cancelled.",null))
                .setPositiveButton("Open settings",(d,w)->{
                    try{startActivityForResult(permission?new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.parse("package:"+getActivity().getPackageName())):new Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS),SETTINGS);}
                    catch(RuntimeException ex){finish("Open Android Settings to allow location.",null);}
                }).show();
    }

    @SuppressLint("MissingPermission")
    private void locate(boolean ask) {
        if(pending==null || !isAdded())return;
        Activity a=getActivity();
        if(Build.VERSION.SDK_INT>=23 && a.checkSelfPermission(COARSE)!=PackageManager.PERMISSION_GRANTED){
            if(ask)requestPermissions(new String[]{COARSE},LOCATION);
            else finish("Location permission is off.",null);
            return;
        }
        manager=(LocationManager)a.getSystemService(Context.LOCATION_SERVICE);
        if(manager==null){finish("Location service unavailable.",null);return;}
        if(Build.VERSION.SDK_INT>=28&&!manager.isLocationEnabled()){
            if(ask)offerSettings(false);else finish("Location is off.",null);
            return;
        }
        String[] providers=Build.VERSION.SDK_INT>=31?new String[]{"network","fused","passive"}:new String[]{"network","passive"};
        for(String provider:providers){
            try{
                if(!manager.isProviderEnabled(provider))continue;
                Location old=manager.getLastKnownLocation(provider);
                if(usable(old)){reply(old);return;}
                if(!"passive".equals(provider)){
                    manager.requestSingleUpdate(provider,this,Looper.getMainLooper());
                    waiting=true;
                }
            }catch(RuntimeException ignored){}
        }
        if(!waiting){finish("No location provider is available. Check Location in Settings.",null);return;}
        main.postDelayed(timeout,12000);
    }
    private boolean usable(Location loc){
        if(loc==null||!loc.hasAccuracy()||!(loc.getAccuracy()>0 && loc.getAccuracy()<=20000))return false;
        long age=SystemClock.elapsedRealtimeNanos()-loc.getElapsedRealtimeNanos();
        return age>=0 && age<=300000000000L;
    }
    private void reply(Location loc) {
        try{finish(null,new JSONObject().put("latitude",Math.round(loc.getLatitude()*100)/100.0)
            .put("longitude",Math.round(loc.getLongitude()*100)/100.0));}
        catch(Exception ex){finish("Location unavailable.",null);}
    }
    private void stopFix(){
        main.removeCallbacks(timeout);
        if(manager!=null && waiting)try{manager.removeUpdates(this);}catch(RuntimeException ignored){}
        manager=null;waiting=false;
    }
    @Override public void onLocationChanged(Location location){if(waiting&&usable(location))reply(location);}
    @Override public void onStatusChanged(String p,int s,Bundle b){}
    @Override public void onProviderEnabled(String p){}
    @Override public void onProviderDisabled(String p){}
    @Override public void onRequestPermissionsResult(int request,String[] permissions,int[] grants){
        if(request!=LOCATION || pending==null)return;
        if(grants.length>0 && grants[0]==PackageManager.PERMISSION_GRANTED)locate(false);
        else if(grants.length!=0 && !shouldShowRequestPermissionRationale(COARSE))offerSettings(true);
        else finish("Location permission declined. Tap again to retry.",null);
    }
    @Override public void onActivityResult(int request,int result,Intent data){
        if(pending==null)return;
        if(request==SETTINGS){locate(false);return;}
        if(request!=PICK && request!=SAVE)return;
        if(result!=Activity.RESULT_OK||data==null||data.getData()==null){finish("Cancelled.",null);return;}
        Uri uri=data.getData();
        if(!"content".equals(uri.getScheme())){finish("Choose a document with Android Files.",null);return;}
        Context context=getActivity().getApplicationContext();
        String value=contents;
        String token=pending;
        new Thread(()->{
            try{
                JSONObject outcome=new JSONObject();
                if(request==PICK){
                    try(InputStream in=context.getContentResolver().openInputStream(uri)){
                        ByteArrayOutputStream bytes=new ByteArrayOutputStream();
                        byte[] buf=new byte[4096];int n;
                        while((n=in.read(buf))!=-1){
                            if(bytes.size()+n>240000)throw new java.io.IOException();
                            bytes.write(buf,0,n);
                        }
                        String text=StandardCharsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(bytes.toByteArray())).toString();
                        if(text.indexOf(0)>=0)throw new java.io.IOException();
                        outcome.put("text",text);
                    }
                }else{
                    try(OutputStream out=context.getContentResolver().openOutputStream(uri,"wt")){
                        out.write(value.getBytes(StandardCharsets.UTF_8));
                    }
                    outcome.put("saved",true);
                }
                main.post(()->{if(token.equals(pending))finish(null,outcome);});
            }catch(Exception error){
                main.post(()->{if(token.equals(pending))finish(request==PICK?"Choose UTF-8 text up to 240 KB.":"Unable to save. Choose another destination.",null);});
            }
        },"tool-file").start();
    }
    @Override public void onStop(){
        if(waiting)finish("Location stopped when app closed.",null);
        super.onStop();
    }
    @Override public void onDestroy(){stopFix();pending=null;contents=null;view=null;super.onDestroy();}
}
