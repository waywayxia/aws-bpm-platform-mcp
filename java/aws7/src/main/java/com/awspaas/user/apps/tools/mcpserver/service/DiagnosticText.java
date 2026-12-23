package com.awspaas.user.apps.tools.mcpserver.service;

import java.util.regex.*;
import org.apache.commons.text.StringEscapeUtils;

/** Common credential patterns, not a promise to remove all business PII or unlabelled secrets. */
public final class DiagnosticText {
    private static final String KEYS="(?:sid|targetSid|password|passwd|pwd|awsPwd|secret|client[_-]?secret|access[_-]?token|refresh[_-]?token|token|ticket|code|mcpSignature|authorization|cookie|set-cookie)";
    private static final Pattern QUOTED=Pattern.compile("(?i)([\\\"']?"+KEYS+"[\\\"']?\\s*[:=]\\s*)([\\\"'])([^\\\"']*)(\\2)");
    private static final Pattern BARE=Pattern.compile("(?i)(\\b"+KEYS+"\\s*[:=]\\s*)([^\\s&;,<>\\\"']+)");
    private static final Pattern ENCODED=Pattern.compile("(?i)(\\b"+KEYS+"(?:%25)*%3d)([^&\\s<>\\\"']+)");
    private static final Pattern AUTH=Pattern.compile("(?i)\\b(Bearer|Basic)\\s+[A-Za-z0-9+/=_\\-.]+");
    private static final Pattern PEM=Pattern.compile("(?s)-----BEGIN [A-Z ]*PRIVATE KEY-----.*?-----END [A-Z ]*PRIVATE KEY-----");
    private DiagnosticText() {}
    public static String redact(String value,String knownSid) {
        String s=StringEscapeUtils.unescapeHtml4(value==null?"":value);
        if(knownSid!=null && !knownSid.isBlank())s=s.replace(knownSid,"[REDACTED]");
        s=PEM.matcher(s).replaceAll("[PRIVATE KEY REDACTED]");
        s=AUTH.matcher(s).replaceAll("$1 [REDACTED]");
        s=QUOTED.matcher(s).replaceAll("$1$2[REDACTED]$4");
        s=BARE.matcher(s).replaceAll("$1[REDACTED]");
        s=ENCODED.matcher(s).replaceAll("$1[REDACTED]");
        return s;
    }
    public static String bounded(String value,String sid,int max){String s=redact(value,sid);return s.length()>max?s.substring(0,max)+" [TRUNCATED]":s;}
}
