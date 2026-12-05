package com.testpilot.planner;

import java.util.Arrays;
import java.util.List;

public enum TestingSkill {
    CONTRACT("依据已声明的响应状态和 Schema 设计代表性的功能用例。"),
    BOUNDARY("每个异常用例只改变一个契约约束，例如省略必填字段或使用长度、数值的边界。"),
    WORKFLOW("为自然的业务流程设计依赖。仅使用已声明的响应字段和请求参数构造变量传递。");

    private final String guidance;

    TestingSkill(String guidance) {
        this.guidance = guidance;
    }

    public String guidance() {
        return guidance;
    }

    public static List<Descriptor> catalog() {
        return Arrays.stream(values()).map(skill -> new Descriptor(skill.name(), skill.guidance)).toList();
    }

    public record Descriptor(String name, String guidance) {}
}
