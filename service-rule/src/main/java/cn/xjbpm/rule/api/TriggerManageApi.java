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

/**
 * 触发器管理API
 */
package cn.xjbpm.rule.api;

import cn.xjbpm.rule.security.RequireRole;
import cn.xjbpm.rule.service.TriggerService;
import cn.xjbpm.rule.vo.RuleFlowVO;
import cn.xjbpm.rule.vo.TriggerVO;
import cn.xjbpm.rule.vo.common.IDRequestVO;
import cn.xjbpm.rule.vo.common.PageVO;
import cn.xjbpm.rule.vo.common.ResultVO;
import org.springframework.validation.annotation.Validated;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/**
 * TriggerManageApi服务
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@RequireRole(RequireRole.Role.ADMIN)
@RestController
@RequestMapping("/manage/ruleflow/trigger")
@AllArgsConstructor
@Slf4j
public class TriggerManageApi {

    private final TriggerService triggerService;

    @PostMapping("/page")
    public ResultVO<PageVO<TriggerVO>> page(Pageable pageable, @RequestBody TriggerVO.PageQuery query) {
        Page<TriggerVO> page = triggerService.findPage(query.getName(), query.getType(), query.getStatus(), pageable);
        return ResultVO.success(PageVO.of(page));
    }

    @PostMapping("/details")
    public ResultVO<TriggerVO> details(@Validated @RequestBody IDRequestVO request) {
        TriggerVO vo = triggerService.findById(request.getId());
        return ResultVO.success(vo);
    }

    @PostMapping("/save")
    public ResultVO<Boolean> save(@Validated @RequestBody TriggerVO request) {
        return ResultVO.success(triggerService.save(request));
    }

    @PostMapping("/delete")
    public ResultVO<Boolean> delete(@Validated @RequestBody IDRequestVO request) {
        return ResultVO.success(triggerService.deleteById(request.getId()));
    }

    @PostMapping("/enable")
    public ResultVO<Boolean> enable(@Validated @RequestBody IDRequestVO request) {
        return ResultVO.success(triggerService.enable(request.getId()));
    }

    @PostMapping("/disable")
    public ResultVO<Boolean> disable(@Validated @RequestBody IDRequestVO request) {
        return ResultVO.success(triggerService.disable(request.getId()));
    }

    @PostMapping("/bindings")
    public ResultVO<Boolean> updateBindings(@Validated @RequestBody BindingsRequest request) {
        return ResultVO.success(triggerService.updateBindings(request.getId(), request.getRuleFlowKeys()));
    }

    @PostMapping("/bound-flows")
    public ResultVO<List<RuleFlowVO>> boundFlows(@Validated @RequestBody IDRequestVO request) {
        return ResultVO.success(triggerService.findBoundFlows(request.getId()));
    }

    @PostMapping("/flow-triggers")
    public ResultVO<List<TriggerVO>> flowTriggers(@RequestBody FlowKeyRequest request) {
        return ResultVO.success(triggerService.findTriggersByFlowKey(request.getRuleFlowKey()));
    }

    @PostMapping("/execute")
    public ResultVO<Integer> execute(@Validated @RequestBody IDRequestVO request) {
        return ResultVO.success(triggerService.executeNow(request.getId()));
    }

    @Data
    public static class BindingsRequest {
        private Long id;
        private List<String> ruleFlowKeys;
    }

    @Data
    public static class FlowKeyRequest {
        private String ruleFlowKey;
    }
}
