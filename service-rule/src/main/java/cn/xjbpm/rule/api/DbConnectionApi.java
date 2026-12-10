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

import cn.xjbpm.rule.repository.entity.DbConnectionEntity;
import cn.xjbpm.rule.security.RequireRole;
import cn.xjbpm.rule.service.DbConnectionService;
import cn.xjbpm.rule.vo.DbConnectionVO;
import cn.xjbpm.rule.vo.common.IDRequestVO;
import cn.xjbpm.rule.vo.common.PageVO;
import cn.xjbpm.rule.vo.common.ResultVO;
import cn.xjbpm.rule.constant.Messages;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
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
 * AI 直连数据源管理 API
 * <p>
 * 仅管理员：普通用户可在对话中使用已开放的连接，但不能看到或修改连接配置。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
@RequireRole(RequireRole.Role.ADMIN)
@RestController
@RequestMapping("/manage/ruleflow/db-connection")
@RequiredArgsConstructor
public class DbConnectionApi {

    private final DbConnectionService dbConnectionService;

    @PostMapping("/meta")
    public ResultVO<DbConnectionVO.Meta> meta() {
        return ResultVO.success(dbConnectionService.meta());
    }

    @PostMapping("/page")
    public ResultVO<PageVO<DbConnectionVO.ListItem>> page(
            Pageable pageable,
            @RequestBody(required = false) DbConnectionVO.ListQuery query) {
        Page<DbConnectionEntity> page = dbConnectionService.findPage(query, pageable);
        List<DbConnectionVO.ListItem> items = page.getContent().stream()
                .map(DbConnectionVO.ListItem::fromEntity)
                .collect(Collectors.toList());
        return ResultVO.success(PageVO.of(page, items));
    }

    @PostMapping("/detail")
    public ResultVO<DbConnectionVO.Detail> detail(@Validated @RequestBody IDRequestVO request) {
        return ResultVO.success(dbConnectionService.detail(request.getId()));
    }

    @PostMapping("/save")
    public ResultVO<String> save(@Validated @RequestBody DbConnectionVO.Save request) {
        return ResultVO.success(String.valueOf(dbConnectionService.save(request)));
    }

    @PostMapping("/delete")
    public ResultVO<String> delete(@Validated @RequestBody IDRequestVO request) {
        dbConnectionService.delete(request.getId());
        return ResultVO.success(Messages.OK);
    }

    @PostMapping("/toggle")
    public ResultVO<String> toggle(@Validated @RequestBody DbConnectionVO.ToggleRequest request) {
        dbConnectionService.toggle(request.getId(), request.getEnabled());
        return ResultVO.success(Messages.OK);
    }

    @PostMapping("/permissions")
    public ResultVO<String> permissions(@Validated @RequestBody DbConnectionVO.PermissionRequest request) {
        dbConnectionService.updatePermissions(request);
        return ResultVO.success(Messages.OK);
    }

    @PostMapping("/test")
    public ResultVO<DbConnectionVO.TestResult> test(@RequestBody DbConnectionVO.TestRequest request) {
        return ResultVO.success(dbConnectionService.test(request));
    }

    @PostMapping("/test-existing")
    public ResultVO<DbConnectionVO.TestResult> testExisting(@Validated @RequestBody IDRequestVO request) {
        return ResultVO.success(dbConnectionService.testExisting(request.getId()));
    }
}
