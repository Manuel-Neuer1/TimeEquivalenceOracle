package sqlancer.mysql.oracle;

import java.util.ArrayList;
import java.util.List;

import sqlancer.ComparatorHelper;
import sqlancer.IgnoreMeException;
import sqlancer.Randomly;
import sqlancer.common.oracle.TestOracle;
import sqlancer.common.query.ExpectedErrors;
import sqlancer.mysql.MySQLErrors;
import sqlancer.mysql.MySQLGlobalState;
import sqlancer.mysql.MySQLSchema.MySQLColumn;
import sqlancer.mysql.MySQLSchema.MySQLTable;
import sqlancer.mysql.MySQLVisitor;
import sqlancer.mysql.ast.MySQLAggregate;
import sqlancer.mysql.ast.MySQLAggregate.MySQLAggregateFunction;
import sqlancer.mysql.ast.MySQLBinaryLogicalOperation;
import sqlancer.mysql.ast.MySQLBinaryLogicalOperation.MySQLBinaryLogicalOperator;
import sqlancer.mysql.ast.MySQLConstant;
import sqlancer.mysql.ast.MySQLExpression;
import sqlancer.mysql.ast.MySQLJoin;
import sqlancer.mysql.ast.MySQLJoin.JoinType;
import sqlancer.mysql.ast.MySQLSelect;
import sqlancer.mysql.ast.MySQLTableReference;
import sqlancer.mysql.gen.MySQLExpressionGenerator;

public class MySQLJoinEquivalenceOracle implements TestOracle<MySQLGlobalState> {

    private final MySQLGlobalState state;
    private final ExpectedErrors errors = new ExpectedErrors();

    public MySQLJoinEquivalenceOracle(MySQLGlobalState globalState) {
        this.state = globalState;
        MySQLErrors.addExpressionErrors(errors);
    }

    @Override
    public void check() throws Exception {
        List<MySQLTable> databaseTables = state.getSchema().getDatabaseTables();
        if (databaseTables.size() < 2) {
            throw new IgnoreMeException();
        }

        List<MySQLTable> selectedTables = Randomly.extractNrRandomColumns(databaseTables, 2);
        MySQLTable leftTable = selectedTables.get(0);
        MySQLTable rightTable = selectedTables.get(1);

        List<MySQLColumn> columns = new ArrayList<>();
        columns.addAll(leftTable.getColumns());
        columns.addAll(rightTable.getColumns());

        MySQLExpressionGenerator gen = new MySQLExpressionGenerator(state).setColumns(columns);
        MySQLExpression joinPredicate = gen.generateExpression();

        MySQLExpression wherePredicate = null;
        if (Randomly.getBoolean() || Randomly.getBoolean()) {
            wherePredicate = gen.generateExpression();
        }

        MySQLExpression countExpr = new MySQLAggregate(List.of(MySQLConstant.createIntConstant(1)),
                MySQLAggregateFunction.COUNT);

        MySQLSelect innerJoinSelect = buildInnerJoinSelect(leftTable, rightTable, joinPredicate, wherePredicate,
                countExpr);
        MySQLSelect crossJoinSelect = buildCrossJoinSelect(leftTable, rightTable, joinPredicate, wherePredicate,
                countExpr);

        String innerQuery = MySQLVisitor.asString(innerJoinSelect);
        String crossQuery = MySQLVisitor.asString(crossJoinSelect);

        List<String> innerResult = ComparatorHelper.getResultSetFirstColumnAsString(innerQuery, errors, state);
        List<String> crossResult = ComparatorHelper.getResultSetFirstColumnAsString(crossQuery, errors, state);
        ComparatorHelper.assumeResultSetsAreEqual(innerResult, crossResult, innerQuery, List.of(crossQuery), state);
    }

    private MySQLSelect buildInnerJoinSelect(MySQLTable leftTable, MySQLTable rightTable, MySQLExpression joinPredicate,
            MySQLExpression wherePredicate, MySQLExpression countExpr) {
        MySQLSelect select = new MySQLSelect();
        select.setSelectType(MySQLSelect.SelectType.ALL);
        select.setFetchColumns(List.of(countExpr));
        select.setFromList(List.of(new MySQLTableReference(leftTable)));
        select.setJoinClauses(List.of(new MySQLJoin(rightTable, joinPredicate, JoinType.INNER)));
        select.setWhereClause(wherePredicate);
        return select;
    }

    private MySQLSelect buildCrossJoinSelect(MySQLTable leftTable, MySQLTable rightTable, MySQLExpression joinPredicate,
            MySQLExpression wherePredicate, MySQLExpression countExpr) {
        MySQLSelect select = new MySQLSelect();
        select.setSelectType(MySQLSelect.SelectType.ALL);
        select.setFetchColumns(List.of(countExpr));
        select.setFromList(List.of(new MySQLTableReference(leftTable)));
        select.setJoinClauses(List.of(new MySQLJoin(rightTable, null, JoinType.CROSS)));

        MySQLExpression combinedPredicate = joinPredicate;
        if (wherePredicate != null) {
            combinedPredicate = new MySQLBinaryLogicalOperation(joinPredicate, wherePredicate,
                    MySQLBinaryLogicalOperator.AND);
        }
        select.setWhereClause(combinedPredicate);
        return select;
    }
}
