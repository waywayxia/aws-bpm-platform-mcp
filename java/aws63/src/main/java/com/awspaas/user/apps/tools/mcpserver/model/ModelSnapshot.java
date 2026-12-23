package com.awspaas.user.apps.tools.mcpserver.model;

import com.awspaas.user.apps.tools.mcpserver.util.Compat;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 某一时刻的完整模型快照。
 *
 * <p>快照是后续差异比较与基线校验的唯一依据。{@code content} 的形态取决于
 * {@code format}：
 *
 * <ul>
 *   <li>{@code define-json}：设计器画布 JSON（流程的写入表示），含 page/elements/
 *       processProperties；</li>
 *   <li>{@code platform-bo-model-json}：由 {@code BOModel} 逐属性派生的 JSON；</li>
 *   <li>{@code platform-form-model-json}：由 {@code FormModel} 逐属性派生的 JSON。</li>
 * </ul>
 *
 * <p>{@code bpmn-2.0}（原生 BPMN XML）已弃用：{@code CONSOLE_M_PROCESS_DESIGNER_SAVE}
 * 只接受 {@code define}，用 BPMN 做基线会让 checksum 永远对不上。
 *
 * <p>平台没有为 BO/Form 提供原生 XML 出口，因此这两个类型只能使用派生 JSON。
 * 派生 JSON 不包含平台未暴露的内部字段，跨版本对比时需注意这一点。
 *
 * <p>6.3GA 适配：JDK 8 不支持 {@code record}，改为不可变普通类。</p>
 */
public final class ModelSnapshot {

    private final String modelType;
    private final String modelId;
    private final String modelName;
    private final String format;
    private final String version;
    private final String checksum;
    private final Object content;
    private final List<Map<String, Object>> relatedModels;
    private final String readAt;

    public ModelSnapshot(
            String modelType,
            String modelId,
            String modelName,
            String format,
            String version,
            String checksum,
            Object content,
            List<Map<String, Object>> relatedModels,
            String readAt) {
        this.modelType = modelType;
        this.modelId = modelId;
        this.modelName = modelName;
        this.format = format;
        this.version = version;
        this.checksum = checksum;
        this.content = content;
        this.relatedModels = relatedModels == null
                ? Compat.<Map<String, Object>>listOf()
                : Compat.copyOfList(relatedModels);
        this.readAt = readAt;
    }

    public String modelType() {
        return modelType;
    }

    public String modelId() {
        return modelId;
    }

    public String modelName() {
        return modelName;
    }

    public String format() {
        return format;
    }

    public String version() {
        return version;
    }

    public String checksum() {
        return checksum;
    }

    public Object content() {
        return content;
    }

    public List<Map<String, Object>> relatedModels() {
        return relatedModels;
    }

    public String readAt() {
        return readAt;
    }

    public Map<String, Object> toWireValue() {
        Map<String, Object> result = new LinkedHashMap<String, Object>();
        result.put("modelType", modelType);
        result.put("modelId", modelId);
        result.put("modelName", modelName);
        result.put("format", format);
        result.put("version", version);
        result.put("checksum", checksum);
        result.put("content", content);
        List<Map<String, Object>> related = new ArrayList<Map<String, Object>>();
        for (Map<String, Object> item : relatedModels) {
            related.add(new LinkedHashMap<String, Object>(item));
        }
        result.put("relatedModels", related);
        result.put("readAt", readAt);
        return result;
    }

    /** 不带完整内容的摘要，用于列表和关联模型展示。 */
    public Map<String, Object> toSummaryValue() {
        Map<String, Object> result = new LinkedHashMap<String, Object>();
        result.put("modelType", modelType);
        result.put("modelId", modelId);
        result.put("modelName", modelName);
        result.put("format", format);
        result.put("version", version);
        result.put("checksum", checksum);
        result.put("readAt", readAt);
        return result;
    }
}
