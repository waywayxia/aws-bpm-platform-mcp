package com.awspaas.user.apps.tools.mcpserver.service;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import java.math.BigDecimal;
import java.util.*;
import static com.awspaas.user.apps.tools.mcpserver.service.ProcessGraph7.text;

/** Forward scenarios on a DAG. A state contains the whole active set, not one DFS branch. */
final class ApprovalPaths7 {
    private final ProcessGraph7 g;
    private final int limit;
    private boolean truncated, unsupported;
    // Bound state cloning on wide graphs even when most paths are later pruned.
    private long remainingWork=2_000_000;
    private boolean consume(State state) {
        remainingWork-=1L+state.tasks.size()+state.pending.size()+state.choices.size()+state.ranges.size()+state.codes.size();
        if (remainingWork<0) truncated=true;
        return remainingWork>=0;
    }
    private final Set<String> warnings=new HashSet<>();
    ApprovalPaths7(ProcessGraph7 graph,int limit) { g=graph;this.limit=limit; }

    JSONObject analyze(boolean valid) {
        JSONObject result=new JSONObject(true); JSONArray paths=new JSONArray();
        result.put("scope","正向静态路径，假设同一字段的非空值在途中不变，等值按字面代码比较。任务按拓扑排列，同时命中的分支没有办理先后要求。退回和终止另见菜单。");
        result.put("maxPaths",limit);result.put("paths",paths);
        List<State> states=new ArrayList<>();
        if (valid) states.add(new State());
        for (String id:g.order) {
            if (states.isEmpty()) break;
            JSONObject node=g.nodes.get(id);String type=text(node,"type");List<String> out=g.outgoing.get(id);
            List<State> next=new ArrayList<>();
            for (State state:states) {
                if (!"startEvent".equals(type) && !state.pending.containsKey(id)) { add(next,state);continue; }
                Integer arrivals=state.pending.remove(id);
                if ("parallelGateway".equals(type) && g.incoming.get(id).size()>1 && !Objects.equals(arrivals,g.incoming.get(id).size())) {
                    warn(id,"INCOMPLETE_JOIN","并行汇聚存在未到达的入线");continue;
                }
                if ("userTask".equals(type)) state.tasks.add(id);
                if ("signalIntermediateCatchEvent".equals(type)) state.waits.add(id);
                if ("endEvent".equals(type)) state.ends.add(id);
                if (out.size()<=1 || "parallelGateway".equals(type)) {
                    boolean conditional=false;
                    for (String edge:out) if (!conditions(edge).isEmpty()) conditional=true;
                    if (conditional) {warn(id,"UNSUPPORTED_CONDITION","非条件网关出线含条件，仅保留原图");continue;}
                    follow(state,id,out,next);
                } else split(state,id,type,out,next);
            }
            states=next;
        }
        Set<String> chosen=new HashSet<>();
        for (State s:states) if (!s.ends.isEmpty() && s.pending.isEmpty()) {
            paths.add(s.wire(g));
            for (List<String> selected:s.choices.values()) chosen.addAll(selected);
        }
        if (valid && !truncated && !unsupported && !paths.isEmpty()) {
            for (String id:g.order) if (g.outgoing.get(id).size()>1) {
                for (String flow:g.outgoing.get(id)) if (!chosen.contains(flow))
                    g.issue(flow,"UNSELECTED_FLOW","静态路径未命中此线，请核对条件优先级及上游限制");
            }
        }
        result.put("complete",valid && !unsupported && !truncated && !paths.isEmpty());
        result.put("truncated",truncated);
        return result;
    }

    private void split(State state,String id,String type,List<String> out,List<State> next) {
        String def=text(g.nodes.get(id),"defaultFlowId");
        List<String> tests=new ArrayList<>();Set<Integer> orders=new HashSet<>();String scope="";
        for (String edge:out) {
            if (edge.equals(def)) {
                if (!conditions(edge).isEmpty()) {warn(id,"CONDITIONAL_DEFAULT","默认线也有条件，需核对设计器");return;}
                continue;
            }
            if (conditions(edge).size()!=1) {warn(id,"UNSUPPORTED_CONDITION","缺少条件或含组合表达式，请核对原图");return;}
            if (!orders.add(g.flows.get(edge).getIntValue("order"))) {warn(id,"AMBIGUOUS_ORDER","出线优先级重复");return;}
            String current=text(rule(edge),"contextScope");
            if (!tests.isEmpty() && !scope.equals(current)) {warn(id,"MIXED_CONDITIONS","多种条件来源，需结合上下文");return;}
            scope=current;tests.add(edge);
        }
        boolean exclusive="exclusiveGateway".equals(type);
        if ("USER_COMMENT".equals(scope)) {
            String owner=text(g.flows.get(g.incoming.get(id).get(0)),"from");
            for (String edge:tests) if (!"select".equals(rule(edge).get("compareType"))) {
                warn(id,"UNSUPPORTED_CONDITION","未识别的菜单条件运算符");return;
            }
            for (Object value:g.nodes.get(owner).getJSONArray("menus")) {
                JSONObject m=(JSONObject)value;
                if (!text(m,"actionType").isEmpty() && !"agree".equals(text(m,"actionType"))) continue;
                List<String> chosen=new ArrayList<>();
                if (text(m,"actionName").isEmpty() || text(m,"id").isEmpty()) {
                    warn(owner,"UNRESOLVED_MENU","向前菜单缺少名称或 ID");continue;
                }
                for (String edge:tests) if (text(rule(edge),"itemName").equals(m.get("id"))) {
                    chosen.add(edge);if (exclusive) break;
                }
                if (!consume(state)) return;
                State copy=new State(state);copy.menus.put(owner,text(m,"actionName"));
                finish(copy,id,chosen,def,next);
            }
            return;
        }
        if (!"BO_DATA".equals(scope)) {warn(id,"UNSUPPORTED_CONDITION","未静态推断该类条件");return;}
        List<Option> remaining=new ArrayList<>();remaining.add(new Option(state,new ArrayList<>()));
        for (String edge:tests) {
            JSONObject r=rule(edge);String op=text(r,"compareType"),raw=text(r,"compareValue");
            String field=text(r,"resourceSet")+"."+text(r,"itemName");
            boolean equality="=".equals(op);
            boolean numeric=Arrays.asList(">=",">","<","<=").contains(op) && raw.matches("-?[0-9]{1,38}(?:\\.[0-9]{1,18})?");
            if (!(numeric || (equality && raw.matches("[\\p{L}\\p{N}_-]{1,64}")))
                    || field.startsWith(".") || field.endsWith(".")) {
                warn(id,"UNSUPPORTED_CONDITION","仅静态展开单项数值大小比较或字面代码等值，其他条件见 flows");return;
            }
            BigDecimal value=numeric?new BigDecimal(raw):null;List<Option> rest=new ArrayList<>();
            for (Option option:remaining) {
                for (boolean hit:new boolean[]{true,false}) {
                    if (!consume(option.state)) return;
                    State s=new State(option.state);
                    if (equality ? s.ranges.containsKey(field) : s.codes.containsKey(field)) {
                        warn(id,"MIXED_COMPARISONS","同一字段混用代码和数值比较，请核对字段类型");return;
                    }
                    if (equality) {
                        if (!s.codes.computeIfAbsent(field,k->new Code()).intersect(raw,hit)) continue;
                    } else if (!s.ranges.computeIfAbsent(field,k->new Range()).intersect(op,value,hit)) continue;
                    List<String> selected=new ArrayList<>(option.selected);if (hit) selected.add(edge);
                    if (hit && exclusive) follow(s,id,selected,next);
                    else if (rest.size()<limit) rest.add(new Option(s,selected));
                    else truncated=true;
                }
            }
            remaining=rest;
        }
        for (Option option:remaining) finish(option.state,id,option.selected,def,next);
    }
    private void finish(State s,String id,List<String> selected,String def,List<State> next) {
        if (selected.isEmpty()) {
            if (def.isEmpty()) {warn(id,"NO_MATCHING_PATH","存在无条件命中且无默认线的场景");return;}
            selected.add(def);
        }
        follow(s,id,selected,next);
    }
    private void follow(State s,String id,List<String> selected,List<State> next) {
        if (g.outgoing.get(id).size()>1) s.choices.put(id,new ArrayList<>(selected));
        for (String edge:selected) s.pending.merge(text(g.flows.get(edge),"to"),1,Integer::sum);
        add(next,s);
    }
    private void add(List<State> next,State s) {
        if (next.size()<limit) next.add(s);else truncated=true;
    }
    private JSONArray conditions(String id) { return g.flows.get(id).getJSONArray("conditions"); }
    private JSONObject rule(String id) {return conditions(id).getJSONObject(0);}
    private void warn(String id,String code,String reason) {
        unsupported=true;if (warnings.add(id+":"+code)) g.issue(id,code,reason);
    }
    private static final class Option {
        final State state; final List<String> selected;
        Option(State state,List<String> selected) {this.state=state;this.selected=selected;}
    }
    private static final class State {
        final Map<String,Integer> pending=new HashMap<>();
        final List<String> tasks=new ArrayList<>(),waits=new ArrayList<>(),ends=new ArrayList<>();
        final Map<String,List<String>> choices=new LinkedHashMap<>();
        final Map<String,String> menus=new LinkedHashMap<>();
        final Map<String,Code> codes=new LinkedHashMap<>();
        final Map<String,Range> ranges=new LinkedHashMap<>();
        State() {}
        State(State s) {
            pending.putAll(s.pending);tasks.addAll(s.tasks);waits.addAll(s.waits);ends.addAll(s.ends);
            s.codes.forEach((k,v)->codes.put(k,new Code(v)));
            choices.putAll(s.choices);menus.putAll(s.menus);s.ranges.forEach((k,v)->ranges.put(k,new Range(v)));
        }
        JSONObject wire(ProcessGraph7 g) {
            JSONObject p=new JSONObject(true);p.put("taskIds",tasks);
            List<String> labels=new ArrayList<>();for (String id:tasks) labels.add(text(g.nodes.get(id),"title"));
            p.put("taskTitles",labels);p.put("endIds",ends);if (!waits.isEmpty()) p.put("waitIds",waits);
            if (!menus.isEmpty()) p.put("menuChoices",menus);
            JSONObject selected=new JSONObject(true);choices.forEach((k,v)->selected.put(k,new ArrayList<>(v)));
            p.put("selectedFlows",selected);
            if (!codes.isEmpty()) {
                JSONObject predicates=new JSONObject(true);
                codes.forEach((k,v)->predicates.put(k,v.wire()));p.put("codes",predicates);
            }
            JSONObject bounds=new JSONObject(true);ranges.forEach((k,v)->bounds.put(k,v.wire()));p.put("ranges",bounds);
            return p;
        }
    }
    private static final class Code {
        String equal;
        final Set<String> excluded=new LinkedHashSet<>();
        Code() {}
        Code(Code other) { equal=other.equal;excluded.addAll(other.excluded); }
        boolean intersect(String value,boolean hit) {
            if (equal!=null) return hit==equal.equals(value);
            if (!hit) {excluded.add(value);return true;}
            if (excluded.contains(value)) return false;
            equal=value;return true;
        }
        JSONObject wire() {
            JSONObject result=new JSONObject(true);
            if (equal!=null) result.put("eq",equal); else result.put("notIn",new ArrayList<>(excluded));
            return result;
        }
    }
    private static final class Range {
        BigDecimal low,high;boolean includeLow,includeHigh;
        Range() {}
        Range(Range r) {low=r.low;high=r.high;includeLow=r.includeLow;includeHigh=r.includeHigh;}
        boolean intersect(String op,BigDecimal value,boolean hit) {
            boolean inclusive=op.endsWith("=")==hit;
            if (op.startsWith(">")==hit) {
                if (low==null || low.compareTo(value)<0) {low=value;includeLow=inclusive;}
                else if (low.compareTo(value)==0) includeLow&=inclusive;
            } else {
                if (high==null || high.compareTo(value)>0) {high=value;includeHigh=inclusive;}
                else if (high.compareTo(value)==0) includeHigh&=inclusive;
            }
            return low==null || high==null || low.compareTo(high)<0 || (low.compareTo(high)==0 && includeLow && includeHigh);
        }
        JSONObject wire() {
            JSONObject out=new JSONObject(true);
            if (low!=null) out.put(includeLow?"gte":"gt",low.toPlainString());
            if (high!=null) out.put(includeHigh?"lte":"lt",high.toPlainString());
            return out;
        }
    }
}
