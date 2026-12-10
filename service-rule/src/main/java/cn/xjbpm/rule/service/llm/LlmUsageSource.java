/**
 * Copyright 2025 threefish.
 * <p>
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 * <p>
 * http://www.apache.org/licenses/LICENSE-2.0
 */
package cn.xjbpm.rule.service.llm;

/**
 * LLM 调用来源，用于用量账本归因与统计。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
public enum LlmUsageSource {

    /** 交互聊天主流程 */
    CHAT,
    /** 定时/触发自动化 */
    AUTOMATION,
    /** 上下文压缩 */
    COMPRESS,
    /** 循环诊断 */
    LOOP_DETECT,
    /** 聊天内自动图片理解 */
    VISION,
    /** vision_understand 工具 */
    VISION_TOOL,
    /** 规则流 AI 节点 */
    RULEFLOW_AI,
    /** 页面内 AI 生成（结构化数据生成抽屉） */
    AI_GENERATE

}
