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

import cn.xjbpm.rule.common.utils.JsonUtils;
import cn.xjbpm.rule.repository.ConnectionStateRepository;
import cn.xjbpm.rule.repository.entity.ConnectionStateEntity;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Map;

/**
 * 长连接运行态读写。
 * <p>
 * 游标只影响「已读到哪里」，写失败时保留旧值即可，消息去重由流水表兜底；
 * 因此写入异常只告警，不向上抛去打断轮询。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class ConnectionStateService {

    private static final String KEY_CURSOR = "cursor";

    private final ConnectionStateRepository connectionStateRepository;

    @Transactional(readOnly = true)
    public String loadCursor(Long connectionId) {
        Map<String, Object> state = connectionStateRepository.findByConnectionId(connectionId)
                .map(ConnectionStateEntity::getStateJson)
                .filter(json -> json != null && !json.isBlank())
                .map(json -> (Map<String, Object>) JsonUtils.json2Obj(json, Map.class))
                .orElse(null);
        if (state == null) {
            return "";
        }
        Object cursor = state.get(KEY_CURSOR);
        return cursor == null ? "" : String.valueOf(cursor);
    }

    @Transactional(rollbackFor = Exception.class)
    public void saveCursor(Long connectionId, String cursor) {
        ConnectionStateEntity entity = connectionStateRepository.findByConnectionId(connectionId)
                .orElseGet(() -> {
                    ConnectionStateEntity created = new ConnectionStateEntity();
                    created.setConnectionId(connectionId);
                    return created;
                });
        entity.setStateJson(JsonUtils.obj2Json(Map.of(KEY_CURSOR, cursor == null ? "" : cursor)));
        connectionStateRepository.save(entity);
    }

    /**
     * 游标写入失败的止损：旧游标会重复拉取一批消息，但不会丢消息。
     */
    public void saveCursorQuietly(Long connectionId, String cursor) {
        try {
            saveCursor(connectionId, cursor);
        } catch (Exception e) {
            log.warn("长连接游标保存失败，下轮将重复拉取: connectionId={}, error={}", connectionId, e.getMessage());
        }
    }

    @Transactional(rollbackFor = Exception.class)
    public void deleteByConnectionId(Long connectionId) {
        connectionStateRepository.deleteByConnectionId(connectionId);
    }
}