/**
 * Copyright 2025 threefish.
 * <p>
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 * <p>
 * http://www.apache.org/licenses/LICENSE-2.0
 * <p>
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package cn.xjbpm.rule.agentx.permission;

import java.util.Locale;

/**
 * 会话级权限模式。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
public enum AgentXPermissionMode {

    /** 完全访问：全部工具免审批（含 DDL），高风险由 UI 提示。 */
    FULL,
    /** 自动审批：全部工具自动通过，仅 DDL 强制人工审批。 */
    AUTO,
    /** 选择性审批：预选工具 + DDL 需要人工审批，其余自动通过。 */
    SELECTIVE;

    /** 空值与未知值按 AUTO 处理，兼容上线前的历史会话。 */
    public static AgentXPermissionMode parse(String raw) {
        if (raw == null || raw.isBlank()) {
            return AUTO;
        }
        try {
            return valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            return AUTO;
        }
    }
}
