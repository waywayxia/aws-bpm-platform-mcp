package com.awspaas.user.apps.tools.mcpserver.service;

import com.awspaas.user.apps.tools.mcpserver.util.Compat;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 把「任务清单」展开成设计器 {@code define}。
 *
 * <p>解决的痛点：{@code model.apply} 的最小入参只能建出空壳流程——骨架的
 * {@code formSets} 为空、审批人是「任意指定」、节点数固定为 3。
 * 而直接传完整 {@code define} 又要求调用方自己构造上百个属性、手算坐标与连线。
 *
 * <p>本类提供中间层：调用方只写业务意图，其余全部由这里补齐：
 *
 * <pre>{@code
 * {
 *   "appId": "com.example.app",
 *   "title": "请假审批",
 *   "formId": "caf6a651-...",        // 可选，绑定到所有节点
 *   "tasks": [
 *     {"title": "起草",     "formId": "...", "route": {"type": "creator"}},
 *     {"title": "部门审批", "route": {"type": "deptLeader"}},
 *     {"title": "业务审批", "route": {"type": "fixedUsers", "users": ["admin"]}},
 *     {"title": "归档",     "route": {"type": "creator"}, "buttons": ["同意"]}
 *   ]
 * }
 * }</pre>
 *
 * <p>展开结果是一条**横向直线**流程：开始 → 各任务 → 结束，每个任务独占一条泳道，
 * 全部节点共轴（同一 y），因此所有连线都是水平直线段，不会产生交叉或斜线。
 * 这与设计器手工搭建的形态一致。
 */
public final class ProcessDefineBuilder {

    private static final ProcessFormService FORM_SETS = new ProcessFormService();


    /** 泳道横向间距与尺寸，取自平台骨架的实测值，保证与手工搭建一致。 */
    private static final int LANE_HEIGHT = 482;
    private static final int LANE_Y = 134;
    private static final int POOL_Y = 94;
    private static final int POOL_X = 217;
    private static final int NODE_H = 70;
    private static final int TASK_W = 100;
    private static final int EVENT_W = 40;
    private static final int LANE_PAD = 113;
    private static final int TASK_GAP = 203;
    private static final int EDGE_PAD = 60;
    /** 首尾阶段的额外留白，用于拉开开始/结束事件与相邻节点的距离。 */
    private static final int EDGE_PAD_EXTRA = 80;
    /** 竖向布局时首尾阶段的额外留白（上下方向）。 */
    private static final int EDGE_PAD_EXTRA_V = 60;
    /** 竖向布局：阶段之间的纵向间距。 */
    private static final int STAGE_GAP_V = 60;
    /** 竖向布局：分支左右展开时的水平间距。 */
    private static final int BRANCH_GAP_V = 60;

    /** 任务节点与事件节点共轴：都以泳道垂直中线为基准各自居中。 */
    private static final int AXIS_Y = LANE_Y + LANE_HEIGHT / 2;
    private static final int NODE_Y = AXIS_Y - NODE_H / 2;
    private static final int EVENT_Y = AXIS_Y - EVENT_W / 2;

    /** 网关尺寸与分支布局参数。 */
    private static final int GW_W = 50;
    private static final int BRANCH_PAD = 120;
    private static final int GAP = 60;
    private static final int ROW_GAP = 145;
    private static final int PATH_STEP = 200;

    private static final String OBJ_PREFIX = "obj_";

    /** 展开结果。 */
    public static final class Built {

        private final JSONObject define;
        private final String processGroupId;
        private final List<String> warnings;

        public Built(JSONObject define, String processGroupId, List<String> warnings) {
            this.define = define;
            this.processGroupId = processGroupId;
            this.warnings = warnings;
        }

        public JSONObject define() {
            return define;
        }

        public String processGroupId() {
            return processGroupId;
        }

        public List<String> warnings() {
            return warnings;
        }
    }

    private ProcessDefineBuilder() {
    }

    /**
     * 展开。
     *
     * @param minimal 调用方入参（含 {@code appId/title/tasks}）
     * @param base    基线 define；UPDATE 时用于继承 uuid/groupId/versionId 等
     * @param modelId 目标 processDefId
     */
    public static Built build(JSONObject minimal, JSONObject base, String modelId) {
        return build(minimal, base, modelId, null);
    }

    /**
     * @param skeleton 平台骨架 define。传入后，{@code processProperties} 与各类元素的
     *                 默认字段都以它为底——平台校验器要求这些结构完整，
     *                 逐个硬编码键名既易漏又难维护。为 {@code null} 时用内置默认值。
     */
    public static Built build(
            JSONObject minimal, JSONObject base, String modelId, JSONObject skeleton) {
        List<String> warnings = new ArrayList<>();
        JSONArray tasks = minimal.getJSONArray("tasks");
        ReturnAction63.validate(minimal);
        SignalWait63.validate(minimal);
        ParallelBranch63.validate(minimal);
        MultiApproval63.validateScope(minimal);
        if (tasks == null || tasks.isEmpty()) {
            throw new McpServiceException("INVALID_ARGUMENT", "tasks 不能为空");
        }
        String appId = text(minimal.get("appId"));
        String title = text(minimal.get("title"));
        if (title.isEmpty()) {
            throw new McpServiceException("INVALID_ARGUMENT", "流程入参缺少 title");
        }
        String defaultFormId = text(minimal.get("formId"));
        // 布局方向：默认横向（阶段沿 x 排列）；"vertical" 为竖排（阶段沿 y 排列）。
        // 竖排时不生成泳池与泳道。
        boolean vertical = "vertical".equalsIgnoreCase(text(minimal.get("layout")));

        // ---- 阶段划分：普通任务 / 分支 ----
        //
        // 把 tasks[] 展平成「阶段」序列。一个带 branch 的任务会拆成两段：
        //   ① 任务本身  ② 分支段（分流网关 + 各路径 + 汇聚网关）
        // 这样主链仍是「阶段 → 阶段」的直线，分支只在局部展开。
        List<Stage> stages = new ArrayList<>();
        int maxPaths = 1;
        int noSeq = 0;
        for (int i = 0; i < tasks.size(); i++) {
            JSONObject task = tasks.getJSONObject(i);
            String taskTitle = text(task.get("title"));
            if (taskTitle.isEmpty()) {
                throw new McpServiceException(
                        "INVALID_ARGUMENT", "tasks[" + i + "] 缺少 title");
            }
            JSONObject branch = task.getJSONObject("branch");
            if (branch == null) {
                stages.add(Stage.task(task, i, noSeq++));
                continue;
            }
            List<JSONObject> pathList = new ArrayList<>();
            for (Object path:branch.getJSONArray("paths")) pathList.add((JSONObject)path);
            int widest=longest(branch);
            maxPaths=Math.max(maxPaths,bands(branch));
            stages.add(Stage.task(task, i, noSeq++));
            stages.add(Stage.branch(task, i, branch, pathList, widest, noSeq++));
        }

        // ---- 尺寸与定位 ----
        //
        // 横向（默认）：阶段沿 x 排列，主轴 y 固定，分支上下展开。
        // 竖向（layout=vertical）：阶段沿 y 排列，主轴 x 固定，分支左右展开。
        // 两种方向共用同一套「主轴坐标 + 横向偏移」计算，只在最后
        // 组装 props 时按方向交换 x/y。
        int laneH = maxPaths <= 1 ? LANE_HEIGHT
                : Math.max(LANE_HEIGHT, (maxPaths - 1) * ROW_GAP + 300);
        int axisY = LANE_Y + laneH / 2;
        int nodeY = axisY - NODE_H / 2;
        int evY = axisY - EVENT_W / 2;
        int poolH = laneH + 40;

        // 竖向布局参数
        //
        // 竖向时阶段沿 y 排列，所以纵向"厚度"用 NODE_H + 间距，
        // 而不是横向那套 TASK_W + LANE_PAD（那会让节点间拉出 300+ 的空当）。
        int stageH = NODE_H + STAGE_GAP_V * 2;       // 普通阶段占的纵向长度
        int axisX = Math.max(POOL_X + 400, (maxPaths-1)*ROW_GAP/2 + 170);                    // 竖向时的主轴 x
        int stageTop = POOL_Y + EDGE_PAD;            // 竖向时首个阶段的起始 y

        int cursor = POOL_X;
        int cursorV = stageTop;
        for (int i = 0; i < stages.size(); i++) {
            Stage st = stages.get(i);
            int edge = (i == 0 || i == stages.size() - 1) ? EDGE_PAD_EXTRA : 0;
            if (st.kind == StageKind.TASK) {
                st.w = TASK_W + LANE_PAD * 2 + edge;
                st.h = stageH + (vertical
                        ? ((i == 0 || i == stages.size() - 1) ? EDGE_PAD_EXTRA_V : 0) : 0);
            } else {
                int chainW = (st.widest - 1) * PATH_STEP + TASK_W;
                st.w = BRANCH_PAD * 2 + GW_W * 2 + GAP * 2 + chainW + edge;
                // 竖向时分支向左右展开，阶段高度按分支数反推
                // 竖向分支阶段的高度 = 网关 + 分支链 + 网关 + 上下留白
                int chainLen = (st.widest - 1) * (NODE_H + GAP) + NODE_H;
                st.h = BRANCH_GAP_V * 2 + GW_W * 2 + chainLen + STAGE_GAP_V * 2
                        + ((i == 0 || i == stages.size() - 1) ? EDGE_PAD_EXTRA_V : 0);
            }
            st.x = cursor;
            st.y = cursorV;
            cursor += st.w;
            cursorV += st.h;
        }
        int poolW = cursor - POOL_X;
        int totalH = cursorV - stageTop;

        JSONObject define = new JSONObject(true);
        JSONObject elements = new JSONObject(true);

        String poolId = objId();
        String startId = objId();
        String endId = objId();

        // ---- 泳池与泳道 ----
        //
        // 竖向布局不生成泳池/泳道（用户显式要求"去掉泳池泳道"）。
        // 横向布局保持原有的一阶段一泳道。
        List<String> laneIds = new ArrayList<>();
        if (vertical) {
            poolId = "";
        } else {
            JSONObject pool = shape(poolId, "verticalPool", "默认流程节点", "lane");
            pool.put("props", props(POOL_X, POOL_Y, poolW, poolH, 10));
            for (int i = 0; i < stages.size(); i++) {
                laneIds.add(objId());
            }
            pool.put("children", laneIds);
            elements.put(poolId, pool);

            for (int i = 0; i < stages.size(); i++) {
                Stage st = stages.get(i);
                String laneTitle = st.kind == StageKind.TASK
                        ? text(st.task.get("title"))
                        : textOr(st.branch.get("label"), "分支");
                JSONObject lane = shape(laneIds.get(i), "verticalLane", laneTitle, "lane");
                lane.put("props", props(st.x, LANE_Y, st.w, laneH, 13));
                lane.put("parent", poolId);
                elements.put(laneIds.get(i), lane);
            }
        }

        // ---- 开始事件 ----
        JSONObject start = shape(startId, "startEvent", "开始事件", "bpmn");
        // 竖向时开始事件放在**首个阶段节点上方**固定间距处。
        // 用 stageTop 直接加留白会与居中节点重叠（阶段是有厚度的）。
        start.put("props", vertical
                ? props(axisX - EVENT_W / 2,
                        firstNodeY(stages) - EDGE_PAD - EVENT_W,
                        EVENT_W, EVENT_W, 1)
                : props(POOL_X + EDGE_PAD, evY, EVENT_W, EVENT_W, 1));
        start.put("dataAttributes", eventAttributes(
                startId, modelId, "startEvent", "开始事件", 0));
        elements.put(startId, start);

        Map<Integer,String> earlierTasks = new LinkedHashMap<>();
        BranchCanvas canvas=new BranchCanvas(elements,modelId,defaultFormId,tasks.size(),vertical,warnings);
        // ---- 各阶段节点 ----
        for (Stage st : stages) {
            if (st.kind == StageKind.TASK) {
                String nodeId = objId();
                st.entry = nodeId;
                st.exit = nodeId;
                if (st.task.containsKey("signalWait")) {
                    JSONObject wait=shape(nodeId,SignalWait63.SHAPE,text(st.task.get("title")),"bpmn");
                    int cx=vertical ? axisX : st.x+st.w/2;
                    int cy=vertical ? st.y+st.h/2 : axisY;
                    wait.put("props",props(cx-EVENT_W/2,cy-EVENT_W/2,EVENT_W,EVENT_W,2));
                    wait.put("dataAttributes",attrs(escapeJson(SignalWait63.properties(nodeId,modelId,st.task,st.no).toJSONString())));
                    elements.put(nodeId,wait);
                    continue;
                }
                JSONObject node = shape(nodeId, "userTask", text(st.task.get("title")), "bpmn");
                node.put("props", vertical
                        ? props(axisX - TASK_W / 2, st.y + (st.h - NODE_H) / 2,
                                TASK_W, NODE_H, 2)
                        : props(st.x + (st.w - TASK_W) / 2, nodeY,
                                TASK_W, NODE_H, 2));
                node.put("dataAttributes", taskAttributes(
                        nodeId, modelId, ReturnAction63.bind(st.task,tasks,st.index,earlierTasks), defaultFormId, st.index,
                        tasks.size(), st.no, warnings));
                elements.put(nodeId, node);
                earlierTasks.put(st.index,nodeId);
                continue;
            }

            int offset=vertical ? st.y+BRANCH_GAP_V : st.x+BRANCH_PAD;
            int last=vertical ? st.y+st.h-BRANCH_GAP_V : st.x+st.w-BRANCH_PAD;
            int first=offset+GW_W+GAP+(vertical?NODE_H:TASK_W)/2;
            canvas.draw(st,earlierTasks.get(st.index),offset+GW_W/2,first,last-GW_W/2,vertical?axisX:axisY);
        }

        // ---- 结束事件 ----
        JSONObject end = shape(endId, "endEvent", "结束事件", "bpmn");
        end.put("props", vertical
                ? props(axisX - EVENT_W / 2,
                        lastNodeBottom(elements) + EDGE_PAD,
                        EVENT_W, EVENT_W, 3)
                : props(POOL_X + poolW - EDGE_PAD - EVENT_W,
                        evY, EVENT_W, EVENT_W, 3));
        end.put("dataAttributes", eventAttributes(
                endId, modelId, "endEvent", "结束事件", 1));
        elements.put(endId, end);

        // ---- 连线 ----
        //
        // 平台要求节点的 AWSProperties.incoming/outgoing 列出连线引用，
        // 因此分两遍：先造连线（拿到 id），再回填节点的出入边。
        Map<String, List<JSONObject>> incomingOf = new LinkedHashMap<>();
        Map<String, List<JSONObject>> outgoingOf = new LinkedHashMap<>();
        int[] orderBox = {0};
        // Only the join of each fork leads to the next task. Never connect a split directly to its join.
        String previous=startId;
        for (Stage stage:stages) {
            addLink(elements,previous,stage.entry,modelId,orderBox,incomingOf,outgoingOf,null,null);
            previous=stage.exit;
        }
        addLink(elements,previous,endId,modelId,orderBox,incomingOf,outgoingOf,null,null);
        Map<String,String> branchReturns=new LinkedHashMap<>();
        for (Stage st : canvas.forks) {
            // 默认出线（网关元素的 defaultLine = 该出线的 linkId）规则：
            //
            //   · 单条出线：**强制**设为默认。
            //     排他/包容网关只有一条出线时，若它带条件且未命中，
            //     流程会永久卡在该网关 —— 这是平台侧的约束，必须兜底。
            //   · 多条出线：**不干预**，仅按 paths[].default 显式指定。
            //     走哪条由业务规则决定，这里不猜也不自动挑。
            //
            // default 与 condition 不冲突：defaultLine 只是网关上指向某条线的
            // 指针，被指向的线照常携带条件与标签。
            String defaultLinkId = "";
            int explicitDefaultIdx = -1;
            for (int k = 0; k < st.paths.size(); k++) {
                Object dv = st.paths.get(k).get("default");
                boolean isDef = dv instanceof Boolean
                        ? ((Boolean) dv).booleanValue()
                        : "true".equalsIgnoreCase(text(dv));
                if (isDef) {
                    explicitDefaultIdx = k;
                    break;
                }
            }
            List<String> joinInputs=new ArrayList<>();
            for (int k = 0; k < st.pathChains.size(); k++) {
                List<String> chain = st.pathChains.get(k);
                JSONObject path = st.paths.get(k);
                JSONObject cond = path.getJSONObject("condition");
                if (cond!=null && "USER_COMMENT".equals(cond.getString("scope"))) {
                    JSONObject source=elements.getJSONObject(st.source);
                    cond=ConditionalBranch63.resolve(cond, ProcessReadback.propertiesOf(source).getJSONArray("commentModels"));
                }
                // 条件照常写入；default 只是在网关上指向这条线，
                // 表示「所有条件都不满足时走这里」，与条件本身不冲突。
                String firstLinkId = addLink(elements, st.entry, chain.get(0), modelId,
                        orderBox, incomingOf, outgoingOf,
                        cond, text(path.get("label")));
                branchBend(elements.getJSONObject(firstLinkId),elements.getJSONObject(st.entry),
                        elements.getJSONObject(chain.get(0)),vertical,true);
                if (k == explicitDefaultIdx && !firstLinkId.isEmpty()) {
                    defaultLinkId = firstLinkId;
                }
                for (int j=0;j<chain.size();j++) {
                    String from=chain.get(j);
                    Stage inner=canvas.nested.get(from);
                    if (inner!=null) {
                        addLink(elements,from,inner.entry,modelId,orderBox,incomingOf,outgoingOf,null,null);
                        from=inner.exit;
                    }
                    boolean last=j+1==chain.size();
                    String link=addLink(elements,from,last?st.exit:chain.get(j+1),modelId,orderBox,incomingOf,outgoingOf,null,null);
                    if (last) {
                        joinInputs.add(link);
                        branchBend(elements.getJSONObject(link),elements.getJSONObject(from),
                                elements.getJSONObject(st.exit),vertical,false);
                    }
                }
            }
            ParallelBranch63.bind(st.paths,st.pathChains,st.exit,joinInputs,branchReturns);
            // 写默认出线。
            String branchLabel = textOr(st.branch.get("label"), "分支");
            if (st.paths.size() == 1) {
                // 单条出线：必须设默认，否则条件未命中时卡死
                if (defaultLinkId.isEmpty()) {
                    defaultLinkId = text(findLink(elements, st.entry,
                            st.pathChains.get(0).get(0)).get("id"));
                }
                warnings.add("分支「" + branchLabel
                        + "」只有一条出线，已强制设为默认（避免条件未命中时流程卡在网关）");
            } else if (explicitDefaultIdx >= 0 && !defaultLinkId.isEmpty()) {
                warnings.add("分支「" + branchLabel + "」的默认出线：「"
                        + textOr(st.paths.get(explicitDefaultIdx).get("label"), "指定路径")
                        + "」（条件保留）");
            }
            JSONObject splitEl = elements.getJSONObject(st.entry);
            if (splitEl != null && !defaultLinkId.isEmpty()) {
                splitEl.put("defaultLine", defaultLinkId);
            }
        }
        // 回填出入边。
        //
        // 必须遍历「入边 ∪ 出边」的全部节点：分流网关只有出边、没有入边，
        // 只按 incomingOf 遍历会漏掉它，导致平台报「网关节点必须有一条出线」。
        java.util.Set<String> allNodes = new java.util.LinkedHashSet<>();
        allNodes.addAll(incomingOf.keySet());
        allNodes.addAll(outgoingOf.keySet());
        for (String nodeId : allNodes) {
            JSONObject node = elements.getJSONObject(nodeId);
            if (node == null) {
                continue;
            }
            JSONArray in = new JSONArray();
            in.addAll(incomingOf.getOrDefault(nodeId, Compat.listOf()));
            JSONArray out = new JSONArray();
            out.addAll(outgoingOf.getOrDefault(nodeId, Compat.listOf()));
            updateNodeFlows(node, in, out, branchReturns.get(nodeId));
        }

        define.put("elements", elements);
        define.put("page", page(Math.max(poolW + POOL_X * 2,vertical ? axisX*2 : 0), Math.max(2500, (vertical?totalH:poolH) + 400)));
        define.put("processName", title);
        define.put("uuid", modelId);
        define.put("processDocument", "");
        define.put("processProperties", processProperties(
                minimal, base, modelId, title, warnings, skeleton));
        return new Built(define, groupIdOf(define), warnings);
    }

    /** Route the cross-axis segment at the gateway, outside every sibling's task band. */
    static void branchBend(JSONObject link,JSONObject source,JSONObject destination,boolean vertical,boolean split) {
        JSONObject a=source.getJSONObject("props"), b=destination.getJSONObject("props");
        double ax=a.getDoubleValue("x")+a.getDoubleValue("w")/2, ay=a.getDoubleValue("y")+a.getDoubleValue("h")/2;
        double bx=b.getDoubleValue("x")+b.getDoubleValue("w")/2, by=b.getDoubleValue("y")+b.getDoubleValue("h")/2;
        double cross=vertical ? bx-ax : by-ay;
        if (Math.abs(cross)<0.5) return;
        boolean xFirst=split==vertical;
        double cx=xFirst ? bx : ax, cy=xFirst ? ay : by;
        anchor(link.getJSONObject("from"),a,ax,ay,cx,cy);
        anchor(link.getJSONObject("to"),b,bx,by,cx,cy);
        JSONArray points=new JSONArray();points.add(pointD(cx,cy));link.put("points",points);
    }
    private static void anchor(JSONObject point,JSONObject box,double x,double y,double cx,double cy) {
        double dx=Math.signum(cx-x),dy=Math.signum(cy-y);
        point.put("x",x+dx*box.getDoubleValue("w")/2);
        point.put("y",y+dy*box.getDoubleValue("h")/2);
        point.put("angle", dx>0 ? Math.PI : dx<0 ? 0 : dy>0 ? 3*Math.PI/2 : Math.PI/2);
    }

    /** One cell per task or nested gateway along the flow axis. Siblings own disjoint cross-axis bands. */
    private static int chainLength(JSONArray tasks) {
        int length=tasks.size();
        for (Object value:tasks) {
            JSONObject branch=((JSONObject)value).getJSONObject("branch");
            if (branch!=null) length+=2+longest(branch);
        }
        return length;
    }
    private static int longest(JSONObject branch) {
        int longest=0;
        for (Object path:branch.getJSONArray("paths"))
            longest=Math.max(longest,chainLength(((JSONObject)path).getJSONArray("tasks")));
        return longest;
    }
    private static int band(JSONArray tasks) {
        int count=1;
        for (Object value:tasks) {
            JSONObject branch=((JSONObject)value).getJSONObject("branch");
            if (branch!=null) count=Math.max(count,bands(branch));
        }
        return count;
    }
    private static int bands(JSONObject branch) {
        int count=0;
        for (Object path:branch.getJSONArray("paths")) count+=band(((JSONObject)path).getJSONArray("tasks"));
        return count;
    }
    static JSONObject centered(boolean vertical,int along,int across,int w,int h,int z) {
        return props((vertical?across:along)-w/2,(vertical?along:across)-h/2,w,h,z);
    }

    private static final class BranchCanvas {
        final JSONObject elements;
        final String modelId, formId;
        final int taskCount, step;
        final boolean vertical;
        final List<String> warnings;
        final List<Stage> forks=new ArrayList<>();
        final Map<String,Stage> nested=new LinkedHashMap<>();

        BranchCanvas(JSONObject elements,String modelId,String formId,int tasks,boolean vertical,List<String> warnings) {
            this.elements=elements;this.modelId=modelId;this.formId=formId;this.taskCount=tasks;
            this.vertical=vertical;this.warnings=warnings;step=vertical ? NODE_H+GAP : PATH_STEP;
        }
        String gateway(Stage stage,int along,int across,boolean split) {
            String id=objId(), kind=gatewayName(stage.branch);
            JSONObject node=shape(id,kind,"","bpmn");
            node.put("props",centered(vertical,along,across,GW_W,GW_W,split?27:28));
            node.put("dataAttributes",gatewayAttributes(id,modelId,kind,stage.no+(split?0:1),warnings));
            elements.put(id,node);
            return id;
        }
        void draw(Stage stage,String source,int start,int first,int end,int axis) {
            forks.add(stage);
            stage.source=source;
            stage.entry=gateway(stage,start,axis,true);
            stage.exit=gateway(stage,end,axis,false);
            int cursor=axis-(bands(stage.branch)-1)*ROW_GAP/2;
            for (JSONObject path:stage.paths) {
                JSONArray tasks=path.getJSONArray("tasks");
                int width=band(tasks), across=cursor+(width-1)*ROW_GAP/2;
                cursor+=width*ROW_GAP;
                int along=first;
                List<String> chain=new ArrayList<>();
                for (Object value:tasks) {
                    JSONObject task=(JSONObject)value;
                    String title=text(task.get("title")), id=objId();
                    if (title.isEmpty()) throw new McpServiceException("INVALID_ARGUMENT","分支人工任务缺少 title");
                    if (task.containsKey("signalWait")) {
                        JSONObject wait=shape(id,SignalWait63.SHAPE,title,"bpmn");
                        wait.put("props",centered(vertical,along,across,EVENT_W,EVENT_W,2));
                        wait.put("dataAttributes",attrs(escapeJson(SignalWait63.properties(id,modelId,task,stage.no).toJSONString())));
                        elements.put(id,wait);
                        chain.add(id);
                        along+=step;
                        continue;
                    }
                    JSONObject node=shape(id,"userTask",title,"bpmn");
                    node.put("props",centered(vertical,along,across,TASK_W,NODE_H,2));
                    node.put("dataAttributes",taskAttributes(id,modelId,task,formId,stage.index,taskCount,stage.no,warnings));
                    elements.put(id,node);
                    chain.add(id);
                    along+=step;
                    JSONObject child=task.getJSONObject("branch");
                    if (child==null) continue;
                    List<JSONObject> paths=new ArrayList<>();
                    for(Object item:child.getJSONArray("paths")) paths.add((JSONObject)item);
                    Stage inner=Stage.branch(task,stage.index,child,paths,longest(child),stage.no+1);
                    int merge=along+(inner.widest+1)*step;
                    draw(inner,id,along,along+step,merge,across);
                    nested.put(id,inner);
                    along=merge+step;
                }
                stage.pathChains.add(chain);
            }
        }
    }

    /** 阶段类型。 */
    private enum StageKind { TASK, BRANCH }

    /** 布局阶段：一个普通任务，或一整段分支。 */
    private static final class Stage {
        final StageKind kind;
        final JSONObject task;
        final JSONObject branch;
        final int index;
        final int no;
        final List<JSONObject> paths;
        final int widest;
        int x;
        int w;
        /** 竖向布局时的阶段起始 y 与纵向长度。 */
        int y;
        int h;
        String source;
        String entry;
        String exit;
        final List<List<String>> pathChains = new ArrayList<>();

        private Stage(StageKind kind, JSONObject task, JSONObject branch,
                List<JSONObject> paths, int widest, int index, int no) {
            this.kind = kind;
            this.task = task;
            this.branch = branch;
            this.paths = paths;
            this.widest = widest;
            this.index = index;
            this.no = no;
        }

        static Stage task(JSONObject task, int index, int no) {
            return new Stage(StageKind.TASK, task, null, Compat.listOf(), 1, index, no);
        }

        static Stage branch(JSONObject parent, int index, JSONObject branch,
                List<JSONObject> paths, int widest, int no) {
            return new Stage(StageKind.BRANCH, parent, branch, paths, widest, index, no);
        }
    }

    /** 网关元素名：exclusiveGateway / inclusiveGateway / parallelGateway。 */
    private static String gatewayName(JSONObject branch) {
        String type = textOr(branch.get("type"), "exclusive");
        String normalized = type.toLowerCase(java.util.Locale.ROOT);
        if ("inclusive".equals(normalized)) {
            return "inclusiveGateway";
        }
        if ("parallel".equals(normalized)) {
            return "parallelGateway";
        }
        return "exclusiveGateway";
    }

    /**
     * 建一条连线并登记出入边。
     *
     * <p>{@code points} 用水平/垂直折线，**不含斜线**：起止 y 相同则两点直连，
     * 否则走「横—竖—横」的 Z 形折线。
     */
    private static String addLink(
            JSONObject elements,
            String fromId,
            String toId,
            String modelId,
            int[] orderBox,
            Map<String, List<JSONObject>> incomingOf,
            Map<String, List<JSONObject>> outgoingOf,
            JSONObject condition,
            String linkLabel) {
        JSONObject fromEl = elements.getJSONObject(fromId);
        JSONObject toEl = elements.getJSONObject(toId);
        if (fromEl == null || toEl == null) {
            return "";
        }
        int order = orderBox[0]++;
        JSONObject link = linker(fromId, toId, modelId, order, fromEl, toEl);
        if (condition != null || (linkLabel!=null && !linkLabel.isEmpty())) {
            applyCondition(link, condition, linkLabel);
        }
        String linkId = text(link.get("id"));
        elements.put(linkId, link);
        int inOrder = incomingOf.getOrDefault(toId, Compat.listOf()).size();
        int outOrder = outgoingOf.getOrDefault(fromId, Compat.listOf()).size();
        incomingOf.computeIfAbsent(toId, key -> new ArrayList<>())
                .add(flowRef(linkId, fromId, modelId, inOrder));
        outgoingOf.computeIfAbsent(fromId, key -> new ArrayList<>())
                .add(flowRef(linkId, toId, modelId, outOrder));
        return linkId;
    }

    // ------------------------------------------------------------ 属性

    /** 任务节点的 {@code AWSProperties}：审批人、表单、按钮、审批方式。 */
    static JSONArray taskAttributes(
            String nodeId,
            String modelId,
            JSONObject task,
            String defaultFormId,
            int index,
            int total,
            int no,
            List<String> warnings) {
        JSONObject p = new JSONObject(true);
        p.put("id", nodeId);
        p.put("processElemenetType", "userTask");
        p.put("processDefId", modelId);
        p.put("name", text(task.get("title")));
        // 平台对按钮文案统一用 %uXXXX；任务侧若传了中文，必须同样转义，
        // 否则界面会显示原文或乱码。
        String completeLabel = text(task.get("completeLabel"));
        p.put("completeButtonLabel", completeLabel.isEmpty() ? "办理" : completeLabel);
        p.put("delegateTaskButtonLabel", "转办");
        p.put("ccTaskButtonLabel", "传阅");
        p.put("supplyComment", true);
        p.put("isSupplyComment", true);
        p.put("traceOpinion", true);
        p.put("isTraceOpinion", true);
        p.put("shareOpinion", true);
        p.put("isShareOpinion", true);
        // 会签/串签：sequential 是 int（-1 不开启 / 0 串签 / 1 并签）
        MultiApproval63.validate(task,false);
        applySign(p, task);
        p.put("dynamicBehaviorType", task.containsKey("dynamicBehaviorType")
                ? text(task.get("dynamicBehaviorType")) : " 0");
        p.put("branchGatewayType", "Parallel");
        p.put("incomingGatewayType", "Parallel");
        p.put("notifyPolicys", new JSONArray());
        p.put("monitorings", new JSONArray());
        p.put("executionListeners", TaskListeners63.compile(task));
        p.put("buttons", new JSONArray());
        p.put("customExtButtons", "");
        p.put("operatingAuthorization", "[]");
        p.put("formImpExps", new JSONArray());
        p.put("routeRef", "");
        p.put("defaultSequenceFlow", "");
        p.put("no", no);

        // 路由：默认「任意指定」，可换成固定账户/申请人/主管等
        JSONObject route = task.getJSONObject("route");


        // 表单绑定：节点级优先，否则用流程级默认
        String formId = text(task.get("formId"));
        if (formId.isEmpty()) {
            formId = defaultFormId;
        }
        applyRoute(p, route, index, warnings, formId);
        p.put("formSets", formSets(formId, task));
        if (task.containsKey("formPermissions"))
            p.put("operatingAuthorization", FormPermissions63.forTask(formId,task,p.getJSONArray("formImpExps")).toJSONString());

        // 其余平台默认值。这些字段业务上无需调用方关心，但**必须存在**：
        // 平台校验器要求 userTask 的 AWSProperties 是完整结构（实测骨架有 115 个键），
        // 缺键会报「文件校验失败」且不给明细。
        p.put("customUniqueId", "");
        p.put("commentPosition", 0);
        p.put("isCommentsLib", false);
        p.put("commentsLib", false);
        p.put("commentsLibFilter", "");
        p.put("commentsStyle", "");
        p.put("commentsCycleCoverRule", "");
        p.put("ignoreTask", false);
        p.put("isIgnoreTask", false);
        p.put("isDynamicJump", false);
        p.put("dynamicJump", false);
        p.put("dynamicJumpNums", "");
        p.put("removeUser", false);
        p.put("isRemoveUser", false);
        p.put("shortMessageNotify", false);
        p.put("isShortMessageNotify", false);
        p.put("isForCompensation", false);
        p.put("isPrintForm", false);
        p.put("printForm", false);
        p.put("printFormMaxTimes", -1);
        p.put("complexSignButtonName", "");
        p.put("isComplexTransactBack", true);
        p.put("complexTransactBack", true);
        p.put("supplyUnusualTransfer", false);
        p.put("isSupplyUnusualTransfer", false);
        p.put("timeDuration", 0);
        p.put("timeDurationText", "");
        p.put("wariningTimeDuration", 0);
        p.put("wariningTimeDurationText", "");
        p.put("opinionOption", 0);
        p.put("isBatchComplete", false);
        p.put("batchComplete", false);
        p.put("isDelegateTask", true);
        p.put("delegateTask", true);
        p.put("isClaimTask", task.getBooleanValue("firstReceive"));
        p.put("claimTask", task.getBooleanValue("firstReceive"));
        p.put("isAddUser", false);
        p.put("addUser", false);
        p.put("CCTask", false);
        p.put("isCCTask", false);
        p.put("cCCustomUser", true);
        p.put("isCCCustomUser", true);
        p.put("cCFixedUser", false);
        p.put("isCCFixedUser", false);
        p.put("ccFixedUsers", "");
        p.put("ccDefaultComment", "");
        p.put("ccTaskButtonLabel", "传阅");
        p.put("roleIds", "");
        p.put("performerOwner", "");
        p.put("extendProperty", "");
        p.put("refActivityDefId", "");
        p.put("transferRestriction", "");
        p.put("transferRestrictionType", 0);
        p.put("traceOpinionPermAt", "");
        p.put("buttonsCustomOrder", "");
        p.put("commentModel", "");
        p.put("emailNotifyType", 0);
        p.put("emailNotifyTemplate", "");
        p.put("notifyMessageTpl", "");
        p.put("notifyConfig", "{\"taskReceived\":[],\"taskCC\":[]}");
        Collaboration63.apply(task,p);
        p.put("printConfig", "{\"printCommentControl\":\"\",\"printTemplateFormDefId\":\"\",\"optionName\":\"\",\"printPageSize\":\"\"}");
        p.put("formToKMSOption", "{\"cardName\":\"\",\"cardCreateUser\":\"@uid\",\"dimensionIdJsonArray\":[],\"option\":\"none\"}");
        p.put("formCommentsConfig", "");
        p.put("dwAppSchemaPolicy", "");
        p.put("multiSelectDisabledCheckBox", true);
        // 🔴 potentialOwner / humanPerformer 的 id 必须是**非空合法 xs:ID**。
        //
        // 平台会把这些 id 原样写进 BPMN 的
        //   <humanPerformer id="..."/> / <potentialOwner id="..."/>
        // 而 BPMN 的 XSD 要求它们是 xs:ID（禁止空串）。写成空串后：
        //   1) 生成出的 .bpmn 违反 xs:ID 约束，平台日志报
        //      `cvc-datatype-valid.1.1: string value '' does not match pattern for xs:ID`
        //      （每个任务两条，行号即 humanPerformer/potentialOwner 所在行）；
        //   2) 引擎按 XSD 校验失败 → 该流程的 ProcessDefinition 部分字段没被填充，
        //      其中就包括 trackDiagramType；
        //   3) 打开「流程跟踪」时 TrackWebFactory 取到空的 trackDiagramType，
        //      转去自定义跟踪分支，ProcessTrackProfileManager.getMainPageObject("")
        //      抛 `参数[流程跟踪实现类]是必须的`，页面全空白。
        //
        // 症状（跟踪页打不开）与根因（空 xs:ID）毫无字面关联，只能靠日志里的
        // XSD 校验错误定位，所以这里必须给每个任务生成独立的 id，不能留空。
        String humanPerformerId = objId();
        String potentialOwnerId = objId();
        p.put("potentialOwnerName", "");
        p.put("potentialOwnerId", potentialOwnerId);
        JSONObject potentialOwnerModel = new JSONObject(true);
        potentialOwnerModel.put("id", potentialOwnerId);
        potentialOwnerModel.put("name", "");
        p.put("potentialOwnerModel", potentialOwnerModel);
        JSONObject humanPerformer = new JSONObject(true);
        humanPerformer.put("id", humanPerformerId);
        humanPerformer.put("name", "");
        JSONObject rae = new JSONObject(true);
        rae.put("formalExpression", "");
        humanPerformer.put("resourceAssignmentExpressionModel", rae);
        p.put("humanPerformer", humanPerformer);
        p.put("humanPerformerId", humanPerformerId);
        p.put("IOBD", "");
        p.put("IOC", "");
        p.put("IOR", "");
        p.put("IOS", "");

        // 审核菜单：给了就用，否则用平台默认的同意/不同意
        p.put("commentModels", commentModels(task, total, index));
        p.put("incoming", new JSONArray());
        p.put("outgoing", new JSONArray());
        p.put("processDefinition", new JSONObject(true));
        return taskAttrs(escapeJson(p.toJSONString()));
    }

    /**
     * 审批方式：会签（并签）/ 串签。
     *
     * <p>入参 {@code sign} 取值：
     * <ul>
     *   <li>{@code "parallel"} → {@code sequential=1}（并签，全部办完才推进）</li>
     *   <li>{@code "sequential"} → {@code sequential=0}（串签，逐个通知）</li>
     *   <li>省略 → {@code sequential=-1}（不开启，单人办理）</li>
     * </ul>
     *
     * <p>可选：{@code loopCardinality}（人数上限，int）、
     * {@code completionCondition}（完成率 0–1，仅并签有意义）。
     */
    private static void applySign(JSONObject p, JSONObject task) {
        String sign=text(task.get("sign")).toLowerCase(java.util.Locale.ROOT);
        int mode=java.util.Arrays.asList("parallel","并签","会签").contains(sign) ? 1
                : ("sequential".equals(sign) || "串签".equals(sign)) ? 0 : -1;
        p.put("sequential",mode);
        int defaultLimit=(task.getBooleanValue("firstReceive") || task.containsKey("parallelReturn")) ? -1 : 1;
        p.put("loopCardinality",task.containsKey("loopCardinality") ? task.getIntValue("loopCardinality") : defaultLimit);
        p.put("completionCondition",task.containsKey("completionCondition") ? task.getDoubleValue("completionCondition") : 1.0);
    }

    /**
     * 路由配置。
     *
     * <p>{@code route.type} 支持：{@code any}（默认）/ {@code creator} /
     * {@code deptLeader} / {@code fixedUsers}。
     */
    /**
     * 参与者路由。
     *
     * <p>🔴 {@code routeTxt} 必须是**完整结构**：平台真实配置有 15 个键，
     * 缺项会让引擎在 {@code ProcessCreater.getHumanPerformer} 处
     * 抛 {@code Map.get(...) is null}，实例能 create 但 start 失败。
     * 早期只写 5 个键，症状是「引擎报 NoneStartEvent 定义必须的 / NPE」，
     * 与路由毫无字面关联，排查成本很高。
     */
    private static void applyRoute(
            JSONObject p, JSONObject route, int index, List<String> warnings, String formId) {
        String type = route == null ? "any" : textOr(route.get("type"), "any");
        String prefix = "com.actionsoft.bpms.commons.performer.impl.";
        JSONObject routeTxt = routeTemplate();
        if ("creator".equals(type)) {
            // 与流程申请人相关：申请人本人
            String clazz = prefix + "user.ProcessCreater";
            p.put("routeClazzName", clazz);
            // 🔴 routeType 必须是**完整类名**：平台读它来反推 routeClazzName。
            // 传短名（如 "creator"）会让 routeClazzName 被覆盖成该短名，流程不可用。
            routeTxt.put("routeType", clazz);
            routeTxt.put("customRuleVal", "processCreater");
            routeTxt.put("ignoreOptionVal", "auto");
            routeTxt.put("isHistoryRoute", true);
            p.put("humanPerformerName", "");
        } else if ("deptLeader".equals(type)) {
            // 🔴 部门主管 = 包路径 ...performer.impl.manager.ProcessCreater
            //
            // 路由类型由**包路径**决定，不是 customRuleVal：
            //   impl.user.ProcessCreater       → 申请人本人
            //   impl.manager.ProcessCreater    → 部门主管   ← 本分支
            //   impl.department.ProcessCreater → 部门
            //   impl.role.ProcessCreater       → 角色
            //
            // 早期误用 user.ProcessCreater 配 customRuleVal=processCreaterDeptManager，
            // 结果 deptLeader 永远解析成申请人自己（引擎忽略了那个自定义值）。
            String clazz = prefix + "manager.ProcessCreater";
            p.put("routeClazzName", clazz);
            routeTxt.put("routeType", clazz);
            routeTxt.put("ignoreOptionVal", "auto");
            routeTxt.put("isHistoryRoute", true);
            p.put("humanPerformerName", "");
        } else if ("formUser".equals(type)) {
            String clazz = prefix + "user.FromFormSetUsers";
            p.put("routeClazzName", clazz);
            routeTxt.put("routeType", clazz);
            routeTxt.put("formFormSet", AddressPicker63.route(formId, route));
            routeTxt.put("isHistoryRoute", false);
            routeTxt.put("multiSelectDisabledCheckBox", true);
            routeTxt.put("userOrderPolicy", "deptPriorityOrder");
            p.put("humanPerformerName", ""); // 6.3 回读为空，路由由 routeType 和 formFormSet 指定。
        } else if (MultiApproval63.role(route)) {
            String clazz=prefix+"role.ClaimRole";
            p.put("routeClazzName",clazz);
            routeTxt.put("routeType",clazz);
            routeTxt.put("routeGroupValue","role");
            routeTxt.put("claimRoleId",route.getString("roleId").trim());
            routeTxt.put("isHistoryRoute",false);
            p.put("humanPerformerName","");
        } else if ("fixedUsers".equals(type)) {
            String clazz = prefix + "user.FixUsers";
            p.put("routeClazzName",clazz);
            routeTxt.put("routeType",clazz);
            routeTxt.put("uids",Collaboration63.fixedUsers(route));
            p.put("humanPerformerName", "");
        } else {
            // 任意指定：办理时再选人
            String clazz = prefix + "user.DynamicUsers";
            p.put("routeClazzName", clazz);
            routeTxt.put("routeType", clazz);
            routeTxt.put("multiSelectDisabledCheckBox", true);
            routeTxt.put("includeSelf", true);
            p.put("humanPerformerName", "%u4EFB%u610F%u6307%u5B9A");
        }
        // 两个字段平台都要求是**对象**（传 JSON 字符串会校验失败），
        // 且 routeJSONObject 要给完整副本而不是 $ref —— 平台按它取运行期参数。
        p.put("routeTxt", routeTxt);
        p.put("routeJSONObject", JSON.parseObject(routeTxt.toJSONString()));
        p.put("routeType", 0);
        p.put("multiSelect", true);
        p.put("isDynamicTask", true);
        p.put("dynamicTask", true);
    }

    /** 参与者路由的完整骨架（实测自平台原生 ProcessCreater 配置）。 */
    private static JSONObject routeTemplate() {
        JSONObject addressSetting = new JSONObject(true);
        addressSetting.put("isDepartment", true);
        addressSetting.put("filterClass", "");
        addressSetting.put("isRole", true);
        addressSetting.put("range", "department|role|team");
        addressSetting.put("isDisplayMap", true);
        addressSetting.put("sourceDataClass", "");
        addressSetting.put("isTeam", true);
        addressSetting.put("layerTo", "");
        addressSetting.put("readonly", false);
        JSONObject addmove = new JSONObject(true);
        addmove.put("layerTo", "");
        addmove.put("readonly", false);
        addmove.put("filterClass", "");
        addmove.put("range", "department|position|role|team");
        addmove.put("isDisplayMap", true);
        addmove.put("sourceDataClass", "");
        addmove.put("rootDetpId", "");
        addmove.put("layerFrom", "");
        addressSetting.put("addmoveAdrSetting", addmove);
        addressSetting.put("companyList", new JSONArray());
        addressSetting.put("isPosition", false);
        addressSetting.put("isDisplayOtherMap", false);
        addressSetting.put("rootDetpId", "");
        addressSetting.put("layerFrom", "");

        JSONObject txt = new JSONObject(true);
        txt.put("isSupportMap", true);
        txt.put("customRuleVal", "");
        txt.put("ignoreOptionVal", "auto");
        txt.put("isHistoryRoute", true);
        txt.put("routeGroupValue", "user");
        txt.put("ignoreOptions", "");
        txt.put("multiSelectDisabledCheckBox", false);
        txt.put("includeSelf", true);
        txt.put("isUp", true);
        txt.put("addressSetting", addressSetting);
        txt.put("isEnableAddressSetting", true);
        txt.put("userOrderPolicy", "none");
        txt.put("routeType", "");
        txt.put("multiSelect", true);
        txt.put("option", "target");
        // 🔴 manager.ProcessCreater 必读这两个键：
        //   layer    —— 向上找几级主管（Integer.parseInt，缺了抛 NumberFormatException）
        //   roadType —— 取哪条路线的上级
        // 它们只有「部门主管」这类向上解析的路由才用，所以放在模板里给默认值，
        // 由各分支按需覆盖。
        txt.put("layer", "1");
        txt.put("roadType", "");
        return txt;
    }

    /** 表单绑定。给了 formId 就生成一条 {@code formSets}，否则为空数组。 */
    private static JSONArray formSets(String formId, JSONObject task) {
        JSONArray sets = new JSONArray();
        if (formId == null || formId.isEmpty()) {
            return sets;
        }
        // 🔴 实测：平台上 693 个 formSet 全部带 boProperty 子项，只有自闭合（无字段权限）
        // 的那条是我早期生成的。空 boPropertys 会让表单字段在节点上不可见，
        // 所以这里默认从表单绑定的主表 BO 全量生成「全部可看可改」。
        JSONArray boProps = task.containsKey("fieldAccess") ? FieldAccess63.forTask(formId, task)
                : task.getJSONArray("fieldPermissions");
        if (boProps == null || boProps.isEmpty()) {
            boProps = FORM_SETS.buildFormSets(formId).getJSONObject(0)
                    .getJSONArray("boPropertys");
        }
        JSONObject set = new JSONObject(true);
        set.put("formId", formId);
        set.put("id", formId);
        set.put("orderIndex", 0);
        set.put("boPropertys", boProps);
        set.put("historyConfig", "{}");
        set.put("copyConfig", "{}");
        set.put("shareLinkConfig", "");
        sets.add(set);
        return sets;
    }

    /**
     * 审核菜单：默认「提交 / 不同意」，最后一个节点只有「提交」。
     *
     * <p>这里用 <b>actionType 空串 + actionName 中文</b> 的组合，
     * 而不是 {@code agree}。原因：
     * <ul>
     *   <li>{@code actionType=agree} 时平台按语言包渲染，出现的是「同意」等内置文案，
     *       写进 {@code actionName} 的自定义文案会被忽略</li>
     *   <li>实测平台自带应用里，「提交」「通过」「处理完毕」等自定义文案
     *       全部是 {@code actionType=""} + {@code actionName="中文"}</li>
     * </ul>
     * 另外「不同意」保留 {@code disagree}，因为它是平台内置的反对语义，
     * 会影响流转（配合 bpmn 的默认出线判定）。
     */
    private static JSONArray commentModels(JSONObject task, int total, int index) {
        if (task.containsKey("menuActions")) return ConditionalBranch63.menu(task);
        if (task.containsKey("parallelReturn")) return MultiApproval63.menu();
        if (task.containsKey("terminateAction")) return FlowControl63.menu(task);
        JSONArray custom = task.getJSONArray("commentModels");
        if (custom != null && !custom.isEmpty()) {
            return custom;
        }
        JSONArray models = new JSONArray();
        models.add(comment("提交", "", true));
        boolean last = index == total - 1;
        if (!last) {
            // disagree 用内置语义，actionName 留空由平台渲染
            models.add(comment("", "disagree", false));
        }
        return models;
    }

    /**
     * 字段必须与平台真实数据完全一致，缺字段或值不对会导致：
     * <ul>
     *   <li>按钮不显示 —— 平台按 {@code actionName} 渲染文案，不用 {@code name}/{@code label}</li>
     *   <li>显示成「校验表单,」—— 因为没有 {@code actionName}，平台退化成拼接校验提示</li>
     * </ul>
     *
     * <p>{@code actionType} 有两种用法：
     * <ul>
     *   <li>语义内置（{@code agree}/{@code disagree}/{@code JUMP_TO_USERSTART}/{@code END_EVENT}）：
     *       文案由平台语言包生成，{@code actionName} 留空</li>
     *   <li>自定义文案：{@code actionType} 写空串，文案写进 {@code actionName}</li>
     * </ul>
     * 混用（如 {@code actionType=agree} 但 {@code actionName} 为空）会渲染异常。
     */
    static JSONObject comment(String actionName, String actionType, boolean isDefault) {
        JSONObject m = new JSONObject(true);
        m.put("tooltip", "");
        m.put("compensateSQL", "");
        m.put("isValidateForm", true);
        m.put("actionType", actionType);
        m.put("default", isDefault);
        m.put("isDefault", isDefault);
        m.put("msgRequired", -1);
        m.put("defaultMsg", "");
        m.put("targetDefId", "");
        m.put("validateForm", true);
        m.put("remindClazz", "");
        m.put("remindType", "");
        m.put("iconColor", "");
        m.put("orderIndex", isDefault ? 1 : 2);
        m.put("id", objId());
        // ★ 平台真正用来渲染按钮文案的字段。
        m.put("actionName", actionName);
        return m;
    }

    /** 连线元素。{@code from}/{@code to} 指向节点几何信息，{@code points} 是拐点。 */
    static JSONObject linker(
            String from, String to, String modelId, int order,
            JSONObject fromEl, JSONObject toEl) {
        String linkId = objId();
        JSONObject link = new JSONObject(true);
        link.put("id", linkId);
        link.put("type", "Linker");
        link.put("name", "linker");
        link.put("bpmnName", "linker");
        link.put("title", "");
        link.put("text", "");
        link.put("group", "");
        link.put("locked", false);
        link.put("orderIndex", order);
        // 🔴 linkerType 必须是 "broken"（折线），不是 "sequenceFlow"。
        // 写成 sequenceFlow 时连线**完全不渲染**（节点正常、连线消失，且无 JS 报错）。
        link.put("linkerType", "broken");
        link.put("defaultLine", "");
        JSONObject linkProps = new JSONObject(true);
        linkProps.put("zindex", 9);
        link.put("props", linkProps);
        link.put("fontStyle", linkFontStyle());
        link.put("lineStyle", linkLineStyle());
        // from/to 是**节点边框上的连接点**，不是中心点；angle 是出线方向（弧度）。
        // points 只放两个重合的中点，实际路径由平台按锚点自动生成。
        //
        // 早期实现把 from/to 写成中心点、points 写成完整折线，等于"我自己画一遍"，
        // 平台再按锚点画一遍，结果是连线绕成方框（实测：分支线走矩形绕行）。
        JSONObject fromPoint = borderPoint(from, fromEl, toEl);
        JSONObject toPoint = borderPoint(to, toEl, fromEl);
        link.put("from", fromPoint);
        link.put("to", toPoint);
        // points 放**直角拐点**（文档 §4.3 的做法）。
        //
        // 两端同 y 或同 x 时不放拐点（直线）；否则放一个拐点，
        // 让路径变成「横 → 竖」或「竖 → 横」，避免斜线。
        // 路径 = from → points... → to
        double fx = fromPoint.getDoubleValue("x");
        double fy = fromPoint.getDoubleValue("y");
        double tx = toPoint.getDoubleValue("x");
        double ty = toPoint.getDoubleValue("y");
        boolean fromHorizontal = isHorizontalAngle(fromPoint.getDoubleValue("angle"));
        boolean toHorizontal = isHorizontalAngle(toPoint.getDoubleValue("angle"));
        JSONArray points = new JSONArray();
        if (Math.abs(fy - ty) > 0.6 || Math.abs(fx - tx) > 0.6) {
            if (fromHorizontal && toHorizontal) {
                // 两端都在左右边缘：竖段放在**两者间隙的中点**，形成 Z 形。
                // 若无脑取目标 x，竖段会正好压在目标节点的边框上（实测很丑）。
                double midX = (fx + tx) / 2;
                points.add(pointD(midX, fy));
                points.add(pointD(midX, ty));
            } else if (!fromHorizontal && !toHorizontal) {
                double midY = (fy + ty) / 2;
                points.add(pointD(fx, midY));
                points.add(pointD(tx, midY));
            } else if (fromHorizontal) {
                points.add(pointD(tx, fy));
            } else {
                points.add(pointD(fx, ty));
            }
        }
        link.put("points", points);
        JSONObject p = new JSONObject(true);
        p.put("id", linkId);
        p.put("processElemenetType", "sequenceFlow");
        p.put("conditionItem", new JSONArray());
        p.put("compensateSQL", "");
        p.put("name", "");
        p.put("orderIndex", order);
        p.put("processDefId", modelId);
        p.put("processDefinition", new JSONObject(true));
        // 连线只有 AWSProperties 一个属性（不要塞 Name/documentation）
        JSONArray linkAttrs = new JSONArray();
        JSONObject holder = new JSONObject(true);
        holder.put("name", "AWSProperties");
        holder.put("type", "string");
        holder.put("category", "default");
        holder.put("value", urlEncode(escapeJson(p.toJSONString())));
        linkAttrs.add(holder);
        link.put("dataAttributes", linkAttrs);
        return link;
    }

    /**
     * 给连线写入条件与显示文字。
     *
     * <p>条件存在连线 {@code AWSProperties.conditionItem} 里。入参用**简化写法**
     * （{@code scope/field/op/value/boName}），这里翻译成平台的
     * {@code ConditionItem} 结构。
     *
     * <p>组合语义：不同 {@code group} 之间是「或」，同 {@code group} 内是「与」。
     * 单个条件固定用 {@code group1}。
     */
    /** 在 elements 里按 from→to 找连线元素。 */
    private static JSONObject findLink(JSONObject elements, String fromId, String toId) {
        for (String key : elements.keySet()) {
            JSONObject el = elements.getJSONObject(key);
            if (el == null || !"linker".equals(el.getString("name"))) {
                continue;
            }
            JSONObject f = el.getJSONObject("from");
            JSONObject t = el.getJSONObject("to");
            if (f != null && t != null
                    && fromId.equals(f.getString("id"))
                    && toId.equals(t.getString("id"))) {
                return el;
            }
        }
        return null;
    }

    /** 清空连线上的条件，使其成为无条件兜底出线。 */
    private static void clearCondition(JSONObject link) {
        JSONArray attrs = link.getJSONArray("dataAttributes");
        if (attrs == null) {
            return;
        }
        for (int i = 0; i < attrs.size(); i++) {
            JSONObject attr = attrs.getJSONObject(i);
            if (!"AWSProperties".equals(attr.getString("name"))) {
                continue;
            }
            try {
                JSONObject props = JSON.parseObject(
                        urlDecode(text(attr.getString("value"))));
                props.put("conditionItem", new JSONArray());
                props.put("name", "");
                attr.put("value", urlEncode(escapeJson(props.toJSONString())));
            } catch (RuntimeException e) {
                // 解析失败就保持原样，不影响主流程
            }
        }
        link.put("text", "");
        link.put("title", "");
    }

    static void applyCondition(
            JSONObject link, JSONObject condition, String label) {
        JSONArray items = new JSONArray();
        if (condition!=null) items.add(conditionItem(condition));
        setLinkProperties(link,items,label);
    }

    private static JSONObject conditionItem(JSONObject condition) {
        String scope = textOr(condition.get("scope"), "BO_DATA");
        String field = text(condition.get("field"));
        String op = textOr(condition.get("op"), "=");
        String value = text(condition.get("value"));
        String boName = text(condition.get("boName"));

        JSONObject item = new JSONObject(true);
        item.put("contextScope", scope);
        item.put("itemName", field);
        // 🔴 itemTitle 是**界面显示名**，必须与 BO 字段的 title 一致，不能拿字段名顶替。
        //
        // 平台用 itemTitle 去业务参数表里查显示文字：
        //   写成字段名（如 "AMOUNT"）→ 查不到 → 连线条件框渲染成
        //   `[已删除]业务参数：BO_EU_...`，看起来像条件被删了/配错了。
        // 但**引擎执行读的是 itemName**，所以条件实际仍然生效——
        // 这个"显示错、运行对"的分裂极容易让人误判，实测就踩到了。
        //
        // 正确值来自 BO 字段的 title（如 "金额"）。优先用入参给的 fieldTitle，
        // 没给就用字段名兜底（仍是合法值，只是显示不够友好）。
        item.put("itemTitle", textOr(condition.get("fieldTitle"), field));
        item.put("compareType", "USER_COMMENT".equals(scope) ? "select" : op);
        item.put("compareValue", value);
        item.put("resourceSet", "BO_DATA".equals(scope) ? boName : "USER_COMMENT".equals(scope) ? field : "");
        item.put("group", "group1");
        item.put("groupOrderIndex", 1);
        return item;
    }

    private static void setLinkProperties(JSONObject link,JSONArray items,String label) {

        // 连线显示文字（条件标签），中文按 Unicode 转义
        String linkText = label == null ? "" : label;

        JSONArray attrs = link.getJSONArray("dataAttributes");
        if (attrs == null) {
            return;
        }
        for (int i = 0; i < attrs.size(); i++) {
            JSONObject attr = attrs.getJSONObject(i);
            if (!"AWSProperties".equals(text(attr.get("name")))) {
                continue;
            }
            JSONObject props = ModelPlanService.parseObject(urlDecode(text(attr.get("value"))));
            if (props == null) {
                return;
            }
            props.put("conditionItem", items);
            props.put("name", escapeUnicode(linkText));
            attr.put("value", urlEncode(escapeJson(props.toJSONString())));
            link.put("title", linkText);
            link.put("text", linkText);
            return;
        }
    }

    /** 构造节点的入/出边引用（平台要的是含 id 的连线摘要）。 */
    private static JSONObject flowRef(
            String linkId, String otherId, String modelId, int orderIndex) {
        JSONObject ref = new JSONObject(true);
        ref.put("processElemenetType", "sequenceFlow");
        ref.put("conditionItem", new JSONArray());
        ref.put("processDefinition", new JSONObject(true));
        ref.put("name", "");
        ref.put("orderIndex", orderIndex);
        ref.put("id", linkId);
        ref.put("processDefId", modelId);
        ref.put("compensateSQL", "");
        return ref;
    }

    /**
     * 把 {@code incoming/outgoing} 写进节点的 {@code AWSProperties}。
     *
     * <p>{@code AWSProperties} 存的是**转义后的 JSON 字符串**，所以要解出来改完再塞回去。
     */
    private static void updateNodeFlows(
            JSONObject node, JSONArray incoming, JSONArray outgoing, String returnTarget) {
        JSONArray attrs = node.getJSONArray("dataAttributes");
        if (attrs == null) {
            return;
        }
        for (int i = 0; i < attrs.size(); i++) {
            JSONObject attr = attrs.getJSONObject(i);
            if (!"AWSProperties".equals(text(attr.get("name")))) {
                continue;
            }
            // value 只需 URL 解码即可解析成对象。
            //
            // 不要再做 Unicode 反转义：写入时 escapeJson 已把非 ASCII 转成 Unicode 转义，
            // 存进 JSON 字符串后这些序列是**内容的一部分**；再反转义会把
            // 字符串里合法的转义改坏（实测会产出非法 JSON，导致整段被丢弃）。
            String raw = urlDecode(text(attr.get("value")));
            JSONObject props = ModelPlanService.parseObject(raw);
            if (props == null) {
                return;
            }
            if (returnTarget!=null) props.put("commentModels",ParallelBranch63.menu(returnTarget));
            // 6.3 evaluates the inclusive join's sole outgoing flow like a split. It needs a fallback.
            if ("inclusiveGateway".equals(node.getString("name")) && outgoing.size()==1)
                node.put("defaultLine",outgoing.getJSONObject(0).getString("id"));
            if (!text(node.get("defaultLine")).isEmpty()) props.put("defaultSequenceFlow",node.getString("defaultLine"));
            props.put("incoming", incoming);
            props.put("outgoing", outgoing);
            attr.put("value", urlEncode(escapeJson(props.toJSONString())));
            return;
        }
    }

    /** URL 解码，与 {@link #urlEncode} 对应。 */
    static String urlDecode(String text) {
        if (text == null || text.indexOf('%') < 0) {
            return text;
        }
        java.io.ByteArrayOutputStream buf = new java.io.ByteArrayOutputStream(text.length());
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '%' && i + 2 < text.length()) {
                try {
                    buf.write(Integer.parseInt(text.substring(i + 1, i + 3), 16));
                    i += 2;
                    continue;
                } catch (NumberFormatException ignored) {
                    // 非法转义，按原样写出
                }
            }
            byte[] bytes = String.valueOf(c).getBytes(StandardCharsets.UTF_8);
            buf.write(bytes, 0, bytes.length);
        }
        return new String(buf.toByteArray(), StandardCharsets.UTF_8);
    }

    /** 把 Unicode 转义序列还原成真实字符。 */
    static String unescapeUnicode(String text) {
        if (text == null || text.indexOf('\\') < 0) {
            return text;
        }
        StringBuilder out = new StringBuilder(text.length());
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '\\' && i + 5 < text.length() && text.charAt(i + 1) == 'u') {
                try {
                    out.append((char) Integer.parseInt(text.substring(i + 2, i + 6), 16));
                    i += 5;
                    continue;
                } catch (NumberFormatException ignored) {
                    // 不是合法转义，按原样输出
                }
            }
            out.append(c);
        }
        return out.toString();
    }

    // ------------------------------------------------------------ 结构

    /**
     * 构造 {@code dataAttributes}。
     *
     * <p>实测：平台的 {@code AWSProperties} 必须与 {@code Name}/{@code documentation}
     * 一同出现；只给 {@code AWSProperties} 会让校验器报「文件校验失败」且不给明细。
     */
    private static JSONArray attrs(String awsProperties) {
        JSONArray attrs = new JSONArray();
        attrs.add(attr("Name", ""));
        attrs.add(attr("documentation", ""));
        attrs.add(attr("AWSProperties", awsProperties));
        return attrs;
    }

    /**
     * userTask 的完整 {@code dataAttributes}（骨架实测 12 项）。
     *
     * <p>少领会报「JSON格式错误」，因此整段照抄骨架结构。
     */
    private static JSONArray taskAttrs(String awsProperties) {
        JSONArray attrs = new JSONArray();
        attrs.add(attr("Name", ""));
        attrs.add(attr("documentation", ""));
        attrs.add(attr("AWSProperties", awsProperties));
        attrs.add(attr("loopCharacteristics", ""));
        attrs.add(attr("isSequantial", "false"));
        attrs.add(attr("isForCompensation", "false"));
        attrs.add(attr("renderings", ""));
        attrs.add(attr("implementation", ""));
        attrs.add(attr("resources", ""));
        attrs.add(attr("ioSpecification", ""));
        attrs.add(attr("dataInputAssociations", ""));
        attrs.add(attr("dataOutputAssociations", ""));
        return attrs;
    }

    private static JSONObject attr(String name, String value) {
        JSONObject a = new JSONObject(true);
        a.put("name", name);
        a.put("id", objId());
        a.put("type", "string");
        a.put("category", "default");
        // 🔴 AWSProperties 的 value 必须是 **URL 编码**（%7B%22...）而非纯 JSON。
        // 传纯 JSON 平台会报「JSON格式错误」。Name/documentation 等普通字段不编码。
        a.put("value", "AWSProperties".equals(name) ? urlEncode(value) : value);
        return a;
    }

    /** URL 编码（RFC 3986，保留 {@code -_.~}），与平台存储形态一致。 */
    static String urlEncode(String text) {
        StringBuilder out = new StringBuilder(text.length() * 2);
        for (byte b : text.getBytes(StandardCharsets.UTF_8)) {
            int c = b & 0xFF;
            if ((c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z')
                    || (c >= '0' && c <= '9') || c == '-' || c == '_' || c == '.' || c == '~') {
                out.append((char) c);
            } else {
                out.append('%').append(Character.toUpperCase(Character.forDigit(c >> 4, 16)))
                        .append(Character.toUpperCase(Character.forDigit(c & 0xF, 16)));
            }
        }
        return out.toString();
    }

    /**
     * 网关的 {@code AWSProperties}。
     *
     * <p>结构取自实测样本（见「分支与网关.md」§2）：{@code gatewayDirection} 通常
     * {@code Unspecified}；{@code branchGatewayType} / {@code incomingGatewayType}
     * 都填 {@code Parallel}。
     */
    static JSONArray gatewayAttributes(
            String nodeId, String modelId, String gatewayName, int no,
            List<String> warnings) {
        JSONObject p = new JSONObject(true);
        p.put("id", nodeId);
        p.put("processElemenetType", gatewayName);
        p.put("processDefId", modelId);
        p.put("gatewayDirection", "Unspecified");
        p.put("defaultSequenceFlow", "");
        p.put("branchGatewayType", "Parallel");
        p.put("incomingGatewayType", "Parallel");
        p.put("name", "");
        p.put("no", no);
        p.put("incoming", new JSONArray());
        p.put("outgoing", new JSONArray());
        p.put("processDefinition", new JSONObject(true));
        return attrs(escapeJson(p.toJSONString()));
    }

    /** 开始/结束事件的 {@code AWSProperties}。 */
    private static JSONArray eventAttributes(
            String nodeId, String modelId, String type, String name, int no) {
        JSONObject p = new JSONObject(true);
        p.put("id", nodeId);
        p.put("processElemenetType", type);
        p.put("processDefId", modelId);
        p.put("name", escapeUnicode(name));
        p.put("no", no);
        p.put("incoming", new JSONArray());
        p.put("outgoing", new JSONArray());
        p.put("eventDefinitions", new JSONArray());
        p.put("branchGatewayType", "Parallel");
        p.put("incomingGatewayType", "Parallel");
        p.put("processDefinition", new JSONObject(true));
        if ("endEvent".equals(type)) {
            p.put("isNotifyAll", false);
            p.put("notifyAll", false);
            p.put("isNotifyInstanceOwner", false);
            p.put("notifyInstanceOwner", false);
            p.put("notifyRange", "");
            p.put("notifyUsers", "");
        }
        return attrs(escapeJson(p.toJSONString()));
    }

    /**
     * 形状定义资源。{@code path} 是画布的**绘制指令**（move/line/curve/close），
     * {@code attribute} 决定可编辑性，缺了它们画布上什么都画不出来。
     */
    private static final String SHAPES_RESOURCE = "process-shapes.json";

    private static volatile JSONObject shapes;

    /** 读取形状定义（懒加载 + 缓存）。 */
    private static JSONObject shapes() {
        JSONObject cached = shapes;
        if (cached != null) {
            return cached;
        }
        try (java.io.InputStream in = ProcessDefineBuilder.class
                .getClassLoader().getResourceAsStream(SHAPES_RESOURCE)) {
            if (in == null) {
                return new JSONObject(true);
            }
            shapes = JSON.parseObject(readStream(in));
            return shapes;
        } catch (Exception e) {
            return new JSONObject(true);
        }
    }

    /**
     * 构造画布元素。
     *
     * <p>🔴 {@code path} 不能为空：它是画布的绘制指令。早期实现把它写成 {@code []}，
     * 结果是「数据齐全但画布一片空白」——列表、缩略图、API 回读都正常，
     * 只有打开设计器才发现什么都没有。
     */
    static JSONObject shape(String id, String name, String title, String category) {
        JSONObject el = new JSONObject(true);
        el.put("type", "Node");
        el.put("name", name);
        el.put("bpmnName", name);
        el.put("title", title);
        el.put("text", title);
        el.put("id", id);
        el.put("group", "");
        el.put("locked", false);
        el.put("category", category);
        el.put("parent", "");
        el.put("children", new JSONArray());
        el.put("link", "");
        el.put("defaultLine", "");
        el.put("orderIndex", 0);
        el.put("props", new JSONObject(true));
        el.put("dataAttributes", new JSONArray());
        el.put("fontStyle", fontStyle());
        el.put("groupName", "");

        // 从资源取该类型的形状；取不到时用最小可用默认值（不要留空 path）
        JSONObject def = shapes().getJSONObject(name);
        el.put("path", def == null || def.get("path") == null
                ? defaultPath(name) : def.get("path"));
        el.put("attribute", def == null || def.get("attribute") == null
                ? defaultAttribute(category) : def.get("attribute"));
        el.put("textBlock", def == null || def.get("textBlock") == null
                ? textBlock(name) : def.get("textBlock"));
        el.put("anchors", def == null || def.get("anchors") == null
                ? anchors() : def.get("anchors"));
        el.put("resizeDir", def == null || def.get("resizeDir") == null
                ? "" : def.get("resizeDir"));
        // 填充与描边样式必须来自形状定义。
        // 留空会让平台套默认样式——实测网关会变成**实心蓝菱形**（看着像并行网关图标）。
        el.put("fillStyle", def == null || def.get("fillStyle") == null
                ? new JSONObject(true) : def.get("fillStyle"));
        el.put("lineStyle", def == null || def.get("lineStyle") == null
                ? lineStyle() : def.get("lineStyle"));
        el.put("shapeStyle", def == null || def.get("shapeStyle") == null
                ? shapeStyle() : def.get("shapeStyle"));
        if ("lane".equals(category)) {
            el.put("elements", new JSONArray());
        }
        return el;
    }

    /** 兜底矩形路径（资源缺失时保证画布至少能画出框）。 */
    private static JSONArray defaultPath(String name) {
        JSONObject seg = new JSONObject(true);
        seg.put("lineStyle", lineStyle());
        seg.put("fillStyle", new JSONObject(true));
        JSONArray actions = new JSONArray();
        actions.add(action("move", "0", "0"));
        actions.add(action("line", "w", "0"));
        actions.add(action("line", "w", "h"));
        actions.add(action("line", "0", "h"));
        JSONObject close = new JSONObject(true);
        close.put("action", "close");
        actions.add(close);
        seg.put("actions", actions);
        JSONArray path = new JSONArray();
        path.add(seg);
        return path;
    }

    private static JSONObject action(String name, String x, String y) {
        JSONObject a = new JSONObject(true);
        a.put("action", name);
        a.put("x", x);
        a.put("y", y);
        return a;
    }

    private static JSONObject defaultAttribute(String category) {
        JSONObject a = new JSONObject(true);
        a.put("container", "lane".equals(category));
        a.put("rotatable", false);
        a.put("visible", true);
        a.put("editable", true);
        a.put("linkable", !"lane".equals(category));
        a.put("markerOffset", 5);
        return a;
    }

    private static JSONObject props(int x, int y, int w, int h, int z) {
        JSONObject p = new JSONObject(true);
        p.put("x", x);
        p.put("y", y);
        p.put("w", w);
        p.put("h", h);
        p.put("angle", 0);
        p.put("zindex", z);
        return p;
    }

    private static String processProperties(
            JSONObject minimal,
            JSONObject base,
            String modelId,
            String title,
            List<String> warnings,
            JSONObject skeleton) {
        JSONObject props = new JSONObject(true);
        // 以骨架的 processProperties 为底（平台有 60+ 个必填默认键）
        if (skeleton != null && skeleton.get("processProperties") != null) {
            JSONObject sk = ModelPlanService.parseObject(
                    String.valueOf(skeleton.get("processProperties")));
            if (sk != null) {
                sk.forEach(props::put);
            }
        }
        if (base != null && base.get("processProperties") != null) {
            Object raw = base.get("processProperties");
            JSONObject parsed = raw instanceof JSONObject
                    ? (JSONObject) raw
                    : ModelPlanService.parseObject(String.valueOf(raw));
            if (parsed != null) {
                parsed.forEach(props::put);
            }
        }
        FlowControl63.apply(minimal,props);
        SignalWait63.declare(minimal.getJSONArray("tasks"),props);
        props.put("versionId", textOr(props.get("versionId"), modelId));
        props.put("defaultInstanceTitle", title);
        // 🔴 这些键**必须显式给值**，否则「流程跟踪」页打不开。
        //
        // 平台从 define 的 processProperties 收属性时，用的是
        // `UtilJson.optString(json, "key")`（2 参，缺键返回**空串**），
        // 而不是 3 参的重载（可带默认值）。于是少了这个键，ProcessDefinition
        // 上的 trackDiagramType 就被写成空串，一路带到运行时缓存：
        //   TrackWebFactory.getTrackPage → 空 => 不走「设计器默认」分支，
        //   转去按「自定义跟踪实现类」查插件 → ProcessTrackProfileManager
        //   .getMainPageObject("") → 抛 `参数[流程跟踪实现类]是必须的` → 页面空白。
        //
        // 注意这**不是** bpmn 文件的问题：平台回写 bpmn 时用的是 3 参 optString
        // 带默认值 "0"，所以磁盘上的 bpmn 里明明写着 trackDiagramType="0"，
        // 而运行时缓存里是空——只看文件会完全误判。
        // "0" = TRACK_DIAGRAM_TYPE_DESINGER（用设计器默认跟踪图）。
        props.put("trackDiagramType", textOr(props.get("trackDiagramType"), "0"));
        // 同理：这两个时长文本用 2 参读取，缺键会变成空串，
        // 平台存量为 "0Days,0Hours,0Minutes,0Seconds,0Milliseconds"。
        props.put("wariningTimeDurationText", textOr(
                props.get("wariningTimeDurationText"),
                "0Days,0Hours,0Minutes,0Seconds,0Milliseconds"));
        props.put("timeDurationText", textOr(props.get("timeDurationText"), ""));
        props.put("processAdministrator", textOr(minimal.get("administrator"), "admin"));
        props.put("isIgnoreMapRoleSelect", true);
        props.put("versionNo", props.getOrDefault("versionNo", 1));
        // 分组必须独占：绝不继承他流程的 groupId（会导致按组删除时连带删除）
        String groupId = text(minimal.get("processGroupId"));
        if (groupId.isEmpty()) {
            groupId = objId();
            warnings.add("已分配独立 processGroupId: " + groupId);
        }
        props.put("processGroupId", groupId);
        props.put("processGroupName", textOr(minimal.get("processGroupName"), title));
        // 分类：原样透传，**这里不再兜一个「默认」**。
        //
        // 早先缺省时写死 "默认"，等于把"调用方没给分类"这件事藏起来：
        // 流程照样建出来，只是悄悄挂进了错误（或空）的分类树下，
        // 而平台没有「改单个流程分类」的命令，发现时只能删了重建。
        //
        // 现在改为：builder 只负责如实透传，**是否允许缺省由上层
        // ModelApplyService.requireCategoryName 统一裁决**（CREATE 必填、
        // UPDATE 可继承基线）。校验集中在一处，不会出现"某条路径漏校验"。
        props.put("categoryName", text(minimal.get("categoryName")));
        return props.toJSONString();
    }

    private static String groupIdOf(JSONObject define) {
        JSONObject pp = ModelPlanService.parseObject(
                text(define.get("processProperties")));
        return pp == null ? "" : text(pp.get("processGroupId"));
    }

    private static JSONObject page(int width, int height) {
        JSONObject page = new JSONObject(true);
        page.put("padding", 60);
        page.put("backgroundColor", "255,255,255");
        page.put("gridSize", 15);
        page.put("width", width);
        page.put("showGrid", true);
        page.put("height", height);
        return page;
    }

    // ------------------------------------------------------------ 小工具

    private static int nodeY() {
        return NODE_Y;
    }

    private static int eventY() {
        return EVENT_Y;
    }

    /**
     * 求连线的**边框连接点**及其外法线角度。
     *
     * <p>平台约定（实测自真实流程）：
     * <ul>
     *   <li>{@code from} 取源节点**朝目标那一侧的边框点**；</li>
     *   <li>{@code to} 取目标节点**朝源那一侧的边框点**；</li>
     *   <li>{@code angle} 是该边缘的朝向（指向节点内部）：右=π、左=0、
     *       下=3π/2、上=π/2。</li>
     * </ul>
     *
     * <p>实测对照（水平向右 / 垂直向下）：
     * <pre>
     *   向右: from(右边缘, π)    to(左边缘, 0)
     *   向下: from(下边缘, 3π/2) to(上边缘, π/2)
     * </pre>
     * 注意并非"朝对方"：右边缘的 from 是 π（朝左，指向节点内部）。
     */
    private static JSONObject borderPoint(
            String id, JSONObject el, JSONObject targetEl) {
        JSONObject pr = el.getJSONObject("props");
        JSONObject tp = targetEl.getJSONObject("props");
        int x = pr.getIntValue("x");
        int y = pr.getIntValue("y");
        int w = pr.getIntValue("w");
        int h = pr.getIntValue("h");
        double cx = pr.getIntValue("x") + w / 2.0;
        double cy = pr.getIntValue("y") + h / 2.0;
        double tx = tp.getIntValue("x") + tp.getIntValue("w") / 2.0;
        double ty = tp.getIntValue("y") + tp.getIntValue("h") / 2.0;
        double dx = tx - cx;
        double dy = ty - cy;

        double px;
        double py;
        double angle;
        // 主轴方向取绝对值大的那一维，保证锚点在边框上
        // 取边框点，angle = 该边缘的朝向（指向节点内部）：
        //   右边缘→π、左边缘→0、下边缘→3π/2、上边缘→π/2
        if (Math.abs(dx) >= Math.abs(dy)) {
            if (dx >= 0) {
                px = x + w;
                py = cy;
                angle = Math.PI;
            } else {
                px = x;
                py = cy;
                angle = 0;
            }
        } else {
            if (dy >= 0) {
                px = cx;
                py = y + h;
                angle = 3 * Math.PI / 2;
            } else {
                px = cx;
                py = y;
                angle = Math.PI / 2;
            }
        }
        JSONObject pt = new JSONObject(true);
        pt.put("x", (int) Math.round(px));
        pt.put("y", (int) Math.round(py));
        pt.put("angle", angle);
        pt.put("id", id);
        return pt;
    }

    /** 判断锚点是否在左右边缘（水平出/入线）。 */
    private static boolean isHorizontalAngle(double angle) {
        return Math.abs(angle) < 0.01 || Math.abs(angle - Math.PI) < 0.01;
    }

    /** 竖向布局：首个阶段主节点的 y（用于定位开始事件）。 */
    private static int firstNodeY(List<Stage> stages) {
        for (Stage st : stages) {
            if (st.kind == StageKind.TASK) {
                return st.y + (st.h - NODE_H) / 2;
            }
            // 分支阶段：取分流网关位置
            return st.y + BRANCH_GAP_V;
        }
        return POOL_Y;
    }

    /** 竖向布局：所有节点中最靠下的一条边（用于定位结束事件）。 */
    private static int lastNodeBottom(JSONObject elements) {
        int bottom = 0;
        for (String key : elements.keySet()) {
            JSONObject el = elements.getJSONObject(key);
            if ("linker".equals(el.getString("name"))) {
                continue;
            }
            JSONObject pr = el.getJSONObject("props");
            if (pr == null || pr.get("y") == null) {
                continue;
            }
            bottom = Math.max(bottom, pr.getIntValue("y") + pr.getIntValue("h"));
        }
        return bottom;
    }

    private static JSONObject pointD(double x, double y) {
        JSONObject p = new JSONObject(true);
        p.put("x", x);
        p.put("y", y);
        return p;
    }

    private static int halfW(JSONObject el) {
        return el.getJSONObject("props").getIntValue("w") / 2;
    }

    private static JSONObject point(int x, int y) {
        JSONObject p = new JSONObject(true);
        p.put("x", x);
        p.put("y", y);
        return p;
    }

    /** 连线的字体样式（无 orientation/vAlign，与节点不同）。 */
    private static JSONObject linkFontStyle() {
        JSONObject f = new JSONObject(true);
        f.put("fontFamily", "Arial");
        f.put("size", 13);
        f.put("color", "50,50,50");
        f.put("underline", false);
        f.put("textAlign", "center");
        f.put("bold", false);
        f.put("italic", false);
        return f;
    }

    /** 连线的线样式：必须带箭头定义，否则不渲染。 */
    private static JSONObject linkLineStyle() {
        JSONObject l = new JSONObject(true);
        l.put("lineStyle", "solid");
        l.put("lineColor", "50,50,50");
        l.put("beginArrowStyle", "none");
        l.put("endArrowStyle", "solidArrow");
        l.put("lineWidth", 1);
        return l;
    }

    private static JSONObject fontStyle() {
        JSONObject f = new JSONObject(true);
        f.put("orientation", "vertical");
        f.put("fontFamily", "Arial");
        f.put("size", 13);
        f.put("color", "50,50,50");
        f.put("underline", false);
        f.put("textAlign", "center");
        f.put("bold", false);
        f.put("italic", false);
        f.put("vAlign", "middle");
        return f;
    }

    private static JSONObject lineStyle() {
        JSONObject l = new JSONObject(true);
        l.put("lineStyle", "solid");
        l.put("lineColor", "50,50,50");
        l.put("lineWidth", 2);
        return l;
    }

    private static JSONObject shapeStyle() {
        JSONObject s = new JSONObject(true);
        s.put("alpha", 1);
        return s;
    }

    private static JSONArray anchors() {
        JSONArray a = new JSONArray();
        a.add(anchor("w/2", "0"));
        a.add(anchor("w/2", "h"));
        a.add(anchor("0", "h/2"));
        a.add(anchor("w", "h/2"));
        return a;
    }

    private static JSONObject anchor(String x, String y) {
        JSONObject a = new JSONObject(true);
        a.put("x", x);
        a.put("y", y);
        return a;
    }

    private static JSONObject textBlock(String name) {
        JSONObject t = new JSONObject(true);
        t.put("w", "w-20");
        t.put("x", 10);
        t.put("h", "h");
        t.put("y", 0);
        return t;
    }

    static String objId() {
        return OBJ_PREFIX + UUID.randomUUID().toString().replace("-", "").substring(0, 31);
    }

    private static String text(Object value) {
        return value == null ? "" : String.valueOf(value).trim();
    }

    private static String textOr(Object value, String fallback) {
        String t = text(value);
        return t.isEmpty() ? fallback : t;
    }

    private static List<String> toStringList(JSONArray array) {
        List<String> list = new ArrayList<>();
        for (Object item : array) {
            String t = text(item);
            if (!t.isEmpty()) {
                list.add(t);
            }
        }
        return list;
    }

    /**
     * 把 JSON 里的非 ASCII 字符转成反斜杠 unicode 转义序列。
     *
     * <p>平台把 {@code dataAttributes[].value} 按 Latin-1 解释，裸 UTF-8 中文
     * 会变成 {@code åæ} 这类乱码。转义后平台按 Unicode 解码，显示正常。
     */
    static String escapeJson(String json) {
        StringBuilder out = new StringBuilder(json.length() + 64);
        for (int i = 0; i < json.length(); i++) {
            char c = json.charAt(i);
            if (c < 0x80) {
                out.append(c);
            } else {
                out.append(String.format("\\u%04X", (int) c));
            }
        }
        return out.toString();
    }

    /** 单条文案转义（与 {@link #escapeJson} 同规则，但用于纯文本值）。 */
    static String escapeUnicode(String text) {
        StringBuilder out = new StringBuilder(text.length() + 16);
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c < 0x80) {
                out.append(c);
            } else {
                out.append(String.format("\\u%04X", (int) c));
            }
        }
        return out.toString();
    }

    /**
     * 平台在 <b>processProperties / AWSProperties 内部</b>用的是百分号形式的
     * unicode 转义，不是 JSON 标准那种反斜杠形式。
     *
     * <p>实测依据：平台自带应用里所有节点的 {@code completeButtonLabel}
     * 都是 {@code "%u529E%u7406"}（286 个节点一致），
     * 审核菜单的 {@code actionName} 是 {@code "%u63D0%u4EA4"}。
     *
     * <p>用 {@link #escapeUnicode} 产出的是反斜杠形式，经 JSON 序列化后反斜杠还会加倍，
     * 平台当成普通文本，界面上就显示出转义序列字面量本身。
     */
    static String escapePercentUnicode(String text) {
        StringBuilder out = new StringBuilder(text.length() + 16);
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c < 0x80) {
                out.append(c);
            } else {
                out.append(String.format("%%u%04X", (int) c));
            }
        }
        return out.toString();
    }

    /**
     * 6.3GA 适配：JDK 8 没有 {@code InputStream#readAllBytes()}（JDK 9+），
     * 这里用缓冲区手动读取。
     */
    private static String readStream(java.io.InputStream in) throws java.io.IOException {
        if (in == null) {
            return "";
        }
        java.io.ByteArrayOutputStream buffer = new java.io.ByteArrayOutputStream();
        byte[] chunk = new byte[8192];
        int read;
        while ((read = in.read(chunk)) != -1) {
            buffer.write(chunk, 0, read);
        }
        return new String(buffer.toByteArray(), java.nio.charset.StandardCharsets.UTF_8);
    }

}
