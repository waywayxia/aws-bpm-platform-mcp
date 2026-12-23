package com.awspaas.user.apps.tools.mcpserver.service;

import com.actionsoft.bpms.commons.database.LocalTxManager;
import com.actionsoft.bpms.server.UserContext;
import com.awspaas.user.apps.tools.mcpserver.McpApplication;
import com.awspaas.user.apps.tools.mcpserver.config.McpBoFields;
import com.awspaas.user.apps.tools.mcpserver.model.*;
import com.awspaas.user.apps.tools.mcpserver.repository.McpCapabilityRepository;
import com.awspaas.user.apps.tools.mcpserver.service.McpConfigSeeder.ToolSeed;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Logger;

/** Admin-only reconciliation. The code catalog never owns enablement or local policy. */
final class ToolSync {
    private static final Logger LOG = Logger.getLogger(ToolSync.class.getName());
    private static final AtomicBoolean CHECKED = new AtomicBoolean();
    private final McpCapabilityRepository repository;
    private final McpReleaseValidator validator;

    ToolSync(McpCapabilityRepository repository, McpReleaseValidator validator) {
        this.repository = repository;
        this.validator = validator;
    }

    static void checkOnce(McpCapabilitySnapshot snapshot, McpCapabilityRepository repository) {
        if (!CHECKED.compareAndSet(false,true)) return;
        try {
            Plan p = plan(snapshot, disabled(repository,snapshot), McpConfigSeeder.seeds());
            LOG.info("MCP_TOOL_DIFF added="+p.added.size()+" changed="+p.changed.size()+
                    " onlyPublished="+p.onlyPublished.size()+" disabled="+p.disabled.size());
        } catch (RuntimeException | LinkageError e) {
            LOG.warning("MCP_TOOL_DIFF unavailable="+e.getClass().getSimpleName());
        }
    }

    private static Map<String,String> disabled(McpCapabilityRepository repo, McpCapabilitySnapshot s) {
        Map<String,String> disabled = new TreeMap<>();
        Set<String> seen = new HashSet<>();
        for (var row : repo.listTools(s.bindId())) {
            String code = Objects.toString(row.get(McpBoFields.ACTION_CODE), "").trim();
            if (code.isEmpty() || !seen.add(code)) throw new McpServiceException("SYNC_CONFLICT","工具编码为空或重复");
            if (!McpCapabilityRepository.enabled(row))
                disabled.put(code, Objects.toString(row.get(McpBoFields.TOOL_NAME), "").trim());
        }
        seen.removeAll(disabled.keySet());
        if (!seen.equals(s.byActionCode().keySet())) throw new McpServiceException("SYNC_STALE","工具清单已改变");
        return disabled;
    }

    static McpCapabilityDefinition desired(ToolSeed seed, McpCapabilityDefinition old) {
        var schema = new JsonSchemaService();
        return new McpCapabilityDefinition(old==null?"":old.boId(),old==null?"":old.bindId(),seed.actionCode(),
                seed.toolName(),seed.description().trim(),old==null?"1":old.version(),true,
                schema.parseObjectSchema(seed.inputSchema(),"INPUT_SCHEMA",true),
                schema.parseObjectSchema(seed.outputSchema(),"OUTPUT_SCHEMA",true),seed.readOnly(),seed.destructive(),
                seed.idempotent(),seed.openWorld(),old==null?"":old.permissionCode(),old==null?100:old.maxPageSize(),
                old==null?(seed.actionCode().startsWith("app.")?300:20):old.timeoutSeconds(),seed.sortNo());
    }

    record Plan(String id, List<String> added, Map<String,List<String>> changed,
                Set<String> onlyPublished, Map<String,String> disabled, Map<String,ToolSeed> catalog) {
        List<ToolSeed> select(String previewId,String codes,String confirm) {
            if (!"SYNC_SELECTED_TOOLS".equals(confirm)) throw new McpServiceException("CONFIRMATION_REQUIRED","请确认选中的工具");
            if (!id.equals(previewId)) throw new McpServiceException("SYNC_STALE","清单已改变，请重新预览");
            Set<String> selected = new LinkedHashSet<>();
            for (String code : Objects.toString(codes,"").split(",",-1)) {
                if (!selected.add(code) || !(added.contains(code) || changed.containsKey(code)))
                    throw new McpServiceException("INVALID_SELECTION","仅接受预览中新增或修改的非重复编码");
            }
            return selected.stream().map(catalog::get).toList();
        }
    }

    static Plan plan(McpCapabilitySnapshot snapshot,Map<String,String> disabled,List<ToolSeed> seeds) {
        var current = snapshot.byActionCode();
        var catalog = new TreeMap<String,ToolSeed>();
        var targets = new ArrayList<McpCapabilityDefinition>();
        var changed = new TreeMap<String,List<String>>();
        var added = new ArrayList<String>();
        for (var seed : seeds) {
            String code=seed.actionCode();
            if (catalog.put(code,seed)!=null) throw new McpServiceException("SYNC_CONFLICT","代码中存在重复工具编码");
            if (disabled.containsKey(code)) continue;
            var old = current.get(code);
            var target = desired(seed,old);
            targets.add(target);
            if (old==null) { added.add(code); continue; }
            List<String> fields = new ArrayList<>();
            var previous=old.toWireValue();
            target.toWireValue().forEach((k,v)->{ if (!Objects.equals(previous.get(k),v)) fields.add(k); });
            if (old.sortNo()!=target.sortNo()) fields.add("sortNo");
            if (!fields.isEmpty()) changed.put(code,fields);
        }
        var extra = new TreeSet<>(current.keySet());
        extra.removeAll(catalog.keySet());
        String key = com.alibaba.fastjson.JSON.toJSONString(List.of(snapshot.releaseBoId(),snapshot.bindId(),
                snapshot.version(),snapshot.checksum(),McpChecksumService.compute(snapshot.version(),snapshot.capabilities()),
                new TreeMap<>(disabled)));
        return new Plan(McpChecksumService.compute(key,targets),added,changed,extra,disabled,catalog);
    }

    private Plan read(McpCapabilitySnapshot s) {
        return plan(s,disabled(repository,s),McpConfigSeeder.seeds());
    }
    Map<String,Object> preview() {
        var s=repository.loadFreshPublishedSnapshot();
        Plan p=read(s);
        return Map.of("releaseVersion",s.version(),"previewId",p.id,"added",p.added,"changed",p.changed,
                "onlyPublished",p.onlyPublished,"disabled",p.disabled.keySet(),"activeCount",s.capabilities().size());
    }

    static McpCapabilitySnapshot project(McpCapabilitySnapshot s,Plan p,List<ToolSeed> selected) {
        var rows=new TreeMap<>(s.byActionCode());
        for (var seed:selected) {
            McpConfigSeeder.validateDescription(seed.description());
            if (p.disabled.containsValue(seed.toolName())) throw new McpServiceException("SYNC_CONFLICT","工具名与停用项冲突");
            rows.put(seed.actionCode(),desired(seed,rows.get(seed.actionCode())));
        }
        if (rows.size()+p.disabled.size()>500) throw new McpServiceException("TOO_MANY_CAPABILITIES","工具总数超过500");
        return new McpCapabilitySnapshot(s.releaseBoId(),s.bindId(),s.version(),"",List.copyOf(rows.values()));
    }

    Map<String,Object> apply(UserContext user,String id,String codes,String confirmation) {
        synchronized (McpConfigSeeder.class) {
            var tx=LocalTxManager.getInstance();
            if (tx.inTransaction()) throw new McpServiceException("TX_ALREADY_BOUND","同步需要独立事务");
            try {
                tx.begin();
                if (!tx.inTransaction()) throw new McpServiceException("TX_NOT_BOUND","未开启事务");
                var before=repository.loadFreshPublishedSnapshot();
                Plan p=read(before);
                var selected=p.select(id,codes,confirmation);
                var expected=project(before,p,selected);
                validator.validate(expected);
                String checksum=McpChecksumService.compute(expected.version(),expected.capabilities());
                var result=McpConfigSeeder.seedTools(user,selected,before);
                var after=repository.loadFreshPublishedSnapshot();
                if (!before.releaseBoId().equals(after.releaseBoId()) || !checksum.equals(after.checksum())
                        || !p.disabled.equals(disabled(repository,after)))
                    throw new McpServiceException("SYNC_VERIFY_FAILED","写入结果与预览不一致");
                tx.commit();
                if (tx.inTransaction()) throw new McpServiceException("SYNC_UNCONFIRMED","提交后仍有事务绑定");
                return result;
            } finally {
                try { if (tx.inTransaction()) tx.rollback(); }
                finally { repository.invalidate(); McpApplication.invalidateCapabilities(); }
            }
        }
    }
}
