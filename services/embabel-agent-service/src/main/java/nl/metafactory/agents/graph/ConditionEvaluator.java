package nl.metafactory.agents.graph;

import java.util.ArrayList;
import java.util.List;
import java.util.function.UnaryOperator;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Java twin of the designer core's {@code parseComparison} (graph-execution spec section 3): a condition's
 * {@code when} is exactly one comparison {@code left OP right} with {@code OP} one of
 * {@code == != > < >= <= contains}. References inside {@code {{ }}} are masked while looking for the operator,
 * then resolved by the caller-supplied resolver before comparing. Shared fixtures keep the two grammars aligned.
 */
public final class ConditionEvaluator {

    private static final Pattern OPERATOR = Pattern.compile(">=|<=|==|!=|>|<|\\bcontains\\b");
    private static final Pattern REFERENCE = Pattern.compile("\\{\\{[^}]*}}");

    private ConditionEvaluator() {
    }

    /** A parsed comparison; {@code problem} is non-null when {@code when} is not exactly one comparison. */
    public record Comparison(String problem, String operator, String left, String right) {
    }

    public static Comparison parse(String when) {
        String text = when == null ? "" : when;
        Matcher refs = REFERENCE.matcher(text);
        StringBuilder masked = new StringBuilder();
        while (refs.find()) {
            refs.appendReplacement(masked, Matcher.quoteReplacement("\u0000".repeat(refs.group().length())));
        }
        refs.appendTail(masked);
        Matcher matcher = OPERATOR.matcher(masked);
        List<int[]> hits = new ArrayList<>();
        List<String> operators = new ArrayList<>();
        while (matcher.find()) {
            hits.add(new int[] {matcher.start(), matcher.end()});
            operators.add(matcher.group());
        }
        if (hits.isEmpty()) {
            return new Comparison("when must contain a comparison operator.", null, null, null);
        }
        if (hits.size() > 1) {
            return new Comparison("when must contain exactly one comparison operator.", null, null, null);
        }
        String left = text.substring(0, hits.get(0)[0]).trim();
        String right = text.substring(hits.get(0)[1]).trim();
        if (left.isEmpty() || right.isEmpty()) {
            return new Comparison("both sides of the comparison must be non-empty.", operators.get(0), left, right);
        }
        return new Comparison(null, operators.get(0), left, right);
    }

    /**
     * Evaluates {@code when}; {@code resolve} substitutes the references of one operand. Numbers compare
     * numerically when both sides are numbers; otherwise {@code ==}/{@code !=} compare the trimmed, unquoted text
     * and the ordering operators are false.
     */
    public static boolean evaluate(String when, UnaryOperator<String> resolve) {
        Comparison comparison = parse(when);
        if (comparison.problem() != null) {
            throw new IllegalArgumentException("Invalid condition '" + when + "': " + comparison.problem());
        }
        String left = unquote(resolve.apply(comparison.left()).trim());
        String right = unquote(resolve.apply(comparison.right()).trim());
        Double leftNumber = number(left);
        Double rightNumber = number(right);
        boolean numeric = leftNumber != null && rightNumber != null;
        return switch (comparison.operator()) {
            case "==" -> numeric ? leftNumber.equals(rightNumber) : left.equals(right);
            case "!=" -> numeric ? !leftNumber.equals(rightNumber) : !left.equals(right);
            case ">" -> numeric && leftNumber > rightNumber;
            case "<" -> numeric && leftNumber < rightNumber;
            case ">=" -> numeric && leftNumber >= rightNumber;
            case "<=" -> numeric && leftNumber <= rightNumber;
            default -> left.contains(right);
        };
    }

    private static final Pattern NUMBER = Pattern.compile("-?\\d+(\\.\\d+)?");

    private static Double number(String text) {
        return NUMBER.matcher(text).matches() ? Double.valueOf(text) : null;
    }

    private static String unquote(String text) {
        if (text.length() >= 2 && (text.startsWith("\"") && text.endsWith("\"") || text.startsWith("'") && text.endsWith("'"))) {
            return text.substring(1, text.length() - 1);
        }
        return text;
    }
}
