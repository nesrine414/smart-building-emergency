package com.smartbuilding.ai;

import dev.langchain4j.http.client.jdk.JdkHttpClient;
import dev.langchain4j.mcp.McpToolProvider;
import dev.langchain4j.mcp.client.DefaultMcpClient;
import dev.langchain4j.mcp.client.McpClient;
import dev.langchain4j.mcp.client.transport.McpTransport;
import dev.langchain4j.mcp.client.transport.http.StreamableHttpMcpTransport;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.ollama.OllamaChatModel;
import dev.langchain4j.service.AiServices;
import dev.langchain4j.service.tool.ToolProvider;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.inject.Produces;
import jakarta.inject.Inject;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.Map;
import java.util.logging.Level;
import java.util.logging.Logger;

@ApplicationScoped
public class AiAgentFactory {

    private static final Logger LOG = Logger.getLogger(AiAgentFactory.class.getName());

    @Inject
    private BuildingTools buildingTools;

    @Produces
    @ApplicationScoped
    public EmergencyAiAgent createEmergencyAiAgent() {
        String baseUrl = config("ollama.base.url", "OLLAMA_BASE_URL", "http://localhost:11434");
        String modelName = config("ollama.model.name", "OLLAMA_MODEL_NAME", "llama3.2:3b");

        ChatModel chatModel = OllamaChatModel.builder()
                .baseUrl(baseUrl)
                .modelName(modelName)
                .temperature(0.2) // Température basse pour éviter les hallucinations
                .timeout(Duration.ofSeconds(180))
                .build();

        String mcpServerUrl = config("mcp.server.url", "MCP_SERVER_URL", null);
        String mcpAuthToken = config("mcp.auth.token", "MCP_AUTH_TOKEN", null);

        var builder = AiServices.builder(EmergencyAiAgent.class)
                .chatModel(chatModel);

        ToolProvider mcpToolProvider = (mcpServerUrl != null && !mcpServerUrl.isBlank())
                ? createMcpToolProvider(mcpServerUrl.trim(), mcpAuthToken)
                : null;

        if (mcpToolProvider != null) {
            LOG.info("AiAgentFactory: MCP ToolProvider active at " + mcpServerUrl);
            return builder.toolProvider(mcpToolProvider).build();
        }
        LOG.info("AiAgentFactory: using local BuildingTools (MCP_SERVER_URL not set or unavailable)");
        return builder.tools(buildingTools).build();
    }

    private ToolProvider createMcpToolProvider(String mcpServerUrl, String mcpAuthToken) {
        try {
            StreamableHttpMcpTransport.Builder transportBuilder = StreamableHttpMcpTransport.builder()
                    .url(mcpServerUrl)
                    .httpClientBuilder(JdkHttpClient.builder()
                            .httpClientBuilder(HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1)));
            if (mcpAuthToken != null && !mcpAuthToken.isBlank()) {
                transportBuilder.customHeaders(Map.of("Authorization", "Bearer " + mcpAuthToken.trim()));
            }
            McpTransport transport = transportBuilder.build();

            McpClient mcpClient = DefaultMcpClient.builder()
                    .transport(transport)
                    .build();

            return McpToolProvider.builder()
                    .mcpClients(mcpClient)
                    .build();
        } catch (Exception e) {
            LOG.log(Level.WARNING, "Failed to connect to MCP server at " + mcpServerUrl + ", falling back to local tools", e);
            return null;
        }
    }

    private static String config(String sysProp, String envVar, String defaultValue) {
        String value = System.getProperty(sysProp);
        if (value == null || value.isBlank()) {
            value = System.getenv(envVar);
        }
        return (value == null || value.isBlank()) ? defaultValue : value;
    }
}