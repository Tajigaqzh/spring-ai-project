package com.hp.springaiproject.tool;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import static org.assertj.core.api.Assertions.assertThat;

class ToolServiceTests {
    private final ToolService tools = new ToolService();

    @Test
    void reportsRunningJavaVersion() {
        assertThat(tools.shellCommandTool("java-version")).isEqualTo("Java " + Runtime.version());
    }

    @Test
    @EnabledIfSystemProperty(named = "test.node.version", matches = "v.+")
    void reportsInstalledNodeVersion() {
        assertThat(tools.shellCommandTool("node-version")).isEqualTo("Node.js " + System.getProperty("test.node.version"));
    }

    @Test
    void rejectsAdditionalArguments() {
        assertThat(tools.shellCommandTool("node --version extra")).isEqualTo("仅支持 java-version 和 node-version");
    }
}
