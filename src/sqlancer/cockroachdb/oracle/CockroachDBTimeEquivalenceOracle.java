package sqlancer.cockroachdb.oracle;

import java.sql.SQLException;
import java.util.List;
import java.util.stream.Collectors;

import sqlancer.ComparatorHelper;
import sqlancer.IgnoreMeException;
import sqlancer.Randomly;
import sqlancer.cockroachdb.CockroachDBErrors;
import sqlancer.cockroachdb.CockroachDBProvider.CockroachDBGlobalState;
import sqlancer.cockroachdb.CockroachDBSchema.CockroachDBColumn;
import sqlancer.cockroachdb.CockroachDBSchema.CockroachDBDataType;
import sqlancer.cockroachdb.CockroachDBSchema.CockroachDBTable;
import sqlancer.cockroachdb.CockroachDBSchema.CockroachDBTables;
import sqlancer.cockroachdb.CockroachDBVisitor;
import sqlancer.cockroachdb.ast.CockroachDBAggregate;
import sqlancer.cockroachdb.ast.CockroachDBBetweenOperation;
import sqlancer.cockroachdb.ast.CockroachDBBinaryArithmeticOperation;
import sqlancer.cockroachdb.ast.CockroachDBBinaryComparisonOperator;
import sqlancer.cockroachdb.ast.CockroachDBBinaryLogicalOperation;
import sqlancer.cockroachdb.ast.CockroachDBCaseOperation;
import sqlancer.cockroachdb.ast.CockroachDBCast;
import sqlancer.cockroachdb.ast.CockroachDBCollate;
import sqlancer.cockroachdb.ast.CockroachDBColumnReference;
import sqlancer.cockroachdb.ast.CockroachDBConcatOperation;
import sqlancer.cockroachdb.ast.CockroachDBConstant;
import sqlancer.cockroachdb.ast.CockroachDBExpression;
import sqlancer.cockroachdb.ast.CockroachDBFunctionCall;
import sqlancer.cockroachdb.ast.CockroachDBInOperation;
import sqlancer.cockroachdb.ast.CockroachDBJoin;
import sqlancer.cockroachdb.ast.CockroachDBMultiValuedComparison;
import sqlancer.cockroachdb.ast.CockroachDBNotOperation;
import sqlancer.cockroachdb.ast.CockroachDBOrderingTerm;
import sqlancer.cockroachdb.ast.CockroachDBRegexOperation;
import sqlancer.cockroachdb.ast.CockroachDBSelect;
import sqlancer.cockroachdb.ast.CockroachDBTableReference;
import sqlancer.cockroachdb.ast.CockroachDBTypeAnnotation;
import sqlancer.cockroachdb.ast.CockroachDBUnaryPostfixOperation;
import sqlancer.cockroachdb.gen.CockroachDBExpressionGenerator;
import sqlancer.common.oracle.TestOracle;
import sqlancer.common.query.ExpectedErrors;

public class CockroachDBTimeEquivalenceOracle implements TestOracle<CockroachDBGlobalState> {

    private enum Rule {
        WHERE_TO_SUBQUERY, EXISTS_TO_SUBQUERY, HAVING_TO_SUBQUERY
    }

    private final CockroachDBGlobalState state;
    private final ExpectedErrors errors = new ExpectedErrors();

    public CockroachDBTimeEquivalenceOracle(CockroachDBGlobalState state) {
        this.state = state;
        CockroachDBErrors.addExpressionErrors(errors);
    }

    @Override
    public void check() throws SQLException {
        CockroachDBTables tables = state.getSchema().getRandomTableNonEmptyTables();
        List<CockroachDBTable> tableList = tables.getTables();
        if (tableList.isEmpty()) {
            throw new IgnoreMeException();
        }
        List<CockroachDBColumn> columns = tables.getColumns();
        CockroachDBExpressionGenerator gen = new CockroachDBExpressionGenerator(state).setColumns(columns);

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

    private void checkWhereToSubquery(CockroachDBExpressionGenerator gen, List<CockroachDBTable> tables,
            List<CockroachDBColumn> columns) throws SQLException {
        CockroachDBExpression predicate = generateCompoundPredicate(gen);
        String predicateString = CockroachDBVisitor.asString(predicate);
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

    private void checkExistsToSubquery(List<CockroachDBTable> outerTables) throws SQLException {
        List<CockroachDBColumn> outerColumns = outerTables.stream().flatMap(t -> t.getColumns().stream())
                .collect(Collectors.toList());
        if (outerColumns.isEmpty()) {
            throw new IgnoreMeException();
        }

        List<CockroachDBTable> innerTables = Randomly.nonEmptySubset(state.getSchema().getDatabaseTables());
        List<CockroachDBColumn> innerColumns = innerTables.stream().flatMap(t -> t.getColumns().stream())
                .collect(Collectors.toList());
        CockroachDBExpressionGenerator innerGen = new CockroachDBExpressionGenerator(state).setColumns(innerColumns);
        CockroachDBExpression innerPredicate = generateSafeScalarExpression(innerGen);

        String innerFrom = buildFromClause(innerTables);
        String innerPredicateString = CockroachDBVisitor.asString(innerPredicate);
        String existsString = "EXISTS (SELECT 1 FROM " + innerFrom + " WHERE " + innerPredicateString + ")";

        String signatureExpr = buildSignatureExpression(outerColumns,
                new CockroachDBExpressionGenerator(state).setColumns(outerColumns));
        String outerFrom = buildFromClause(outerTables);

        CockroachDBExpression outerPredicate = Randomly.getBoolean() ? generateCompoundPredicate(
                new CockroachDBExpressionGenerator(state).setColumns(outerColumns)) : null;
        String outerPredicateString = null;
        if (outerPredicate != null) {
            outerPredicateString = CockroachDBVisitor.asString(outerPredicate);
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

    private void checkHavingToSubquery(List<CockroachDBTable> tables, List<CockroachDBColumn> columns)
            throws SQLException {
        if (columns.isEmpty()) {
            throw new IgnoreMeException();
        }
        List<CockroachDBColumn> groupByColumns = Randomly.nonEmptySubset(columns);
        CockroachDBExpressionGenerator havingGen = new CockroachDBExpressionGenerator(state).setColumns(groupByColumns);
        CockroachDBExpression havingPredicate = havingGen.generateHavingClause();
        String havingString = CockroachDBVisitor.asString(havingPredicate);

        CockroachDBExpressionGenerator whereGen = new CockroachDBExpressionGenerator(state).setColumns(columns);
        CockroachDBExpression wherePredicate = Randomly.getBoolean()
                ? whereGen.generateExpression(CockroachDBDataType.BOOL.get())
                : null;
        String whereString = wherePredicate == null ? null : CockroachDBVisitor.asString(wherePredicate);

        String signatureExpr = buildSignatureExpression(columns, whereGen);
        String fromClause = buildFromClause(tables);
        String groupByClause = groupByColumns.stream().map(CockroachDBColumn::getFullQualifiedName)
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

    private String buildSignatureExpression(List<CockroachDBColumn> columns, CockroachDBExpressionGenerator gen) {
        if (columns.isEmpty()) {
            throw new IgnoreMeException();
        }
        StringBuilder sb = new StringBuilder();
        int parts = 0;
        for (int i = 0; i < columns.size(); i++) {
            CockroachDBColumn col = columns.get(i);
            if (parts > 0) {
                sb.append(" || '#' || ");
            }
            sb.append("COALESCE(CAST(");
            sb.append(col.getFullQualifiedName());
            sb.append(" AS STRING), '__NULL__')");
            parts++;
        }
        if (gen != null && Randomly.getBoolean()) {
            CockroachDBExpression extra = generateSafeScalarExpression(gen);
            sb.append(" || '#' || ");
            sb.append("COALESCE(CAST(");
            sb.append(CockroachDBVisitor.asString(extra));
            sb.append(" AS STRING), '__NULL__')");
        }
        return sb.toString();
    }

    private String buildFromClause(List<CockroachDBTable> tables) {
        return tables.stream().map(CockroachDBTable::getName).collect(Collectors.joining(", "));
    }

    private CockroachDBExpression generateCompoundPredicate(CockroachDBExpressionGenerator gen) {
        int terms = Math.min(3, 1 + Randomly.smallNumber());
        CockroachDBExpression predicate = null;
        for (int i = 0; i < terms; i++) {
            CockroachDBExpression term = generateSafeScalarExpression(gen);
            if (Randomly.getBoolean()) {
                term = new CockroachDBNotOperation(term);
            }
            if (predicate == null) {
                predicate = term;
            } else {
                CockroachDBBinaryLogicalOperation.CockroachDBBinaryLogicalOperator op = Randomly.fromOptions(
                        CockroachDBBinaryLogicalOperation.CockroachDBBinaryLogicalOperator.AND,
                        CockroachDBBinaryLogicalOperation.CockroachDBBinaryLogicalOperator.OR);
                predicate = new CockroachDBBinaryLogicalOperation(predicate, term, op);
            }
        }
        return predicate == null ? generateSafeScalarExpression(gen) : predicate;
    }

    private CockroachDBExpression generateSafeScalarExpression(CockroachDBExpressionGenerator gen) {
        for (int i = 0; i < 100; i++) {
            CockroachDBExpression expr = gen.generateExpression(CockroachDBDataType.BOOL.get());
            if (isSafeScalar(expr)) {
                return expr;
            }
        }
        throw new IgnoreMeException();
    }

    private boolean isSafeScalar(CockroachDBExpression expr) {
        if (expr == null) {
            return false;
        }
        if (expr instanceof CockroachDBConstant || expr instanceof CockroachDBColumnReference) {
            return true;
        }
        if (expr instanceof CockroachDBNotOperation) {
            return isSafeScalar(((CockroachDBNotOperation) expr).getExpression());
        }
        if (expr instanceof CockroachDBUnaryPostfixOperation) {
            return isSafeScalar(((CockroachDBUnaryPostfixOperation) expr).getExpression());
        }
        if (expr instanceof CockroachDBBinaryLogicalOperation) {
            CockroachDBBinaryLogicalOperation op = (CockroachDBBinaryLogicalOperation) expr;
            return isSafeScalar(op.getLeft()) && isSafeScalar(op.getRight());
        }
        if (expr instanceof CockroachDBBinaryComparisonOperator) {
            CockroachDBBinaryComparisonOperator op = (CockroachDBBinaryComparisonOperator) expr;
            return isSafeScalar(op.getLeft()) && isSafeScalar(op.getRight());
        }
        if (expr instanceof CockroachDBBinaryArithmeticOperation) {
            CockroachDBBinaryArithmeticOperation op = (CockroachDBBinaryArithmeticOperation) expr;
            return isSafeScalar(op.getLeft()) && isSafeScalar(op.getRight());
        }
        if (expr instanceof CockroachDBInOperation) {
            CockroachDBInOperation op = (CockroachDBInOperation) expr;
            if (!isSafeScalar(op.getLeft())) {
                return false;
            }
            for (CockroachDBExpression e : op.getRight()) {
                if (!isSafeScalar(e)) {
                    return false;
                }
            }
            return true;
        }
        if (expr instanceof CockroachDBBetweenOperation) {
            CockroachDBBetweenOperation op = (CockroachDBBetweenOperation) expr;
            return isSafeScalar(op.getExpr()) && isSafeScalar(op.getLeft()) && isSafeScalar(op.getRight());
        }
        if (expr instanceof CockroachDBCaseOperation) {
            CockroachDBCaseOperation op = (CockroachDBCaseOperation) expr;
            for (CockroachDBExpression e : op.getConditions()) {
                if (!isSafeScalar(e)) {
                    return false;
                }
            }
            for (CockroachDBExpression e : op.getThenClauses()) {
                if (!isSafeScalar(e)) {
                    return false;
                }
            }
            return op.getElseClause() == null || isSafeScalar(op.getElseClause());
        }
        if (expr instanceof CockroachDBFunctionCall) {
            CockroachDBFunctionCall func = (CockroachDBFunctionCall) expr;
            for (CockroachDBExpression e : func.getArguments()) {
                if (!isSafeScalar(e)) {
                    return false;
                }
            }
            return true;
        }
        if (expr instanceof CockroachDBConcatOperation) {
            CockroachDBConcatOperation op = (CockroachDBConcatOperation) expr;
            return isSafeScalar(op.getLeft()) && isSafeScalar(op.getRight());
        }
        if (expr instanceof CockroachDBCollate) {
            return isSafeScalar(((CockroachDBCollate) expr).getExpression());
        }
        if (expr instanceof CockroachDBRegexOperation) {
            CockroachDBRegexOperation op = (CockroachDBRegexOperation) expr;
            return isSafeScalar(op.getLeft()) && isSafeScalar(op.getRight());
        }
        if (expr instanceof CockroachDBMultiValuedComparison) {
            CockroachDBMultiValuedComparison op = (CockroachDBMultiValuedComparison) expr;
            if (!isSafeScalar(op.getLeft())) {
                return false;
            }
            for (CockroachDBExpression e : op.getRight()) {
                if (!isSafeScalar(e)) {
                    return false;
                }
            }
            return true;
        }
        if (expr instanceof CockroachDBCast) {
            return isSafeScalar(((CockroachDBCast) expr).getExpression());
        }
        if (expr instanceof CockroachDBTypeAnnotation) {
            return isSafeScalar(((CockroachDBTypeAnnotation) expr).getExpression());
        }
        if (expr instanceof CockroachDBAggregate || expr instanceof CockroachDBSelect || expr instanceof CockroachDBJoin
                || expr instanceof CockroachDBTableReference || expr instanceof CockroachDBOrderingTerm) {
            return false;
        }
        return false;
    }
}
