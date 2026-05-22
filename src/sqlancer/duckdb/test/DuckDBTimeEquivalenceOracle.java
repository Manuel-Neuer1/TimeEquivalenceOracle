// package sqlancer.duckdb.test;

// import java.sql.SQLException;
// import java.util.List;
// import java.util.stream.Collectors;

// import sqlancer.ComparatorHelper;
// import sqlancer.IgnoreMeException;
// import sqlancer.Randomly;
// import sqlancer.common.oracle.TestOracle;
// import sqlancer.common.query.ExpectedErrors;
// import sqlancer.duckdb.DuckDBErrors;
// import sqlancer.duckdb.DuckDBProvider.DuckDBGlobalState;
// import sqlancer.duckdb.DuckDBSchema.DuckDBColumn;
// import sqlancer.duckdb.DuckDBSchema.DuckDBTable;
// import sqlancer.duckdb.DuckDBSchema.DuckDBTables;
// import sqlancer.duckdb.DuckDBToStringVisitor;
// import sqlancer.duckdb.ast.DuckDBBetweenOperator;
// import sqlancer.duckdb.ast.DuckDBBinaryOperator;
// import sqlancer.duckdb.ast.DuckDBCaseOperator;
// import sqlancer.duckdb.ast.DuckDBColumnReference;
// import sqlancer.duckdb.ast.DuckDBConstant;
// import sqlancer.duckdb.ast.DuckDBExpression;
// import sqlancer.duckdb.ast.DuckDBFunction;
// import sqlancer.duckdb.ast.DuckDBInOperator;
// import sqlancer.duckdb.ast.DuckDBJoin;
// import sqlancer.duckdb.ast.DuckDBOrderingTerm;
// import sqlancer.duckdb.ast.DuckDBPostFixText;
// import sqlancer.duckdb.ast.DuckDBSelect;
// import sqlancer.duckdb.ast.DuckDBTableReference;
// import sqlancer.duckdb.ast.DuckDBTernary;
// import sqlancer.duckdb.ast.DuckDBUnaryPostfixOperator;
// import sqlancer.duckdb.ast.DuckDBUnaryPrefixOperator;
// import sqlancer.duckdb.gen.DuckDBExpressionGenerator;

// public class DuckDBTimeEquivalenceOracle implements TestOracle<DuckDBGlobalState> {

//     private enum Rule {
//         // WHERE_TO_SUBQUERY,
//         HAVING_TO_SUBQUERY
//     }

//     private final DuckDBGlobalState state;
//     private final ExpectedErrors errors = new ExpectedErrors();

//     public DuckDBTimeEquivalenceOracle(DuckDBGlobalState state) {
//         this.state = state;
//         DuckDBErrors.addExpressionErrors(errors);
//         errors.add("Scalar Function with name to_json does not exist");
//         errors.add("Parser Error: syntax error at or near \"MATERIALIZED\"");
//     }

//     @Override
//     public void check() throws SQLException {
//         DuckDBTables tables = state.getSchema().getRandomTableNonEmptyTables();
//         List<DuckDBTable> tableList = tables.getTables();
//         if (tableList.isEmpty()) {
//             throw new IgnoreMeException();
//         }
//         List<DuckDBColumn> columns = tables.getColumns();
//         DuckDBExpressionGenerator gen = new DuckDBExpressionGenerator(state).setColumns(columns);

//         Rule rule = Randomly.fromOptions(Rule.values());
//         switch (rule) {
//             // case WHERE_TO_SUBQUERY:
//             // checkWhereToSubquery(gen, tableList, columns);
//             // break;
//             case HAVING_TO_SUBQUERY:
//                 checkHavingToSubquery(gen, tableList, columns);
//                 break;
//             default:
//                 throw new AssertionError(rule);
//         }
//     }

//     private void checkWhereToSubquery(DuckDBExpressionGenerator gen, List<DuckDBTable> tables,
//             List<DuckDBColumn> columns) throws SQLException {
//         // DuckDBExpression predicate = generateCompoundPredicate(gen);
//         DuckDBExpression predicate = gen.generateExpression();

//         String predicateString = DuckDBToStringVisitor.asString(predicate);
//         String signatureExpr = buildSignatureExpression(columns, gen);
//         String fromClause = buildFromClause(tables);

//         String baseQuery = "SELECT " + signatureExpr + " FROM " + fromClause + " WHERE " + predicateString;
//         String innerQuery = "SELECT " + signatureExpr + " AS ref0, (" + predicateString + ") AS ref1 FROM "
//                 + fromClause;
//         // String movedQuery = "WITH s AS MATERIALIZED (" + innerQuery + ") SELECT ref0
//         // FROM s WHERE ref1";
//         String movedQuery = "SELECT ref0 FROM (" + innerQuery + ") AS s WHERE ref1";

//         List<String> baseResult = ComparatorHelper.getResultSetFirstColumnAsString(baseQuery, errors, state);
//         List<String> movedResult = ComparatorHelper.getResultSetFirstColumnAsString(movedQuery, errors, state);
//         ComparatorHelper.assumeResultSetsAreEqual(baseResult, movedResult, baseQuery, List.of(movedQuery), state);
//     }

//     private void checkHavingToSubquery(DuckDBExpressionGenerator gen, List<DuckDBTable> tables,
//             List<DuckDBColumn> columns) throws SQLException {
//         if (columns.isEmpty()) {
//             throw new IgnoreMeException();
//         }

//         List<DuckDBColumn> groupByColumns = Randomly.nonEmptySubset(columns);
//         DuckDBExpressionGenerator havingGen = new DuckDBExpressionGenerator(state).setColumns(groupByColumns);
//         DuckDBExpression havingPredicate = havingGen.generateHavingClause();
//         String havingString = DuckDBToStringVisitor.asString(havingPredicate);

//         DuckDBExpression predicate = gen.generateExpression();
//         String whereClause = DuckDBToStringVisitor.asString(predicate);

//         String signatureExpr = buildSignatureExpression(groupByColumns,
//                 new DuckDBExpressionGenerator(state).setColumns(groupByColumns));
//         String fromClause = buildFromClause(tables);
//         String groupByClause = groupByColumns.stream().map(DuckDBColumn::getFullQualifiedName)
//                 .collect(Collectors.joining(", "));

//         String baseQuery = "SELECT " + signatureExpr + " FROM " + fromClause + " WHERE " + whereClause + " GROUP BY "
//                 + groupByClause
//                 + " HAVING " + havingString;
//         String innerQuery = "SELECT " + signatureExpr + " AS ref0, (" + havingString + ") AS ref1 FROM " + fromClause
//                 + " WHERE " + whereClause
//                 + " GROUP BY " + groupByClause;
//         // String movedQuery = "WITH s AS MATERIALIZED (" + innerQuery + ") SELECT ref0
//         // FROM s WHERE ref1";
//         String movedQuery = "SELECT ref0 FROM (" + innerQuery + ") AS s WHERE ref1";

//         List<String> baseResult = ComparatorHelper.getResultSetFirstColumnAsString(baseQuery, errors, state);
//         List<String> movedResult = ComparatorHelper.getResultSetFirstColumnAsString(movedQuery, errors, state);
//         ComparatorHelper.assumeResultSetsAreEqual(baseResult, movedResult, baseQuery, List.of(movedQuery), state);
//     }

//     private String buildSignatureExpression(List<DuckDBColumn> columns, DuckDBExpressionGenerator gen) {
//         if (columns.isEmpty()) {
//             throw new IgnoreMeException();
//         }
//         StringBuilder sb = new StringBuilder();
//         sb.append("CONCAT(");
//         int parts = 0;
//         for (int i = 0; i < columns.size(); i++) {
//             DuckDBColumn col = columns.get(i);
//             if (parts > 0) {
//                 sb.append(", '#', ");
//             }
//             sb.append("COALESCE(to_json(");
//             sb.append(col.getFullQualifiedName());
//             sb.append("), 'null')");
//             parts++;
//         }
//         if (gen != null && Randomly.getBoolean()) {
//             DuckDBExpression extra = gen.generateExpression();
//             sb.append(", '#', ");
//             sb.append("COALESCE(to_json(");
//             sb.append(DuckDBToStringVisitor.asString(extra));
//             sb.append("), 'null')");
//         }
//         sb.append(")");
//         return sb.toString();
//     }

//     private String buildFromClause(List<DuckDBTable> tables) {
//         return tables.stream().map(DuckDBTable::getName).collect(Collectors.joining(", "));
//     }

// }
package sqlancer.duckdb.test;

import java.sql.SQLException;
import java.util.List;
import java.util.stream.Collectors;

import sqlancer.ComparatorHelper;
import sqlancer.IgnoreMeException;
import sqlancer.Randomly;
import sqlancer.common.oracle.TestOracle;
import sqlancer.common.query.ExpectedErrors;
import sqlancer.duckdb.DuckDBErrors;
import sqlancer.duckdb.DuckDBProvider.DuckDBGlobalState;
import sqlancer.duckdb.DuckDBSchema.DuckDBColumn;
import sqlancer.duckdb.DuckDBSchema.DuckDBTable;
import sqlancer.duckdb.DuckDBSchema.DuckDBTables;
import sqlancer.duckdb.DuckDBToStringVisitor;
import sqlancer.duckdb.ast.DuckDBBetweenOperator;
import sqlancer.duckdb.ast.DuckDBBinaryOperator;
import sqlancer.duckdb.ast.DuckDBCaseOperator;
import sqlancer.duckdb.ast.DuckDBColumnReference;
import sqlancer.duckdb.ast.DuckDBConstant;
import sqlancer.duckdb.ast.DuckDBExpression;
import sqlancer.duckdb.ast.DuckDBFunction;
import sqlancer.duckdb.ast.DuckDBInOperator;
import sqlancer.duckdb.ast.DuckDBJoin;
import sqlancer.duckdb.ast.DuckDBOrderingTerm;
import sqlancer.duckdb.ast.DuckDBPostFixText;
import sqlancer.duckdb.ast.DuckDBSelect;
import sqlancer.duckdb.ast.DuckDBTableReference;
import sqlancer.duckdb.ast.DuckDBTernary;
import sqlancer.duckdb.ast.DuckDBUnaryPostfixOperator;
import sqlancer.duckdb.ast.DuckDBUnaryPrefixOperator;
import sqlancer.duckdb.gen.DuckDBExpressionGenerator;

public class DuckDBTimeEquivalenceOracle implements TestOracle<DuckDBGlobalState> {

    private enum Rule {
        WHERE_TO_SUBQUERY, /* EXISTS_TO_SUBQUERY, */ HAVING_TO_SUBQUERY
    }

    private final DuckDBGlobalState state;
    private final ExpectedErrors errors = new ExpectedErrors();

    public DuckDBTimeEquivalenceOracle(DuckDBGlobalState state) {
        this.state = state;
        DuckDBErrors.addExpressionErrors(errors);
        errors.add("Scalar Function with name to_json does not exist");
        errors.add("Parser Error: syntax error at or near \"MATERIALIZED\"");
    }

    @Override
    public void check() throws SQLException {
        DuckDBTables tables = state.getSchema().getRandomTableNonEmptyTables();
        List<DuckDBTable> tableList = tables.getTables();
        if (tableList.isEmpty()) {
            throw new IgnoreMeException();
        }
        List<DuckDBColumn> columns = tables.getColumns();
        DuckDBExpressionGenerator gen = new DuckDBExpressionGenerator(state).setColumns(columns);

        Rule rule = Randomly.fromOptions(Rule.values());
        switch (rule) {
            case WHERE_TO_SUBQUERY:
                checkWhereToSubquery(gen, tableList, columns);
                break;
            // case EXISTS_TO_SUBQUERY:
            // checkExistsToSubquery(tableList);
            // break;
            case HAVING_TO_SUBQUERY:
                checkHavingToSubquery(tableList, columns);
                break;
            default:
                throw new AssertionError(rule);
        }
    }

    private void checkWhereToSubquery(DuckDBExpressionGenerator gen, List<DuckDBTable> tables,
            List<DuckDBColumn> columns) throws SQLException {
        // DuckDBExpression predicate = generateCompoundPredicate(gen);
        DuckDBExpression predicate = gen.generateExpression();

        String predicateString = DuckDBToStringVisitor.asString(predicate);
        String signatureExpr = buildSignatureExpression(columns, gen);
        String fromClause = buildFromClause(tables);

        String baseQuery = "SELECT " + signatureExpr + " FROM " + fromClause + " WHERE " + predicateString;
        String innerQuery = "SELECT " + signatureExpr + " AS ref0, (" + predicateString + ") AS ref1 FROM "
                + fromClause;
        String movedQuery = "WITH s AS MATERIALIZED (" + innerQuery + ") SELECT ref0 FROM s WHERE ref1";

        List<String> baseResult = ComparatorHelper.getResultSetFirstColumnAsString(baseQuery, errors, state);
        List<String> movedResult = ComparatorHelper.getResultSetFirstColumnAsString(movedQuery, errors, state);
        ComparatorHelper.assumeResultSetsAreEqual(baseResult, movedResult, baseQuery, List.of(movedQuery), state);
    }

    // private void checkExistsToSubquery(List<DuckDBTable> outerTables) throws
    // SQLException {
    // List<DuckDBColumn> outerColumns = outerTables.stream().flatMap(t ->
    // t.getColumns().stream())
    // .collect(Collectors.toList());
    // if (outerColumns.isEmpty()) {
    // throw new IgnoreMeException();
    // }

    // List<DuckDBTable> innerTables =
    // Randomly.nonEmptySubset(state.getSchema().getDatabaseTables());
    // List<DuckDBColumn> innerColumns = innerTables.stream().flatMap(t ->
    // t.getColumns().stream())
    // .collect(Collectors.toList());
    // DuckDBExpressionGenerator innerGen = new
    // DuckDBExpressionGenerator(state).setColumns(innerColumns);
    // DuckDBExpression innerPredicate = generateSafeScalarExpression(innerGen);

    // String innerFrom = buildFromClause(innerTables);
    // String innerPredicateString = DuckDBToStringVisitor.asString(innerPredicate);
    // String existsString = "EXISTS (SELECT 1 FROM " + innerFrom + " WHERE " +
    // innerPredicateString + ")";

    // String signatureExpr = buildSignatureExpression(outerColumns,
    // new DuckDBExpressionGenerator(state).setColumns(outerColumns));
    // String outerFrom = buildFromClause(outerTables);

    // DuckDBExpression outerPredicate = Randomly.getBoolean() ?
    // generateCompoundPredicate(
    // new DuckDBExpressionGenerator(state).setColumns(outerColumns)) : null;
    // String outerPredicateString = null;
    // if (outerPredicate != null) {
    // outerPredicateString = DuckDBToStringVisitor.asString(outerPredicate);
    // }

    // String baseQuery;
    // if (outerPredicate == null) {
    // baseQuery = "SELECT " + signatureExpr + " FROM " + outerFrom + " WHERE " +
    // existsString;
    // } else {
    // baseQuery = "SELECT " + signatureExpr + " FROM " + outerFrom + " WHERE (" +
    // existsString + ") AND ("
    // + outerPredicateString + ")";
    // }

    // String innerQuery;
    // if (outerPredicate == null) {
    // innerQuery = "SELECT " + signatureExpr + " AS ref0, (" + existsString + ") AS
    // ref1 FROM " + outerFrom;
    // } else {
    // innerQuery = "SELECT " + signatureExpr + " AS ref0, (" + existsString + ") AS
    // ref1, ("
    // + outerPredicateString + ") AS ref2 FROM " + outerFrom;
    // }

    // String movedQuery;
    // if (outerPredicate == null) {
    // movedQuery = "WITH s AS MATERIALIZED (" + innerQuery + ") SELECT ref0 FROM s
    // WHERE ref1";
    // } else {
    // movedQuery = "WITH s AS MATERIALIZED (" + innerQuery + ") SELECT ref0 FROM s
    // WHERE ref1 AND ref2";
    // }

    // List<String> baseResult =
    // ComparatorHelper.getResultSetFirstColumnAsString(baseQuery, errors, state);
    // List<String> movedResult =
    // ComparatorHelper.getResultSetFirstColumnAsString(movedQuery, errors, state);
    // ComparatorHelper.assumeResultSetsAreEqual(baseResult, movedResult, baseQuery,
    // List.of(movedQuery), state);
    // }

    private void checkHavingToSubquery(List<DuckDBTable> tables, List<DuckDBColumn> columns) throws SQLException {
        if (columns.isEmpty()) {
            throw new IgnoreMeException();
        }

        List<DuckDBColumn> groupByColumns = Randomly.nonEmptySubset(columns);
        DuckDBExpressionGenerator havingGen = new DuckDBExpressionGenerator(state).setColumns(groupByColumns);
        DuckDBExpression havingPredicate = generateSafeScalarHavingExpression(havingGen);
        String havingString = DuckDBToStringVisitor.asString(havingPredicate);

        String signatureExpr = buildSignatureExpression(groupByColumns,
                new DuckDBExpressionGenerator(state).setColumns(groupByColumns));
        String fromClause = buildFromClause(tables);
        String groupByClause = groupByColumns.stream().map(DuckDBColumn::getFullQualifiedName)
                .collect(Collectors.joining(", "));

        String baseQuery = "SELECT " + signatureExpr + " FROM " + fromClause + " GROUP BY " + groupByClause
                + " HAVING " + havingString;
        String innerQuery = "SELECT " + signatureExpr + " AS ref0, (" + havingString + ") AS ref1 FROM " + fromClause
                + " GROUP BY " + groupByClause;
        // String movedQuery = "WITH s AS MATERIALIZED (" + innerQuery + ") SELECT ref0
        // FROM s WHERE ref1";
        String movedQuery = "SELECT ref0 FROM (" + innerQuery + ") AS s WHERE ref1";

        List<String> baseResult = ComparatorHelper.getResultSetFirstColumnAsString(baseQuery, errors, state);
        List<String> movedResult = ComparatorHelper.getResultSetFirstColumnAsString(movedQuery, errors, state);
        ComparatorHelper.assumeResultSetsAreEqual(baseResult, movedResult, baseQuery, List.of(movedQuery), state);
    }

    private String buildSignatureExpression(List<DuckDBColumn> columns, DuckDBExpressionGenerator gen) {
        if (columns.isEmpty()) {
            throw new IgnoreMeException();
        }
        StringBuilder sb = new StringBuilder();
        sb.append("CONCAT(");
        int parts = 0;
        for (int i = 0; i < columns.size(); i++) {
            DuckDBColumn col = columns.get(i);
            if (parts > 0) {
                sb.append(", '#', ");
            }
            sb.append("COALESCE(to_json(");
            sb.append(col.getFullQualifiedName());
            sb.append("), 'null')");
            parts++;
        }
        if (gen != null && Randomly.getBoolean()) {
            DuckDBExpression extra = generateSafeScalarExpression(gen);
            sb.append(", '#', ");
            sb.append("COALESCE(to_json(");
            sb.append(DuckDBToStringVisitor.asString(extra));
            sb.append("), 'null')");
        }
        sb.append(")");
        return sb.toString();
    }

    private String buildFromClause(List<DuckDBTable> tables) {
        return tables.stream().map(DuckDBTable::getName).collect(Collectors.joining(", "));
    }

    private DuckDBExpression generateCompoundPredicate(DuckDBExpressionGenerator gen) {
        int terms = Math.min(3, 1 + Randomly.smallNumber());
        DuckDBExpression predicate = null;
        for (int i = 0; i < terms; i++) {
            DuckDBExpression term = generateSafeScalarExpression(gen);
            if (Randomly.getBoolean()) {
                term = new DuckDBUnaryPrefixOperator(term,
                        sqlancer.duckdb.gen.DuckDBExpressionGenerator.DuckDBUnaryPrefixOperator.NOT);
            }
            if (Randomly.getBooleanWithSmallProbability()) {
                term = new DuckDBPostFixText(term,
                        Randomly.fromOptions(" IS TRUE", " IS FALSE", " IS NULL", " IS NOT NULL"));
            }
            if (predicate == null) {
                predicate = term;
            } else {
                sqlancer.duckdb.gen.DuckDBExpressionGenerator.DuckDBBinaryLogicalOperator op = Randomly.fromOptions(
                        sqlancer.duckdb.gen.DuckDBExpressionGenerator.DuckDBBinaryLogicalOperator.AND,
                        sqlancer.duckdb.gen.DuckDBExpressionGenerator.DuckDBBinaryLogicalOperator.OR);
                predicate = new DuckDBBinaryOperator(predicate, term, op);
            }
        }
        return predicate == null ? generateSafeScalarExpression(gen) : predicate;
    }

    private DuckDBExpression generateSafeScalarExpression(DuckDBExpressionGenerator gen) {
        for (int i = 0; i < 100; i++) {
            DuckDBExpression expr = gen.generateExpression();
            if (isSafeScalar(expr)) {
                return expr;
            }
        }
        throw new IgnoreMeException();
    }

    private DuckDBExpression generateSafeScalarHavingExpression(DuckDBExpressionGenerator gen) {
        for (int i = 0; i < 100; i++) {
            DuckDBExpression expr = gen.generateHavingClause();
            if (isSafeScalar(expr)) {
                return expr;
            }
        }
        throw new IgnoreMeException();
    }

    private boolean isSafeScalar(DuckDBExpression expr) {
        if (expr == null) {
            return false;
        }
        if (expr instanceof DuckDBConstant || expr instanceof DuckDBColumnReference) {
            return true;
        }
        if (expr instanceof DuckDBUnaryPrefixOperator) {
            return isSafeScalar(((DuckDBUnaryPrefixOperator) expr).getExpr());
        }
        if (expr instanceof DuckDBUnaryPostfixOperator) {
            return isSafeScalar(((DuckDBUnaryPostfixOperator) expr).getExpr());
        }
        if (expr instanceof DuckDBBinaryOperator) {
            DuckDBBinaryOperator op = (DuckDBBinaryOperator) expr;
            return isSafeScalar(op.getLeft()) && isSafeScalar(op.getRight());
        }
        if (expr instanceof DuckDBBetweenOperator) {
            DuckDBBetweenOperator op = (DuckDBBetweenOperator) expr;
            return isSafeScalar(op.getLeft()) && isSafeScalar(op.getMiddle()) && isSafeScalar(op.getRight());
        }
        if (expr instanceof DuckDBCaseOperator) {
            DuckDBCaseOperator op = (DuckDBCaseOperator) expr;
            if (op.getSwitchCondition() != null && !isSafeScalar(op.getSwitchCondition())) {
                return false;
            }
            for (DuckDBExpression e : op.getConditions()) {
                if (!isSafeScalar(e)) {
                    return false;
                }
            }
            for (DuckDBExpression e : op.getExpressions()) {
                if (!isSafeScalar(e)) {
                    return false;
                }
            }
            return op.getElseExpr() == null || isSafeScalar(op.getElseExpr());
        }
        if (expr instanceof DuckDBFunction) {
            DuckDBFunction<?> func = (DuckDBFunction<?>) expr;
            for (DuckDBExpression e : func.getArgs()) {
                if (!isSafeScalar(e)) {
                    return false;
                }
            }
            return true;
        }
        if (expr instanceof DuckDBInOperator) {
            DuckDBInOperator op = (DuckDBInOperator) expr;
            if (!isSafeScalar(op.getLeft())) {
                return false;
            }
            for (DuckDBExpression e : op.getRight()) {
                if (!isSafeScalar(e)) {
                    return false;
                }
            }
            return true;
        }
        if (expr instanceof DuckDBTernary) {
            DuckDBTernary op = (DuckDBTernary) expr;
            return isSafeScalar(op.getLeft()) && isSafeScalar(op.getMiddle()) && isSafeScalar(op.getRight());
        }
        if (expr instanceof DuckDBPostFixText) {
            return isSafeScalar(((DuckDBPostFixText) expr).getExpr());
        }
        if (expr instanceof DuckDBSelect || expr instanceof DuckDBJoin || expr instanceof DuckDBTableReference
                || expr instanceof DuckDBOrderingTerm) {
            return false;
        }
        return false;
    }
}
