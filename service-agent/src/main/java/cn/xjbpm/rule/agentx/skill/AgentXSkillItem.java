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
package cn.xjbpm.rule.agentx.skill;

import cn.xjbpm.rule.constant.TimeFormats;

import com.fasterxml.jackson.annotation.JsonFormat;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 技能列表项：name/description 来自 SKILL.md frontmatter，files 是技能目录内的参考资料。
 * <p>
 * {@code builtin/displayName/mirrored} 由「技能管理」同步标记给出：原生文件技能默认
 * false/null/false，镜像技能带 DB 侧展示名与内置标记。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
public record AgentXSkillItem(String name, String description, String scope, String ownerId,
                              List<String> files,
                              @JsonFormat(pattern = TimeFormats.DATE_TIME_PATTERN, timezone = TimeFormats.ZONE_GMT8)
                              LocalDateTime updateTime,
                              Boolean builtin, String displayName, boolean mirrored) {
}
