package com.awspaas.user.apps.tools.mcpserver.handler;

import com.actionsoft.bpms.bpmn.engine.model.run.TaskCommentModel;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class CommentReadbackTest {
    @Test void empty() {
        Map<String,Object> out = new HashMap<>();
        GetProcessStatusHandler.appendComments(out,null);
        assertEquals(0,out.get("commentCount")); assertEquals(false,out.get("commentsTruncated"));
    }
    @Test void repeatedNodeAndTruncation() {
        List<TaskCommentModel> items=new ArrayList<>();
        for (int i=0;i<101;i++) {
            TaskCommentModel item=new TaskCommentModel();item.setTaskInstId("t"+i);item.setActivityName("复核");
            item.setCreateDate(new java.sql.Timestamp(0));items.add(item);
        }
        Map<String,Object> out=new HashMap<>();GetProcessStatusHandler.appendComments(out,items);
        List<?> rows=(List<?>)out.get("comments");assertEquals(100,rows.size());
        assertEquals(101,out.get("commentCount"));assertEquals(true,out.get("commentsTruncated"));
        assertEquals("t99",((Map<?,?>)rows.get(99)).get("taskInstanceId"));
        assertEquals("1970-01-01T00:00:00Z",((Map<?,?>)rows.get(0)).get("createDate"));
    }
}
