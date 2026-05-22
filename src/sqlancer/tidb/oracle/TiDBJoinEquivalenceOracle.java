package sqlancer.tidb.oracle;

import java.util.ArrayList;
import java.util.List;

import sqlancer.ComparatorHelper;
import sqlancer.IgnoreMeException;
import sqlancer.Randomly;
import sqlancer.common.oracle.TestOracle;
import sqlancer.common.query.ExpectedErrors;
import sqlancer.tidb.TiDBErrors;
import sqlancer.tidb.TiDBExpressionGenerator;
import sqlancer.tidb.TiDBProvider.TiDBGlobalState;
import sqlancer.tidb.TiDBSchema.TiDBColumn;
import sqlancer.tidb.TiDBSchema.TiDBTable;
import sqlancer.tidb.ast.TiDBAggregate;
import sqlancer.tidb.ast.TiDBAggregate.TiDBAggregateFunction;
import sqlancer.tidb.ast.TiDBBinaryLogicalOperation;
import sqlancer.tidb.ast.TiDBBinaryLogicalOperation.TiDBBinaryLogicalOperator;
import sqlancer.tidb.ast.TiDBConstant;
import sqlancer.tidb.ast.TiDBExpression;
import sqlancer.tidb.ast.TiDBJoin;
import sqlancer.tidb.ast.TiDBSelect;
import sqlancer.tidb.ast.TiDBTableReference;
import sqlancer.tidb.visitor.TiDBVisitor;

public class TiDBJoinEquivalenceOracle implements TestOracle<TiDBGlobalState> {

    private final TiDBGlobalState state;
    private final ExpectedErrors errors = new ExpectedErrors();

    public TiDBJoinEquivalenceOracle(TiDBGlobalState state) {
        this.state = state;
        TiDBErrors.addExpressionErrors(errors);
    }

    @Override
    public void check() throws Exception {
        List<TiDBTable> tables = state.getSchema().getDatabaseTablesWithoutViews();
        if (tables.size() < 2) {
            throw new IgnoreMeException();
        }

        List<TiDBTable> selectedTables = Randomly.extractNrRandomColumns(tables, 2);
        TiDBTable leftTable = selectedTables.get(0);
        TiDBTable rightTable = selectedTables.get(1);

        List<TiDBColumn> columns = new ArrayList<>();
        columns.addAll(leftTable.getColumns());
        columns.addAll(rightTable.getColumns());
        TiDBExpressionGenerator gen = new TiDBExpressionGenerator(state).setColumns(columns);

        TiDBExpression joinPredicate = gen.generateExpression();
        TiDBExpression wherePredicate = Randomly.getBoolean() ? gen.generateExpression() : null;

        TiDBExpression countExpr = new TiDBAggregate(List.of(TiDBConstant.createIntConstant(1)),
                TiDBAggregateFunction.COUNT);

        TiDBSelect innerJoinSelect = buildInnerJoinSelect(leftTable, rightTable, joinPredicate, wherePredicate,
                countExpr);
        TiDBSelect crossJoinSelect = buildCrossJoinSelect(leftTable, rightTable, joinPredicate, wherePredicate,
                countExpr);

        String innerQuery = TiDBVisitor.asString(innerJoinSelect);
        String crossQuery = TiDBVisitor.asString(crossJoinSelect);

        List<String> innerResult = ComparatorHelper.getResultSetFirstColumnAsString(innerQuery, errors, state);
        List<String> crossResult = ComparatorHelper.getResultSetFirstColumnAsString(crossQuery, errors, state);
        ComparatorHelper.assumeResultSetsAreEqual(innerResult, crossResult, innerQuery, List.of(crossQuery), state);
    }

    private TiDBSelect buildInnerJoinSelect(TiDBTable leftTable, TiDBTable rightTable, TiDBExpression joinPredicate,
            TiDBExpression wherePredicate, TiDBExpression countExpr) {
        TiDBSelect select = new TiDBSelect();
        select.setFetchColumns(List.of(countExpr));
        select.setFromList(List.of());
        TiDBTableReference leftRef = new TiDBTableReference(leftTable);
        TiDBTableReference rightRef = new TiDBTableReference(rightTable);
        select.setJoinList(List.of(TiDBJoin.createInnerJoin(leftRef, rightRef, joinPredicate)));
        select.setWhereClause(wherePredicate);
        return select;
    }

    private TiDBSelect buildCrossJoinSelect(TiDBTable leftTable, TiDBTable rightTable, TiDBExpression joinPredicate,
            TiDBExpression wherePredicate, TiDBExpression countExpr) {
        TiDBSelect select = new TiDBSelect();
        select.setFetchColumns(List.of(countExpr));
        select.setFromList(List.of());
        TiDBTableReference leftRef = new TiDBTableReference(leftTable);
        TiDBTableReference rightRef = new TiDBTableReference(rightTable);
        select.setJoinList(List.of(TiDBJoin.createCrossJoin(leftRef, rightRef, null)));

        TiDBExpression combinedPredicate = joinPredicate;
        if (wherePredicate != null) {
            combinedPredicate = new TiDBBinaryLogicalOperation(joinPredicate, wherePredicate,
                    TiDBBinaryLogicalOperator.AND);
        }
        select.setWhereClause(combinedPredicate);
        return select;
    }
}
