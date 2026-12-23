package com.awspaas.user.apps.tools.mcpserver.service;

import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static com.awspaas.user.apps.tools.mcpserver.service.ProcessDiagnostic7.*;

class ProcessDiagnostic7Test {
    final Map<String,Object> wait=Map.of("type","catchEvent","waitType","signal");
    final Map<String,Object> human=Map.of("type","userTask","parentTaskId","second");
    @Test void waitsAreNotMissingTasks(){
        assertEquals("WAIT_SIGNAL",classify(false,"active",false,false,false,1,List.of(wait),false));
        assertEquals("MIXED_WAIT",classify(false,"active",false,false,false,2,List.of(wait,human),false));
        assertEquals("NO_ACTIVE_TASK",classify(false,"active",false,false,false,0,List.of(),false));
        assertEquals("CHECK_TASK_VISIBILITY",classify(false,"active",false,false,false,1,List.of(),false));
    }
    @Test void avoidDiagnosisOnPartialEvidence(){
        assertEquals("INCOMPLETE",classify(false,"active",false,false,true,0,List.of(),false));
        assertEquals("ENGINE_EXCEPTION",classify(false,"active",true,false,false,0,List.of(),false));
        assertEquals("CHANGED_DURING_READ",classify(false,"active",false,true,false,1,List.of(wait),false));
        assertEquals("ENDED",classify(true,"end",false,false,true,0,List.of(),false));
        assertEquals("TERMINATED",classify(true,"terminate",false,false,false,0,List.of(),false));
    }
    @Test void repeatedEdgesDoNotFillMissingIncoming(){
        List<Map<String,Object>> edges=List.of(Map.of("to","join","flowId","f","active",true,"taskId","first"),
            Map.of("to","join","flowId","f","active",true,"taskId","second"),
            Map.of("to","join","flowId","g","active",false,"taskId","old"));
        var e=joinEvidence("join",Set.of("f","g"),edges);
        assertEquals(Set.of("g"),e.get("notObserved"));assertEquals(true,e.get("repeatedActive"));
        assertEquals(List.of("second"),repeats(edges,List.of(human)).get(0).get("matchesActiveParent"));
        assertEquals("PARALLEL_IN_PROGRESS",classify(false,"active",false,false,false,1,List.of(human),true));
        assertEquals("CHECK_PARALLEL_JOIN",classify(false,"active",false,false,false,0,List.of(),true));
    }
    @Test void snapshotUsesFreshReads(){
        assertTrue(McpExecutionService.transientDiagnostic("diagnostic.process.snapshot",true));
        assertFalse(McpExecutionService.transientDiagnostic("diagnostic.process.snapshot",false));
        var entry=DiagnosticToolSeeds.seeds().stream().filter(t->t.actionCode().equals("diagnostic.process.snapshot")).findFirst().orElseThrow();
        assertTrue(entry.readOnly());assertFalse(entry.idempotent());
    }
}
