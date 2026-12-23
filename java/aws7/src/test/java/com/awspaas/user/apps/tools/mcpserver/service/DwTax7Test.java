package com.awspaas.user.apps.tools.mcpserver.service;
import com.alibaba.fastjson.*;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class DwTax7Test {
    @Test void distinguishLegacyAndTerminated(){
        var s=JSON.parseObject("{boName:'BO_EU_TAX',viewType:'PROCESS',processGroupId:'g',finishedOnly:true}");
        String old=Dw7DesignService.scope(s);
        assertTrue(old.contains("ISEND = 1"));assertFalse(old.contains("CONTROLSTATE"));
        s.put("normalEndOnly",true);s.put("requiredValueField","TAX_RATE");
        String scope=Dw7DesignService.scope(s);
        assertTrue(scope.contains("CONTROLSTATE = 'end'"));assertTrue(scope.contains("BO_EU_TAX.TAX_RATE <> ''"));
    }
    @Test void sumsRequireUniqueVisibleNumericColumns(){
        var nums=List.of("AMOUNT","NET");
        assertEquals(nums,DwModelService.totals(JSON.parseArray("['amount','NET']"),nums));
        for(String v:List.of("[]","['AMOUNT','amount']","['TITLE']"))assertThrows(McpServiceException.class,()->DwModelService.totals(JSON.parseArray(v),nums));
    }
}
