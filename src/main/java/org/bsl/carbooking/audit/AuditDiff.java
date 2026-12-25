package org.bsl.carbooking.audit;

import java.util.*;
import java.time.Instant;

/** Field-level diff. Never retain credential values or binary/image payloads. */
public final class AuditDiff {
    private AuditDiff() {}
    public record Change(String field, String before, String after) {}
    private static boolean secret(String field) {
        String f=field.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]", "");
        return f.contains("password")||f.contains("secret")||f.contains("token")||f.contains("credential")||f.contains("authorization")||f.contains("apikey")||f.contains("privatekey")||f.contains("cookie")||f.equals("htmlbody")||f.equals("calendarbody")||f.equals("lasterror");
    }
    private static boolean binary(String field) {
        String f=field.toLowerCase(Locale.ROOT);
        return f.contains("photo")||f.contains("image")||f.contains("base64")||f.contains("binary");
    }
    private static String cap(String s) { return s.length()>1500?s.substring(0,1500)+" … [truncated]":s; }
    private static String value(String field,Object v,int depth) {
        if(v==null)return null;
        if(secret(field))return "[REDACTED]";
        if(binary(field)||v instanceof byte[]||v.getClass().getName().equals("org.bson.types.Binary"))return "[BINARY OMITTED]";
        if(depth>5)return "[nested value omitted]";
        if(v instanceof Map<?,?> m){StringJoiner out=new StringJoiner(", ","{","}"); int n=0;for(var e:m.entrySet()){if(n++>=40){out.add("…");break;}String k=String.valueOf(e.getKey());out.add(k+": "+value(k,e.getValue(),depth+1));}return cap(out.toString());}
        if(v instanceof Iterable<?> items){StringJoiner out=new StringJoiner(", ","[","]");int n=0;for(Object item:items){if(n++>=40){out.add("…");break;}out.add(value(field,item,depth+1));}return cap(out.toString());}
        if(v instanceof Date d)return Instant.ofEpochMilli(d.getTime()).toString();
        String s=String.valueOf(v);if(s.startsWith("data:"))return "[DATA URI OMITTED]";s=s.replaceAll("(?i)([?&](?:token|access_token|approvalToken|key|secret|password)=)[^&\\s\"<>]+", "$1[REDACTED]").replaceAll("eyJ[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+", "[JWT REDACTED]");return cap(s);
    }
    private static Map<String,Object> timelineFields(Object raw){
        Map<String,Object> out=new TreeMap<>();if(raw instanceof Iterable<?> items)for(Object item:items)if(item instanceof Map<?,?> m&&m.get("key")!=null){String prefix="moments["+m.get("key")+"]";for(String f:List.of("arrivalAt","departureAt"))if(m.get(f)!=null)out.put(prefix+"."+f,m.get(f));}return out;
    }
    public static List<Change> between(Map<String,?> before,Map<String,?> after){
        Map<String,?> a=before==null?Map.of():before,b=after==null?Map.of():after;
        Set<String> keys=new TreeSet<>(a.keySet());keys.addAll(b.keySet());keys.remove("_id");keys.remove("_class");
        List<Change> changes=new ArrayList<>();for(String k:keys){Object old=a.get(k),next=b.get(k);
        if("moments".equals(k)&&(old instanceof Iterable<?>||next instanceof Iterable<?>)){Map<String,Object> left=timelineFields(old),right=timelineFields(next);Set<String> fields=new TreeSet<>(left.keySet());fields.addAll(right.keySet());for(String f:fields)if(!Objects.deepEquals(left.get(f),right.get(f)))changes.add(new Change(f,value(f,left.get(f),0),value(f,right.get(f),0)));continue;}
        if(!Objects.deepEquals(old,next)||a.containsKey(k)!=b.containsKey(k))changes.add(new Change(k,value(k,old,0),value(k,next,0)));}return changes;
    }
}
