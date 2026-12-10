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

import cn.xjbpm.rule.repository.entity.AiProviderEntity;
import cn.xjbpm.rule.security.RequireRole;
import cn.xjbpm.rule.service.AiModelService;
import cn.xjbpm.rule.service.AiProviderBalanceService;
import cn.xjbpm.rule.service.AiProviderModelService;
import cn.xjbpm.rule.service.AiProviderService;
import cn.xjbpm.rule.vo.AiProviderModelVO;
import cn.xjbpm.rule.vo.AiProviderVO;
import cn.xjbpm.rule.vo.common.IDRequestVO;
import cn.xjbpm.rule.vo.common.PageVO;
import cn.xjbpm.rule.vo.common.ResultVO;
import cn.xjbpm.rule.constant.Messages;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.stream.Collectors;

/**
 * AI 模型提供商管理 API
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@RequireRole(RequireRole.Role.ADMIN)
@RestController
@RequestMapping("/manage/ruleflow/aiprovider")
@RequiredArgsConstructor
public class AiProviderManageApi {

    private final AiProviderService aiProviderService;
    private final AiModelService aiModelService;
    private final AiProviderModelService aiProviderModelService;
    private final AiProviderBalanceService aiProviderBalanceService;

    @PostMapping("/balance")
    public ResultVO<List<AiProviderVO.BalanceItem>> balance() {
        return ResultVO.success(aiProviderBalanceService.queryAll());
    }

    @PostMapping("/list")
    public ResultVO<List<AiProviderVO.PageResponse>> list() {
        List<AiProviderEntity> all = aiProviderService.findAll();
        List<AiProviderVO.PageResponse> voList = all.stream()
                .map(AiProviderVO.PageResponse::createPageView)
                .collect(Collectors.toList());
        return ResultVO.success(voList);
    }

    @PostMapping("/page")
    public ResultVO<PageVO<AiProviderVO.PageResponse>> page(Pageable pageable, @RequestBody AiProviderVO.PageQuery query) {
        Page<AiProviderEntity> page = aiProviderService.findPage(query, pageable);
        List<AiProviderVO.PageResponse> voList = page.getContent().stream()
                .map(AiProviderVO.PageResponse::createPageView)
                .collect(Collectors.toList());
        return ResultVO.success(PageVO.of(page, voList));
    }

    @PostMapping("/details")
    public ResultVO<AiProviderVO.Details> details(@Validated @RequestBody IDRequestVO request) {
        AiProviderVO.Details details = aiProviderService.details(request.getId());
        if (details != null) {
            details.setApiKey("******");
        }
        return ResultVO.success(details);
    }

    @PostMapping("/save")
    public ResultVO<String> save(@Validated @RequestBody AiProviderVO.Save request) {
        Long id = aiProviderService.save(request);
        aiModelService.invalidateCache(id);
        return ResultVO.success(String.valueOf(id));
    }

    @PostMapping("/delete")
    public ResultVO<String> delete(@Validated @RequestBody IDRequestVO request) {
        aiModelService.invalidateCache(request.getId());
        aiProviderModelService.deleteByProviderId(request.getId());
        aiProviderService.delete(request.getId());
        return ResultVO.success(Messages.OK);
    }

    @PostMapping("/models")
    public ResultVO<List<AiProviderVO.ModelInfo>> models(@Validated @RequestBody IDRequestVO request) {
        return ResultVO.success(aiModelService.fetchModels(request.getId()));
    }

    @RequireRole(RequireRole.Role.ANY)
    @PostMapping("/all-models")
    public ResultVO<List<AiProviderVO.ModelInfo>> allModels() {
        return ResultVO.success(aiModelService.fetchAllModels());
    }

    @PostMapping("/all-model-list")
    public ResultVO<List<AiProviderModelVO.Response>> allModelList() {
        return ResultVO.success(aiProviderModelService.listAllWithProviderName());
    }

    @PostMapping("/model/list")
    public ResultVO<List<AiProviderModelVO.Response>> modelList(@Validated @RequestBody AiProviderModelVO.ListRequest request) {
        return ResultVO.success(aiProviderModelService.listByProviderId(request.getProviderId()));
    }

    @PostMapping("/model/sync")
    public ResultVO<List<AiProviderModelVO.Response>> modelSync(@Validated @RequestBody AiProviderModelVO.SyncRequest request) {
        return ResultVO.success(aiProviderModelService.syncModels(request.getProviderId()));
    }

    @PostMapping("/model/save")
    public ResultVO<String> modelSave(@Validated @RequestBody AiProviderModelVO.Save request) {
        Long id = aiProviderModelService.save(request);
        aiModelService.invalidateCache(request.getProviderId());
        return ResultVO.success(String.valueOf(id));
    }

    @PostMapping("/model/delete")
    public ResultVO<String> modelDelete(@Validated @RequestBody IDRequestVO request) {
        aiProviderModelService.delete(request.getId());
        return ResultVO.success(Messages.OK);
    }
}
