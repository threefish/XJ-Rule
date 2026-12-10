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

import cn.xjbpm.rule.properties.RuleServiceProperties;
import cn.xjbpm.rule.properties.SiteProperties;
import cn.xjbpm.rule.repository.SiteRepository;
import cn.xjbpm.rule.repository.SysUserRepository;
import cn.xjbpm.rule.repository.entity.SiteEntity;
import cn.xjbpm.rule.vo.SiteVO;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletResponse;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 站点 sandbox 收紧回归测试（P0-4）
 */
class SiteSandboxSecurityTest {

    private SiteRepository siteRepository;
    private SiteService siteService;

    @BeforeEach
    void setUp() {
        siteRepository = mock(SiteRepository.class);
        siteService = new SiteService(
                siteRepository,
                mock(SysUserRepository.class),
                new SiteProperties(),
                mock(FileAccessUrlHelper.class),
                mock(SiteDbService.class),
                mock(CryptoService.class));
    }

    @AfterEach
    void tearDown() {
        UserContext.clear();
    }

    @Test
    void normalUserCannotDisableSandbox() {
        SiteEntity site = site(1L, "alice");
        when(siteRepository.findById(1L)).thenReturn(Optional.of(site));
        UserContext.setCurrent(new UserContext.CurrentUser("alice", "ROLE_USER", false));

        SiteVO.Save request = new SiteVO.Save();
        request.setId(1L);
        request.setSandboxMode("OFF");

        assertThrows(IllegalArgumentException.class, () -> siteService.update(request));
        assertNull(site.getSandboxEnabled(), "普通用户提交 OFF 时不得写入站点");
        verify(siteRepository, never()).save(any());
    }

    @Test
    void normalUserCanKeepInheritMode() {
        SiteEntity site = site(2L, "alice");
        when(siteRepository.findById(2L)).thenReturn(Optional.of(site));
        UserContext.setCurrent(new UserContext.CurrentUser("alice", "ROLE_USER", false));

        SiteVO.Save request = new SiteVO.Save();
        request.setId(2L);
        request.setSandboxMode("INHERIT");

        siteService.update(request);
        assertNull(site.getSandboxEnabled());
        verify(siteRepository).save(site);
    }

    @Test
    void adminCanDisableSandbox() {
        SiteEntity site = site(3L, "admin");
        when(siteRepository.findById(3L)).thenReturn(Optional.of(site));
        UserContext.setCurrent(new UserContext.CurrentUser("admin", "ROLE_ADMIN", true));

        SiteVO.Save request = new SiteVO.Save();
        request.setId(3L);
        request.setSandboxMode("OFF");

        siteService.update(request);
        assertFalse(site.getSandboxEnabled());
        verify(siteRepository).save(site);
    }

    @Test
    void missingSiteConfigFallsBackToGlobalSandbox() {
        SiteProperties properties = new SiteProperties();
        properties.setSandbox(true);
        SiteAccessGuard guard = new SiteAccessGuard(mock(SiteService.class), properties, new SiteSessionToken(properties, new RuleServiceProperties()));
        MockHttpServletResponse response = new MockHttpServletResponse();

        guard.applySecurityHeaders(response, site(4L, "alice"), "index.html");

        String csp = response.getHeader("Content-Security-Policy");
        assertTrue(csp.contains("sandbox"));
        assertFalse(csp.contains("allow-same-origin"), "站点隔离禁止 allow-same-origin");
        assertEquals("no-cache, must-revalidate", response.getHeader("Cache-Control"));
    }

    @Test
    void unknownSiteStillGetsGlobalSandbox() {
        SiteProperties properties = new SiteProperties();
        properties.setSandbox(true);
        SiteAccessGuard guard = new SiteAccessGuard(mock(SiteService.class), properties, new SiteSessionToken(properties, new RuleServiceProperties()));
        MockHttpServletResponse response = new MockHttpServletResponse();

        guard.applySecurityHeaders(response, null, "index.html");

        assertTrue(response.getHeader("Content-Security-Policy").contains("sandbox"));
    }

    @Test
    void globalSandboxOffIsTheOnlyWayToSkipSandbox() {
        SiteProperties properties = new SiteProperties();
        properties.setSandbox(false);
        SiteAccessGuard guard = new SiteAccessGuard(mock(SiteService.class), properties, new SiteSessionToken(properties, new RuleServiceProperties()));
        MockHttpServletResponse response = new MockHttpServletResponse();

        guard.applySecurityHeaders(response, site(5L, "admin"), "index.html");

        assertFalse(response.getHeader("Content-Security-Policy").contains("sandbox"));
    }

    private SiteEntity site(Long id, String owner) {
        SiteEntity site = new SiteEntity();
        site.setId(id);
        site.setSiteKey("site-" + id);
        site.setOwnerId(owner);
        site.setSandboxEnabled(null);
        return site;
    }
}
