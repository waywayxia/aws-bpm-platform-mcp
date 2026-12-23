// Installed in a 6.3 PC form by GridMulti63. No session, SQL or lookup endpoint in the generated template.
function installGridMulti63(cfg) {
    var input = document.getElementById(cfg.field);
    if (!input || input.disabled || $('#readonly').val() === 'true') return;
    var root = window.mcpGridMulti63 = window.mcpGridMulti63 || {};
    var pending = [], busy = false, timer, seen, waiting = false;
    var grid = function () { return AWSGrid.getGrid(cfg.grid); };
    var status = $('<div role="status">').css({color:'#245d7c',padding:'4px 0'});
    $(input).closest('td').append(status);
    function finish(message, failed) {
        clearTimeout(timer);
        busy = waiting = false;
        pending = [];
        $(input).val('').prop('disabled',false);
        status.css('color',failed?'#a53123':'#245d7c').text(message);
    }
    function getRows() {
        var g=grid(), rows=g.awsGrid('getData'), page=g.awsGrid('option').pageModel;
        if (!Array.isArray(rows) || (page && (page.curPage>1 || page.totalPages>1 || page.totalRecords>rows.length))) {
            throw Error('请等待完整的单页明细加载。');
        }
        return rows;
    }
    function key(value) { return $.trim(value == null ? '' : String(value)); }
    function next() {
        if (!pending.length) {finish('已带入所选明细，已有记录保持不变。');return;}
        waiting=true;
        timer=setTimeout(function () {finish('新增行超时，请核对明细后重新选择。',true);},12000);
        AWSGrid.addRow(cfg.boId,cfg.grid);
    }
    function inserted(index) {
        if (!busy || !waiting) return;
        clearTimeout(timer);waiting=false;
        try {
            var item=pending.shift(), api=AWSGrid.getGridAPI(cfg.grid);
            $.each(cfg.columns,function (i,col) {
                if (col.target) api.setFieldValue(index,col.target,item[i]);
            });
            setTimeout(next,0);
        } catch (e) {finish('回填失败，请核对已新增行。',true);}
    }
    function apply(items) {
        try {
            var rows=getRows(), duplicate=0;
            seen={};
            $.each(rows,function (_,row) {
                var id=key(row[cfg.keyTarget]);
                if (id) seen['#'+id]=true;
            });
            $.each(items,function (_,values) {
                if (values.length!==cfg.columns.length) throw Error('选择数据格式不符，请检查字典列和分隔符。');
                var id=key(values[cfg.keyIndex]);
                if (!id) throw Error('唯一键不能为空。');
                if (seen['#'+id]) {duplicate++;return;}
                seen['#'+id]=true;
                $.each(cfg.columns,function (i,col) {
                    if (col.number && values[i]!=='' && !/^-?\d+(?:\.\d+)?$/.test(values[i])) throw Error('数值列格式不符。');
                });
                pending.push(values);
            });
            if (!pending.length) {finish(duplicate?'所选记录已存在，未重复添加。':'未选择记录。');return;}
            if (cfg.pageLimit>0 && rows.length+pending.length>cfg.pageLimit) throw Error('本次选择将超过子表单页容量。');
            if (pending.length>50) throw Error('每次最多带入 50 行。');
            next();
        } catch (e) {finish(e.message,true);}
    }
    function changed() {
        if (busy || !input.value || input.disabled) return;
        // The native dialog is still open during change. Snapshot the entire selection before it closes.
        var frame=document.getElementById('id-awsui-win-frm-2013-frm'+cfg.field);
        if (!frame || !frame.contentDocument) return;
        var doc=$(frame.contentDocument), items=[], byKey={}, invalid='';
        doc.find('input[name=multiChoice]').each(function () {
            var code=key(this.value), cells=$(this).closest('tr').children('td').slice(1), row=[], pos=0;
            if (!code || byKey['#'+code]) {invalid='候选编码为空或重复，请先核对目录。';return;}
            $.each(cfg.columns,function (i,col) {
                var value=col.hidden?'':cells.eq(pos++).text();
                if (i===cfg.keyIndex) {
                    if (!col.hidden && key(value)!==code) invalid='字典列顺序与回填映射不符。';
                    value=code;
                }
                row.push(value);
            });
            if (cells.length!==pos) invalid='字典显示列与配置不一致，请核对列设置。';
            byKey['#'+code]=row;
        });
        doc.find('#selectCondition .awsui-supertext-items').each(function () {
            var row=byKey['#'+key($(this).attr('value'))];
            if (row) items.push(row);
            else invalid='只支持当前页选行，请分次选择。';
        });
        busy=true;
        setTimeout(function () {
            $(input).prop('disabled',true);
            if (invalid) {finish(invalid,true);return;}
            if (!items.length) {finish('未读到原生字典选行，请检查组件版本。',true);return;}
            apply(items);
        },0);
    }
    if (!input.onchange) input.onchange=function () {};
    root[cfg.field]={changed:changed,inserted:inserted,save:function () {
        if (busy) {$.simpleAlert('正在回填明细，请稍候。','info');return false;}
        return true;
    }};
}
