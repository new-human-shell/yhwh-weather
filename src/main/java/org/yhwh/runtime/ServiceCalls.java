package org.yhwh.runtime;

import android.app.Activity;
import android.media.AudioManager;
import org.json.JSONArray;
import org.json.JSONObject;
import java.lang.reflect.Array;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;

/** Routes typed calls only to methods harvested from the public Android SDK. */
final class ServiceCalls {
    static final class Surface {
        final String name,key;
        final Class<?> owner;
        final String[] symbols;
        Surface(String name,String key,Class<?> owner,String... symbols){
            this.name=name;this.key=key;this.owner=owner;this.symbols=symbols;
        }
    }
    private static final class Signature {
        final String spec,name,ret;
        final String[] args;
        final Method method;
        Signature(Surface surface,String spec) throws ReflectiveOperationException{
            this.spec=spec;int left=spec.indexOf('('),right=spec.indexOf(')');
            name=spec.substring(0,left);ret=spec.substring(right+2);
            String parameters=spec.substring(left+1,right);
            args=parameters.isEmpty()?new String[0]:parameters.split(",");
            Class<?>[] params=new Class<?>[args.length];
            for(int i=0;i<args.length;i++)params[i]=type(args[i]);
            method=surface.owner.getDeclaredMethod(name,params);
            if(!Modifier.isPublic(method.getModifiers())||Modifier.isStatic(method.getModifiers())||
                    method.getReturnType()!=type(ret))throw new NoSuchMethodException(name);
        }
    }
    private final Activity owner;
    private Integer originalMusicVolume,lastMusicVolume;

    ServiceCalls(Activity owner){this.owner=owner;}
    private static void need(boolean yes,String why){if(!yes)throw new IllegalArgumentException(why);}
    private static Class<?> type(String name){
        if(name.endsWith("[]"))return Array.newInstance(type(name.substring(0,name.length()-2)),0).getClass();
        switch(name){
            case "void":return void.class;case "boolean":return boolean.class;
            case "byte":return byte.class;case "short":return short.class;case "int":return int.class;
            case "long":return long.class;case "float":return float.class;case "double":return double.class;
            case "char":return char.class;case "String":return String.class;
            default:throw new IllegalArgumentException("Unsupported value type.");
        }
    }
    private static Surface surface(String name){
        for(Surface s:PublicServiceCatalog.ALL)if(s.name.equals(name))return s;
        throw new IllegalArgumentException("Unknown Android service.");
    }
    static JSONArray names(){
        JSONArray names=new JSONArray();for(Surface s:PublicServiceCatalog.ALL)names.put(s.name);return names;
    }
    private Object manager(Surface s){
        Object m=owner.getSystemService(s.key);need(s.owner.isInstance(m),"Android service unavailable on this device: "+s.name);return m;
    }

    // Android SDK versions differ. Intersect published signatures with the
    // device's actual API without enumerating any hidden classes or members.
    private static List<Signature> signatures(Surface surface){
        List<Signature> out=new ArrayList<>();
        for(String spec:surface.symbols)try{out.add(new Signature(surface,spec));}catch(ReflectiveOperationException|LinkageError ignored){}
        return out;
    }
    static String verifyPublished(String service,String symbol){
        for(Signature sig:signatures(surface(service)))if(sig.spec.equals(symbol))return sig.method.toGenericString();
        throw new IllegalArgumentException("No such published signature.");
    }

    JSONObject catalog(String name) throws Exception{
        Surface s=surface(name);manager(s);
        JSONArray methods=new JSONArray();for(Signature f:signatures(s))methods.put(f.spec);
        JSONObject r=new JSONObject();r.put("service",s.name);r.put("methods",methods);
        if(name.equals("audio"))r.put("writePolicy","setStreamVolume accepts STREAM_MUSIC (3), an available volume step, and 0 or FLAG_SHOW_UI (1). Each call asks for approval; the prior step returns when the feature closes unless you change it elsewhere.");
        return r;
    }
    boolean writes(JSONObject request){return "service".equals(request.optString("op"))&&"audio".equals(request.optString("service"))&&"setStreamVolume".equals(request.optString("method"));}
    private Signature resolve(JSONObject r,Surface s,JSONArray args) throws Exception{
        String requested=r.getString("method");
        JSONArray requestedTypes=r.has("types")?r.getJSONArray("types"):null;
        List<Signature> matches=new ArrayList<>();
        for(Signature f:signatures(s)){
            if(!f.name.equals(requested)||f.args.length!=args.length())continue;
            if(requestedTypes!=null){
                if(f.args.length!=requestedTypes.length())continue;
                boolean same=true;
                for(int i=0;i<f.args.length;i++)if(!f.args[i].equals(requestedTypes.getString(i)))same=false;
                if(!same)continue;
            }
            matches.add(f);
        }
        need(matches.size()==1,"No unique supported signature. Call serviceCatalog and copy its exact method and parameter types.");
        return matches.get(0);
    }
    private static Object convert(Object value,String kind) throws Exception{
        if(kind.endsWith("[]")){
            need(value instanceof JSONArray,"Expected an array.");
            JSONArray a=(JSONArray)value;need(a.length()<=256,"Array exceeds 256 values.");
            String scalar=kind.substring(0,kind.length()-2);
            Object ary=Array.newInstance(type(scalar),a.length());
            for(int i=0;i<a.length();i++)Array.set(ary,i,convert(a.get(i),scalar));return ary;
        }
        switch(kind){
            case "String":need(value instanceof String&&((String)value).length()<=2000,"Expected a short string.");return value;
            case "char":need(value instanceof String&&((String)value).length()==1,"Expected one character.");return ((String)value).charAt(0);
            case "boolean":need(value instanceof Boolean,"Expected a boolean.");return value;
            case "float":case "double":{
                need(value instanceof Number,"Expected a numeric argument.");double d=((Number)value).doubleValue();
                need(!Double.isNaN(d)&&!Double.isInfinite(d),"Expected a finite number.");
                if(kind.equals("float")){float f=(float)d;need(!Float.isInfinite(f),"Number too large.");return Float.valueOf(f);}
                return Double.valueOf(d);
            }
            default:{
                boolean exactText=value instanceof String&&kind.equals("long")&&((String)value).matches("-?[0-9]{1,19}");
                need(exactText||value instanceof Number,"Expected an integer.");
                java.math.BigDecimal decimal=new java.math.BigDecimal(value.toString());
                switch(kind){case "long":return decimal.longValueExact();case "int":return decimal.intValueExact();
                    case "short":return decimal.shortValueExact();case "byte":return decimal.byteValueExact();
                    default:throw new IllegalArgumentException("Unsupported integer type.");}
            }
        }
    }
    private static Object jsonValue(Object out) throws Exception{
        if(out==null)return JSONObject.NULL;
        if(out.getClass().isArray()){
            int n=Array.getLength(out);need(n<=256,"Service result exceeds 256 values.");
            JSONArray ary=new JSONArray();for(int i=0;i<n;i++)ary.put(jsonValue(Array.get(out,i)));return ary;
        }
        if(out instanceof Character)return out.toString();
        if(out instanceof String){need(((String)out).length()<=4000,"Service text too long.");return out;}
        if(out instanceof Long&&(((Long)out)>9007199254740991L||((Long)out)<-9007199254740991L))return out.toString();
        if(out instanceof Double||out instanceof Float){double d=((Number)out).doubleValue();if(Double.isNaN(d)||Double.isInfinite(d))return JSONObject.NULL;}
        return out;
    }
    private final class Selected {
        final Surface surface;
        final Object manager;
        final Signature method;
        final Object[] values;
        Selected(JSONObject r)throws Exception{
            surface=surface(r.getString("service"));manager=manager(surface);
            JSONArray input=r.has("args")?r.getJSONArray("args"):new JSONArray();
            method=resolve(r,surface,input);values=new Object[method.args.length];
            for(int i=0;i<values.length;i++)values[i]=convert(input.get(i),method.args[i]);
            if(writes(r)){
                AudioManager audio=(AudioManager)manager;
                need((Integer)values[0]==AudioManager.STREAM_MUSIC,"Only foreground media volume is available.");
                int min=android.os.Build.VERSION.SDK_INT>=28?audio.getStreamMinVolume(AudioManager.STREAM_MUSIC):0;
                need(!audio.isVolumeFixed()&&(Integer)values[1]>=min&&(Integer)values[1]<=audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC),"Use an available media volume step.");
                need((Integer)values[2]==0||(Integer)values[2]==AudioManager.FLAG_SHOW_UI,"Only the system's volume indicator flag is available.");
                values[2]=AudioManager.FLAG_SHOW_UI;
            }
        }
    }
    String review(JSONObject r)throws Exception{
        Selected x=new Selected(r);
        if(writes(r)){
            AudioManager a=(AudioManager)x.manager;
            return "Change media volume on this device from "+a.getStreamVolume(AudioManager.STREAM_MUSIC)+" to "+x.values[1]+" of "+a.getStreamMaxVolume(AudioManager.STREAM_MUSIC)+"? The previous volume returns when this feature closes unless you adjust it.";
        }
        return "Read "+x.surface.name+"."+x.method.name+".";
    }
    JSONObject call(JSONObject r)throws Exception{
        Selected x=new Selected(r);
        try{
            boolean writes=writes(r);
            Integer before=writes?((AudioManager)x.manager).getStreamVolume(AudioManager.STREAM_MUSIC):null;
            Object output=x.method.method.invoke(x.manager,x.values);
            JSONObject v=new JSONObject();v.put("service",x.surface.name);v.put("signature",x.method.spec);v.put("value",jsonValue(output));
            if(writes){
                if(originalMusicVolume==null||!before.equals(lastMusicVolume))originalMusicVolume=before;
                lastMusicVolume=((AudioManager)x.manager).getStreamVolume(AudioManager.STREAM_MUSIC);
                v.put("appliedVolume",lastMusicVolume);
            }
            return new JSONObject().put("ok",true).put("value",v);
        }catch(InvocationTargetException failure){
            Throwable cause=failure.getCause();
            String exception=cause==null?"AndroidException":cause.getClass().getSimpleName();
            JSONObject e=new JSONObject();e.put("code",cause instanceof SecurityException?"denied":"service");e.put("exception",exception);
            String detail=cause==null?null:cause.getMessage();
            e.put("message",x.method.name+" returned "+exception+(detail==null?"":": "+detail.substring(0,Math.min(detail.length(),260))));
            return new JSONObject().put("ok",false).put("error",e);
        }
    }
    void close(){
        if(originalMusicVolume==null||lastMusicVolume==null)return;
        try{
            AudioManager audio=(AudioManager)owner.getSystemService(Activity.AUDIO_SERVICE);
            if(audio!=null&&audio.getStreamVolume(AudioManager.STREAM_MUSIC)==lastMusicVolume)
                audio.setStreamVolume(AudioManager.STREAM_MUSIC,originalMusicVolume,0);
        }catch(RuntimeException ignored){}
        originalMusicVolume=null;lastMusicVolume=null;
    }
}
