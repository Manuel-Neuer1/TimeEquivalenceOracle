package sqlancer.postgres.oracle;

import java.sql.SQLException;
import java.util.List;
import java.util.stream.Collectors;

import sqlancer.ComparatorHelper;
import sqlancer.IgnoreMeException;
import sqlancer.Randomly;
import sqlancer.common.oracle.TestOracle;
import sqlancer.common.query.ExpectedErrors;
import sqlancer.postgres.PostgresGlobalState;
import sqlancer.postgres.PostgresSchema.PostgresColumn;
import sqlancer.postgres.PostgresSchema.PostgresDataType;
import sqlancer.postgres.PostgresSchema.PostgresTable;
import sqlancer.postgres.PostgresSchema.PostgresTables;
import sqlancer.postgres.PostgresVisitor;
import sqlancer.postgres.gen.PostgresCommon;
import sqlancer.postgres.gen.PostgresExpressionGenerator;
import sqlancer.postgres.ast.PostgresAggregate;
import sqlancer.postgres.ast.PostgresBetweenOperation;
import sqlancer.postgres.ast.PostgresBinaryArithmeticOperation;
import sqlancer.postgres.ast.PostgresBinaryBitOperation;
import sqlancer.postgres.ast.PostgresBinaryComparisonOperation;
import sqlancer.postgres.ast.PostgresBinaryLogicalOperation;
import sqlancer.postgres.ast.PostgresBinaryRangeOperation;
import sqlancer.postgres.ast.PostgresCastOperation;
import sqlancer.postgres.ast.PostgresCollate;
import sqlancer.postgres.ast.PostgresColumnReference;
import sqlancer.postgres.ast.PostgresColumnValue;
import sqlancer.postgres.ast.PostgresConcatOperation;
import sqlancer.postgres.ast.PostgresConstant;
import sqlancer.postgres.ast.PostgresExpression;
import sqlancer.postgres.ast.PostgresFunction;
import sqlancer.postgres.ast.PostgresInOperation;
import sqlancer.postgres.ast.PostgresJoin;
import sqlancer.postgres.ast.PostgresLikeOperation;
import sqlancer.postgres.ast.PostgresOrderByTerm;
import sqlancer.postgres.ast.PostgresPOSIXRegularExpression;
import sqlancer.postgres.ast.PostgresPostfixOperation;
import sqlancer.postgres.ast.PostgresPostfixText;
import sqlancer.postgres.ast.PostgresPrefixOperation;
import sqlancer.postgres.ast.PostgresSelect;
import sqlancer.postgres.ast.PostgresSimilarTo;
import sqlancer.postgres.ast.PostgresTableReference;
import sqlancer.postgres.ast.PostgresWindowFunction;

public class PostgresTimeEquivalenceOracle implements TestOracle<PostgresGlobalState> {

    private enum Rule {
        WHERE_TO_SUBQUERY, EXISTS_TO_SUBQUERY, HAVING_TO_SUBQUERY
    }

    private final PostgresGlobalState state;
    private final ExpectedErrors errors = new ExpectedErrors();

    public PostgresTimeEquivalenceOracle(PostgresGlobalState state) {
        this.state = state;
        PostgresCommon.addCommonExpressionErrors(errors);
        PostgresCommon.addCommonFetchErrors(errors);
        errors.add("syntax error at or near \"MATERIALIZED\"");
    }

    @Override
    public void check() throws SQLException {
        PostgresTables tables = state.getSchema().getRandomTableNonEmptyTables();
        List<PostgresTable> tableList = tables.getTables();
        if (tableList.isEmpty()) {
            throw new IgnoreMeException();
        }
        List<PostgresColumn> columns = tables.getColumns();
        PostgresExpressionGenerator gen = new PostgresExpressionGenerator(state).setColumns(columns);

        Rule rule = Randomly.fromOptions(Rule.values());
        switch (rule) {
        case WHERE_TO_SUBQUERY:
            checkWhereToSubquery(gen, tableList, columns);
            break;
        case EXISTS_TO_SUBQUERY:
            checkExistsToSubquery(tableList);
            break;
        case HAVING_TO_SUBQUERY:
            checkHavingToSubquery(tableList, columns);
            break;
        default:
            throw new AssertionError(rule);
        }
    }

    private void checkWhereToSubquery(PostgresExpressionGenerator gen, List<PostgresTable> tables,
            List<PostgresColumn> columns) throws SQLException {
        PostgresExpression predicate = generateCompoundPredicate(gen);
        String predicateString = PostgresVisitor.asString(predicate);
        String signatureExpr = buildSignatureExpression(columns, gen);
        String fromClause = buildFromClause(tables);

        String baseQuery = "SELECT " + signatureExpr + " FROM " + fromClause + " WHERE " + predicateString;
        String innerQuery = "SELECT " + signatureExpr + " AS ref0, (" + predicateString + ") AS ref1 FROM "
                + fromClause;
        String movedQuery = "SELECT ref0 FROM (" + innerQuery + ") AS s WHERE ref1";

        List<String> baseResult = ComparatorHelper.getResultSetFirstColumnAsString(baseQuery, errors, state);
        List<String> movedResult = ComparatorHelper.getResultSetFirstColumnAsString(movedQuery, errors, state);
        ComparatorHelper.assumeResultSetsAreEqual(baseResult, movedResult, baseQuery, List.of(movedQuery), state);
    }

    private void checkExistsToSubquery(List<PostgresTable> outerTables) throws SQLException {
        List<PostgresColumn> outerColumns = outerTables.stream().flatMap(t -> t.getColumns().stream())
                .collect(Collectors.toList());
        if (outerColumns.isEmpty()) {
            throw new IgnoreMeException();
        }

        List<PostgresTable> innerTables = Randomly.nonEmptySubset(state.getSchema().getDatabaseTables());
        List<PostgresColumn> innerColumns = innerTables.stream().flatMap(t -> t.getColumns().stream())
                .collect(Collectors.toList());
        PostgresExpressionGenerator innerGen = new PostgresExpressionGenerator(state).setColumns(innerColumns);
        PostgresExpression innerPredicate = generateSafeScalarExpression(innerGen);

        String innerFrom = buildFromClause(innerTables);
        String innerPredicateString = PostgresVisitor.asString(innerPredicate);
        String existsString = "EXISTS (SELECT 1 FROM " + innerFrom + " WHERE " + innerPredicateString + ")";

        String signatureExpr = buildSignatureExpression(outerColumns,
                new PostgresExpressionGenerator(state).setColumns(outerColumns));
        String outerFrom = buildFromClause(outerTables);

        PostgresExpression outerPredicate = Randomly.getBoolean() ? generateCompoundPredicate(
                new PostgresExpressionGenerator(state).setColumns(outerColumns)) : null;
        String outerPredicateString = null;
        if (outerPredicate != null) {
            outerPredicateString = PostgresVisitor.asString(outerPredicate);
        }

        String baseQuery;
        if (outerPredicate == null) {
            baseQuery = "SELECT " + signatureExpr + " FROM " + outerFrom + " WHERE " + existsString;
        } else {
            baseQuery = "SELECT " + signatureExpr + " FROM " + outerFrom + " WHERE (" + existsString
                    + ") AND (" + outerPredicateString + ")";
        }

        String innerQuery;
        if (outerPredicate == null) {
            innerQuery = "SELECT " + signatureExpr + " AS ref0, (" + existsString + ") AS ref1 FROM " + outerFrom;
        } else {
            innerQuery = "SELECT " + signatureExpr + " AS ref0, (" + existsString + ") AS ref1, ("
                    + outerPredicateString + ") AS ref2 FROM " + outerFrom;
        }

        String movedQuery;
        if (outerPredicate == null) {
            movedQuery = "SELECT ref0 FROM (" + innerQuery + ") AS s WHERE ref1";
        } else {
            movedQuery = "SELECT ref0 FROM (" + innerQuery + ") AS s WHERE ref1 AND ref2";
        }

        List<String> baseResult = ComparatorHelper.getResultSetFirstColumnAsString(baseQuery, errors, state);
        List<String> movedResult = ComparatorHelper.getResultSetFirstColumnAsString(movedQuery, errors, state);
        ComparatorHelper.assumeResultSetsAreEqual(baseResult, movedResult, baseQuery, List.of(movedQuery), state);
    }

    private void checkHavingToSubquery(List<PostgresTable> tables, List<PostgresColumn> columns) throws SQLException {
        if (columns.isEmpty()) {
            throw new IgnoreMeException();
        }
        List<PostgresColumn> groupByColumns = Randomly.nonEmptySubset(columns);
        PostgresExpressionGenerator havingGen = new PostgresExpressionGenerator(state).setColumns(groupByColumns)
                .allowAggregates(true);
        PostgresExpression havingPredicate = havingGen.generateExpression(PostgresDataType.BOOLEAN);
        String havingString = PostgresVisitor.asString(havingPredicate);

        PostgresExpressionGenerator whereGen = new PostgresExpressionGenerator(state).setColumns(columns);
        PostgresExpression wherePredicate = Randomly.getBoolean() ? generateCompoundPredicate(whereGen) : null;
        String whereString = wherePredicate == null ? null : PostgresVisitor.asString(wherePredicate);

        String signatureExpr = buildSignatureExpression(columns, whereGen);
        String fromClause = buildFromClause(tables);
        String groupByClause = groupByColumns.stream().map(PostgresColumn::getFullQualifiedName)
                .collect(Collectors.joining(", "));

        String baseQuery = "SELECT " + signatureExpr + " FROM " + fromClause
                + (whereString == null ? "" : " WHERE " + whereString) + " GROUP BY " + groupByClause + " HAVING "
                + havingString;

        String innerQuery = "SELECT " + signatureExpr + " AS ref0, (" + havingString + ") AS ref1 FROM " + fromClause
                + (whereString == null ? "" : " WHERE " + whereString) + " GROUP BY " + groupByClause;

        String movedQuery = "SELECT ref0 FROM (" + innerQuery + ") AS s WHERE ref1";

        List<String> baseResult = ComparatorHelper.getResultSetFirstColumnAsString(baseQuery, errors, state);
        List<String> movedResult = ComparatorHelper.getResultSetFirstColumnAsString(movedQuery, errors, state);
        ComparatorHelper.assumeResultSetsAreEqual(baseResult, movedResult, baseQuery, List.of(movedQuery), state);
    }

    private String buildSignatureExpression(List<PostgresColumn> columns, PostgresExpressionGenerator gen) {
        if (columns.isEmpty()) {
            throw new IgnoreMeException();
        }
        StringBuilder sb = new StringBuilder();
        int parts = 0;
        for (int i = 0; i < columns.size(); i++) {
            PostgresColumn col = columns.get(i);
            if (parts > 0) {
                sb.append(" || '#' || ");
            }
            sb.append("quote_nullable(");
            sb.append(col.getFullQualifiedName());
            sb.append(")");
            parts++;
        }
        if (gen != null && Randomly.getBoolean()) {
            PostgresExpression extra = generateSafeScalarExpression(gen);
            sb.append(" || '#' || ");
            sb.append("quote_nullable(");
            sb.append(PostgresVisitor.asString(extra));
            sb.append(")");
        }
        return sb.toString();
    }

    private String buildFromClause(List<PostgresTable> tables) {
        return tables.stream().map(PostgresTable::getName).collect(Collectors.joining(", "));
    }

    private PostgresExpression generateCompoundPredicate(PostgresExpressionGenerator gen) {
        int terms = Math.min(3, 1 + Randomly.smallNumber());
        PostgresExpression predicate = null;
        for (int i = 0; i < terms; i++) {
            PostgresExpression term = generateSafeScalarExpression(gen);
            if (Randomly.getBoolean()) {
                term = new PostgresPrefixOperation(term, PostgresPrefixOperation.PrefixOperator.NOT);
            }
            if (predicate == null) {
                predicate = term;
            } else {
                PostgresBinaryLogicalOperation.BinaryLogicalOperator op = Randomly
                        .fromOptions(PostgresBinaryLogicalOperation.BinaryLogicalOperator.AND,
                                PostgresBinaryLogicalOperation.BinaryLogicalOperator.OR);
                predicate = new PostgresBinaryLogicalOperation(predicate, term, op);
            }
        }
        return predicate == null ? generateSafeScalarExpression(gen) : predicate;
    }

    private PostgresExpression generateSafeScalarExpression(PostgresExpressionGenerator gen) {
        for (int i = 0; i < 100; i++) {
            PostgresExpression expr = gen.generateExpression(PostgresDataType.BOOLEAN);
            if (isSafeScalar(expr)) {
                return expr;
            }
        }
        throw new IgnoreMeException();
    }

    private boolean isSafeScalar(PostgresExpression expr) {
        if (expr == null) {
            return false;
        }
        if (expr instanceof PostgresConstant || expr instanceof PostgresColumnReference
                || expr instanceof PostgresColumnValue) {
            return true;
        }
        if (expr instanceof PostgresPrefixOperation) {
            return isSafeScalar(((PostgresPrefixOperation) expr).getExpression());
        }
        if (expr instanceof PostgresPostfixOperation) {
            return isSafeScalar(((PostgresPostfixOperation) expr).getExpression());
        }
        if (expr instanceof PostgresBinaryLogicalOperation) {
            PostgresBinaryLogicalOperation op = (PostgresBinaryLogicalOperation) expr;
            return isSafeScalar(op.getLeft()) && isSafeScalar(op.getRight());
        }
        if (expr instanceof PostgresBinaryComparisonOperation) {
            PostgresBinaryComparisonOperation op = (PostgresBinaryComparisonOperation) expr;
            return isSafeScalar(op.getLeft()) && isSafeScalar(op.getRight());
        }
        if (expr instanceof PostgresBinaryArithmeticOperation) {
            PostgresBinaryArithmeticOperation op = (PostgresBinaryArithmeticOperation) expr;
            return isSafeScalar(op.getLeft()) && isSafeScalar(op.getRight());
        }
        if (expr instanceof PostgresBinaryBitOperation) {
            PostgresBinaryBitOperation op = (PostgresBinaryBitOperation) expr;
            return isSafeScalar(op.getLeft()) && isSafeScalar(op.getRight());
        }
        if (expr instanceof PostgresBinaryRangeOperation) {
            PostgresBinaryRangeOperation op = (PostgresBinaryRangeOperation) expr;
            return isSafeScalar(op.getLeft()) && isSafeScalar(op.getRight());
        }
        if (expr instanceof PostgresInOperation) {
            PostgresInOperation op = (PostgresInOperation) expr;
            if (!isSafeScalar(op.getExpr())) {
                return false;
            }
            for (PostgresExpression e : op.getListElements()) {
                if (!isSafeScalar(e)) {
                    return false;
                }
            }
            return true;
        }
        if (expr instanceof PostgresBetweenOperation) {
            PostgresBetweenOperation op = (PostgresBetweenOperation) expr;
            return isSafeScalar(op.getExpr()) && isSafeScalar(op.getLeft()) && isSafeScalar(op.getRight());
        }
        if (expr instanceof PostgresLikeOperation) {
            PostgresLikeOperation op = (PostgresLikeOperation) expr;
            return isSafeScalar(op.getLeft()) && isSafeScalar(op.getRight());
        }
        if (expr instanceof PostgresSimilarTo) {
            PostgresSimilarTo op = (PostgresSimilarTo) expr;
            return isSafeScalar(op.getString()) && isSafeScalar(op.getSimilarTo())
                    && (op.getEscapeCharacter() == null || isSafeScalar(op.getEscapeCharacter()));
        }
        if (expr instanceof PostgresPOSIXRegularExpression) {
            PostgresPOSIXRegularExpression op = (PostgresPOSIXRegularExpression) expr;
            return isSafeScalar(op.getString()) && isSafeScalar(op.getRegex());
        }
        if (expr instanceof PostgresFunction) {
            PostgresFunction func = (PostgresFunction) expr;
            for (PostgresExpression e : func.getArguments()) {
                if (!isSafeScalar(e)) {
                    return false;
                }
            }
            return true;
        }
        if (expr instanceof PostgresConcatOperation) {
            PostgresConcatOperation op = (PostgresConcatOperation) expr;
            return isSafeScalar(op.getLeft()) && isSafeScalar(op.getRight());
        }
        if (expr instanceof PostgresCollate) {
            return isSafeScalar(((PostgresCollate) expr).getExpr());
        }
        if (expr instanceof PostgresPostfixText) {
            return isSafeScalar(((PostgresPostfixText) expr).getExpr());
        }
        if (expr instanceof PostgresCastOperation) {
            return isSafeScalar(((PostgresCastOperation) expr).getExpression());
        }
        if (expr instanceof PostgresAggregate || expr instanceof PostgresSelect || expr instanceof PostgresJoin
                || expr instanceof PostgresTableReference || expr instanceof PostgresOrderByTerm
                || expr instanceof PostgresWindowFunction) {
            return false;
        }
        return false;
    }
}
