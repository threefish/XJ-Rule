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
 * 自动化执行中预算用尽：向上抛出以便本次运行被标记为 FAILED，
 * 交互聊天不走该异常（改为发送结构化错误事件后正常结束）。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
public class LlmQuotaExceededException extends RuntimeException {

    public LlmQuotaExceededException(String message) {
        super(message);
    }
}
