/**
 * Copyright 2025 threefish.
 * <p>
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 * <p>
 * http://www.apache.org/licenses/LICENSE-2.0
 */

package cn.xjbpm.rule;

import cn.xjbpm.rule.plugin.worker.PluginWorkerMain;

/**
 * 应用统一入口。
 * <p>
 * fat jar 部署时子 JVM 无法用 {@code -cp} 看到 BOOT-INF 里的类，worker 改为用
 * {@code -Drule.plugin.worker.child=true -jar app.jar} 重新进入；这里必须在
 * {@link RuleEngineApplication} 初始化（含日志框架）之前转入 worker，避免污染 worker 的 stdout 协议。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
public final class RuleEngineLauncher {

    private RuleEngineLauncher() {
    }

    public static void main(String[] args) {
        if (Boolean.getBoolean(PluginWorkerMain.BOOTSTRAP_PROPERTY)) {
            PluginWorkerMain.main(args);
            return;
        }
        RuleEngineApplication.main(args);
    }
}
