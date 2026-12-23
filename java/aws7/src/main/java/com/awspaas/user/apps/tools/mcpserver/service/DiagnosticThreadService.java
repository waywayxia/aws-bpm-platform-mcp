package com.awspaas.user.apps.tools.mcpserver.service;

import com.actionsoft.bpms.server.UserContext;
import com.actionsoft.bpms.commons.log.sla.SLAUtil;
import com.alibaba.fastjson.*;
import java.lang.management.*;
import java.time.Instant;
import java.util.*;
import java.util.regex.*;

/** Native SLA task timings, or a bounded local JMX snapshot with waiting-lock owners. No mutation. */
public final class DiagnosticThreadService {
    private final DiagnosticNativeClient nativeClient=new DiagnosticNativeClient();
    public Map<String,Object> snapshot(UserContext user,Map<String,Object> args){
        String view=Objects.toString(args.getOrDefault("view","slow"));
        int limit=DiagnosticLogService.integer(args,"limit",20,1,50),depth=DiagnosticLogService.integer(args,"stackDepth",16,0,32);
        String match=Objects.toString(args.getOrDefault("nameContains",""));if(match.length()>80)throw new McpServiceException("INVALID_ARGUMENT","nameContains最多80字符");
        Long id=null;if(args.containsKey("threadId")){Object v=args.get("threadId");if(!(v instanceof Number n) || n.longValue()<1 || n.doubleValue()!=n.longValue())throw new McpServiceException("INVALID_ARGUMENT","threadId须为正整数");id=((Number)v).longValue();}
        if("all".equals(view))return live(ManagementFactory.getThreadMXBean(),id,match,limit,depth,user.getSessionId());
        if(!Set.of("slow","top").contains(view))throw new McpServiceException("INVALID_ARGUMENT","view仅slow/top/all");
        if(id!=null)throw new McpServiceException("INVALID_ARGUMENT","threadId仅用于all，历史Top不保证有活动线程ID");
        String type="slow".equals(view)?"thread-info":"thread-topN";
        JSONObject root=nativeClient.call(user.getSessionId(),"CONSOLE_SLA_JSON_MVCRESOURCE",Map.of("type",type,"params",""));
        JSONObject data=root.getJSONObject("data");if(data==null || !(data.get("list") instanceof JSONArray rows))throw new McpServiceException("DIAGNOSTIC_BAD_RESPONSE","原生SLA未返回7线程数组");
        List<Map<String,Object>> out=new ArrayList<>();int matched=0;boolean truncated=false;
        for(Object raw:rows){JSONObject row=(JSONObject)raw;String title=Objects.toString(row.get("title"),"").replaceAll("<[^>]*>","");if(!title.contains(match))continue;matched++;if(out.size()>=limit){truncated=true;continue;}
            Map<String,Object> entry=new LinkedHashMap<>();entry.put("title",DiagnosticText.bounded(title,user.getSessionId(),1000));
            if(row.get("opTime") instanceof Number n)entry.put("elapsedSeconds",n.longValue());else entry.put("elapsedText",DiagnosticText.bounded(row.getString("opTime"),user.getSessionId(),200));
            if("slow".equals(view)){
                entry.put("state",Objects.toString(row.get("state"),""));
                Matcher m=Pattern.compile("^\\[[^]]*]\\[(\\d+)]").matcher(title);if(m.find())entry.put("threadId",Long.parseLong(m.group(1)));
                JSONArray frames=row.getJSONArray("tmp");List<String> stack=new ArrayList<>();int available=0;
                if(frames!=null)for(Object f:frames){String line=Objects.toString(f,"");if(line.startsWith("记录时间") || line.startsWith("Record time"))continue;available++;if(stack.size()<depth)stack.add(DiagnosticText.bounded(line,user.getSessionId(),500));}
                entry.put("stack",stack);entry.put("stackTruncated",available>depth);
            }
            out.add(entry);
        }
        Map<String,Object> result=base();result.put("view",view);result.put("source","platform-native-sla-http");result.put("threads",out);result.put("returnedCount",out.size());result.put("nativeListCount",rows.size());result.put("matchedCount",matched);result.put("nativeThreadCount",data.get("threadCount"));result.put("truncated",truncated);result.put("nativeThresholdSeconds",SLAUtil.getMonitThreshold());result.put("nativeCandidateLimit","slow".equals(view)?50:5);result.put("timingMeaning","slow".equals(view)?"registered-task-wall-clock-elapsed":"completed-task-wall-clock-duration");return result;
    }
    static Map<String,Object> live(ThreadMXBean bean,Long onlyId,String match,int limit,int depth,String sid){
        long[] ids=onlyId==null?bean.getAllThreadIds():new long[]{onlyId};Arrays.sort(ids);ThreadInfo[] brief=bean.getThreadInfo(ids,0);
        List<Long> selected=new ArrayList<>();int matched=0;
        for(ThreadInfo info:brief){if(info==null || info.getThreadId()==Thread.currentThread().getId() || !info.getThreadName().contains(match))continue;matched++;if(selected.size()<limit)selected.add(info.getThreadId());}
        ThreadInfo[] full=bean.getThreadInfo(selected.stream().mapToLong(Long::longValue).toArray(),depth);
        boolean cpu=bean.isThreadCpuTimeSupported() && bean.isThreadCpuTimeEnabled();long[] deadlocked;
        try{deadlocked=bean.isSynchronizerUsageSupported()?bean.findDeadlockedThreads():bean.findMonitorDeadlockedThreads();}catch(UnsupportedOperationException e){deadlocked=null;}
        Set<Long> deadIds=new HashSet<>();if(deadlocked!=null)for(long id:deadlocked)deadIds.add(id);
        List<Map<String,Object>> rows=new ArrayList<>();
        for(ThreadInfo info:full){if(info==null)continue;Map<String,Object> row=new LinkedHashMap<>();row.put("threadId",info.getThreadId());row.put("name",DiagnosticText.bounded(info.getThreadName(),sid,300));row.put("state",info.getThreadState().name());row.put("lockName",info.getLockName()==null?"":info.getLockName());row.put("lockOwnerId",info.getLockOwnerId());row.put("lockOwnerName",info.getLockOwnerName()==null?"":DiagnosticText.bounded(info.getLockOwnerName(),sid,300));row.put("deadlocked",deadIds.contains(info.getThreadId()));row.put("blockedCount",info.getBlockedCount());row.put("waitedCount",info.getWaitedCount());row.put("blockedTimeMillis",info.getBlockedTime()<0?null:info.getBlockedTime());row.put("waitedTimeMillis",info.getWaitedTime()<0?null:info.getWaitedTime());long elapsed=cpu?bean.getThreadCpuTime(info.getThreadId()):-1;row.put("cpuTimeMillis",elapsed<0?null:elapsed/1_000_000d);row.put("cpuMeaning","thread-lifetime-cumulative-if-already-enabled");row.put("stack",Arrays.stream(info.getStackTrace()).map(f->DiagnosticText.bounded(f.toString(),sid,500)).toList());row.put("stackAtDepthLimit",depth>0 && info.getStackTrace().length==depth);rows.add(row);}
        Map<String,Object> result=base();result.put("view","all");result.put("source","local-jvm-threadmxbean");result.put("threads",rows);result.put("returnedCount",rows.size());result.put("matchedCount",matched);result.put("snapshotThreadIdCount",ids.length);result.put("liveThreadCount",bean.getThreadCount());result.put("truncated",matched>selected.size());result.put("contentionMonitoringEnabled",bean.isThreadContentionMonitoringEnabled());result.put("cpuTimeAlreadyEnabled",cpu);result.put("deadlockDetected",!deadIds.isEmpty());result.put("deadlockedThreadIds",deadIds.stream().sorted().limit(50).toList());result.put("deadlockIdsTruncated",deadIds.size()>50);result.put("timingMeaning","instant-state-and-stack;no-task-execution-duration");return result;
    }
    private static Map<String,Object> base(){Map<String,Object> m=new LinkedHashMap<>();m.put("sampledAt",Instant.now().toString());m.put("instanceName",System.getProperty("aws.inst",""));m.put("pid",ProcessHandle.current().pid());m.put("jvmStartTimeMillis",ManagementFactory.getRuntimeMXBean().getStartTime());m.put("redacted",true);return m;}
}
