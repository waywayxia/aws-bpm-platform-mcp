"""Exercise the generated Java validator offline with in-memory SDK stand-ins."""
from pathlib import Path
import shutil
import subprocess
from tempfile import TemporaryDirectory
from unittest import TestCase, skipUnless


@skipUnless(shutil.which("javac") and shutil.which("java"), "needs JDK 17+")
class LineEvent(TestCase):
    def test_node_validation(self):
        template = Path(__file__).resolve().parents[2] / "delivery/templates/ValidateLines.java.in"
        with TemporaryDirectory() as folder:
            root = Path(folder)
            (root / "delivery.properties").write_text("process.id=test\nbo.name=MAIN\nline.name=DETAIL\n")
            (root / "ValidateLines.java").write_text(
                template.read_text(encoding="utf8").replace("@APP@", "test"), encoding="utf8"
            )
            (root / "InterruptListener.java").write_text(
                """package com.actionsoft.bpms.bpmn.engine.listener;
import com.actionsoft.bpms.bpmn.engine.core.delegate.ProcessExecutionContext;
public abstract class InterruptListener { public abstract boolean execute(ProcessExecutionContext c); }"""
            )
            (root / "ProcessExecutionContext.java").write_text(
                """package com.actionsoft.bpms.bpmn.engine.core.delegate;
public class ProcessExecutionContext {
    public String snapshot;
    public ProcessExecutionContext getProcessInstance(){return this;}
    public String getProcessDefId(){return "test";}
    public String getId(){return "current";}
    public void setVariable(String key,String value){if(!key.equals("DELIVERY_LINES"))throw new AssertionError();snapshot=value;}
}"""
            )
            (root / "BPMNError.java").write_text(
                """package com.actionsoft.exception;
public class BPMNError extends RuntimeException { public BPMNError(String code,String msg){super(code);} }"""
            )
            (root / "SDK.java").write_text(
                """package com.actionsoft.sdk.local;
import java.util.*;
public class SDK {
    public static List<Map<String,String>> rows = new ArrayList<>();
    public static String total;
    public static SDK getBOAPI(){return new SDK();}
    public Row getByProcess(String name,String iid){
        if(!name.equals("MAIN")||!iid.equals("current"))throw new AssertionError();
        return new Row(Map.of("AMOUNT",total));
    }
    public SDK query(String name){if(!name.equals("DETAIL"))throw new AssertionError(); return this;}
    public SDK bindId(String iid){if(!iid.equals("current"))throw new AssertionError();return this;}
    public List<Row> listPage(int offset,int size){return rows.stream().skip(offset).limit(size).map(Row::new).toList();}
    public record Row(Map<String,String> data){public String getString(String key){return data.get(key);}}
}"""
            )
            (root / "Check.java").write_text(
                """import java.util.*;
import com.actionsoft.sdk.local.SDK;
import com.actionsoft.exception.BPMNError;
import com.actionsoft.bpms.bpmn.engine.core.delegate.ProcessExecutionContext;
public class Check {
    static void check(int n,String item,String cost,String total,String expected){
        SDK.rows=Collections.nCopies(n,Map.of("ITEM_NAME",item,"COST",cost)); SDK.total=total;
        var ctx=new ProcessExecutionContext();
        try {
            if(!new test.event.ValidateLines().execute(ctx)||!expected.equals(ctx.snapshot))throw new AssertionError(expected);
        } catch(BPMNError e){ if(!expected.equals(e.getMessage())||ctx.snapshot!=null)throw e; }
    }
    public static void main(String[] args){
        check(0,"A","1","1","INVALID_ROWS");
        check(101,"A","1","101","INVALID_ROWS");
        check(100,"A","0.10","10","100|10.00");
        check(2,"A","0.10","0.21","TOTAL_MISMATCH");
        check(1," ","1","1","INVALID_ITEM");
        for(String value:List.of("-1","0","1.001","x"))check(1,"A",value,"1","INVALID_AMOUNT");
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
