package org.yhwh.surface;

import android.app.Activity;
import android.app.Application;
import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.database.Cursor;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.text.method.PasswordTransformationMethod;
import android.util.TypedValue;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.webkit.WebView;
import android.widget.EditText;
import android.widget.TextView;
import org.json.JSONArray;
import org.json.JSONObject;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.WeakHashMap;

/** Restores user-installed presentation rules as native screens are recreated. */
public final class FeatureSurfaceProvider extends ContentProvider {
    public interface Callback { void complete(JSONObject snapshot); }
    private static final Handler main=new Handler(Looper.getMainLooper());
    private static final Map<Activity,Screen> screens=new WeakHashMap<>();
    private static final Map<WebView,Boolean> trusted=java.util.Collections.synchronizedMap(new WeakHashMap<WebView,Boolean>());
    public static void navigation(WebView view,String url,String localHome){
        boolean packaged="https://appassets.androidplatform.net/index.html".equals(localHome)||
                "https://agent.appassets.androidplatform.net/agent/index.html".equals(localHome);
        trusted.put(view,packaged&&url!=null&&localHome.equals(Uri.parse(url).buildUpon().fragment(null).build().toString()));
    }
    public static boolean trusted(WebView view){return view!=null&&Boolean.TRUE.equals(trusted.get(view));}
    private static final String PREF="installed-surface-rules";
    private static final Object lock=new Object();
    private static volatile String saved="[]", snapshot="{\"native\":[],\"dom\":[]}";
    private static volatile int revision;
    private static WeakReference<Screen> latest=new WeakReference<>(null);
    private static boolean attached;

    private static JSONObject fields(Object... values){
        JSONObject out=new JSONObject();
        try{for(int i=0;i<values.length;i+=2)out.put((String)values[i],values[i+1]);}
        catch(Exception e){throw new IllegalArgumentException(e);}
        return out;
    }
    private static void need(boolean yes){if(!yes)throw new IllegalArgumentException("Invalid surface rule");}
    private static void keys(JSONObject o,String... allowed){
        for(Iterator<String> it=o.keys();it.hasNext();)need(Arrays.asList(allowed).contains(it.next()));
    }
    private static String string(JSONObject o,String key,int limit) throws Exception{
        Object v=o.get(key);need(v instanceof String&&((String)v).length()<=limit&&((String)v).indexOf('\u0000')<0);return (String)v;
    }
    private static void range(JSONObject o,String k,double min,double max) throws Exception{
        Object v=o.get(k);need(v instanceof Number&&((Number)v).doubleValue()>=min&&((Number)v).doubleValue()<=max);
    }
    private static void validateRule(JSONObject r) throws Exception{
        keys(r,"kind","selector","set");String kind=r.getString("kind");JSONObject set=r.getJSONObject("set");need(set.length()>0);
        if(kind.equals("native")){
            JSONObject selector=r.getJSONObject("selector");keys(selector,"id","type","path","text","description","activity");
            need(selector.length()>0 && !(selector.length()==1&&selector.has("activity")));
            for(Iterator<String> it=selector.keys();it.hasNext();){String k=it.next();need(!string(selector,k,240).isEmpty());}
            keys(set,"text","description","visible","enabled","alpha","textColor","textSizeSp","paddingDp");
            if(set.has("visible"))need(set.get("visible") instanceof Boolean);
            if(set.has("enabled"))need(set.get("enabled") instanceof Boolean);
            if(set.has("alpha"))range(set,"alpha",0,1);
            if(set.has("textSizeSp"))range(set,"textSizeSp",6,120);
            if(set.has("paddingDp"))range(set,"paddingDp",0,128);
            if(set.has("textColor"))need(string(set,"textColor",9).matches("#[0-9a-fA-F]{6}|#[0-9a-fA-F]{8}"));
        }else{
            need(kind.equals("dom")&&!string(r,"selector",320).isEmpty());
            keys(set,"text","description","style");
            if(set.has("style")){
                JSONObject css=set.getJSONObject("style");need(css.length()<=24);
                for(Iterator<String> it=css.keys();it.hasNext();){String k=it.next();need(k.matches("[a-z-]{1,35}"));string(css,k,120);}
            }
        }
        if(set.has("text"))string(set,"text",600);
        if(set.has("description"))string(set,"description",300);
    }
    static void validate(String raw) throws Exception{
        need(raw!=null&&raw.length()<=64000);
        JSONArray packages=new JSONArray(raw);need(packages.length()<=150);
        int total=0;java.util.HashSet<String> ids=new java.util.HashSet<>();
        for(int i=0;i<packages.length();i++){
            JSONObject tool=packages.getJSONObject(i);keys(tool,"id","rules");
            need(ids.add(string(tool,"id",96))&&!tool.getString("id").isEmpty());
            JSONArray rules=tool.getJSONArray("rules");total+=rules.length();need(total<=192);
            for(int j=0;j<rules.length();j++)validateRule(rules.getJSONObject(j));
        }
    }
    /** Atomic full snapshot of enabled recipes, replaced on install, edit and Undo. */
    public static boolean replace(Context c,String raw){
        try{
            validate(raw);
            synchronized(lock){
                if(raw.equals(saved))return true;
                if(!c.getSharedPreferences(PREF,Context.MODE_PRIVATE).edit().putString("rules",raw).commit())return false;
                saved=raw;revision++;
            }
            main.post(()->{for(Screen s:new ArrayList<>(screens.values()))s.schedule();});
            return true;
        }catch(Exception e){return false;}
    }
    public static JSONObject catalog(){try{return new JSONObject(snapshot);}catch(Exception e){return fields("native",new JSONArray(),"dom",new JSONArray());}}
    public static void describe(Activity ignored,boolean labels,Callback callback){
        main.post(()->{
            Screen s=latest.get();
            if(s==null){callback.complete(catalog());return;}
            s.render(labels,callback);
        });
    }
    @Override public boolean onCreate(){
        Context ctx=getContext();if(ctx==null)return false;
        Context ac=ctx instanceof Application?ctx:ctx.getApplicationContext();if(!(ac instanceof Application))return false;
        if(attached)return true;attached=true;
        String persisted=ctx.getSharedPreferences(PREF,Context.MODE_PRIVATE).getString("rules","[]");
        try{validate(persisted);saved=persisted;}catch(Exception ignored){}
        ((Application)ac).registerActivityLifecycleCallbacks(new Application.ActivityLifecycleCallbacks(){
            public void onActivityCreated(Activity a,Bundle state){}
            public void onActivityStarted(Activity a){}
            public void onActivityResumed(Activity a){
                String n=a.getClass().getName();
                if(n.startsWith("app.optagent.")||n.startsWith("app.featurehost."))return;
                Screen s=screens.get(a);
                if(s==null){s=new Screen(a);screens.put(a,s);}
                latest=new WeakReference<>(s);s.schedule();
            }
            public void onActivityPaused(Activity a){Screen s=screens.get(a);if(s!=null)s.schedule();}
            public void onActivityStopped(Activity a){}
            public void onActivitySaveInstanceState(Activity a,Bundle b){}
            public void onActivityDestroyed(Activity a){Screen s=screens.remove(a);if(s!=null)s.detach();}
        });
        return true;
    }

    private static final class Old {
        Object base,last;
        Old(Object initial){base=initial;last=initial;}
    }
    private static boolean same(Object a,Object b){
        if(a instanceof int[]&&b instanceof int[])return Arrays.equals((int[])a,(int[])b);
        if(a instanceof CharSequence&&b instanceof CharSequence)return TextUtils.equals((CharSequence)a,(CharSequence)b);
        return Objects.equals(a,b);
    }
    private static boolean sensitive(View v){
        return v instanceof EditText || (v instanceof TextView&&((TextView)v).getTransformationMethod() instanceof PasswordTransformationMethod);
    }
    private static Object get(View v,String k){
        switch(k){
            case "text":return v instanceof TextView&&!sensitive(v)?((TextView)v).getText():null;
            case "description":return v.getContentDescription();
            case "visible":return v.getVisibility();
            case "enabled":return v.isEnabled();
            case "alpha":return v.getAlpha();
            case "textColor":return v instanceof TextView?((TextView)v).getTextColors():null;
            case "textSizeSp":return v instanceof TextView?((TextView)v).getTextSize():null;
            case "paddingDp":return new int[]{v.getPaddingLeft(),v.getPaddingTop(),v.getPaddingRight(),v.getPaddingBottom()};
            default:return null;
        }
    }
    private static void put(View v,String k,Object value){
        switch(k){
            case "text":if(v instanceof TextView&&!sensitive(v))((TextView)v).setText((CharSequence)value);break;
            case "description":v.setContentDescription((CharSequence)value);break;
            case "visible":v.setVisibility((Integer)value);break;
            case "enabled":v.setEnabled((Boolean)value);break;
            case "alpha":v.setAlpha((Float)value);break;
            case "textColor":if(v instanceof TextView)((TextView)v).setTextColor((ColorStateList)value);break;
            case "textSizeSp":if(v instanceof TextView)((TextView)v).setTextSize(TypedValue.COMPLEX_UNIT_PX,(Float)value);break;
            case "paddingDp":int[] p=(int[])value;v.setPadding(p[0],p[1],p[2],p[3]);break;
            default:break;
        }
    }
    private static Object desired(View v,String k,JSONObject set) throws Exception{
        switch(k){
            case "text":case "description":return set.getString(k);
            case "visible":return set.getBoolean(k)?View.VISIBLE:View.GONE;
            case "enabled":return set.getBoolean(k);
            case "alpha":return (float)set.getDouble(k);
            case "textColor":return ColorStateList.valueOf(Color.parseColor(set.getString(k)));
            case "textSizeSp":return TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP,(float)set.getDouble(k),v.getResources().getDisplayMetrics());
            case "paddingDp":int dp=(int)Math.round(set.getDouble(k)*v.getResources().getDisplayMetrics().density);return new int[]{dp,dp,dp,dp};
            default:throw new IllegalArgumentException();
        }
    }
    private static String rid(View v){
        if(v.getId()==View.NO_ID)return "";
        try{return v.getResources().getResourceEntryName(v.getId());}catch(RuntimeException ignored){return "";}
    }
    private static String brief(Object v){if(v==null)return "";String s=v.toString();return s.substring(0,Math.min(120,s.length()));}
    private static final class Rule {
        JSONObject match,set;
        Rule(JSONObject rule) throws Exception {match=rule.getJSONObject("selector");set=rule.getJSONObject("set");}
    }
    private static final class Screen {
        final Activity activity;
        final View root;
        final ViewTreeObserver.OnGlobalLayoutListener listener;
        final Map<View,Map<String,Old>> stored=new WeakHashMap<>();
        final List<Rule> rules=new ArrayList<>();
        JSONArray dom=new JSONArray();
        
        final WeakHashMap<WebView,Integer> injected=new WeakHashMap<>();
        int rev=-1;
        boolean queued;
        Screen(Activity a){
            activity=a;root=a.findViewById(android.R.id.content);
            listener=this::schedule;
            if(root!=null)root.getViewTreeObserver().addOnGlobalLayoutListener(listener);
        }
        void detach(){if(root!=null&&root.getViewTreeObserver().isAlive())root.getViewTreeObserver().removeOnGlobalLayoutListener(listener);main.removeCallbacksAndMessages(this);}
        void schedule(){
            if(queued)return;queued=true;
            main.postAtTime(()->{queued=false;if(!activity.isDestroyed())render(false,null);},this,android.os.SystemClock.uptimeMillis()+90);
        }
        void rules() throws Exception{
            if(rev==revision)return;rules.clear();dom=new JSONArray();
            JSONArray packages=new JSONArray(saved);
            for(int i=0;i<packages.length();i++){
                JSONArray arr=packages.getJSONObject(i).getJSONArray("rules");
                for(int n=0;n<arr.length();n++){
                    JSONObject rule=arr.getJSONObject(n);
                    if(rule.getString("kind").equals("native"))rules.add(new Rule(rule));else dom.put(rule);
                }
            }
            rev=revision;
        }
        boolean match(View v,String path,String id,JSONObject sel,Map<String,Old> before){
            if(sel.has("activity")&&!activity.getClass().getName().equals(sel.optString("activity"))&&!activity.getClass().getSimpleName().equals(sel.optString("activity")))return false;
            if(sel.has("path")&&!path.equals(sel.optString("path")))return false;
            if(sel.has("id")&&!id.equals(sel.optString("id")))return false;
            if(sel.has("type")){
                String name=sel.optString("type");boolean found=false;
                for(Class<?> klass=v.getClass();klass!=null;klass=klass.getSuperclass())
                    if(name.equals(klass.getName())||name.equals(klass.getSimpleName())){found=true;break;}
                if(!found)return false;
            }
            for(String k:new String[]{"text","description"})if(sel.has(k)){
                Object now=get(v,k);Old old=before.get(k);
                Object original=old!=null&&same(old.last,now)?old.base:now;
                if(!sel.optString(k).equals(original==null?"":original.toString()))return false;
            }
            return true;
        }
        void apply(View v,String path,String id) throws Exception{
            Map<String,Old> before=stored.get(v);
            if(before==null&&rules.isEmpty())return;
            if(before==null)before=new HashMap<>();
            Map<String,Object> wanted=new HashMap<>();
            for(Rule r:rules)if(match(v,path,id,r.match,before)){
                for(Iterator<String> it=r.set.keys();it.hasNext();){
                    String k=it.next();
                    if((k.startsWith("text"))&&(!(v instanceof TextView)||sensitive(v)))continue;
                    wanted.put(k,desired(v,k,r.set));
                }
            }
            Iterator<Map.Entry<String,Old>> it=before.entrySet().iterator();
            while(it.hasNext()){
                Map.Entry<String,Old> e=it.next();String k=e.getKey();Old old=e.getValue();Object now=get(v,k);
                if(!same(now,old.last))old.base=now;
                if(!wanted.containsKey(k)){if(same(old.last,now)&&!same(old.base,now))put(v,k,old.base);it.remove();}
            }
            for(Map.Entry<String,Object> e:wanted.entrySet()){
                String k=e.getKey();Object now=get(v,k);Old old=before.get(k);
                if(old==null){old=new Old(now);before.put(k,old);}
                if(!same(now,e.getValue()))put(v,k,e.getValue());
                old.last=get(v,k);
            }
            if(before.isEmpty())stored.remove(v);else stored.put(v,before);
        }
        void walk(View v,String path,boolean labels,JSONArray nodes,List<WebView> pages,int[] left,int depth) throws Exception{
            if(v==null||left[0]--<=0||depth>32)return;
            String id=rid(v);
            if(v!=root&&!(v instanceof WebView))apply(v,path,id);
            JSONObject info=fields("path",path,"type",v.getClass().getSimpleName());
            if(!id.isEmpty())info.put("id",id);
            if(labels&&!sensitive(v)){
                String text=brief(get(v,"text")),description=brief(get(v,"description"));
                if(!text.isEmpty())info.put("text",text);
                if(!description.isEmpty())info.put("description",description);
            }
            if(nodes.length()<220)nodes.put(info);
            if(v instanceof WebView){
                WebView w=(WebView)v;
                if(trusted(w))pages.add(w);
                return;
            }
            if(v instanceof ViewGroup){
                ViewGroup group=(ViewGroup)v;
                for(int n=0;n<group.getChildCount()&&left[0]>0;n++)walk(group.getChildAt(n),path+"/"+n,labels,nodes,pages,left,depth+1);
            }
        }
        boolean trusted(WebView w){
            if(w.getUrl()==null)return false;
            return "https://appassets.androidplatform.net/index.html".equals(Uri.parse(w.getUrl()).buildUpon().fragment(null).build().toString());
        }
        void render(boolean labels,Callback cb){
            final JSONArray nodes=new JSONArray();List<WebView> pages=new ArrayList<>();
            try{rules();walk(root,"0",labels,nodes,pages,new int[]{520},0);}catch(Exception ignored){}
            JSONObject report=fields("activity",activity.getClass().getName(),"native",nodes,"dom",new JSONArray());
            if(!labels&&latest.get()==this){snapshot=report.toString();}
            if(pages.isEmpty()){if(cb!=null)cb.complete(report);return;}
            WebView w=pages.get(0);
            Integer applied=injected.get(w);
            String setup="";
            if(applied==null||applied!=rev){
                setup=SurfaceScript.SOURCE+";window.__yhwhSurface.set("+dom.toString()+");";
                injected.put(w,rev);
            }
            final int currentRev=rev;
            String expr="(()=>{if(location.origin!=='https://appassets.androidplatform.net'||location.pathname!=='/index.html')return null;"+
                    setup+"return window.__yhwhSurface?window.__yhwhSurface.describe("+labels+"):null;})()";
            w.evaluateJavascript(expr,value->{
                try{
                    if(trusted(w)&&value!=null&&value.startsWith("["))report.put("dom",new JSONArray(value));
                    else if(applied!=null)injected.remove(w);
                }catch(Exception ignored){}
                if(!labels&&latest.get()==this&&rev==currentRev){snapshot=report.toString();}
                if(cb!=null)cb.complete(report);
            });
        }
    }

    @Override public Cursor query(Uri uri,String[] projection,String selection,String[] args,String sort){return null;}
    @Override public String getType(Uri uri){return null;}
    @Override public Uri insert(Uri uri,ContentValues values){throw new UnsupportedOperationException();}
    @Override public int delete(Uri uri,String selection,String[] args){throw new UnsupportedOperationException();}
    @Override public int update(Uri uri,ContentValues values,String selection,String[] args){throw new UnsupportedOperationException();}
}
