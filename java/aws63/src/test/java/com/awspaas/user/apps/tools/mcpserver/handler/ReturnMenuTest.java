package com.awspaas.user.apps.tools.mcpserver.handler;

import com.actionsoft.bpms.bpmn.engine.model.def.ext.CommentModel;
import com.awspaas.user.apps.tools.mcpserver.service.McpServiceException;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ReturnMenuTest {
    private static CommentModel menu(String name,String type,boolean standard) {
        CommentModel item=new CommentModel();item.setActionName(name);item.setActionType(type);item.setDefault(standard);return item;
    }
    private static final List<CommentModel> ITEMS=Arrays.asList(menu("提交","",true),menu("驳回修改","JUMP_TO_SPECIFY_USERTASK",false));
    @Test void explicitOnly() {
        assertEquals("驳回修改",CompleteTaskHandler.choose(ITEMS,"驳回修改",null,"请改正"));
        assertThrows(McpServiceException.class,()->CompleteTaskHandler.choose(ITEMS,"驳回修改",null,"  "));
        assertThrows(McpServiceException.class,()->CompleteTaskHandler.choose(ITEMS,"","驳回修改","请改正"));
        assertThrows(McpServiceException.class,()->CompleteTaskHandler.choose(ITEMS,"驳回",null,"写错名称"));
    }
    @Test void ordinaryDefaults() {
        assertEquals("提交",CompleteTaskHandler.choose(ITEMS,"",null,""));
        assertEquals("提交",CompleteTaskHandler.choose(ITEMS,"同意",null,""));
        assertEquals("已阅",CompleteTaskHandler.choose(Collections.emptyList(),"已阅",null,""));
    }
}
