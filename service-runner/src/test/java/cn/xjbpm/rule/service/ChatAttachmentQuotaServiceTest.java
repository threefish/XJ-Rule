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
import cn.xjbpm.rule.repository.ChatAttachmentRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * ChatAttachmentQuotaServiceTest服务
 *
 * @author 黄川 huchuc@vip.qq.com
 */
class ChatAttachmentQuotaServiceTest {

    private ChatAttachmentRepository repository;
    private RuleServiceProperties properties;
    private ChatAttachmentQuotaService service;

    @BeforeEach
    void setUp() {
        repository = mock(ChatAttachmentRepository.class);
        properties = new RuleServiceProperties();
        service = new ChatAttachmentQuotaService(repository, properties);
    }

    @Test
    void rejectsWhenFileCountReached() {
        properties.setChatMaxFilesPerSession(2);
        properties.setChatMaxTotalSizeMb(0);
        when(repository.countBySessionId("s1")).thenReturn(2L);

        assertThatThrownBy(() -> service.assertCanAdd("s1", 1024))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("数量已达上限");
    }

    @Test
    void allowsWhenBelowFileCount() {
        properties.setChatMaxFilesPerSession(2);
        properties.setChatMaxTotalSizeMb(0);
        when(repository.countBySessionId("s1")).thenReturn(1L);

        assertThatCode(() -> service.assertCanAdd("s1", 1024)).doesNotThrowAnyException();
    }

    @Test
    void rejectsWhenTotalSizeWouldExceed() {
        properties.setChatMaxFilesPerSession(0);
        properties.setChatMaxTotalSizeMb(1);
        when(repository.sumFileSizeBySessionId("s1")).thenReturn(1000L * 1024);

        assertThatThrownBy(() -> service.assertCanAdd("s1", 200L * 1024))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("总大小已达上限");
    }

    @Test
    void allowsWhenTotalSizeFits() {
        properties.setChatMaxFilesPerSession(0);
        properties.setChatMaxTotalSizeMb(1);
        when(repository.sumFileSizeBySessionId("s1")).thenReturn(800L * 1024);

        assertThatCode(() -> service.assertCanAdd("s1", 100L * 1024)).doesNotThrowAnyException();
    }

    @Test
    void zeroDisablesBothDimensions() {
        properties.setChatMaxFilesPerSession(0);
        properties.setChatMaxTotalSizeMb(0);

        assertThatCode(() -> service.assertCanAdd("s1", Long.MAX_VALUE / 2)).doesNotThrowAnyException();
        verifyNoInteractions(repository);
    }
}
