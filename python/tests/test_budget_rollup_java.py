"""Replay dispatch and child callbacks against the generated Java with an in-memory SDK."""
from pathlib import Path
import shutil
import subprocess
from tempfile import TemporaryDirectory
from unittest import TestCase, skipUnless


@skipUnless(shutil.which("java") and shutil.which("javac"), "requires JDK 17+")
class BudgetRollupTests(TestCase):
    def test_duplicate_delivery(self):
        template = Path(__file__).resolve().parents[2] / "delivery/templates/BudgetRollup.java.in"
        with TemporaryDirectory() as folder:
            root = Path(folder)
            (root / "BudgetRollup.java").write_text(template.read_text().replace("@APP@", "test"))
            (root / "BudgetRepair.java").write_text(
                template.with_name("BudgetRepair.java.in").read_text().replace("@APP@", "test")
            )
            (root / "delivery.properties").write_text(
                "reconcile.name=R\nbo.name=P\ndept.name=D\nline.name=L\nprocess.id=parent\nchild.id=child\nbudget.signal=READY\nsubmitter.uid=a\nreviewer.uid=b\n"
            )
            (root / "BPMNError.java").write_text(
                """package com.actionsoft.exception;
public class BPMNError extends RuntimeException {public BPMNError(String code,String msg){super(msg);}}"""
            )
            (root / "UserContext.java").write_text(
                "package com.actionsoft.bpms.server; public class UserContext {}"
            )
            (root / "BO.java").write_text(
                """package com.actionsoft.bpms.bo.engine;
import java.util.*;
public class BO {
    public Map<String,Object> data=new HashMap<>();
    public BO setId(String id){return this;}
    public BO set(String k,Object v){data.put(k,v);return this;}
    public String getString(String k){return Objects.toString(data.get(k),"");}
    public String getId(){return "row";}
}"""
            )
            (root / "ProcessInstance.java").write_text(
                """package com.actionsoft.bpms.bpmn.engine.model.run.delegate;
public class ProcessInstance {
    public String id,def,key,owner,state="active";public boolean started=false;
    public ProcessInstance(String i,String d,String k,String u){id=i;def=d;key=k;owner=u;}
    public String getId(){return id;}
    public String getProcessDefId(){return def;}
    public String getCreateUser(){return owner;}
    public String getProcessBusinessKey(){return key;}
    public boolean isStart(){return started;}
    public boolean isEnd(){return !state.equals("active");}
    public boolean isException(){return false;}
    public String getControlState(){return state;}
}"""
            )
            (root / "SDK.java").write_text(
                """package com.actionsoft.sdk.local;
import com.actionsoft.bpms.bo.engine.BO;
import com.actionsoft.bpms.bpmn.engine.model.run.delegate.ProcessInstance;
import java.util.*;
public class SDK {
    static SDK api=new SDK();
    public static int signals,creates,starts;
    public static Map<String,ProcessInstance> rows=new HashMap<>();
    public static Map<String,Object> vars=new HashMap<>();
    public static Map<String,BO> bos=new HashMap<>();
    public static SDK getBOAPI(){return api;}
    public static SDK getTaskQueryAPI(){return api;}
    public static SDK getProcessAPI(){return api;}
    public static SDK getPermAPI(){return api;}
    public static SDK getRepositoryAPI(){return api;}
    public static SDK getProcessQueryAPI(){return api;}
    public static SDK getTaskAPI(){return api;}
    public boolean havingStartProcessPermission(String u,String c){return true;}
    public void getProcessDefinition(String id){}
    public ProcessInstance detailById(String id){return rows.get(id);}
    public ProcessInstance detailByBusinessKey(String k){return rows.get(k);}
    public ProcessInstance createProcessInstance(String d,String k,String owner,String x,String y,String title,Map<String,String> vars){
        creates++;var child=new ProcessInstance(k,d,k,owner);rows.put(k,child);return child;
    }
    public void start(ProcessInstance p){starts++;p.started=true;}
    public Object getVariable(String id,String key){
        if(key.equals("BP_PARENT"))return "p";
        if(key.equals("BP_SCOPE"))return id.substring(id.length()-1);
        return vars.get(key);
    }
    public void setVariable(String id,String key,Object v){vars.put(key,v);}
    public SDK processInstId(String id){return this;}
    public SDK activeTask(){return this;}
    public List<SDK> list(){return signals==0?List.of(this):List.of();}
    public static String waitId="w1";
    public String getId(){return waitId;}
    public String getActivityType(){return "catchEvent";}
    public String getExt1(){return "signal";}
    public String getExt2(){return "READY";}
    public String getExt3(){return "p";}
    public void signalEventReceived(String s,String id){if(!s.equals("READY")||!id.equals("p"))throw new AssertionError();signals++;}
    public static BO work;
    public BO getByProcess(String table,String id){return table.equals("R")?work:bos.get(id);}
    public int create(String table,BO row,ProcessInstance p,Object user){if(work!=null)throw new AssertionError();work=row;return 1;}
    public int update(String table,BO row){(table.equals("R")?work:bos.get("p")).data.putAll(row.data);return 1;}
    private String binding;
    private String table; public SDK query(String table){this.table=table;return this;}
    public SDK bindId(String id){binding=id;return this;}
    public List<BO> listPage(int offset,int limit){return List.of(table.equals("R")?work:bos.get(binding));}
}"""
            )
            (root / "Check.java").write_text(
                """package test.service;
import com.actionsoft.bpms.bo.engine.BO;
import com.actionsoft.bpms.bpmn.engine.model.run.delegate.ProcessInstance;
import com.actionsoft.sdk.local.SDK;
import com.actionsoft.exception.BPMNError;
public class Check {
    static BO form(){return new BO().set("PLAN_NO","BP-1").set("BUD_YEAR","2027");}
    static void check(boolean ok){if(!ok)throw new AssertionError();}
    static void reject(String reason,Runnable test){
        try{test.run();throw new AssertionError(reason);}catch(IllegalStateException ex){check(reason.equals(ex.getMessage()));}
    }
    static java.util.Map<String,Object> preview(){return BudgetRepair.run("tester","p","preview","","");}
    static void apply(String token){BudgetRepair.run("tester","p","apply",token,SDK.waitId);}
    public static void main(String[] args)throws Exception {
        try{BudgetRollup.parse("X:One:A,X:Two:B");throw new AssertionError();}catch(BPMNError expected){}
        var run=BudgetRollup.class.getDeclaredMethod("reconcile",String.class,boolean.class);run.setAccessible(true);
        SDK.rows.put("p",new ProcessInstance("p","parent","BP-1","a"));
        SDK.rows.get("p").started=true;
        SDK.bos.put("p",form().set("SCOPES","X:One:A,Y:Two:B"));
        run.invoke(null,"p",true);run.invoke(null,"p",true);
        check(SDK.creates==2 && SDK.starts==2 && SDK.signals==0);
        check(SDK.work.getString("STATE").equals("RUNNING") && SDK.work.getString("ATTEMPTS").equals("2"));
        var x=SDK.rows.get("PLAN7:p:X");var y=SDK.rows.get("PLAN7:p:Y");
        SDK.bos.put(x.id,form().set("PARENT_ID","p").set("SCOPE_KEY","X").set("DEPT_NAME","One").set("APPROVER","b").set("AMOUNT","10.01").set("ITEM_NAME","one").set("COST","10.01"));
        SDK.bos.put(y.id,form().set("PARENT_ID","p").set("SCOPE_KEY","Y").set("DEPT_NAME","Two").set("APPROVER","a").set("AMOUNT","20.02").set("ITEM_NAME","two").set("COST","20.02"));
        x.state="end";y.state="terminate";run.invoke(null,"p",false);run.invoke(null,"p",false);
        check(SDK.signals==0 && SDK.vars.get("BP_TOTAL").equals("10.01") && SDK.vars.get("BP_DONE").equals("1"));
        reject("CHILD_ABNORMAL",()->preview());
        y.state="active";check(preview().get("status").equals("NO_CHANGE"));
        y.state="end";String expired=(String)preview().get("previewId");
        SDK.waitId="w2";
        reject("STALE_PREVIEW",()->BudgetRepair.run("tester","p","apply",expired,"w1"));
        reject("INVALID_PREVIEW",()->apply(expired));
        String stale=(String)preview().get("previewId");
        SDK.vars.put("BP_TOTAL","0.00");reject("STALE_PREVIEW",()->apply(stale));
        check(SDK.signals==0 && SDK.work.getString("ATTEMPTS").equals("4"));
        String ticket=(String)preview().get("previewId");
        reject("INVALID_PREVIEW",()->BudgetRepair.run("other","p","apply",ticket,"w2"));
        apply(ticket);reject("INVALID_PREVIEW",()->apply(ticket));
        run.invoke(null,"p",false);
        check(SDK.work.getString("STATE").equals("DONE") && SDK.work.getString("ATTEMPTS").equals("6"));
        check(SDK.signals==1 && SDK.vars.get("BP_TOTAL").equals("30.03") && SDK.vars.get("BP_DONE").equals("2"));
    }
}"""
            )
            subprocess.run(
                [
                    "javac",
                    "--release",
                    "17",
                    "-encoding",
                    "UTF-8",
                    "-d",
                    ".",
                    *[p.name for p in root.glob("*.java")],
                ],
                cwd=root,
                check=True,
                timeout=45,
            )
            subprocess.run(["java", "-cp", ".", "test.service.Check"], cwd=root, check=True, timeout=20)
