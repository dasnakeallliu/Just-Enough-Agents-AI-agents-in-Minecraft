package com.justenoughagents.graph;

import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class GraphModelTest {

    @Test
    void parsesAgentJsonAndComputesNonOverlappingLayeredLayout() {
        String nodes = """
                [
                  {"id":"ore","label":"Raw Iron","subtitle":"Y:-64..72","category":"resource"},
                  {"id":"smelt","label":"Furnace","subtitle":"Smelt","category":"machine"},
                  {"id":"ingot","label":"Iron Ingot","subtitle":"x9","category":"goal"}
                ]
                """;
        String edges = """
                [
                  {"from":"ore","to":"smelt","label":"input"},
                  {"from":"smelt","to":"ingot","label":"output"}
                ]
                """;

        GraphModel.GraphDocument doc = GraphModel.fromAgentJson("Iron Line", nodes, edges);
        assertEquals(3, doc.nodes().size());
        assertEquals(2, doc.edges().size());

        Map<String, GraphModel.NodeBox> layout = GraphModel.computeLayeredLayout(doc);
        assertEquals(3, layout.size());
        assertTrue(layout.get("ore").y() < layout.get("smelt").y());
        assertTrue(layout.get("smelt").y() < layout.get("ingot").y());
    }

    @Test
    void handlesCyclicGraphSafely() {
        String nodes = "[{\"id\":\"a\",\"label\":\"A\"},{\"id\":\"b\",\"label\":\"B\"}]";
        String edges = "[{\"from\":\"a\",\"to\":\"b\"},{\"from\":\"b\",\"to\":\"a\"}]";
        GraphModel.GraphDocument doc = GraphModel.fromAgentJson("Cycle", nodes, edges);
        Map<String, GraphModel.NodeBox> layout = GraphModel.computeLayeredLayout(doc);
        assertEquals(2, layout.size());
        assertNotEquals(layout.get("a").y(), layout.get("b").y());
    }
}
