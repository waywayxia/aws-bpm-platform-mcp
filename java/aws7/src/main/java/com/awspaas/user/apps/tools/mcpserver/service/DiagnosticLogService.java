package com.awspaas.user.apps.tools.mcpserver.service;

import com.alibaba.fastjson.*;
import com.actionsoft.bpms.server.UserContext;
import java.util.*;
import java.util.regex.*;

/** 7 JSON file discovery and bounded tail-window filtering; no arbitrary paths or server files. */
public final class DiagnosticLogService {
    private final DiagnosticNativeClient nativeClient=new DiagnosticNativeClient();
    static final int MAX_OUTPUT_CHARS=40000;
    public Map<String,Object> files(UserContext user){
        JSONArray rows=list(user.getSessionId());List<Map<String,Object>> files=new ArrayList<>();
        for(Object raw:rows){JSONObject row=(JSONObject)raw;String name=row.getString("fileName");if(!validFile(name))continue;
            if(files.size()<200)files.add(Map.of("file",name,"modifiedText",Objects.toString(row.get("fileTime"),""),"sizeText",Objects.toString(row.get("fileSize"),"")));
        }
        Map<String,Object> out=new LinkedHashMap<>();out.put("files",files);out.put("nativeFileCount",rows.size());out.put("truncated",rows.size()>200);out.put("instanceName",System.getProperty("aws.inst",""));out.put("source","platform-native-json-current-node");return out;
    }
    private JSONArray list(String sid){JSONObject root=nativeClient.call(sid,"CONSOLE_LOG_N_LOG_FILE_LIST",Map.of("logFileGroup",""));Object data=root.get("data");if(!(data instanceof JSONArray rows))throw new McpServiceException("DIAGNOSTIC_BAD_RESPONSE","日志文件列表格式不符合7契约");return rows;}
    public Map<String,Object> tail(UserContext user,Map<String,Object> args){
        String sid=user.getSessionId();int lines=integer(args,"lines",50,1,200),context=integer(args,"context",1,0,3);
        String order=Objects.toString(args.getOrDefault("order","asc"));if(!Set.of("asc","desc").contains(order))bad("order仅asc/desc");
        String keyword=Objects.toString(args.getOrDefault("keyword",""));if(keyword.length()>80 || keyword.indexOf('\n')>=0 || keyword.indexOf('\r')>=0)bad("关键词最多80字符且不能换行");
        JSONArray files=list(sid);String file=select(files,Objects.toString(args.getOrDefault("file","")),System.getProperty("aws.inst",""));
        JSONObject root=nativeClient.call(sid,"CONSOLE_LOG_N_LOG_INFO",Map.of("logFileGroup","","logFileName",file,"pageSize",String.valueOf(lines),"sort",order));
        JSONObject data=root.getJSONObject("data");if(data==null || !file.equals(data.getString("currentLog")))throw new McpServiceException("DIAGNOSTIC_BAD_RESPONSE","原生日志文件回读不匹配");
        List<Line> window=parse(data.getString("content"),lines,data.getIntValue("displayTotal"));
        List<Line> selected=filter(window,keyword,context);List<Map<String,Object>> result=new ArrayList<>();int used=0;boolean truncated=false;
        for(Line line:selected){String clean=DiagnosticText.redact(line.text(),sid);if(clean.length()>2000){clean=clean.substring(0,2000)+" [TRUNCATED]";truncated=true;}
            if(used+clean.length()>MAX_OUTPUT_CHARS){truncated=true;break;}used+=clean.length();
            result.add(Map.of("windowIndex",line.index(),"lineNumber",Math.max(0,data.getIntValue("total")-window.size())+line.index(),"text",clean));
        }
        Map<String,Object> out=new LinkedHashMap<>();out.put("file",file);out.put("lines",result);out.put("order",order);out.put("requestedLines",lines);out.put("windowLineCount",window.size());out.put("matchedLineCount",selected.size());out.put("totalFileLines",data.get("total"));out.put("truncated",truncated);out.put("redacted",true);out.put("searchScope","last-requested-lines-only");out.put("source","platform-native-json-current-node");return out;
    }
    record Line(int index,String text){}
    static List<Line> parse(String content,int requested,int displayed){
        if(displayed==0 && (content==null || content.isEmpty()))return List.of();
        if(content==null || displayed<0 || displayed>requested)throw new McpServiceException("DIAGNOSTIC_BAD_RESPONSE","日志尾部计数异常");
        List<Line> rows=new ArrayList<>();Set<Integer> indices=new HashSet<>();
        for(String record:content.split(Pattern.quote("##LG##"),-1)){
            if(record.isEmpty())continue;int p=record.indexOf("##LF##");
            if(p<1)throw new McpServiceException("DIAGNOSTIC_BAD_RESPONSE","原生日志分隔格式不符");
            int number;try{number=Integer.parseInt(record.substring(0,p));}catch(NumberFormatException e){throw new McpServiceException("DIAGNOSTIC_BAD_RESPONSE","日志行号无效");}
            if(number<1 || number>displayed || !indices.add(number))throw new McpServiceException("DIAGNOSTIC_BAD_RESPONSE","日志行号重复或越界");
            rows.add(new Line(number,record.substring(p+6)));
        }
        if(rows.size()!=displayed)throw new McpServiceException("DIAGNOSTIC_BAD_RESPONSE","日志实际条数不匹配");return rows;
    }
    static List<Line> filter(List<Line> rows,String keyword,int context){
        if(keyword.isEmpty())return rows;Set<Integer> chosen=new HashSet<>();
        for(int i=0;i<rows.size();i++)if(rows.get(i).text().contains(keyword))for(int j=Math.max(0,i-context);j<=Math.min(rows.size()-1,i+context);j++)chosen.add(j);
        List<Line> out=new ArrayList<>();for(int i=0;i<rows.size();i++)if(chosen.contains(i))out.add(rows.get(i));return out;
    }
    static String select(JSONArray rows,String requested,String instance){
        List<String> names=new ArrayList<>();for(Object o:rows){String n=((JSONObject)o).getString("fileName");if(validFile(n))names.add(n);}
        if(!requested.isEmpty()){if(!validFile(requested))bad("file须为安全日志文件名，不能为路径");if(!names.contains(requested))throw new McpServiceException("NOT_FOUND","文件不在原生日志列表中");return requested;}
        if(names.contains(instance+".log"))return instance+".log";
        List<String> current=names.stream().filter(n->n.endsWith(".log") && !n.matches(".*-\\d{4}-\\d{2}-\\d{2}\\.\\d+\\.log")).toList();
        if(current.size()==1)return current.get(0);throw new McpServiceException("LOG_FILE_REQUIRED","无法唯一确定当前日志，请先列文件并传file");
    }
    static boolean validFile(String s){return s!=null && s.length()<=255 && !s.startsWith(".") && !s.contains("..") && s.matches("[\\p{L}\\p{N}_#@. -]+\\.log(?:\\.[A-Za-z0-9_-]+)*") && !s.matches(".*\\.(?:gz|zip|bz2|xz)$");}
    static int integer(Map<String,Object> args,String name,int fallback,int min,int max){Object v=args.get(name);if(v==null)return fallback;if(!(v instanceof Number n) || n.doubleValue()!=n.intValue() || n.intValue()<min || n.intValue()>max)bad(name+"超出允许范围");return ((Number)v).intValue();}
    private static void bad(String m){throw new McpServiceException("INVALID_ARGUMENT",m);}
}
