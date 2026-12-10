/**
 * Copyright 2025 threefish.
 * <p>
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 * <p>
 * http://www.apache.org/licenses/LICENSE-2.0
 */
package cn.xjbpm.rule.service;

import cn.xjbpm.rule.manager.DynamicUrlMappingManager;
import cn.xjbpm.rule.properties.DynamicUrlProperties;
import cn.xjbpm.rule.repository.DynamicUrlMappingRepository;
import cn.xjbpm.rule.repository.enums.AuthType;
import cn.xjbpm.rule.vo.DynamicUrlMappingVO;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 动态 URL 认证配置落库回归测试（P0-3）
 */
class DynamicUrlMappingServiceTest {

    private DynamicUrlMappingRepository repository;
    private DynamicUrlProperties properties;
    private DynamicUrlMappingService service;

    @BeforeEach
    void setUp() {
        repository = mock(DynamicUrlMappingRepository.class);
        when(repository.findByUrlPathAndHttpMethod(any(), any())).thenReturn(Optional.empty());
        properties = new DynamicUrlProperties();
        service = new DynamicUrlMappingService(repository, mock(DynamicUrlMappingManager.class), properties);
    }

    @Test
    void publicMappingIsRejectedByDefault() {
        DynamicUrlMappingVO vo = request(AuthType.NONE, null, null);

        assertThrows(IllegalArgumentException.class, () -> service.add(vo));
        verify(repository, never()).save(any());
    }

    @Test
    void publicMappingNeedsExplicitConfirmationAndDeploymentSwitch() {
        DynamicUrlMappingVO vo = request(AuthType.NONE, null, true);
        assertThrows(IllegalArgumentException.class, () -> service.add(vo));

        properties.setAllowPublic(true);
        assertThrows(IllegalArgumentException.class, () -> service.add(request(AuthType.NONE, null, false)));
    }

    @Test
    void publicMappingIsPersistedOnlyWhenFullyAllowed() {
        properties.setAllowPublic(true);
        DynamicUrlMappingVO vo = request(AuthType.NONE, null, true);

        service.add(vo);

        verify(repository).save(any());
    }

    @Test
    void basicAuthRequiresConfig() {
        assertThrows(IllegalArgumentException.class, () -> service.add(request(AuthType.BASIC, " ", null)));
    }

    @Test
    void authTypeAndConfigArePersisted() {
        DynamicUrlMappingVO vo = request(AuthType.BASIC, "user:pass", null);

        service.add(vo);

        verify(repository).save(any());
    }

    private DynamicUrlMappingVO request(AuthType authType, String authConfig, Boolean allowPublic) {
        DynamicUrlMappingVO vo = new DynamicUrlMappingVO();
        vo.setUrlPath("/demo");
        vo.setHttpMethod("POST");
        vo.setRuleFlowKey("demo-flow");
        vo.setAsync(false);
        vo.setHandlerConfig("{}");
        vo.setAuthType(authType);
        vo.setAuthConfig(authConfig);
        vo.setAllowPublic(allowPublic);
        return vo;
    }
}
