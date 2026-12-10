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

import cn.xjbpm.rule.properties.RuleServiceProperties;
import cn.xjbpm.rule.repository.ChatAttachmentRepository;
import cn.xjbpm.rule.repository.entity.ChatAttachmentEntity;
import cn.xjbpm.rule.service.AttachmentAccessCodeService;
import cn.xjbpm.rule.service.AttachmentAccessService;
import cn.xjbpm.rule.service.FileUploadService;
import cn.xjbpm.rule.service.RequestRateLimiter;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.time.LocalDateTime;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 附件外链：枚举限速、失效统一 404、吊销
 */
class FileUploadApiAccessTest {

    private ChatAttachmentRepository repository;
    private AttachmentAccessService accessService;
    private RuleServiceProperties properties;
    private FileUploadApi api;
    private ChatAttachmentEntity entity;

    @BeforeEach
    void setUp() {
        repository = mock(ChatAttachmentRepository.class);
        accessService = mock(AttachmentAccessService.class);
        properties = new RuleServiceProperties();
        properties.setAttachmentAccessRateLimitPerMinute(2);
        AttachmentAccessCodeService codeService = new AttachmentAccessCodeService(repository, properties);
        api = new FileUploadApi(mock(FileUploadService.class), repository, accessService,
                codeService, new RequestRateLimiter(), properties);

        entity = new ChatAttachmentEntity();
        entity.setId(7L);
        entity.setOriginalName("a.txt");
        entity.setAccessCode("ABCDEFGHJKLMNPQRSTUVWXYZ2345");
    }

    @Test
    void unknownCodeReturns404() throws Exception {
        when(repository.findByAccessCode("NOPE")).thenReturn(Optional.empty());
        MockHttpServletResponse response = new MockHttpServletResponse();

        api.downloadByAccessCode("NOPE", request("1.1.1.1"), response);

        assertThat(response.getStatus()).isEqualTo(404);
        assertThat(response.getContentAsString()).contains("文件不存在或访问码无效");
    }

    @Test
    void expiredCodeReturns404() throws Exception {
        entity.setAccessCodeExpiresAt(LocalDateTime.now().minusMinutes(1));
        when(repository.findByAccessCode(entity.getAccessCode())).thenReturn(Optional.of(entity));
        MockHttpServletResponse response = new MockHttpServletResponse();

        api.downloadByAccessCode(entity.getAccessCode(), request("1.1.1.2"), response);

        assertThat(response.getStatus()).isEqualTo(404);
    }

    @Test
    void enumerationIsRateLimited() throws Exception {
        when(repository.findByAccessCode("BAD")).thenReturn(Optional.empty());
        MockHttpServletRequest request = request("2.2.2.2");

        api.downloadByAccessCode("BAD", request, new MockHttpServletResponse());
        api.downloadByAccessCode("BAD", request, new MockHttpServletResponse());
        MockHttpServletResponse third = new MockHttpServletResponse();
        api.downloadByAccessCode("BAD", request, third);

        assertThat(third.getStatus()).isEqualTo(429);
    }

    @Test
    void revokeRequiresReadPermissionAndClearsCode() {
        when(repository.findById(7L)).thenReturn(Optional.of(entity));
        when(accessService.canRead(entity)).thenReturn(false);
        assertThat(api.revokeAccessCode(7L).getCode()).isEqualTo(404);

        when(accessService.canRead(entity)).thenReturn(true);
        assertThat(api.revokeAccessCode(7L).getCode()).isEqualTo(200);
        assertThat(entity.getAccessCode()).isNull();
    }

    private MockHttpServletRequest request(String ip) {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/manage/ruleflow/files/access/x");
        request.setRemoteAddr(ip);
        return request;
    }
}
