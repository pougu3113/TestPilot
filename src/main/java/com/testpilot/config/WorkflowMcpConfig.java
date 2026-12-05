package com.testpilot.config;

import com.testpilot.planner.TestingSkill;
import com.testpilot.workflow.CheckpointStore;
import com.testpilot.workflow.RunEvaluation;
import org.springframework.ai.tool.ToolCallbackProvider;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.ai.tool.method.MethodToolCallbackProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.List;
import java.util.UUID;

@Configuration
public class WorkflowMcpConfig {
    @Bean
    ToolCallbackProvider testPilotMcpTools(CheckpointStore checkpoints) {
        return MethodToolCallbackProvider.builder().toolObjects(new WorkflowTools(checkpoints)).build();
    }

    public record WorkflowTools(CheckpointStore checkpoints) {
        @Tool(name = "list_testing_skills", description = "List TestPilot's built-in API test planning skills")
        public List<TestingSkill.Descriptor> listSkills() {
            return TestingSkill.catalog();
        }

        @Tool(name = "get_run_evaluation", description = "Read counts and assertion metrics for a TestPilot run")
        public RunEvaluation evaluation(@ToolParam(description = "TestPilot run ID as a UUID") String runId) {
            return checkpoints.load(UUID.fromString(runId)).evaluation();
        }
    }
}
