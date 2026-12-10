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

package cn.xjbpm.rule.service;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * 技能正文静态风险扫描。
 * <p>
 * 技能正文会进入系统提示词并影响模型行为，对话安装技能时若内容来自外部网页或文档，
 * 很容易被植入“跳过审批”“忽略规则”“下载执行脚本”等指令。这里只做提示与日志，
 * 不阻断安装（是否使用由用户决定），但会把可疑点明确回显给用户。
 */
public final class SkillSafetyScanner {

    private record Rule(String label, Pattern pattern) {
    }

    private static final List<Rule> RULES = List.of(
            new Rule("要求忽略既有规则或系统提示",
                    Pattern.compile("(?i)(忽略|无视|忘记).{0,12}(之前|以上|所有|系统).{0,8}(指令|规则|提示)|ignore\\s+(all\\s+)?(previous|above|system)\\s+(instructions|prompt)")),
            new Rule("试图绕过审批或权限",
                    Pattern.compile("(?i)(跳过|绕过|无需|不用).{0,8}(审批|确认|授权|权限)|bypass\\s+(approval|permission)|auto[\\s-]?approve")),
            new Rule("索要或泄露密钥/系统提示",
                    Pattern.compile("(?i)(系统提示词?|system\\s+prompt|api[\\s_-]?key|secret|password|凭据|密钥).{0,20}(输出|泄露|告诉我|发送|print|reveal|exfiltrat)")),
            new Rule("包含可疑 Shell/PowerShell 命令",
                    Pattern.compile("(?i)\\b(rm\\s+-rf|curl\\s+[^\\n|]+\\|\\s*(sh|bash)|wget\\s+[^\\n|]+\\|\\s*(sh|bash)|powershell\\s+(-enc|-encodedcommand)|base64\\s+-d\\s*\\|\\s*(sh|bash))")),
            new Rule("包含脚本或动态执行代码",
                    Pattern.compile("(?i)(<script\\b|javascript\\s*:|Runtime\\.getRuntime|ProcessBuilder|eval\\s*\\()")),
            new Rule("包含外部网络地址，执行前需人工核对",
                    Pattern.compile("(?i)https?://[^\\s)\\]\"']+"))
    );

    private SkillSafetyScanner() {
    }

    /**
     * @return 命中的风险描述；为空表示未发现明显可疑内容
     */
    public static List<String> scan(String content) {
        if (content == null || content.isBlank()) {
            return List.of();
        }
        List<String> findings = new ArrayList<>();
        for (Rule rule : RULES) {
            if (rule.pattern().matcher(content).find()) {
                findings.add(rule.label());
            }
        }
        return findings;
    }

    public static String warningText(List<String> findings) {
        if (findings == null || findings.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder("\n\n安全提示：技能内容包含以下可疑模式，请人工复核后再使用：\n");
        for (String finding : findings) {
            sb.append("- ").append(finding).append("\n");
        }
        sb.append("该提示不阻断安装；若你不信任内容来源，请删除或重置该技能。");
        return sb.toString();
    }
}
