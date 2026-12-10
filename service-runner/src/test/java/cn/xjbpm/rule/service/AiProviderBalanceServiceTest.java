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

package cn.xjbpm.rule.service;

import cn.xjbpm.rule.repository.AiProviderRepository;
import cn.xjbpm.rule.repository.entity.AiProviderEntity;
import cn.xjbpm.rule.security.EgressPolicy;
import cn.xjbpm.rule.vo.AiProviderVO;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verifyNoInteractions;

/**
 * AiProviderBalanceServiceTest服务
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@ExtendWith(MockitoExtension.class)
class AiProviderBalanceServiceTest {

    @Mock
    private AiProviderRepository repository;

    @Mock
    private EgressPolicy egressPolicy;

    private AiProviderBalanceService service;

    @BeforeEach
    void setUp() {
        service = new AiProviderBalanceService(repository, egressPolicy, new ObjectMapper());
    }

    private static AiProviderEntity provider(String baseUrl, String apiKey) {
        AiProviderEntity entity = new AiProviderEntity();
        entity.setId(2L);
        entity.setName("公司AI");
        entity.setBaseUrl(baseUrl);
        entity.setApiKey(apiKey);
        return entity;
    }

    @Test
    void unregisteredProviderIsUnsupportedWithoutNetworkCall() {
        AiProviderVO.BalanceItem item = service.query(provider("https://ai-llm.udit.com.cn/v1", "sk-test"));

        assertThat(item.getStatus()).isEqualTo(AiProviderBalanceService.STATUS_UNSUPPORTED);
        assertThat(item.getProviderId()).isEqualTo(2L);
        verifyNoInteractions(egressPolicy);
    }

    @Test
    void missingApiKeyIsError() {
        AiProviderVO.BalanceItem item = service.query(provider("https://api.deepseek.com", " "));

        assertThat(item.getStatus()).isEqualTo(AiProviderBalanceService.STATUS_ERROR);
        assertThat(item.getMessage()).isEqualTo("未配置 API Key");
        verifyNoInteractions(egressPolicy);
    }

    @Test
    void deepSeekBalanceUrlAlwaysUsesOrigin() {
        assertThat(AiProviderBalanceService.deepSeekBalanceUrl("https://api.deepseek.com"))
                .isEqualTo("https://api.deepseek.com/user/balance");
        assertThat(AiProviderBalanceService.deepSeekBalanceUrl("https://api.deepseek.com/v1"))
                .isEqualTo("https://api.deepseek.com/user/balance");
    }

    @Test
    void isDeepSeekMatchesHostOnly() {
        assertThat(AiProviderBalanceService.isDeepSeek("https://api.deepseek.com/v1")).isTrue();
        assertThat(AiProviderBalanceService.isDeepSeek("https://deepseek.com")).isTrue();
        assertThat(AiProviderBalanceService.isDeepSeek("https://api.openai.com/v1")).isFalse();
        assertThat(AiProviderBalanceService.isDeepSeek("https://evil-deepseek.com")).isFalse();
        assertThat(AiProviderBalanceService.isDeepSeek("")).isFalse();
    }

    @Test
    void parsesDeepSeekBalanceLines() throws Exception {
        String body = """
                {
                  "is_available": true,
                  "balance_infos": [
                    {"currency": "CNY", "total_balance": "110.00", "granted_balance": "10.00", "topped_up_balance": "100.00"}
                  ]
                }
                """;
        AiProviderVO.BalanceItem item = new AiProviderVO.BalanceItem();

        service.applyDeepSeekBalance(body, item);

        assertThat(item.getStatus()).isEqualTo(AiProviderBalanceService.STATUS_OK);
        assertThat(item.getAvailable()).isTrue();
        assertThat(item.getBalances()).hasSize(1);
        AiProviderVO.BalanceLine line = item.getBalances().get(0);
        assertThat(line.getCurrency()).isEqualTo("CNY");
        assertThat(line.getTotal()).isEqualTo("110.00");
        assertThat(line.getGranted()).isEqualTo("10.00");
        assertThat(line.getToppedUp()).isEqualTo("100.00");
    }

    @Test
    void emptyBalanceInfosYieldsEmptyList() throws Exception {
        AiProviderVO.BalanceItem item = new AiProviderVO.BalanceItem();

        service.applyDeepSeekBalance("{\"is_available\":false,\"balance_infos\":[]}", item);

        assertThat(item.getStatus()).isEqualTo(AiProviderBalanceService.STATUS_OK);
        assertThat(item.getAvailable()).isFalse();
        assertThat(item.getBalances()).isEmpty();
    }
}
