package com.smartbuilding.ai;

import dev.langchain4j.mcp.client.DefaultMcpClient;
import dev.langchain4j.mcp.client.McpClient;
import dev.langchain4j.mcp.client.McpToolProvider;
import dev.langchain4j.mcp.client.transport.McpTransport;
import dev.langchain4j.mcp.client.transport.http.HttpMcpTransport;
import dev.langchain4j.model.chat.ChatLanguageModel;
import dev.langchain4j.model.ollama.OllamaChatModel;
import dev.langchain4j.service.AiServices;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.inject.Produces;
import jakarta.inject.Inject;
import java.time.Duration;
import java.util.List;
import java.util.Optional;

@ApplicationScoped
public class AiAgentFactory {

    @Inject
    private BuildingTools buildingTools;

    @Produces
    @ApplicationScoped
    public EmergencyAiAgent createEmergencyAiAgent() {
        String baseUrl = System.getProperty("ollama.base.url", "http://localhost:11434");
        String modelName = System.getProperty("ollama.model.name", "llama3.2:3b");

        ChatLanguageModel chatModel = OllamaChatModel.builder()
                .baseUrl(baseUrl)
                .modelName(modelName)
                .temperature(0.2) // Température basse pour éviter les hallucinations
                .timeout(Duration.ofSeconds(180))
                .build();

        // MCP Server configuration (optional - falls back to BuildingTools if not set)
        String mcpServerUrl = System.getProperty("mcp.server.url");
        String mcpAuthToken = System.getProperty("mcp.auth.token");

        List<Object> tools = Optional.ofNullable(mcpServerUrl)
                .filter(url -> !url.isBlank())
                .map(url -> createMcpTools(url, mcpAuthToken))
                .orElseGet(() -> List.of(buildingTools));

        return AiServices.builder(EmergencyAiAgent.class)
                .chatLanguageModel(chatModel)
                .tools(tools)
                .build();
    }

    private List<Object> createMcpTools(String mcpServerUrl, String mcpAuthToken) {
        try {
            McpTransport transport = HttpMcpTransport.builder()
                    .url(mcpServerUrl)
                    .authToken(mcpAuthToken)
                    .build();

            McpClient mcpClient = DefaultMcpClient.builder()
                    .transport(transport)
                    .build();

            McpToolProvider toolProvider = McpToolProvider.builder()
                    .mcpClients(mcpClient)
                    .build();

            return List.of(toolProvider);
        } catch (Exception e) {
            // Log and fall back to local tools if MCP connection fails
            System.err.println("Failed to connect to MCP server at " + mcpServerUrl + ", falling back to local tools: " + e.getMessage());
            return List.of(buildingTools);
        }
    }
}