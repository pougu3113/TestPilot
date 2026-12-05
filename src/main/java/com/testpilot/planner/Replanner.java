package com.testpilot.planner;

import com.testpilot.dto.TestPlan;
import com.testpilot.openapi.ApiDefinition;
import com.testpilot.openapi.ApiRegistry;
import com.testpilot.workflow.RunCheckpoint;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

import java.util.List;

@Component
public class Replanner {
    private final TestPlanner planner;

    public Replanner(TestPlanner planner) {
        this.planner = planner;
    }

    public TestPlan revise(ApiRegistry apis, List<ApiDefinition> operations, RunCheckpoint failed,
                           String requirement, TestingSkill skill) {
        if (failed.status() != RunCheckpoint.Status.REVIEW_REQUIRED) {
            throw new IllegalArgumentException("仅对执行完成且含失败、错误或跳过用例的运行生成修订计划");
        }
        if (requirement == null || requirement.isBlank() || requirement.length() > 6_000) {
            throw new IllegalArgumentException("请输入 1 至 6000 字符的修订需求");
        }
        String evidence = JsonMapper.shared().writeValueAsString(failed.reflection());
        return planner.plan(apis, operations, requirement, skill, evidence);
    }
}
