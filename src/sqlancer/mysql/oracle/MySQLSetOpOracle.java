package sqlancer.mysql.oracle;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

import sqlancer.ComparatorHelper;
import sqlancer.Randomly;
import sqlancer.common.oracle.TestOracle;
import sqlancer.common.query.ExpectedErrors;
import sqlancer.mysql.MySQLErrors;
import sqlancer.mysql.MySQLGlobalState;
import sqlancer.mysql.MySQLSchema.MySQLColumn;
import sqlancer.mysql.MySQLSchema.MySQLTables;
import sqlancer.mysql.MySQLVisitor;
import sqlancer.mysql.ast.MySQLColumnReference;
import sqlancer.mysql.ast.MySQLConstant;
import sqlancer.mysql.ast.MySQLExpression;
import sqlancer.mysql.ast.MySQLSelect;
import sqlancer.mysql.ast.MySQLTableReference;
import sqlancer.mysql.gen.MySQLExpressionGenerator;

public class MySQLSetOpOracle implements TestOracle<MySQLGlobalState> {

        private final MySQLGlobalState state;
        private final ExpectedErrors errors = new ExpectedErrors();
        private MySQLExpressionGenerator gen;
        private List<MySQLExpression> fetchColumns;
        private List<MySQLExpression> fromList;

        public MySQLSetOpOracle(MySQLGlobalState globalState) {
                state = globalState;
                MySQLErrors.addExpressionErrors(errors);
        }

        @Override
        public void check() throws Exception {
                MySQLTables tables = state.getSchema().getRandomTableNonEmptyTables();
                List<MySQLColumn> columns = tables.getColumns();

                gen = new MySQLExpressionGenerator(state).setColumns(columns);
                fetchColumns = Randomly.nonEmptySubset(columns).stream().map(c -> new MySQLColumnReference(c, null))
                                .collect(Collectors.toList());
                fromList = tables.getTables().stream().map(MySQLTableReference::new).collect(Collectors.toList());

                MySQLExpression xPredicate = gen.generateExpression();
                MySQLExpression yPredicate = gen.generateExpression();
                MySQLExpression zPredicate = gen.generateExpression();

                String x = buildSelect(xPredicate);
                String y = buildSelect(yPredicate);
                String z = buildSelect(zPredicate);
                String empty = buildSelect(MySQLConstant.createFalse());

                boolean setSemantics = Randomly.getBoolean();

                Rule rule = setSemantics ? Randomly.fromList(getSetRules(x, y, z, empty))
                                : Randomly.fromList(getBagRules(x, y, z, empty));
                List<String> combined = new ArrayList<>();
                combined.add(rule.rightQuery);

                List<String> leftResult = ComparatorHelper.getResultSetFirstColumnAsString(rule.leftQuery, errors,
                                state);
                List<String> rightResult = ComparatorHelper.getResultSetFirstColumnAsString(rule.rightQuery, errors,
                                state);
                ComparatorHelper.assumeResultSetsAreEqual(leftResult, rightResult, rule.leftQuery, combined, state);
        }

        private String buildSelect(MySQLExpression predicate) {
                MySQLSelect select = new MySQLSelect();
                select.setSelectType(MySQLSelect.SelectType.ALL);
                select.setFetchColumns(fetchColumns);
                select.setFromList(fromList);
                select.setWhereClause(predicate);
                return MySQLVisitor.asString(select);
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
                                "(" + x + " " + intersect + " " + y + ") " + union + " (" + x + " " + intersect + " "
                                                + z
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
                                "(" + x + " " + except + " " + z + ") " + union + " (" + y + " " + except + " " + z
                                                + ")"));
                rules.add(new Rule("(" + x + " " + intersect + " " + y + ") " + except + " " + z,
                                "(" + x + " " + except + " " + z + ") " + intersect + " (" + y + " " + except + " " + z
                                                + ")"));
                rules.add(new Rule(x + " " + except + " (" + y + " " + union + " " + z + ")",
                                "(" + x + " " + except + " " + y + ") " + intersect + " (" + x + " " + except + " " + z
                                                + ")"));
                rules.add(new Rule(x + " " + except + " (" + y + " " + intersect + " " + z + ")",
                                "(" + x + " " + except + " " + y + ") " + union + " (" + x + " " + except + " " + z
                                                + ")"));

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
