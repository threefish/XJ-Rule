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

import cn.xjbpm.rule.security.RequireRole;
import cn.xjbpm.rule.service.MessageRouteService;
import cn.xjbpm.rule.vo.MessageRouteVO;
import cn.xjbpm.rule.vo.RuleFlowVO;
import cn.xjbpm.rule.vo.common.IDRequestVO;
import cn.xjbpm.rule.vo.common.PageVO;
import cn.xjbpm.rule.vo.common.ResultVO;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 消息路由管理API
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@RequireRole(RequireRole.Role.ADMIN)
@RestController
@RequestMapping("/manage/ruleflow/route")
@AllArgsConstructor
@Slf4j
public class MessageRouteApi {

    private final MessageRouteService messageRouteService;

    @PostMapping("/page")
    public ResultVO<PageVO<MessageRouteVO>> page(Pageable pageable, @RequestBody MessageRouteVO.PageQuery query) {
        Page<MessageRouteVO> page = messageRouteService.findPage(query, pageable);
        return ResultVO.success(PageVO.of(page));
    }

    @PostMapping("/details")
    public ResultVO<MessageRouteVO> details(@Validated @RequestBody IDRequestVO request) {
        return ResultVO.success(messageRouteService.findById(request.getId()));
    }

    @PostMapping("/save")
    public ResultVO<Boolean> save(@Validated @RequestBody MessageRouteVO request) {
        return ResultVO.success(messageRouteService.save(request));
    }

    @PostMapping("/delete")
    public ResultVO<Boolean> delete(@Validated @RequestBody IDRequestVO request) {
        return ResultVO.success(messageRouteService.deleteById(request.getId()));
    }

    @PostMapping("/enable")
    public ResultVO<Boolean> enable(@Validated @RequestBody IDRequestVO request) {
        return ResultVO.success(messageRouteService.enable(request.getId()));
    }

    @PostMapping("/disable")
    public ResultVO<Boolean> disable(@Validated @RequestBody IDRequestVO request) {
        return ResultVO.success(messageRouteService.disable(request.getId()));
    }

    @PostMapping("/bound-flows")
    public ResultVO<List<RuleFlowVO>> boundFlows(@Validated @RequestBody IDRequestVO request) {
        return ResultVO.success(messageRouteService.findBoundFlows(request.getId()));
    }

    @PostMapping("/by-flow")
    public ResultVO<List<MessageRouteVO>> byFlow(@RequestBody FlowKeyRequest request) {
        return ResultVO.success(messageRouteService.findByFlowKey(request.getRuleFlowKey()));
    }

    @Data
    public static class FlowKeyRequest {
        private String ruleFlowKey;
    }
}
