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

import cn.xjbpm.rule.agentx.AgentXException;
import cn.xjbpm.rule.agentx.memory.AgentXMemoryItem;
import cn.xjbpm.rule.agentx.memory.AgentXMemoryService;
import cn.xjbpm.rule.security.RequireRole;
import cn.xjbpm.rule.service.UserContext;
import cn.xjbpm.rule.vo.AgentXMemoryVO;
import cn.xjbpm.rule.vo.common.ResultVO;
import cn.xjbpm.rule.constant.Messages;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 智能助手：记忆管理。
 * <p>
 * 个人记忆按登录用户隔离；全局记忆所有登录用户可读，写与删仅管理员。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@RequireRole(RequireRole.Role.ANY)
@RestController
@RequestMapping("/api/agentx/memory")
@RequiredArgsConstructor
public class AgentXMemoryApi {

    private final AgentXMemoryService memoryService;

    @PostMapping("/list")
    public ResultVO<List<AgentXMemoryItem>> list(@RequestBody(required = false) AgentXMemoryVO.ListRequest request) {
        AgentXMemoryVO.ListRequest query = request == null ? new AgentXMemoryVO.ListRequest() : request;
        List<AgentXMemoryItem> items = memoryService
                .list(requireUser(), query.getScope(), query.getKeyword(), query.getLimit())
                .stream().map(AgentXMemoryItem::from).toList();
        return ResultVO.success(items);
    }

    @PostMapping("/save")
    public ResultVO<AgentXMemoryItem> save(@RequestBody AgentXMemoryVO.SaveRequest request) {
        AgentXMemoryItem item = AgentXMemoryItem.from(memoryService.save(requireUser(), UserContext.isAdmin(),
                request.getScope(), request.getKey(), request.getContent(),
                request.getCategory(), request.getImportance()));
        return ResultVO.success(item);
    }

    @PostMapping("/delete")
    public ResultVO<String> delete(@RequestBody AgentXMemoryVO.DeleteRequest request) {
        memoryService.delete(requireUser(), UserContext.isAdmin(), request.getId());
        return ResultVO.success(Messages.OK);
    }

    private String requireUser() {
        return UserContext.requireUsername(
                () -> new AgentXException(AgentXException.CODE_FORBIDDEN, Messages.NOT_LOGGED_IN));
    }
}
