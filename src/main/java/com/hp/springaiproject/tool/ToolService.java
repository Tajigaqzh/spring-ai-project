package com.hp.springaiproject.tool;

import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;

@Service
public class ToolService {

    @Tool(description = "查询当前应用的 Java 版本或本机 Node.js 版本。查询两者时分别调用一次。")
    public String shellCommandTool(@ToolParam(description = "可选 java-version 或 node-version") String command) {
        return switch (command == null ? "" : command.strip()) {
            case "java-version", "java -version", "java --version" -> "Java " + Runtime.version();
            case "node-version", "node -v", "node --version" -> nodeVersion();
            default -> "仅支持 java-version 和 node-version";
        };
    }

    private String nodeVersion() {
        // 固定可执行文件和参数，避免将模型输入传给 Shell。
        Process process = null;
        try {
            process = new ProcessBuilder("node", "--version")
                    .redirectError(ProcessBuilder.Redirect.DISCARD).start();
            if (!process.waitFor(5, TimeUnit.SECONDS)) {
                return "查询 Node.js 版本超时";
            }
            if (process.exitValue() != 0) {
                return "查询 Node.js 版本失败，退出码 " + process.exitValue();
            }
            try (var reader = process.inputReader(StandardCharsets.UTF_8)) {
                String version = reader.readLine();
                return version == null || version.isBlank() ? "未获取到 Node.js 版本" : "Node.js " + version;
            }
        } catch (IOException e) {
            return "无法查询 Node.js 版本，请检查 Node.js 是否已安装并加入 PATH";
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return "查询 Node.js 版本被中断";
        } finally {
            if (process != null && process.isAlive()) {
                process.destroyForcibly();
            }
        }
    }

}
