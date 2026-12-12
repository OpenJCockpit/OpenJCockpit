package nl.metafactory.agents.graph;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** The Java twin of the designer core's {@code parseComparison}, plus the evaluation the designer does not have. */
class ConditionEvaluatorTest {

    @Test
    void parsesExactlyOneComparisonLikeTheDesignerCore() {
        assertThat(ConditionEvaluator.parse("{{a.text}} >= 3")).isEqualTo(new ConditionEvaluator.Comparison(null, ">=", "{{a.text}}", "3"));
        assertThat(ConditionEvaluator.parse("x contains y").operator()).isEqualTo("contains");
        assertThat(ConditionEvaluator.parse("{{a.text}} == b").left()).isEqualTo("{{a.text}}");
        // operators inside a reference are masked
        assertThat(ConditionEvaluator.parse("{{a.x>y}} != 1").operator()).isEqualTo("!=");
        assertThat(ConditionEvaluator.parse("").problem()).isEqualTo("when must contain a comparison operator.");
        assertThat(ConditionEvaluator.parse(null).problem()).isEqualTo("when must contain a comparison operator.");
        assertThat(ConditionEvaluator.parse("a == b == c").problem()).isEqualTo("when must contain exactly one comparison operator.");
        assertThat(ConditionEvaluator.parse("== b").problem()).isEqualTo("both sides of the comparison must be non-empty.");
        assertThat(ConditionEvaluator.parse("a <").problem()).isEqualTo("both sides of the comparison must be non-empty.");
    }

    @Test
    void comparesNumbersNumericallyAndTextAsText() {
        assertThat(ConditionEvaluator.evaluate("10 > 9", s -> s)).isTrue();
        assertThat(ConditionEvaluator.evaluate("10 < 9", s -> s)).isFalse();
        assertThat(ConditionEvaluator.evaluate("2.5 >= 2.5", s -> s)).isTrue();
        assertThat(ConditionEvaluator.evaluate("2 <= 1", s -> s)).isFalse();
        assertThat(ConditionEvaluator.evaluate("1.0 == 1", s -> s)).isTrue();
        assertThat(ConditionEvaluator.evaluate("1 != 2", s -> s)).isTrue();
        assertThat(ConditionEvaluator.evaluate("1 != 1", s -> s)).isFalse();
        assertThat(ConditionEvaluator.evaluate("abc == abc", s -> s)).isTrue();
        assertThat(ConditionEvaluator.evaluate("abc != abd", s -> s)).isTrue();
        assertThat(ConditionEvaluator.evaluate("abc > abb", s -> s)).isFalse();
        assertThat(ConditionEvaluator.evaluate("abc < abd", s -> s)).isFalse();
        assertThat(ConditionEvaluator.evaluate("abc >= abc", s -> s)).isFalse();
        assertThat(ConditionEvaluator.evaluate("abc <= abc", s -> s)).isFalse();
        assertThat(ConditionEvaluator.evaluate("hello world contains world", s -> s)).isTrue();
        assertThat(ConditionEvaluator.evaluate("hello contains world", s -> s)).isFalse();
    }

    @Test
    void resolvesReferencesAndUnquotesBothSides() {
        assertThat(ConditionEvaluator.evaluate("{{a.text}} == \"yes\"", s -> s.replace("{{a.text}}", "yes"))).isTrue();
        assertThat(ConditionEvaluator.evaluate("{{a.text}} == 'yes'", s -> s.replace("{{a.text}}", "'yes'"))).isTrue();
        assertThat(ConditionEvaluator.evaluate("{{a.text}} == \"", s -> s.replace("{{a.text}}", "\""))).isTrue();
    }

    @Test
    void anInvalidConditionIsRefused() {
        assertThatThrownBy(() -> ConditionEvaluator.evaluate("nothing", s -> s)).isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Invalid condition 'nothing'");
    }
}
