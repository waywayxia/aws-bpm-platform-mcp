"""Responsibility grid for the durable plan. The form pickers assist entry only."""
from budget_7 import A, B, require


def configure(spec):
    spec["roster"] = True
    models = spec["models"]
    bo = models["bo"]["content"]
    form = models["form"]["content"]
    columns = [
        dict(name=k, title=v, type="TEXT")
        for k, v in [
            ("SCOPE_KEY", "范围编码"),
            ("SCOPE_TITLE", "范围名称"),
            ("RESP_DEPT", "部门ID（空取负责人主部门）"),
            ("OWNER_UID", "负责人账号"),
            ("CHECK_UID", "复核人账号"),
        ]
    ]
    roster = dict(
        type="BO",
        content=dict(
            appId=spec["appId"],
            categoryName=spec["name"],
            title=spec["name"] + "责任清单",
            name=bo["name"][:-1] + "S",
            fields=columns,
        ),
    )
    spec["models"] = {"roster": roster, **models}
    for target in (bo, form):
        target["fields"] = [f for f in target["fields"] if f["name"] != "SCOPES"]
    models["ledger"]["content"]["columns"].remove("SCOPES")
    for field, title, kind in [
        ("PICK_DEPT", "责任部门", "dept"),
        ("PICK_OWNER", "负责人", "user"),
        ("PICK_CHECK", "复核人", "user"),
        ("PICK_CODE", "填入已有范围编码后移出焦点", None),
    ]:
        col = dict(name=field, title=title, type="TEXT")
        bo["fields"].append(col)
        form["fields"].append(dict(col, addressPicker=dict(type=kind)) if kind else col)
    form["grids"] = [dict(title="责任清单", boModelId="${roster.id}", fields=columns)]
    form["scripts"] = [
        dict(
            id="assign-scope",
            name="按编码填入责任行",
            target=dict(type="FIELD", fieldName="PICK_CODE"),
            action="blur",
            code="""
const code=String(this.ui('PICK_CODE').getVal()||'').trim();
if (!code) return;
const grid=this.grid('@ROSTER_TABLE@');
const rows=grid.getData().filter(x=>x.SCOPE_KEY===code);
const values=['PICK_DEPT','PICK_OWNER','PICK_CHECK'].map(k=>this.ui(k).getVal());
if(rows.length!==1 || values.some(v=>typeof v!=='string'||!v) || values[1]===values[2]) {
  this.feedback.warning('请先新增唯一范围行，选择部门及不同的负责人和复核人');return;
}
const row=grid.row(rows[0].ID);
['RESP_DEPT','OWNER_UID','CHECK_UID'].forEach((key,i)=>row.setValue(values[i],key));
this.ui('PICK_CODE').setVal('',undefined,false,false);
""",
        )
    ]
    for task in models["process"]["content"]["tasks"]:
        if "formPermissions" in task:
            edit = not task["formPermissions"]["readonly"]
            task["formPermissions"]["grids"] = [dict(boName="${roster.name}", add=edit, remove=edit)]


def records(scopes, users):
    return [
        dict(
            SCOPE_KEY=r["code"],
            SCOPE_TITLE=r["name"],
            OWNER_UID=users[r["owner"]],
            CHECK_UID=users[B if r["owner"] == A else A],
        )
        for r in scopes
    ]


def java_source(filename, text):
    if filename not in ("BudgetRollup.java.in", "BudgetRepair.java.in"):
        return text
    if filename == "BudgetRepair.java.in":
        require(text.count('row.getString("SCOPES")') == 1, "ROSTER_TEMPLATE_CHANGED")
        return text.replace('row.getString("SCOPES")', "BudgetRollup.frozen(id)")
    start = text.index("    static Map<String,Scope> parse(")
    end = text.index("    static BO plan(", start)
    text = (
        text[:start]
        + """    static String live(String id){return PlanRoster.read(CFG.getProperty("roster.name"),id,A);}
    static String frozen(String id){
        String current=live(id);
        check(current.equals(SDK.getProcessAPI().getVariable(id,"BP_MANIFEST")),"责任清单已变化");
        return current;
    }
    static Map<String,Scope> parse(String manifest){
        var scopes=new LinkedHashMap<String,Scope>();
        for(String token:manifest.split(",",-1)){
            var p=token.split(":",-1);
            check(p.length==5 && !scopes.containsKey(p[0]),"责任行格式错误");
            scopes.put(p[0],new Scope(p[0],p[1],p[2],p[3]));
        }
        return scopes;
    }
"""
        + text[end:]
    )
    text = (
        text.replace(
            'for(var s:parse(row.getString("SCOPES")).values())',
            """String selected=live(current.getId());
            for(var s:parse(selected).values())""",
        )
        .replace(
            '"负责人无启动权限");',
            """"负责人无启动权限");
            SDK.getProcessAPI().setVariable(current.getId(),"BP_MANIFEST",selected);""",
        )
        .replace('parse(row.getString("SCOPES")).get', "parse(frozen(p[1])).get")
        .replace('String manifest=row.getString("SCOPES");', "String manifest=frozen(id);")
    )
    require('"SCOPES"' not in text and '"BP_MANIFEST",selected' in text, "ROSTER_TEMPLATE_CHANGED")
    return text


def matches(snapshot, expected):
    parts = [s.split(":") for s in snapshot.split(",")]
    return (
        len(parts) == len(expected)
        and all(len(x) == 5 and x[-1] for x in parts)
        and [x[:4] for x in parts]
        == sorted(
            [[r[k] for k in ("SCOPE_KEY", "SCOPE_TITLE", "OWNER_UID", "CHECK_UID")] for r in expected]
        )
    )


async def grid(p, call, tid, expected, write):
    params = dict(taskInstanceId=tid, boName=p.state["models"]["roster"]["name"])

    async def read():
        page = await call("form.grid.list", **params)
        require(
            page["canAdd"] == page["canRemove"] == write and page["total"] == len(page["items"]),
            "ROSTER_ACCESS",
        )
        return page["items"]

    if write:
        require(not await read(), "ROSTER_NOT_EMPTY")
        p.begin("roster.save")
        for row in expected:
            out = await call("form.grid.save", **params, values=row)
            require(out["saved"] and out["created"], "ROSTER_SAVE")
        if len(expected) < 8:
            extra = dict(
                expected[0],
                SCOPE_KEY=next(
                    "TMP" + str(k)
                    for k in range(9)
                    if all(x["SCOPE_KEY"] != "TMP" + str(k) for x in expected)
                ),
            )
            out = await call("form.grid.save", **params, values=extra)
            require(out["saved"] and out["created"], "ROSTER_SAVE")
            removed = await call(
                "form.grid.remove",
                **params,
                rowId=out["rowId"],
                revision=out["revision"],
                confirm="REMOVE_ROW"
            )
            require(removed["removed"], "ROSTER_REMOVE")
    rows = await read()
    require(
        len(rows) == len(expected)
        and all(
            any(
                all(item["values"].get(k) == v for k, v in r.items()) and item["editable"] == write
                for item in rows
            )
            for r in expected
        ),
        "ROSTER_READBACK",
    )
    if write:
        p.finish()
