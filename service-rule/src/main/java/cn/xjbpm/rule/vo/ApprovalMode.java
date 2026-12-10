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

package cn.xjbpm.rule.vo;

/**
 * 审批模式枚举
 * <p>
 * 请求未携带时由 {@code ApprovalPolicy} 按 SELECTIVE 处理，不再默认全自动：
 * <ul>
 *   <li>AUTO: 工具自动执行，无需审批。仅由用户显式选择或无人值守定时任务使用；</li>
 *   <li>MANUAL: 所有工具调用都需要人工审批；</li>
 *   <li>SELECTIVE: 只读工具自动执行，写入/发送/安装/站点变更/Git/执行类与外部工具需要审批，
 *       并额外包含调用方指定的工具；</li>
 *   <li>DENY: 无人值守未开启，需审批工具自动拒绝。</li>
 * </ul>
 */
public enum ApprovalMode {
    AUTO,
    MANUAL,
    SELECTIVE,
    DENY
}
