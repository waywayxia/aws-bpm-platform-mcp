"""Exercise the generated supervisor policy with a local SDK stand-in."""
from pathlib import Path
import shutil
import subprocess
from tempfile import TemporaryDirectory
from unittest import TestCase, skipUnless


@skipUnless(shutil.which("javac") and shutil.which("java"), "requires JDK 17+")
class LeaderTests(TestCase):
    def test_selection(self):
        template = Path(__file__).resolve().parents[2] / "delivery/templates/AssignLeader.java.in"
        with TemporaryDirectory() as folder:
            root = Path(folder)
            (root / "AssignLeader.java").write_text(
                template.read_text(encoding="utf8").replace("@APP@", "test"), encoding="utf8"
            )
            (root / "InterruptListener.java").write_text(
                """package com.actionsoft.bpms.bpmn.engine.listener;
import com.actionsoft.bpms.bpmn.engine.core.delegate.ProcessExecutionContext;
public abstract class InterruptListener {public abstract boolean execute(ProcessExecutionContext c);}"""
            )
            (root / "BPMNError.java").write_text(
                """package com.actionsoft.exception;
public class BPMNError extends RuntimeException {public BPMNError(String code,String msg){super(code);}}"""
            )
            (root / "ProcessExecutionContext.java").write_text(
                """package com.actionsoft.bpms.bpmn.engine.core.delegate;
public class ProcessExecutionContext {
    public String actor="staff";
    public ProcessExecutionContext getProcessInstance(){return this;}
    public ProcessExecutionContext getUserContext(){return this;}
    public String getProcessDefId(){return "process";}
    public String getCreateUser(){return "staff";}
    public String getUID(){return actor;}
    public String getId(){return "i";}
    public String getCreateUserDeptId(){return "leaf";}
    public void setVariable(String k,String v){if(!k.equals("DELIVERY_ASSIGNED")||!v.equals("middle"))throw new AssertionError();}
}"""
            )
            (root / "BO.java").write_text(
                """package com.actionsoft.bpms.bo.engine;
public class BO {
    public String uid;
    public String getId(){return "row";}
    public BO setId(String id){return this;}
    public BO set(String key,String value){if(!key.equals("APPROVER"))throw new AssertionError();uid=value;return this;}
    public String getString(String k){return uid;}
}"""
            )
            (root / "delivery.properties").write_text(
                "process.id=process\nleader.policy=parent\nbo.name=MAIN\n"
            )
            (root / "SDK.java").write_text(
                """package com.actionsoft.sdk.local;
import com.actionsoft.bpms.bo.engine.BO;
import java.util.*;
public class SDK {
    public record Dept(String getParentDepartmentId,String getCompanyId){
        public boolean isValid(){return true;}
        public boolean isClosed(){return false;}
    }
    public record User(String getUID,String getDepartmentId,boolean isClosed,boolean isManager){}
    public static Map<String,Dept> depts=new HashMap<>();
    public static Map<String,List<User>> leaders=new HashMap<>();
    public static String receipt;
    public static BO row=new BO();
    public static SDK getORGAPI(){return new SDK();}
    public static SDK getProcessAPI(){return new SDK();}
    public static SDK getBOAPI(){return new SDK();}
    public Dept getDepartmentById(String id){return depts.get(id);}
    public List<User> getManagersByDepartment(String id){return leaders.getOrDefault(id,List.of());}
    public User getUser(String uid){return new User(uid,"leaf",false,false);}
    public String getVariable(Object i,String k){return receipt;}
    public BO getByProcess(String table,String id){return row;}
    public int update(String table,BO data){row=data;return 1;}
}"""
            )
            (root / "Check.java").write_text(
                """package test.event;
import java.util.*;
import com.actionsoft.sdk.local.SDK;
import com.actionsoft.exception.BPMNError;
import com.actionsoft.bpms.bpmn.engine.core.delegate.ProcessExecutionContext;
public class Check {
    static void expect(String creator,String mode,String expected){
        String result;
        try {result=AssignLeader.choose(creator,"leaf",mode);}
        catch(BPMNError e){result=e.getMessage();}
        if(!expected.equals(result))throw new AssertionError(mode+"/"+result);
    }
    public static void main(String[] args){
        SDK.depts.put("leaf",new SDK.Dept("middle","C"));
        SDK.depts.put("middle",new SDK.Dept("root","C"));
        SDK.depts.put("root",new SDK.Dept("0","C"));
        for(String d:SDK.depts.keySet())SDK.leaders.put(d,List.of(new SDK.User(d,d,false,true)));
        expect("staff","local","leaf");expect("staff","parent","middle");
        expect("LEAF","local","NO_LEADER");expect("leaf","nearest","middle");
        var ctx=new ProcessExecutionContext();var event=new AssignLeader();
        SDK.row.uid="staff";event.execute(ctx);SDK.receipt="i";
        try {event.execute(ctx);throw new AssertionError();} catch(BPMNError e){if(!e.getMessage().equals("LEADER_CHANGED"))throw e;}
        ctx.actor="middle";event.execute(ctx);
        SDK.leaders.remove("middle");expect("staff","parent","NO_LEADER");
        expect("leaf","nearest","root");
        SDK.leaders.put("leaf",List.of(new SDK.User("x","leaf",true,true)));expect("staff","local","NO_LEADER");
        SDK.leaders.put("leaf",List.of(new SDK.User("x","leaf",false,true),new SDK.User("y","leaf",false,true)));
        expect("staff","nearest","MULTIPLE_LEADERS");SDK.leaders.remove("leaf");
        SDK.depts.put("middle",new SDK.Dept("leaf","C"));expect("staff","nearest","BAD_DEPARTMENT");
        SDK.depts.put("middle",new SDK.Dept("root","D"));expect("staff","parent","BAD_DEPARTMENT");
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
                timeout=40,
            )
            subprocess.run(["java", "-cp", ".", "test.event.Check"], cwd=root, check=True, timeout=20)
