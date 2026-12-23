package com.awspaas.user.apps.tools.mcpserver.service;

import java.io.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.zip.*;
import javax.xml.parsers.DocumentBuilderFactory;
import org.w3c.dom.*;

/** Inspect a trusted .app before native upload/install; never extract or run its contents. */
public record AppPackageMetadata(String name,double version,int buildNo,String sha256,int sizeBytes) {
    static final int MAX_BYTES=50*1024*1024;
    static final int MAX_UPLOAD_BYTES=700*1024;
    static AppPackageMetadata inspect(byte[] bytes,String appId) {
        if(bytes.length==0 || bytes.length>MAX_BYTES)throw fail();
        try {
            byte[] manifest=null;int entries=0;long expanded=0;Set<String> names=new HashSet<>();
            try(ZipInputStream zip=new ZipInputStream(new ByteArrayInputStream(bytes))) {
                ZipEntry entry;byte[] buffer=new byte[8192];
                while((entry=zip.getNextEntry())!=null) {
                    String path=entry.getName();
                    if(++entries>10000 || !names.add(path) || path.startsWith("/") || path.indexOf(0)>=0 || path.contains("//") || Arrays.asList(path.split("/")).contains(".") || path.contains("\\") || path.matches("^[A-Za-z]:.*") || Arrays.asList(path.split("/")).contains(".."))throw fail();
                    boolean isManifest="manifest.xml".equals(path);
                    ByteArrayOutputStream body=isManifest?new ByteArrayOutputStream():null;int read;
                    while((read=zip.read(buffer))!=-1) {
                        expanded+=read;if(expanded>200L*1024*1024)throw fail();
                        if(isManifest){if(body.size()+read>1024*1024)throw fail();body.write(buffer,0,read);}
                    }
                    if(isManifest)manifest=body.toByteArray();
                }
            }
            if(manifest==null)throw fail();
            DocumentBuilderFactory factory=DocumentBuilderFactory.newInstance();factory.setNamespaceAware(true);
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl",true);
            factory.setFeature("http://xml.org/sax/features/external-general-entities",false);
            factory.setFeature("http://xml.org/sax/features/external-parameter-entities",false);
            factory.setXIncludeAware(false);factory.setExpandEntityReferences(false);
            var builder=factory.newDocumentBuilder();builder.setErrorHandler(new org.xml.sax.helpers.DefaultHandler(){
                @Override public void error(org.xml.sax.SAXParseException e)throws org.xml.sax.SAXException{throw e;}
                @Override public void fatalError(org.xml.sax.SAXParseException e)throws org.xml.sax.SAXException{throw e;}
            });
            Element root=builder.parse(new ByteArrayInputStream(manifest)).getDocumentElement();
            if(!"app".equals(root.getLocalName()) || !"http://www.actionsoft.com.cn/app".equals(root.getNamespaceURI()))throw fail();
            if(root.hasAttribute("id") && !root.getAttribute("id").isBlank() && !appId.equals(root.getAttribute("id")))throw new McpServiceException("PACKAGE_APP_MISMATCH","包内应用ID与目标不符");
            String name=element(root,"name"),version=element(root,"version"),build=element(root,"buildNo");
            if(name.isBlank() || !version.matches("[0-9]{1,6}(?:\\.[0-9]{1,6})?") || !build.matches("[0-9]{1,9}"))throw fail();
            double versionNumber=Double.parseDouble(version);int buildNo=Integer.parseInt(build);
            return new AppPackageMetadata(name,versionNumber,buildNo,sha256(bytes),bytes.length);
        }catch(McpServiceException e){throw e;}
        catch(Exception e){throw fail();}
    }
    private static String element(Element root,String name) {
        String result=null;
        for(Node n=root.getFirstChild();n!=null;n=n.getNextSibling())if(n instanceof Element e && name.equals(e.getLocalName())) {
            if(result!=null)throw fail();result=e.getTextContent().trim();
        }
        if(result==null)throw fail();return result;
    }
    static String sha256(byte[] bytes) {
        try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));}
        catch(java.security.NoSuchAlgorithmException e){throw new IllegalStateException(e);}
    }
    Map<String,Object> fields(){Map<String,Object> out=new LinkedHashMap<>();out.put("name",name);out.put("version",version);out.put("buildNo",buildNo);out.put("sha256",sha256);out.put("sizeBytes",sizeBytes);return out;}
    private static McpServiceException fail(){return new McpServiceException("INVALID_APP_PACKAGE","安装包格式、路径、清单或大小校验失败");}
}
