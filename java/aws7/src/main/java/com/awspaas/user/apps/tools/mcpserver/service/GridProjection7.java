package com.awspaas.user.apps.tools.mcpserver.service;

import com.alibaba.druid.sql.SQLUtils;
import com.alibaba.druid.sql.ast.SQLExpr;
import com.alibaba.druid.sql.dialect.mysql.visitor.MySqlASTVisitorAdapter;
import com.alibaba.druid.sql.ast.expr.*;
import com.alibaba.druid.sql.ast.statement.*;
import java.util.*;

/** Static direct columns only. No SQL execution, interpolation or external lookup. */
final class GridProjection7 {
    private GridProjection7() {}
    record Origin(String table, String field) {}
    record Projection(Map<String,Origin> columns, String starTable) {
        Origin lookup(String column) {
            String key=identifier(column);
            if (key==null) return null;
            return starTable==null ? columns.get(key) : new Origin(starTable,key);
        }
    }

    private static String identifier(String raw) {
        if (raw==null) return null;
        if (raw.length()>2 && raw.startsWith("`") && raw.endsWith("`")) raw=raw.substring(1,raw.length()-1);
        return raw.matches("[A-Za-z_][A-Za-z0-9_]{0,127}") ? raw.toUpperCase(Locale.ROOT) : null;
    }

    private static boolean tables(SQLTableSource node, Map<String,String> aliases, int depth) {
        if (depth>12 || aliases.size()>=12) return false;
        if (node instanceof SQLJoinTableSource join) {
            return join.getAlias()==null && tables(join.getLeft(),aliases,depth+1)
                    && tables(join.getRight(),aliases,depth+1);
        }
        if (!(node instanceof SQLExprTableSource source) || !(source.getExpr() instanceof SQLIdentifierExpr table)) return false;
        String name=identifier(table.getName()), alias=identifier(Objects.toString(source.getAlias(),name));
        return name!=null && name.startsWith("BO_") && alias!=null && aliases.putIfAbsent(alias,name)==null;
    }

    private static SQLSelectQueryBlock block(SQLSelect select) {
        if (select==null || select.getWithSubQuery()!=null || !(select.getQuery() instanceof SQLSelectQueryBlock q)
                || q.getGroupBy()!=null || q.getInto()!=null) return null;
        return q;
    }

    /** Count only complete formula literals in predicates. Unaccounted @ signs keep the grid native. */
    private static final class FilterFormulas extends MySqlASTVisitorAdapter {
        private int matched;

        @Override public boolean visit(SQLCharExpr literal) {
            String text=literal.getText();
            if ("@uid".equalsIgnoreCase(text) || "@departmentId()".equalsIgnoreCase(text)) matched++;
            return false;
        }
        // A subquery has its own projection, which is not a predicate of the current block.
        @Override public boolean visit(SQLSelect nested) { return false; }

        private void inspect(SQLExpr expr) {
            if (expr!=null) expr.accept(this);
        }
        private void joins(SQLTableSource from, int depth) {
            if (depth>12 || !(from instanceof SQLJoinTableSource join)) return;
            inspect(join.getCondition());
            joins(join.getLeft(),depth+1);
            joins(join.getRight(),depth+1);
        }
    }

    public static Projection project(String sql) {
        if (sql==null || sql.isBlank() || sql.length()>16384 || sql.contains("${")) return null;
        try {
            if (!(SQLUtils.parseSingleMysqlStatement(sql) instanceof SQLSelectStatement stmt)) return null;
            var q=block(stmt.getSelect());
            if (q==null || q.getSelectList().size()>256) return null;
            FilterFormulas filters=sql.indexOf('@')<0 ? null : new FilterFormulas();
            if (filters!=null) filters.inspect(q.getWhere());
            // A transparent wrapper makes projected aliases available to the platform's WHERE clause.
            if (q.getFrom() instanceof SQLSubqueryTableSource sub) {
                if (q.getSelectList().size()!=1 || !(q.getSelectList().get(0).getExpr() instanceof SQLAllColumnExpr)
                        || q.getSelectList().get(0).getAlias()!=null) return null;
                q=block(sub.getSelect());
                if (q==null || q.getSelectList().size()>256) return null;
                if (filters!=null) filters.inspect(q.getWhere());
            }
            Map<String,String> aliases=new HashMap<>();
            if (!tables(q.getFrom(),aliases,0)) return null;
            if (filters!=null) {
                filters.joins(q.getFrom(),0);
                if (filters.matched!=sql.chars().filter(c->c=='@').count()) return null;
            }
            Map<String,Origin> result=new LinkedHashMap<>();
            Set<String> seen=new HashSet<>();
            for (var item:q.getSelectList()) {
                var expr=item.getExpr();
                String table=null, field=null;
                if (expr instanceof SQLAllColumnExpr) {
                    if (aliases.size()!=1 || q.getSelectList().size()!=1 || item.getAlias()!=null) return null;
                    return new Projection(Map.of(),aliases.values().iterator().next());
                }
                if (expr instanceof SQLIdentifierExpr id) {
                    field=identifier(id.getName());
                    if (aliases.size()==1) table=aliases.values().iterator().next();
                } else if (expr instanceof SQLPropertyExpr property && property.getOwner() instanceof SQLIdentifierExpr owner) {
                    table=aliases.get(identifier(owner.getName()));
                    if ("*".equals(property.getName())) {
                        if (table==null || q.getSelectList().size()!=1 || item.getAlias()!=null) return null;
                        return new Projection(Map.of(),table);
                    }
                    field=identifier(property.getName());
                }
                String output=item.getAlias()==null ? field : identifier(item.getAlias());
                if (output==null) return null;
                // Count even an expression's alias: it can obscure a real projected column.
                if (!seen.add(output)) result.remove(output);
                else if (table!=null && field!=null) result.put(output,new Origin(table,field));
            }
            return result.isEmpty()?null:new Projection(Map.copyOf(result),null);
        } catch (RuntimeException unsupported) { return null; }
    }
}
