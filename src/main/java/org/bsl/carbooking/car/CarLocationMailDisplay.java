package org.bsl.carbooking.car;

/** Presentation only: preserve stored route labels, escape each value before emitting HTML. */
final class CarLocationMailDisplay {
    private CarLocationMailDisplay() {}
    private static String esc(String value) {
        return value.replace("&","&amp;").replace("<","&lt;").replace(">","&gt;").replace("\"","&quot;").replace("'","&#39;")
            .replace("\r\n","\n").replace("\r","\n").replace("\n","<br>");
    }
    static String location(String value) {
        if(value==null||value.isBlank())return "";
        int i=value.indexOf(" — ");
        String name=i<0?value.trim():value.substring(0,i).trim();
        String address=i<0?"":value.substring(i+3).trim();
        return "<div style='font-family:Arial,sans-serif;font-size:14px;line-height:20px;color:#193B54;font-weight:700;overflow-wrap:anywhere;'>"+esc(name)+"</div>"+
            (address.isBlank()?"":"<div style='font-family:Arial,sans-serif;font-size:12px;line-height:18px;color:#5F7185;font-weight:400;overflow-wrap:anywhere;'>"+esc(address)+"</div>");
    }
    static String route(String value) {
        if(value==null||value.isBlank())return "";
        int i=value.indexOf(" → ");
        if(i<0)return location(value);
        return location(value.substring(0,i))+"<div style='font-size:13px;line-height:18px;color:#5F7185;font-weight:400;'>&#8595;</div>"+location(value.substring(i+3));
    }
    static String additional(String value) {
        StringBuilder result=new StringBuilder();
        for(String line:value.split("\\R",-1)) {
            if(line.startsWith("Pickup location: ")||line.startsWith("Destination: ")) {
                int i=line.indexOf(": ");
                result.append("<div style='font-size:11px;color:#5F7185;font-weight:400;margin-top:4px;'>").append(esc(line.substring(0,i))).append("</div>").append(location(line.substring(i+2)));
            } else result.append("<div style='font-size:13px;line-height:19px;font-weight:400;'>").append(line.isBlank()?"&nbsp;":esc(line)).append("</div>");
        }
        return result.toString();
    }
}
