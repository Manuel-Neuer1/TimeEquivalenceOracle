package sqlancer.sqlite3.oracle;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;
import sqlancer.ComparatorHelper;
import sqlancer.IgnoreMeException;
import sqlancer.Randomly;
import sqlancer.common.oracle.TestOracle;
import sqlancer.common.query.ExpectedErrors;
import sqlancer.sqlite3.SQLite3Errors;
import sqlancer.sqlite3.SQLite3GlobalState;
import sqlancer.sqlite3.SQLite3Visitor;
import sqlancer.sqlite3.ast.SQLite3Aggregate;
import sqlancer.sqlite3.ast.SQLite3Case;
import sqlancer.sqlite3.ast.SQLite3Case.SQLite3CaseWithBaseExpression;
import sqlancer.sqlite3.ast.SQLite3Case.SQLite3CaseWithoutBaseExpression;
import sqlancer.sqlite3.ast.SQLite3Constant;
import sqlancer.sqlite3.ast.SQLite3Expression;
import sqlancer.sqlite3.ast.SQLite3Expression.BetweenOperation;
import sqlancer.sqlite3.ast.SQLite3Expression.BinaryComparisonOperation;
import sqlancer.sqlite3.ast.SQLite3Expression.Cast;
import sqlancer.sqlite3.ast.SQLite3Expression.CollateOperation;
import sqlancer.sqlite3.ast.SQLite3Expression.Function;
import sqlancer.sqlite3.ast.SQLite3Expression.InOperation;
import sqlancer.sqlite3.ast.SQLite3Expression.Join;
import sqlancer.sqlite3.ast.SQLite3Expression.MatchOperation;
import sqlancer.sqlite3.ast.SQLite3Expression.SQLite3Alias;
import sqlancer.sqlite3.ast.SQLite3Expression.SQLite3ColumnName;
import sqlancer.sqlite3.ast.SQLite3Expression.SQLite3Distinct;
import sqlancer.sqlite3.ast.SQLite3Expression.SQLite3Exist;
import sqlancer.sqlite3.ast.SQLite3Expression.SQLite3OrderingTerm;
import sqlancer.sqlite3.ast.SQLite3Expression.SQLite3PostfixText;
import sqlancer.sqlite3.ast.SQLite3Expression.SQLite3PostfixUnaryOperation;
import sqlancer.sqlite3.ast.SQLite3Expression.SQLite3TableReference;
import sqlancer.sqlite3.ast.SQLite3Expression.SQLite3Text;
import sqlancer.sqlite3.ast.SQLite3Expression.Sqlite3BinaryOperation;
import sqlancer.sqlite3.ast.SQLite3Expression.Subquery;
import sqlancer.sqlite3.ast.SQLite3RowValueExpression;
import sqlancer.sqlite3.ast.SQLite3Select;
import sqlancer.sqlite3.ast.SQLite3UnaryOperation;
import sqlancer.sqlite3.ast.SQLite3WindowFunction;
import sqlancer.sqlite3.ast.SQLite3WindowFunctionExpression;
import sqlancer.sqlite3.gen.SQLite3Common;
import sqlancer.sqlite3.gen.SQLite3ExpressionGenerator;
import sqlancer.sqlite3.schema.SQLite3Schema;
import sqlancer.sqlite3.schema.SQLite3Schema.SQLite3Column;
import sqlancer.sqlite3.schema.SQLite3Schema.SQLite3Table;
import sqlancer.sqlite3.schema.SQLite3Schema.SQLite3Tables;
import sqlancer.sqlite3.ast.SQLite3Function;

public class SQLite3WhereEquivalenceOracle implements TestOracle<SQLite3GlobalState> {

    private final SQLite3GlobalState state;
    private final ExpectedErrors errors = new ExpectedErrors();

    public SQLite3WhereEquivalenceOracle(SQLite3GlobalState state) {
        this.state = state;
        SQLite3Errors.addExpectedExpressionErrors(errors);
        SQLite3Errors.addQueryErrors(errors);
    }

    @Override
    public void check() throws SQLException {
        if (Randomly.getBoolean() && false) {
            try {
                checkHavingEquivalence();
                return;
            } catch (IgnoreMeException ignored) {
                // fall back to WHERE equivalence
            }
        }
        checkWhereEquivalence();
    }

    private void checkWhereEquivalence() throws SQLException {
        SQLite3Schema s = state.getSchema();
        SQLite3Tables tables = s.getRandomTableNonEmptyTables();
        List<SQLite3Table> tableList = new ArrayList<>(tables.getTables());
        if (tableList.isEmpty()) {
            throw new IgnoreMeException();
        }
        List<SQLite3Column> columns = tables.getColumns();
        SQLite3ExpressionGenerator gen = new SQLite3ExpressionGenerator(state).setColumns(columns);

        SQLite3Expression predicate = generateCompoundPredicate(gen);
        String predicateString = SQLite3Visitor.asString(predicate);
        SQLite3Expression frozenPredicate = new SQLite3Text(predicateString, SQLite3Constant.createNullConstant());
        SQLite3Expression signatureExpr = buildSignatureExpression(columns, gen);
        SQLite3Select.SelectType selectType = chooseSelectType();

        List<Join> joinStatements = gen.getRandomJoinClauses(tableList);
        List<SQLite3Expression> tableRefs = SQLite3Common.getTableRefs(tableList, s);

        SQLite3Select base = new SQLite3Select();
        base.setSelectType(selectType);
        base.setFetchColumns(List.of(signatureExpr));
        base.setFromList(tableRefs);
        base.setJoinClauses(joinStatements.stream().collect(Collectors.toList()));
        base.setWhereClause(frozenPredicate);

        SQLite3Select inner = new SQLite3Select();
        inner.setSelectType(SQLite3Select.SelectType.ALL);
        inner.setFetchColumns(
                List.of(aliasExpression(signatureExpr, "ref0"), aliasExpression(frozenPredicate, "ref1")));
        inner.setFromList(tableRefs);
        inner.setJoinClauses(joinStatements.stream().collect(Collectors.toList()));

        String baseQuery = SQLite3Visitor.asString(base);
        String innerQuery = SQLite3Visitor.asString(inner);
        String movedQuery = "SELECT " + selectTypeToSql(selectType) + " ref0 FROM (" + innerQuery
                + " LIMIT -1 OFFSET 0 ) AS s WHERE ref1";

        List<String> baseResult = ComparatorHelper.getResultSetFirstColumnAsString(baseQuery, errors, state);
        List<String> movedResult = ComparatorHelper.getResultSetFirstColumnAsString(movedQuery, errors, state);
        ComparatorHelper.assumeResultSetsAreEqual(baseResult, movedResult, baseQuery, List.of(movedQuery), state);
    }

    private SQLite3Expression buildSignatureExpression(List<SQLite3Column> columns, SQLite3ExpressionGenerator gen) {
        if (columns.isEmpty()) {
            throw new IgnoreMeException();
        }
        StringBuilder sb = new StringBuilder();
        int parts = 0;
        for (int i = 0; i < columns.size(); i++) {
            SQLite3Column col = columns.get(i);
            if (parts > 0) {
                sb.append(" || '#' || ");
            }
            sb.append("quote(");
            sb.append(col.getFullQualifiedName());
            sb.append(")");
            parts++;
        }
        if (gen != null && Randomly.getBoolean()) {
            SQLite3Expression extra = generateSafeScalarExpression(gen);
            sb.append(" || '#' || ");
            sb.append("quote(");
            sb.append(SQLite3Visitor.asString(extra));
            sb.append(")");
        }
        return new SQLite3Text(sb.toString(), SQLite3Constant.createNullConstant());
    }

    private SQLite3Expression buildSignatureExpressionFromGroupBy(List<SQLite3Expression> groupByColumns,
            SQLite3Expression aggregateExpr) {
        StringBuilder sb = new StringBuilder();
        int parts = 0;
        for (SQLite3Expression expr : groupByColumns) {
            if (parts > 0) {
                sb.append(" || '#' || ");
            }
            sb.append("quote(");
            sb.append(SQLite3Visitor.asString(expr));
            sb.append(")");
            parts++;
        }
        if (aggregateExpr != null) {
            if (parts > 0) {
                sb.append(" || '#' || ");
            }
            sb.append("quote(");
            sb.append(SQLite3Visitor.asString(aggregateExpr));
            sb.append(")");
        }
        return new SQLite3Text(sb.toString(), SQLite3Constant.createNullConstant());
    }

    private void checkHavingEquivalence() throws SQLException {
        SQLite3Schema s = state.getSchema();
        SQLite3Tables tables = s.getRandomTableNonEmptyTables();
        List<SQLite3Table> tableList = new ArrayList<>(tables.getTables());
        if (tableList.isEmpty()) {
            throw new IgnoreMeException();
        }
        List<SQLite3Column> columns = tables.getColumns();
        if (columns.isEmpty()) {
            throw new IgnoreMeException();
        }
        List<SQLite3Expression> groupByColumns = Randomly.nonEmptySubset(columns).stream()
                .map(c -> new SQLite3ColumnName(c, null)).collect(Collectors.toList());
        SQLite3ExpressionGenerator gen = new SQLite3ExpressionGenerator(state).setColumns(columns);

        SQLite3Expression havingPredicate = generateSafeScalarHavingExpression(gen);
        SQLite3Expression wherePredicate = Randomly.getBoolean() ? generateCompoundPredicate(gen) : null;
        // SQLite3Expression aggregateExpr = gen.getAggregateFunction(false);
        SQLite3Expression signatureExpr = buildSignatureExpressionFromGroupBy(groupByColumns, null);
        SQLite3Select.SelectType selectType = chooseSelectType();

        List<Join> joinStatements = gen.getRandomJoinClauses(tableList);
        List<SQLite3Expression> tableRefs = SQLite3Common.getTableRefs(tableList, s);

        SQLite3Select base = new SQLite3Select();
        base.setSelectType(selectType);
        base.setFetchColumns(List.of(signatureExpr));
        base.setFromList(tableRefs);
        base.setJoinClauses(joinStatements.stream().collect(Collectors.toList()));
        base.setWhereClause(wherePredicate);
        base.setGroupByClause(groupByColumns);
        base.setHavingClause(havingPredicate);

        SQLite3Select inner = new SQLite3Select();
        inner.setSelectType(SQLite3Select.SelectType.ALL);
        inner.setFetchColumns(
                List.of(aliasExpression(signatureExpr, "ref0"), aliasExpression(havingPredicate, "ref1")));
        inner.setFromList(tableRefs);
        inner.setJoinClauses(joinStatements.stream().collect(Collectors.toList()));
        inner.setWhereClause(wherePredicate);
        inner.setGroupByClause(groupByColumns);

        String baseQuery = SQLite3Visitor.asString(base);
        String innerQuery = SQLite3Visitor.asString(inner);
        String movedQuery = "SELECT " + selectTypeToSql(selectType) + " ref0 FROM (" + innerQuery
                + " LIMIT -1 OFFSET 0 ) AS s WHERE ref1";

        List<String> baseResult = ComparatorHelper.getResultSetFirstColumnAsString(baseQuery, errors, state);
        List<String> movedResult = ComparatorHelper.getResultSetFirstColumnAsString(movedQuery, errors, state);
        ComparatorHelper.assumeResultSetsAreEqual(baseResult, movedResult, baseQuery, List.of(movedQuery), state);
    }

    private SQLite3Expression generateCompoundPredicate(SQLite3ExpressionGenerator gen) {
        int terms = Math.min(3, 1 + Randomly.smallNumber());
        SQLite3Expression predicate = null;
        for (int i = 0; i < terms; i++) {
            SQLite3Expression term = generateSafeScalarExpression(gen);
            if (Randomly.getBoolean()) {
                term = new SQLite3UnaryOperation(SQLite3UnaryOperation.UnaryOperator.NOT, term);
            }
            if (predicate == null) {
                predicate = term;
            } else {
                Sqlite3BinaryOperation.BinaryOperator op = Randomly.fromOptions(
                        Sqlite3BinaryOperation.BinaryOperator.AND, Sqlite3BinaryOperation.BinaryOperator.OR);
                predicate = new Sqlite3BinaryOperation(predicate, term, op);
            }
        }
        return predicate == null ? generateSafeScalarExpression(gen) : predicate;
    }

    private SQLite3Expression generateSafeScalarExpression(SQLite3ExpressionGenerator gen) {
        for (int i = 0; i < 100; i++) {
            SQLite3Expression expr = gen.generateExpression();
            if (isSafeScalar(expr)) {
                return expr;
            }
        }
        throw new IgnoreMeException();
    }

    private SQLite3Expression generateSafeScalarHavingExpression(SQLite3ExpressionGenerator gen) {
        for (int i = 0; i < 100; i++) {
            SQLite3Expression expr = gen.getHavingClause();
            if (isSafeScalar(expr)) {
                return expr;
            }
        }
        throw new IgnoreMeException();
    }

    private boolean isSafeScalar(SQLite3Expression expr) {
        return expr != null && !containsForbiddenExpression(expr);
    }

    private boolean containsForbiddenExpression(SQLite3Expression expr) {
        if (expr == null) {
            return false;
        }
        if (expr instanceof SQLite3WindowFunction || expr instanceof SQLite3WindowFunctionExpression) {
            return true;
        }
        if (expr instanceof MatchOperation) {
            return true;
        }
        if (expr instanceof Function) {
            Function func = (Function) expr;
            if (isNonDeterministicFunction(func.getName())) {
                return true;
            }
            for (SQLite3Expression e : func.getArguments()) {
                if (containsForbiddenExpression(e)) {
                    return true;
                }
            }
            return false;
        }
        if (expr instanceof SQLite3Function) {
            SQLite3Function func = (SQLite3Function) expr;
            if (isNonDeterministicFunction(func.getFunc().name())) {
                return true;
            }
            for (SQLite3Expression e : func.getArgs()) {
                if (containsForbiddenExpression(e)) {
                    return true;
                }
            }
            return false;
        }
        if (expr instanceof SQLite3UnaryOperation) {
            return containsForbiddenExpression(((SQLite3UnaryOperation) expr).getExpression());
        }
        if (expr instanceof SQLite3PostfixUnaryOperation) {
            return containsForbiddenExpression(((SQLite3PostfixUnaryOperation) expr).getExpression());
        }
        if (expr instanceof Sqlite3BinaryOperation) {
            Sqlite3BinaryOperation op = (Sqlite3BinaryOperation) expr;
            return containsForbiddenExpression(op.getLeft()) || containsForbiddenExpression(op.getRight());
        }
        if (expr instanceof BinaryComparisonOperation) {
            BinaryComparisonOperation op = (BinaryComparisonOperation) expr;
            return containsForbiddenExpression(op.getLeft()) || containsForbiddenExpression(op.getRight());
        }
        if (expr instanceof BetweenOperation) {
            BetweenOperation op = (BetweenOperation) expr;
            return containsForbiddenExpression(op.getExpression()) || containsForbiddenExpression(op.getLeft())
                    || containsForbiddenExpression(op.getRight());
        }
        if (expr instanceof InOperation) {
            InOperation op = (InOperation) expr;
            if (containsForbiddenExpression(op.getLeft())) {
                return true;
            }
            if (op.getRightSelect() != null && containsForbiddenExpression(op.getRightSelect())) {
                return true;
            }
            if (op.getRightExpressionList() != null) {
                for (SQLite3Expression e : op.getRightExpressionList()) {
                    if (containsForbiddenExpression(e)) {
                        return true;
                    }
                }
            }
            return false;
        }
        if (expr instanceof CollateOperation) {
            return containsForbiddenExpression(((CollateOperation) expr).getExpression());
        }
        if (expr instanceof Cast) {
            return containsForbiddenExpression(((Cast) expr).getExpression());
        }
        if (expr instanceof SQLite3Distinct) {
            return containsForbiddenExpression(((SQLite3Distinct) expr).getExpression());
        }
        if (expr instanceof SQLite3CaseWithoutBaseExpression) {
            SQLite3CaseWithoutBaseExpression op = (SQLite3CaseWithoutBaseExpression) expr;
            for (SQLite3Case.CasePair pair : op.getPairs()) {
                if (containsForbiddenExpression(pair.getCond()) || containsForbiddenExpression(pair.getThen())) {
                    return true;
                }
            }
            return op.getElseExpr() != null && containsForbiddenExpression(op.getElseExpr());
        }
        if (expr instanceof SQLite3CaseWithBaseExpression) {
            SQLite3CaseWithBaseExpression op = (SQLite3CaseWithBaseExpression) expr;
            if (containsForbiddenExpression(op.getBaseExpr())) {
                return true;
            }
            for (SQLite3Case.CasePair pair : op.getPairs()) {
                if (containsForbiddenExpression(pair.getCond()) || containsForbiddenExpression(pair.getThen())) {
                    return true;
                }
            }
            return op.getElseExpr() != null && containsForbiddenExpression(op.getElseExpr());
        }
        if (expr instanceof SQLite3PostfixText) {
            SQLite3PostfixText op = (SQLite3PostfixText) expr;
            return containsForbiddenExpression(op.getExpression());
        }
        if (expr instanceof SQLite3Aggregate) {
            SQLite3Aggregate op = (SQLite3Aggregate) expr;
            if (op.getExpr() != null) {
                for (SQLite3Expression e : op.getExpr()) {
                    if (containsForbiddenExpression(e)) {
                        return true;
                    }
                }
            }
            return false;
        }
        if (expr instanceof SQLite3Alias) {
            SQLite3Alias op = (SQLite3Alias) expr;
            return containsForbiddenExpression(op.getOriginalExpression())
                    || containsForbiddenExpression(op.getAliasExpression());
        }
        if (expr instanceof SQLite3Exist) {
            return containsForbiddenExpression(((SQLite3Exist) expr).getExpression());
        }
        if (expr instanceof SQLite3OrderingTerm) {
            return containsForbiddenExpression(((SQLite3OrderingTerm) expr).getExpression());
        }
        if (expr instanceof SQLite3RowValueExpression) {
            SQLite3RowValueExpression op = (SQLite3RowValueExpression) expr;
            if (op.getExpressions() != null) {
                for (SQLite3Expression e : op.getExpressions()) {
                    if (containsForbiddenExpression(e)) {
                        return true;
                    }
                }
            }
            return false;
        }
        if (expr instanceof SQLite3Select) {
            SQLite3Select select = (SQLite3Select) expr;
            if (select.getWithClause() != null && containsForbiddenExpression(select.getWithClause())) {
                return true;
            }
            if (select.getFetchColumns() != null) {
                for (SQLite3Expression e : select.getFetchColumns()) {
                    if (containsForbiddenExpression(e)) {
                        return true;
                    }
                }
            }
            if (select.getFromList() != null) {
                for (SQLite3Expression e : select.getFromList()) {
                    if (containsForbiddenExpression(e)) {
                        return true;
                    }
                }
            }
            if (select.getJoinClauses() != null) {
                for (Join join : select.getJoinClauses()) {
                    if (containsForbiddenExpression(join)) {
                        return true;
                    }
                }
            }
            if (containsForbiddenExpression(select.getWhereClause())) {
                return true;
            }
            if (select.getGroupByClause() != null) {
                for (SQLite3Expression e : select.getGroupByClause()) {
                    if (containsForbiddenExpression(e)) {
                        return true;
                    }
                }
            }
            if (containsForbiddenExpression(select.getHavingClause())) {
                return true;
            }
            if (select.getOrderByClauses() != null) {
                for (SQLite3Expression e : select.getOrderByClauses()) {
                    if (containsForbiddenExpression(e)) {
                        return true;
                    }
                }
            }
            if (containsForbiddenExpression(select.getLimitClause())) {
                return true;
            }
            return containsForbiddenExpression(select.getOffsetClause());
        }
        if (expr instanceof Join) {
            Join join = (Join) expr;
            return containsForbiddenExpression(join.getOnClause());
        }
        if (expr instanceof SQLite3Expression.SQLite3WithClause) {
            SQLite3Expression.SQLite3WithClause withClause = (SQLite3Expression.SQLite3WithClause) expr;
            return containsForbiddenExpression(withClause.getLeft())
                    || containsForbiddenExpression(withClause.getRight());
        }
        if (expr instanceof SQLite3Expression.SQLite3ExpressionBag) {
            return containsForbiddenExpression(((SQLite3Expression.SQLite3ExpressionBag) expr).getInnerExpr());
        }
        if (expr instanceof SQLite3Expression.SQLite3Typeof) {
            return containsForbiddenExpression(((SQLite3Expression.SQLite3Typeof) expr).getInnerExpr());
        }
        return false;
    }

    private boolean isNonDeterministicFunction(String name) {
        if (name == null) {
            return false;
        }
        String normalized = name.trim().toUpperCase();
        switch (normalized) {
            case "RANDOM":
            case "RANDOMBLOB":
            case "NEWID":
            case "CHANGES":
            case "LAST_INSERT_ROWID":
            case "LOAD_EXTENSION":
            case "SQLITE_COMPILEOPTION_GET":
            case "SQLITE_COMPILEOPTION_USED":
            case "SQLITE_SOURCE_ID":
            case "SQLITE_VERSION":
            case "TOTAL_CHANGES":
                return true;
            default:
                return false;
        }
    }

    private SQLite3Expression aliasExpression(SQLite3Expression expr, String alias) {
        return new SQLite3Alias(expr, new SQLite3Text(alias, SQLite3Constant.createNullConstant()));
    }

    private SQLite3Select.SelectType chooseSelectType() {
        return Randomly.fromOptions(SQLite3Select.SelectType.values());
    }

    private String selectTypeToSql(SQLite3Select.SelectType selectType) {
        switch (selectType) {
            case DISTINCT:
                return "DISTINCT";
            case ALL:
                return "ALL";
            default:
                throw new AssertionError(selectType);
        }
    }
}
