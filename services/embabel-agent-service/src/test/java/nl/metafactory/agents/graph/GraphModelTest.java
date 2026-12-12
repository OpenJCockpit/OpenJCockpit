package nl.metafactory.agents.graph;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class GraphModelTest {

    @Test
    void parsesNodesEdgesInSavedOrderSettingsAndVariableDefaults() {
        var doc = GraphFixtures.graph().agent("a", "local:a").agent("b", "local:b", "", "all").maxIterations(3).variable("tone", "formal")
                .edge("input", "a").edge("input", "b").edge("a", "b").build();
        ((List<Object>) doc.get("variables")).add(Map.of("name", "nodefault", "type", "string"));
        ((List<Map<String, Object>>) doc.get("edges")).get(0).remove("id");

        var model = GraphModel.parse(doc);

        assertThat(model.inputNodeId()).isEqualTo("input");
        assertThat(model.node("b").joinAll()).isTrue();
        assertThat(model.node("a").joinAll()).isFalse();
        assertThat(model.outgoing("input")).extracting(GraphModel.Edge::targetNode).containsExactly("a", "b");
        assertThat(model.outgoing("input").get(0).id()).isEqualTo("edge0");
        assertThat(model.incoming("b")).hasSize(2);
        assertThat(model.outgoing("b")).isEmpty();
        assertThat(model.maxIterations()).isEqualTo(3);
        assertThat(model.variables()).containsExactly(Map.entry("tone", "formal"));
        assertThat(model.nodes()).hasSize(3);
        assertThat(model.hasPath("a", "b")).isTrue();
        assertThat(model.hasPath("b", "a")).isFalse();
        assertThat(model.forwardIncoming("b")).hasSize(2);
    }

    @Test
    void recognisesLoopBackAndSelfEdgesAndDefaultsWithoutSettings() {
        var doc = GraphFixtures.graph().agent("a", "local:a").agent("b", "local:b")
                .edge("input", "a").edge("a", "b").edge("b", "a").edge("b", "b").build();

        var model = GraphModel.parse(doc);

        assertThat(model.maxIterations()).isZero();
        assertThat(model.isBackEdge(model.outgoing("b").get(0))).isTrue();
        assertThat(model.isBackEdge(model.outgoing("b").get(1))).isTrue();
        assertThat(model.isBackEdge(model.outgoing("a").get(0))).isFalse();
        assertThat(model.forwardIncoming("a")).extracting(GraphModel.Edge::sourceNode).containsExactly("input");
        assertThat(model.descendants("a")).containsExactlyInAnyOrder("a", "b");
        assertThat(GraphModel.parse(Map.of()).inputNodeId()).isNull();
    }
}
