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

import cn.xjbpm.rule.common.utils.LogMaskUtils;
import cn.xjbpm.rule.repository.AiProviderRepository;
import cn.xjbpm.rule.repository.entity.AiProviderEntity;
import cn.xjbpm.rule.security.EgressPolicy;
import cn.xjbpm.rule.vo.AiProviderVO;
import cn.xjbpm.rule.constant.HttpHeaders;
import cn.xjbpm.rule.utils.FileMimeTypes;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.AllArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/**
 * AI 提供方余额查询。
 * <p>
 * 各家余额接口互不兼容且多数不自描述，这里只适配可按 baseUrl 识别的厂商（当前为 DeepSeek）；
 * 其余提供方返回 UNSUPPORTED，由前端显示为不可查询，不做猜测性探测。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
@Service
@AllArgsConstructor
public class AiProviderBalanceService {

    public static final String STATUS_OK = "OK";
    public static final String STATUS_UNSUPPORTED = "UNSUPPORTED";
    public static final String STATUS_ERROR = "ERROR";

    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(6);

    private final AiProviderRepository aiProviderRepository;
    private final EgressPolicy egressPolicy;
    private final ObjectMapper objectMapper;

    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .build();

    public List<AiProviderVO.BalanceItem> queryAll() {
        return aiProviderRepository.findAll().stream().map(this::query).toList();
    }

    public AiProviderVO.BalanceItem query(AiProviderEntity provider) {
        AiProviderVO.BalanceItem item = new AiProviderVO.BalanceItem();
        item.setProviderId(provider.getId());
        item.setQueriedAt(System.currentTimeMillis());

        if (!StringUtils.hasText(provider.getApiKey())) {
            item.setStatus(STATUS_ERROR);
            item.setMessage("未配置 API Key");
            return item;
        }
        if (!isDeepSeek(provider.getBaseUrl())) {
            item.setStatus(STATUS_UNSUPPORTED);
            item.setMessage("该提供方没有可识别的余额查询接口");
            return item;
        }
        return queryDeepSeek(provider, item);
    }

    private AiProviderVO.BalanceItem queryDeepSeek(AiProviderEntity provider, AiProviderVO.BalanceItem item) {
        String url = deepSeekBalanceUrl(provider.getBaseUrl());
        try {
            egressPolicy.checkLlm(url);
            HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                    .timeout(REQUEST_TIMEOUT)
                    .header(HttpHeaders.AUTHORIZATION, HttpHeaders.BEARER_PREFIX + provider.getApiKey())
                    .header("Accept", FileMimeTypes.JSON)
                    .GET()
                    .build();
            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200) {
                log.warn("余额查询失败: providerId={}, status={}, body={}", provider.getId(),
                        response.statusCode(), LogMaskUtils.maskAndAbbreviate(response.body(), 300));
                item.setStatus(STATUS_ERROR);
                item.setMessage("HTTP " + response.statusCode());
                return item;
            }
            applyDeepSeekBalance(response.body(), item);
            log.info("余额查询完成: providerId={}, model={}, available={}, balances={}", provider.getId(),
                    provider.getDefaultModel(), item.getAvailable(),
                    item.getBalances() == null ? 0 : item.getBalances().size());
            return item;
        } catch (HttpTimeoutException e) {
            log.warn("余额查询超时: providerId={}, url={}", provider.getId(), url);
            item.setStatus(STATUS_ERROR);
            item.setMessage("查询超时");
            return item;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            item.setStatus(STATUS_ERROR);
            item.setMessage("查询被中断");
            return item;
        } catch (Exception e) {
            log.warn("余额查询异常: providerId={}, url={}", provider.getId(), url, e);
            item.setStatus(STATUS_ERROR);
            item.setMessage("查询失败");
            return item;
        }
    }

    void applyDeepSeekBalance(String body, AiProviderVO.BalanceItem item) throws IOException {
        JsonNode root = objectMapper.readTree(body);
        item.setStatus(STATUS_OK);
        item.setAvailable(root.path("is_available").asBoolean(false));
        List<AiProviderVO.BalanceLine> lines = new ArrayList<>();
        for (JsonNode node : root.path("balance_infos")) {
            AiProviderVO.BalanceLine line = new AiProviderVO.BalanceLine();
            line.setCurrency(node.path("currency").asText(""));
            line.setTotal(node.path("total_balance").asText(""));
            line.setGranted(node.path("granted_balance").asText(""));
            line.setToppedUp(node.path("topped_up_balance").asText(""));
            lines.add(line);
        }
        item.setBalances(lines);
    }

    static boolean isDeepSeek(String baseUrl) {
        String host = host(baseUrl);
        return host != null && (host.equals("deepseek.com") || host.endsWith(".deepseek.com"));
    }

    /**
     * DeepSeek 余额接口挂在根路径，baseUrl 是否带 /v1 都要回到 origin。
     */
    static String deepSeekBalanceUrl(String baseUrl) {
        URI uri = URI.create(baseUrl);
        return uri.getScheme() + "://" + uri.getAuthority() + "/user/balance";
    }

    private static String host(String baseUrl) {
        if (!StringUtils.hasText(baseUrl)) {
            return null;
        }
        try {
            return URI.create(baseUrl).getHost();
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
