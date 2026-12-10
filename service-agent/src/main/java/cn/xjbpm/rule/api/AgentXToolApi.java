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
package cn.xjbpm.rule.api;

import cn.xjbpm.rule.agentx.tools.AgentXToolDescriptorService;
import cn.xjbpm.rule.security.RequireRole;
import cn.xjbpm.rule.vo.AgentXToolVO;
import cn.xjbpm.rule.vo.common.ResultVO;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 智能助手：工具清单（选择性审批面板数据）。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@RequireRole(RequireRole.Role.ANY)
@RestController
@RequestMapping("/api/agentx/tool")
@RequiredArgsConstructor
public class AgentXToolApi {

    private final AgentXToolDescriptorService descriptorService;

    @GetMapping("/list")
    public ResultVO<AgentXToolVO.Catalog> list() {
        return ResultVO.success(descriptorService.describe());
    }
}
