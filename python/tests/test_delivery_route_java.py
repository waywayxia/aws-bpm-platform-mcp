"""Compile the generated event against an in-memory pair of ordinary test users."""
from pathlib import Path
import shutil
import subprocess
from tempfile import TemporaryDirectory
from unittest import TestCase, skipUnless


@skipUnless(shutil.which("javac") and shutil.which("java"), "needs JDK 17+")
class PurchaseRoute(TestCase):
    def test_pick_and_assignment_guards(self):
        template = Path(__file__).resolve().parents[2] / "delivery/templates/RoutePurchase.java.in"
        with TemporaryDirectory() as folder:
            root = Path(folder)
            (root / "delivery.properties").write_text(
                "submitter.uid=A\nreviewer.uid=B\nclaim.id=R\nbo.name=MAIN\n"
            )
            (root / "RoutePurchase.java").write_text(
                template.read_text(encoding="utf8").replace("@APP@", "test"), encoding="utf8"
            )
            (root / "InterruptListener.java").write_text(
                """package com.actionsoft.bpms.bpmn.engine.listener;
import com.actionsoft.bpms.bpmn.engine.core.delegate.ProcessExecutionContext;
public abstract class InterruptListener { public abstract boolean execute(ProcessExecutionContext c); }"""
            )
            (root / "ValidateLines.java").write_text(
                """package test.event;
public class ValidateLines { public boolean execute(Object c){return true;} }"""
            )
            (root / "BPMNError.java").write_text(
                """package com.actionsoft.exception;
public class BPMNError extends RuntimeException {public BPMNError(String code,String msg){super(code);} }"""
            )
            (root / "ProcessExecutionContext.java").write_text(
                """package com.actionsoft.bpms.bpmn.engine.core.delegate;
public class ProcessExecutionContext {
    public String creator="A",actor="A",assigned;
    public ProcessExecutionContext getProcessInstance(){return this;}
    public ProcessExecutionContext getUserContext(){return this;}
    public String getCreateUser(){return creator;}
    public String getUID(){return actor;}
    public String getId(){return "i";}
    public void setVariable(String key,String value){if(!key.equals("DELIVERY_ASSIGNED"))throw new AssertionError();assigned=value;}
}"""
            )
            (root / "BO.java").write_text(
                """package com.actionsoft.bpms.bo.engine;
public class BO {
    public String uid;
    public String getId(){return "row";}
    public BO setId(String id){if(!id.equals(getId()))throw new AssertionError();return this;}
    public BO set(String key,String value){if(!key.equals("APPROVER"))throw new AssertionError();uid=value;return this;}
    public String getString(String k){return uid;}
}"""
            )
            (root / "SDK.java").write_text(
                """package com.actionsoft.sdk.local;
import com.actionsoft.bpms.bo.engine.BO;
public class SDK {
    public static String pick,receipt,role="R";
    public static BO row=new BO();
    public static SDK getORGAPI(){return new SDK();}
    public static SDK getProcessAPI(){return new SDK();}
    public static SDK getBOAPI(){return new SDK();}
    public SDK getUser(String uid){return this;}
    public boolean isClosed(){return false;}
    public String getRoleId(){return role;}
    public String getVariable(Object i,String k){return k.equals("DELIVERY_PICK")?pick:receipt;}
    public BO getByProcess(String table,String id){return row;}
    public int update(String table,BO data){row=data;return 1;}
}"""
            )
            (root / "Check.java").write_text(
                """import com.actionsoft.sdk.local.SDK;
import com.actionsoft.exception.BPMNError;
import com.actionsoft.bpms.bpmn.engine.core.delegate.ProcessExecutionContext;
public class Check {
    static ProcessExecutionContext ctx=new ProcessExecutionContext();
    static void reject(String reason){
        try {new test.event.RoutePurchase().execute(ctx);throw new AssertionError(reason);}
        catch(BPMNError e){if(!reason.equals(e.getMessage()))throw e;}
    }
    public static void main(String[] args){
        reject("MISSING_PICK");
        SDK.pick="A"; reject("INVALID_PICK");
        SDK.pick="C"; reject("INVALID_PICK");
        SDK.pick="B"; SDK.role="OTHER"; reject("INVALID_ROLE");
        SDK.role="R";SDK.row.uid="C";reject("INVALID_PICK");
        SDK.row.uid=null;new test.event.RoutePurchase().execute(ctx);
        if(!"B".equals(ctx.assigned)||!"B".equals(SDK.row.uid))throw new AssertionError();
        SDK.receipt="i";reject("WRONG_REVIEWER");
        ctx.actor="B";new test.event.RoutePurchase().execute(ctx);
        SDK.row.uid="A";reject("UNCONFIRMED_PICK");
        ctx.creator="C";reject("INVALID_PAIR");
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
            subprocess.run(["java", "-cp", ".", "Check"], cwd=root, check=True, timeout=20)
