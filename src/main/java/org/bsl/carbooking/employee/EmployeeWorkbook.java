package org.bsl.carbooking.employee;

import java.io.*;
import java.util.*;
import java.util.zip.*;
import java.nio.file.Path;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import org.w3c.dom.*;

/** Reads the first worksheet of a bounded XLSX using the JDK only. No macros/formulas are executed. */
public final class EmployeeWorkbook {
    public static final int MAX_UPLOAD=10*1024*1024;
    private static final long MAX_EXPANDED=64L*1024*1024;
    private EmployeeWorkbook() {}
    public record Row(int number, String name, String designation, String company, String department, String email, String resigned, String employeeId) {
        public Row(int number,String name,String designation,String company,String department,String email,String resigned){this(number,name,designation,company,department,email,resigned,null);}
    }
    private static Document xml(byte[] bytes) throws Exception {
        if(bytes==null)throw new IOException("Missing XLSX XML part");
        var f=DocumentBuilderFactory.newInstance(); f.setNamespaceAware(true);
        f.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING,true);
        f.setFeature("http://apache.org/xml/features/disallow-doctype-decl",true);
        f.setFeature("http://xml.org/sax/features/external-general-entities",false);
        f.setFeature("http://xml.org/sax/features/external-parameter-entities",false);
        f.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD,"");f.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA,"");
        f.setXIncludeAware(false);f.setExpandEntityReferences(false);
        return f.newDocumentBuilder().parse(new ByteArrayInputStream(bytes));
    }
    private static NodeList nodes(Element e,String tag){return e.getElementsByTagNameNS("*",tag);}
    private static String texts(Element e,String tag){StringBuilder s=new StringBuilder();NodeList n=nodes(e,tag);for(int i=0;i<n.getLength();i++)s.append(n.item(i).getTextContent());return s.toString();}
    private static String cell(Element c,List<String> shared) throws IOException {
        if(nodes(c,"f").getLength()!=0)throw new IOException("Formula cells are not supported; paste values into Excel first.");
        String t=c.getAttribute("t");if("inlineStr".equals(t))return texts(c,"t");
        String v=texts(c,"v");if("s".equals(t)){int i=Integer.parseInt(v);if(i<0||i>=shared.size())throw new IOException("Invalid shared string");return shared.get(i);}
        return v;
    }
    private static String key(String s){return s.trim().toLowerCase(Locale.ROOT).replaceAll("\\s+", "");}
    public static List<Row> read(InputStream input) throws Exception {
        byte[] raw=input.readNBytes(MAX_UPLOAD+1);if(raw.length>MAX_UPLOAD)throw new IOException("Excel exceeds 10 MB");
        Map<String,byte[]> parts=new HashMap<>();long total=0;int entries=0;
        try(var zip=new ZipInputStream(new ByteArrayInputStream(raw))){ZipEntry e;byte[] buf=new byte[8192];while((e=zip.getNextEntry())!=null){
            if(++entries>2000)throw new IOException("Too many ZIP entries");
            String n=e.getName(); boolean keep=n.equals("xl/workbook.xml")||n.equals("xl/_rels/workbook.xml.rels")||n.equals("xl/sharedStrings.xml")||(n.startsWith("xl/worksheets/")&&n.endsWith(".xml")&&!n.contains("/_rels/"));
            var out=new ByteArrayOutputStream();int got;while((got=zip.read(buf))!=-1){total+=got;if(total>MAX_EXPANDED)throw new IOException("Expanded XLSX exceeds limit");if(keep)out.write(buf,0,got);}
            if(keep&&parts.putIfAbsent(n,out.toByteArray())!=null)throw new IOException("Duplicate ZIP part");
        }}
        var wb=xml(parts.get("xl/workbook.xml"));NodeList sheets=wb.getElementsByTagNameNS("*","sheet");if(sheets.getLength()==0)throw new IOException("Workbook has no worksheet");
        Element first=(Element)sheets.item(0);String rid=first.getAttributeNS("http://schemas.openxmlformats.org/officeDocument/2006/relationships","id");if(rid.isEmpty())rid=first.getAttribute("r:id");
        var rel=xml(parts.get("xl/_rels/workbook.xml.rels"));NodeList relationships=rel.getElementsByTagNameNS("*","Relationship");String sheet=null;
        for(int i=0;i<relationships.getLength();i++){Element r=(Element)relationships.item(i);if(rid.equals(r.getAttribute("Id"))&&r.getAttribute("Type").endsWith("/worksheet")&&!"External".equalsIgnoreCase(r.getAttribute("TargetMode"))){String target=r.getAttribute("Target");sheet=target.startsWith("/")?target.substring(1):Path.of("xl",target).normalize().toString().replace('\\','/');break;}}
        if(sheet==null||!sheet.startsWith("xl/worksheets/"))throw new IOException("Invalid worksheet relationship");
        List<String> shared=new ArrayList<>();if(parts.containsKey("xl/sharedStrings.xml")){NodeList ss=xml(parts.get("xl/sharedStrings.xml")).getElementsByTagNameNS("*","si");for(int i=0;i<ss.getLength();i++)shared.add(texts((Element)ss.item(i),"t"));}
        NodeList rr=xml(parts.get(sheet)).getElementsByTagNameNS("*","row");if(rr.getLength()>20001)throw new IOException("Maximum 20,000 data rows");
        List<Row> result=new ArrayList<>();boolean header=false;boolean hasEmployeeId=false;
        for(int i=0;i<rr.getLength();i++){Element row=(Element)rr.item(i);String[] a=new String[8];Arrays.fill(a,"");NodeList cc=nodes(row,"c");for(int j=0;j<cc.getLength();j++){Element c=(Element)cc.item(j);String ref=c.getAttribute("r");if(ref.matches("[A-H][0-9]+")&&(!header||(ref.charAt(0)!='A'&&(ref.charAt(0)!='H'||hasEmployeeId))))a[ref.charAt(0)-'A']=cell(c,shared).trim();}
            if(Arrays.stream(a).allMatch(String::isBlank))continue;
            if(!header){String[] expected={"stt","hname","hdesignation","hgroupcompanyname","hsubsection","hemail","nghỉviệc"};for(int k=0;k<7;k++)if(!key(a[k]).equals(expected[k])&&!(k==6&&key(a[k]).equals("nghiviec"))&&!(k==3&&key(a[k]).equals("hgroupcompanynam")))throw new IOException("Expected headers A–G: STT, HName, HDesignation, HGroupCompanyName, HSubSection, HEmail, Nghỉ Việc");hasEmployeeId=Set.of("hemployeeid","employeeid","msnv","mãnhânviên","manhanvien").contains(key(a[7]));header=true;continue;}
            int number=row.getAttribute("r").isBlank()?i+1:Integer.parseInt(row.getAttribute("r"));result.add(new Row(number,a[1],a[2],a[3],a[4],a[5],a[6],hasEmployeeId?a[7]:null));
        }
        if(!header)throw new IOException("Excel has no header");return result;
    }
}
