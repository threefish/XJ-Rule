/**
 * Copyright 2025 threefish.
 * <p>
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 * <p>
 * http://www.apache.org/licenses/LICENSE-2.0
 */
package cn.xjbpm.rule.api;

import cn.xjbpm.rule.repository.entity.SiteEntity;
import cn.xjbpm.rule.security.RequireRole;
import cn.xjbpm.rule.service.SiteDataService;
import cn.xjbpm.rule.service.SiteService;
import cn.xjbpm.rule.vo.SiteDataVO;
import cn.xjbpm.rule.vo.common.IDRequestVO;
import cn.xjbpm.rule.vo.common.PageVO;
import cn.xjbpm.rule.vo.common.ResultVO;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Pageable;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 站点数据管理 API（读与清理，写只开放给访客提交接口）
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
@RequireRole(RequireRole.Role.ANY)
@RestController
@RequestMapping("/manage/ruleflow/site-data")
@RequiredArgsConstructor
public class SiteDataManageApi {

    private final SiteService siteService;
    private final SiteDataService siteDataService;

    /**
     * 一次拿全：库文件状态 + 每个表单的定义、行数、最近一条与提交地址
     */
    @PostMapping("/overview")
    public ResultVO<SiteDataVO.Overview> overview(@Validated @RequestBody IDRequestVO request) {
        return ResultVO.success(siteDataService.overview(requireSite(request.getId())));
    }

    @PostMapping("/records")
    public ResultVO<PageVO<SiteDataVO.RecordItem>> records(Pageable pageable,
                                                           @RequestBody SiteDataVO.RecordQuery query) {
        return ResultVO.success(siteDataService.records(requireSite(query.getId()), query, pageable));
    }

    @PostMapping("/aggregate")
    public ResultVO<SiteDataVO.AggregateResult> aggregate(@RequestBody SiteDataVO.AggregateRequest request) {
        return ResultVO.success(siteDataService.aggregate(requireSite(request.getId()), request));
    }

    @PostMapping("/delete-record")
    public ResultVO<Integer> deleteRecord(@RequestBody SiteDataVO.DeleteRequest request) {
        int deleted = siteDataService.deleteRecords(requireSite(request.getId()), request.getFormKey(),
                request.getIds());
        return ResultVO.success(deleted);
    }

    /**
     * 数据接口只按站点主键定位，站点标识由服务端派生，不接受前端传路径；
     * 归属校验由 findAccessible 统一处理（普通用户只能操作自己的站点）
     */
    private SiteEntity requireSite(Long id) {
        return siteService.findAccessible(id);
    }
}
