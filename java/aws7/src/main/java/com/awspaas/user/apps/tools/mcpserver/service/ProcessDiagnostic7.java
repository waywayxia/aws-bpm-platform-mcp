package com.awspaas.user.apps.tools.mcpserver.service;

import com.actionsoft.bpms.bpmn.engine.model.def.*;
import com.actionsoft.bpms.bpmn.engine.model.run.delegate.*;
import com.actionsoft.bpms.util.DBSql;
import com.actionsoft.exception.AWSObjectNotFindException;
import com.actionsoft.sdk.local.SDK;
import com.awspaas.user.apps.tools.mcpserver.security.ApplyPolicy;
import java.sql.*;
import java.util.*;

/** Single-instance read model. No actor identities, business data, variables or repair operations. */
public final class ProcessDiagnostic7 {
    private static final int ACTIVE=50, HISTORY=100, EDGES=150, CHILDREN=20;
    private static String text(Object o){return Objects.toString(o,"");}
    private static String time(Timestamp t){return t==null?"":t.toInstant().toString();}
    private static String limited(String s){return text(s).substring(0,Math.min(80,text(s).length()));}
    private static Map<String,Object> task(TaskInstance t,String iid){
        Map<String,Object> r=new LinkedHashMap<>();
        r.put("id",t.getId());r.put("node",text(t.getActivityDefId()));r.put("type",text(t.getActivityType()));
        r.put("parentTaskId",text(t.getParentTaskInstId()));r.put("state",text(t.getControlState()));
        r.put("begin",time(t.getBeginTime()));r.put("end",time(t.getEndTime()));
        if(t instanceof HistoryTaskInstance past)r.put("undoFlag",past.isUndo());
        if("catchEvent".equals(t.getActivityType())){
            r.put("waitType",limited(t.getExt1()));r.put("trashFlag",t.isTrash());
            if("signal".equals(t.getExt1())){
                r.put("signal",limited(t.getExt2()));r.put("instanceScoped",iid.equals(t.getExt3()));
            }
        }
        return r;
    }
    static String classify(boolean ended,String state,boolean exception,boolean changed,boolean incomplete,
                           int count,List<Map<String,Object>> active,boolean join){
        if(changed)return "CHANGED_DURING_READ";
        if(ended)return switch(state){case "terminate"->"TERMINATED";case "end"->"ENDED";default->"OTHER_END";};
        if(exception)return "ENGINE_EXCEPTION";
        if(!"active".equals(state))return "CHECK_CONTROL_STATE";
        if(incomplete)return "INCOMPLETE";
        if(active.stream().anyMatch(t->"signal".equals(t.get("waitType"))))
            return active.stream().allMatch(t->"signal".equals(t.get("waitType")))?"WAIT_SIGNAL":"MIXED_WAIT";
        if(active.stream().anyMatch(t->"catchEvent".equals(t.get("type"))))return "WAIT_EVENT";
        if(join)return active.isEmpty()?"CHECK_PARALLEL_JOIN":"PARALLEL_IN_PROGRESS";
        if(!active.isEmpty())return active.stream().anyMatch(t->"userTask".equals(t.get("type")))?"USER_TASK":"OTHER_TASK";
        return count>0?"CHECK_TASK_VISIBILITY":"NO_ACTIVE_TASK";
    }
    private static List<Map<String,Object>> transitions(String iid,boolean ended) throws SQLException {
        String table=ended?"WFH_TRANSITION":"WFC_TRANSITION";
        String sql="SELECT SOURCEDEFID,TARGETDEFID,SEQUENCEFLOWDEFID,TASKINSTID,ISACTIVE,CREATETIME FROM "+table+
                " WHERE PROCESSINSTID=? ORDER BY CREATETIME DESC,ID DESC";
        List<Map<String,Object>> out=new ArrayList<>();
        try(Connection db=DBSql.open();PreparedStatement ps=db.prepareStatement(sql)){
            ps.setString(1,iid);ps.setMaxRows(EDGES+1);ps.setQueryTimeout(5);
            try(ResultSet r=ps.executeQuery()){
                while(r.next() && out.size()<=EDGES)out.add(Map.of("from",text(r.getString(1)),"to",text(r.getString(2)),
                    "flowId",text(r.getString(3)),"taskId",text(r.getString(4)),"active",!ended && r.getInt(5)==1,"created",time(r.getTimestamp(6))));
            }
        }
        return out;
    }
    static Map<String,Object> joinEvidence(String node,Set<String> expected,List<Map<String,Object>> edges){
        Set<String> arrived=new TreeSet<>();int active=0;
        for(var e:edges)if(node.equals(e.get("to")) && Boolean.TRUE.equals(e.get("active")) && expected.contains(e.get("flowId"))){
            arrived.add((String)e.get("flowId"));active++;
        }
        Set<String> pending=new TreeSet<>(expected);pending.removeAll(arrived);
        return Map.of("node",node,"activeIncoming",arrived,"notObserved",pending,"repeatedActive",active>arrived.size());
    }
    // Multiple traversals are observations, not a count of required approvals or proof of a loop.
    static List<Map<String,Object>> repeats(List<Map<String,Object>> edges,List<Map<String,Object>> current){
        Set<String> parents=new HashSet<>();
        for(var t:current)parents.add(text(t.get("parentTaskId")));
        Map<String,List<String>> groups=new TreeMap<>();
        for(var e:edges){
            String id=text(e.get("flowId"));
            if(!id.isBlank())groups.computeIfAbsent(id,k->new ArrayList<>()).add(text(e.get("taskId")));
        }
        List<Map<String,Object>> out=new ArrayList<>();
        groups.forEach((id,tasks)->{
            if(tasks.size()>1)out.add(Map.of("flowId",id,"occurrences",tasks.size(),"taskIds",tasks,
                    "matchesActiveParent",tasks.stream().filter(x->!x.isBlank() && !"-1".equals(x) && parents.contains(x)).distinct().toList()));
        });
        return out;
    }
    private static Map<String,Object> child(ProcessInstance p){
        return Map.of("id",p.getId(),"state",text(p.getControlState()),"ended",p.isEnd(),"exception",p.isException());
    }
    private static List<TaskInstance> active(String iid){
        // The default query can omit a signal subscription even when the engine counts it.
        Map<String,TaskInstance> byId=new LinkedHashMap<>();
        for(var t:SDK.getTaskQueryAPI().processInstId(iid).activityType("catchEvent").activeTask().listPage(0,ACTIVE+1)){
            byId.put(t.getId(),t);
        }
        for(var t:SDK.getTaskQueryAPI().processInstId(iid).activityType("catchEvent").ext1("signal").ext3(iid).activeTask().listPage(0,ACTIVE+1))
            byId.put(t.getId(),t);
        for(var t:SDK.getTaskQueryAPI().processInstId(iid).activeTask().filterTrash(true).orderByBeginTime().asc().listPage(0,ACTIVE+1))
            byId.putIfAbsent(t.getId(),t);
        return new ArrayList<>(byId.values());
    }
    private static Set<String> ids(List<TaskInstance> tasks){
        Set<String> ids=new HashSet<>();for(var t:tasks)ids.add(t.getId());return ids;
    }
    public Map<String,Object> snapshot(Map<String,Object> args){
        String iid=text(args.get("processInstanceId")).trim();
        if(!iid.matches("[A-Za-z0-9_-]{1,64}"))throw new McpServiceException("INVALID_ARGUMENT","请提供单个流程实例 ID");
        ProcessInstance p=SDK.getProcessAPI().getInstanceById(iid);
        if(p==null || !iid.equals(p.getId()))throw new McpServiceException("NOT_FOUND","未找到流程实例");
        if(!ApplyPolicy.isAppAllowed(p.getAppId()))throw new McpServiceException("FORBIDDEN","实例超出应用范围");
        String defId=p.getProcessDefId(),state=text(p.getControlState());boolean ended=p.isEnd();
        Map<String,Object> out=new LinkedHashMap<>();List<String> gaps=new ArrayList<>();
        out.put("processInstanceId",iid);out.put("processDefinitionId",defId);out.put("versionId",text(p.getProcessDefVerId()));
        out.put("controlState",state);out.put("ended",ended);out.put("exception",p.isException());out.put("parentInstanceId",text(p.getParentProcessInstId()));
        out.put("source",ended?"WFH_TRANSITION":"WFC_TRANSITION");
        Map<String,String> names=new TreeMap<>();Map<String,Set<String>> joins=new TreeMap<>();
        String definition="AVAILABLE";
        try{
            var def=SDK.getRepositoryAPI().getProcessDefinition(defId);
            if(def==null)definition="MISSING";
            else if(!defId.equals(def.getId())||!p.getAppId().equals(def.getAppId()))definition="MISMATCH";
            else {
                out.put("versionNo",def.getVersionNo());out.put("minorVersion",def.getMinorVersion());
                for(var link:def.getSequenceFlows().values()){
                    var from=link.getSource();var to=link.getTarget();if(from==null||to==null)continue;
                    names.put(from.getId(),limited(from.getName()));names.put(to.getId(),limited(to.getName()));
                    if(to instanceof ParallelGatewayModel)joins.computeIfAbsent(to.getId(),k->new TreeSet<>()).add(link.getId());
                }
            }
        }catch(AWSObjectNotFindException e){definition="MISSING";}
        catch(com.actionsoft.exception.BPMNDefException e){definition="INVALID";}
        catch(RuntimeException e){definition="UNAVAILABLE";}
        if(!"AVAILABLE".equals(definition)){names.clear();joins.clear();gaps.add("DEFINITION_"+definition);}
        out.put("definitionStatus",definition);
        List<TaskInstance> live=ended?List.of():active(iid);
        int count=ended?0:SDK.getProcessAPI().getCountOfActiveTaskById(iid,true);
        List<Map<String,Object>> current=live.stream().limit(ACTIVE).map(t->task(t,iid)).toList();
        out.put("activeTasks",current);out.put("engineTaskCount",count);
        var past=SDK.getHistoryTaskQueryAPI().processInstId(iid).orderByEndTime().desc().listPage(0,HISTORY+1);
        List<Map<String,Object>> history=new ArrayList<>();for(var t:past)if(history.size()<HISTORY)history.add(task(t,iid));
        Collections.reverse(history);out.put("history",history);
        List<Map<String,Object>> edges=new ArrayList<>();
        try{edges=transitions(iid,ended);}catch(SQLException|RuntimeException e){gaps.add("TRANSITIONS_UNAVAILABLE");}
        boolean truncated=live.size()>ACTIVE||past.size()>HISTORY||edges.size()>EDGES;
        if(edges.size()>EDGES)edges.remove(EDGES);Collections.reverse(edges);out.put("transitions",edges);
        out.put("repeatedFlows",repeats(edges,current));
        List<Map<String,Object>> evidence=new ArrayList<>();boolean partial=false;
        if(!ended && !truncated)for(var j:joins.entrySet())if(j.getValue().size()>1){
            var e=joinEvidence(j.getKey(),j.getValue(),edges);
            if(!((Set<?>)e.get("activeIncoming")).isEmpty()){
                if(evidence.size()>=20){truncated=true;break;}
                evidence.add(e);partial|=!((Set<?>)e.get("notObserved")).isEmpty();
            }
        }
        out.put("parallelJoins",evidence);
        out.put("humanTaskCount",current.stream().filter(t->"userTask".equals(t.get("type"))).count());
        List<Map<String,Object>> children=new ArrayList<>();
        try{
            var list=SDK.getProcessQueryAPI().parentProcessInstId(iid).listPage(0,CHILDREN+1);truncated|=list.size()>CHILDREN;
            for(var c:list)if(children.size()<CHILDREN && iid.equals(c.getParentProcessInstId()) && ApplyPolicy.isAppAllowed(c.getAppId()))children.add(child(c));
        }catch(RuntimeException e){gaps.add("CHILDREN_UNAVAILABLE");}
        out.put("nativeChildren",children);
        Set<String> touched=new HashSet<>();for(var t:current)touched.add((String)t.get("node"));for(var t:history)touched.add((String)t.get("node"));
        for(var e:edges){touched.add((String)e.get("from"));touched.add((String)e.get("to"));}
        names.keySet().retainAll(touched);out.put("nodeNames",names);
        var end=SDK.getProcessAPI().getInstanceById(iid);
        boolean changed=end==null||p.isException()!=end.isException()||end.isEnd()!=ended||!state.equals(end.getControlState())||(!ended&&!ids(live).equals(ids(active(iid))));
        out.put("changedDuringRead",changed);out.put("truncated",truncated);out.put("gaps",gaps);
        out.put("diagnosis",classify(ended,state,p.isException(),changed,truncated||!gaps.isEmpty(),count,current,partial));
        return out;
    }
}
