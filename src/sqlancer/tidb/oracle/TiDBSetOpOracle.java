package sqlancer.tidb.oracle;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

import sqlancer.ComparatorHelper;
import sqlancer.Randomly;
import sqlancer.common.oracle.TestOracle;
import sqlancer.common.query.ExpectedErrors;
import sqlancer.tidb.TiDBErrors;
import sqlancer.tidb.TiDBExpressionGenerator;
import sqlancer.tidb.TiDBProvider.TiDBGlobalState;
import sqlancer.tidb.TiDBSchema.TiDBColumn;
import sqlancer.tidb.TiDBSchema.TiDBTables;
import sqlancer.tidb.ast.TiDBColumnReference;
import sqlancer.tidb.ast.TiDBConstant;
import sqlancer.tidb.ast.TiDBExpression;
import sqlancer.tidb.ast.TiDBSelect;
import sqlancer.tidb.ast.TiDBTableReference;
import sqlancer.tidb.visitor.TiDBVisitor;

public class TiDBSetOpOracle implements TestOracle<TiDBGlobalState> {

    private final TiDBGlobalState state;
    private final ExpectedErrors errors = new ExpectedErrors();
    private TiDBExpressionGenerator gen;
    private List<TiDBExpression> fetchColumns;
    private List<TiDBExpression> fromList;

    public TiDBSetOpOracle(TiDBGlobalState globalState) {
        state = globalState;
        TiDBErrors.addExpressionErrors(errors);
    }

    @Override
    public void check() throws Exception {
        TiDBTables tables = state.getSchema().getRandomTableNonEmptyTables();
        List<TiDBColumn> columns = tables.getColumns();

        gen = new TiDBExpressionGenerator(state).setColumns(columns);
        fetchColumns = Randomly.nonEmptySubset(columns).stream().map(TiDBColumnReference::new)
                .collect(Collectors.toList());
        fromList = tables.getTables().stream().map(TiDBTableReference::new).collect(Collectors.toList());

        TiDBExpression xPredicate = gen.generateExpression();
        TiDBExpression yPredicate = gen.generateExpression();
        TiDBExpression zPredicate = gen.generateExpression();

        String x = buildSelect(xPredicate);
        String y = buildSelect(yPredicate);
        String z = buildSelect(zPredicate);
        String empty = buildSelect(TiDBConstant.createBooleanConstant(false));

        boolean setSemantics = Randomly.getBoolean();
        Rule rule = setSemantics ? Randomly.fromList(getSetRules(x, y, z, empty))
                : Randomly.fromList(getBagRules(x, y, z, empty));

        String leftQuery = rule.leftQuery;
        String rightQuery = rule.rightQuery;
        if (setSemantics) {
            leftQuery = distinctWrap(leftQuery, "set_left");
            rightQuery = distinctWrap(rightQuery, "set_right");
        }

        List<String> combined = new ArrayList<>();
        combined.add(rightQuery);

        List<String> leftResult = ComparatorHelper.getResultSetFirstColumnAsString(leftQuery, errors, state);
        List<String> rightResult = ComparatorHelper.getResultSetFirstColumnAsString(rightQuery, errors, state);
        ComparatorHelper.assumeResultSetsAreEqual(leftResult, rightResult, leftQuery, combined, state);
    }

    private String buildSelect(TiDBExpression predicate) {
        TiDBSelect select = new TiDBSelect();
        select.setFetchColumns(fetchColumns);
        select.setFromList(fromList);
        select.setWhereClause(predicate);
        return TiDBVisitor.asString(select);
    }

    private List<Rule> getSetRules(String x, String y, String z, String empty) {
        String union = "UNION";
        String intersect = "INTERSECT";
        String except = "EXCEPT";

        List<Rule> rules = new ArrayList<>();

        // Idempotence
        rules.add(new Rule(x + " " + union + " " + x, x));
        rules.add(new Rule(x + " " + intersect + " " + x, x));
        rules.add(new Rule(distinctWrap(distinctWrap(x, "d1"), "d2"), distinctWrap(x, "d3")));

        // Commutativity
        rules.add(new Rule(x + " " + union + " " + y, y + " " + union + " " + x));
        rules.add(new Rule(x + " " + intersect + " " + y, y + " " + intersect + " " + x));

        // Associativity
        rules.add(new Rule("(" + x + " " + union + " " + y + ") " + union + " " + z,
                x + " " + union + " (" + y + " " + union + " " + z + ")"));
        rules.add(new Rule("(" + x + " " + intersect + " " + y + ") " + intersect + " " + z,
                x + " " + intersect + " (" + y + " " + intersect + " " + z + ")"));

        // Distributivity
        rules.add(new Rule(x + " " + intersect + " (" + y + " " + union + " " + z + ")",
                "(" + x + " " + intersect + " " + y + ") " + union + " (" + x + " " + intersect + " " + z
                        + ")"));
        rules.add(new Rule(x + " " + union + " (" + y + " " + intersect + " " + z + ")",
                "(" + x + " " + union + " " + y + ") " + intersect + " (" + x + " " + union + " " + z
                        + ")"));

        // Empty set
        rules.add(new Rule(x + " " + union + " " + empty, x));
        rules.add(new Rule(x + " " + intersect + " " + empty, empty));
        rules.add(new Rule(x + " " + except + " " + empty, x));
        rules.add(new Rule(empty + " " + except + " " + x, empty));
        rules.add(new Rule(x + " " + except + " " + x, empty));

        // EXCEPT with UNION/INTERSECT
        rules.add(new Rule("(" + x + " " + union + " " + y + ") " + except + " " + z,
                "(" + x + " " + except + " " + z + ") " + union + " (" + y + " " + except + " " + z + ")"));
        rules.add(new Rule("(" + x + " " + intersect + " " + y + ") " + except + " " + z,
                "(" + x + " " + except + " " + z + ") " + intersect + " (" + y + " " + except + " " + z
                        + ")"));
        rules.add(new Rule(x + " " + except + " (" + y + " " + union + " " + z + ")",
                "(" + x + " " + except + " " + y + ") " + intersect + " (" + x + " " + except + " " + z
                        + ")"));
        rules.add(new Rule(x + " " + except + " (" + y + " " + intersect + " " + z + ")",
                "(" + x + " " + except + " " + y + ") " + union + " (" + x + " " + except + " " + z + ")"));

        // EXCEPT associativity
        rules.add(new Rule("(" + x + " " + except + " " + y + ") " + except + " " + z,
                x + " " + except + " (" + y + " " + union + " " + z + ")"));
        rules.add(new Rule(x + " " + except + " (" + y + " " + except + " " + z + ")",
                "(" + x + " " + except + " " + y + ") " + union + " (" + x + " " + intersect + " " + z
                        + ")"));

        // DISTINCT redundancy
        rules.add(new Rule(distinctWrap(x + " " + union + " " + y, "d4"), x + " " + union + " " + y));
        rules.add(new Rule(distinctWrap(x + " " + intersect + " " + y, "d5"), x + " " + intersect + " " + y));
        rules.add(new Rule(distinctWrap(x + " " + except + " " + y, "d6"), x + " " + except + " " + y));

        return rules;
    }

    private List<Rule> getBagRules(String x, String y, String z, String empty) {
        String union = "UNION ALL";
        String intersect = "INTERSECT ALL";
        String except = "EXCEPT ALL";

        List<Rule> rules = new ArrayList<>();

        // Commutativity
        rules.add(new Rule(x + " " + union + " " + y, y + " " + union + " " + x));
        rules.add(new Rule(x + " " + intersect + " " + y, y + " " + intersect + " " + x));

        // Associativity
        rules.add(new Rule("(" + x + " " + union + " " + y + ") " + union + " " + z,
                x + " " + union + " (" + y + " " + union + " " + z + ")"));
        rules.add(new Rule("(" + x + " " + intersect + " " + y + ") " + intersect + " " + z,
                x + " " + intersect + " (" + y + " " + intersect + " " + z + ")"));

        // Empty set
        rules.add(new Rule(x + " " + union + " " + empty, x));
        rules.add(new Rule(x + " " + intersect + " " + empty, empty));
        rules.add(new Rule(x + " " + except + " " + empty, x));
        rules.add(new Rule(empty + " " + except + " " + x, empty));

        // Idempotence for INTERSECT ALL and EXCEPT ALL
        rules.add(new Rule(x + " " + intersect + " " + x, x));
        rules.add(new Rule(x + " " + except + " " + x, empty));

        return rules;
    }

    private String distinctWrap(String query, String alias) {
        return "SELECT DISTINCT * FROM (" + query + ") AS " + alias;
    }

    private static class Rule {
        private final String leftQuery;
        private final String rightQuery;

        Rule(String leftQuery, String rightQuery) {
            this.leftQuery = leftQuery;
            this.rightQuery = rightQuery;
        }
    }
}
