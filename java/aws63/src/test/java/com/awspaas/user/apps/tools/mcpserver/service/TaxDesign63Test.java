package com.awspaas.user.apps.tools.mcpserver.service;

import java.util.Arrays;
import java.util.Collections;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class TaxDesign63Test {
    @Test void onlySingleChoiceDictionary() {
        assertTrue(FormUpdateService.supportedControl("AWSUI.ComboBox","TEXT","{dataType:'dictKey',dictKey:'tier.tax'}"));
        for(String s:new String[]{"{dataType:'dictKey',dictKey:'tier.tax',multiple:true}","{}","{dataType:'localJDBC'}","bad"})
            assertFalse(FormUpdateService.supportedControl("AWSUI.ComboBox","TEXT",s));
    }
    @Test void sumsRequireVisibleNumericColumns() {
        assertEquals(Arrays.asList("AMOUNT","TAX"),DwModelService.totals(Arrays.asList("amount","TAX"),Arrays.asList("AMOUNT","TAX")));
        for(Object x:new Object[]{null,Collections.emptyList(),Arrays.asList("TITLE"),Arrays.asList("TAX","tax"),"TAX"})
            assertThrows(McpServiceException.class,()->DwModelService.totals(x,Arrays.asList("AMOUNT","TAX")));
    }
}
