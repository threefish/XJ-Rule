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

package cn.xjbpm.rule.chat.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.Data;

import java.util.List;
import java.util.Map;

/**
 * OpenAI 兼容 API 聊天请求 DTO
 *
 * @author 黄川 huchuc@vip.qq.com
 */
public class OpenAiChatRequest {

    @Data
    public static class ChatMessage {
        private String role;
        private Object content;
        @JsonProperty("tool_calls")
        private List<ToolCall> toolCalls;
        @JsonProperty("tool_call_id")
        private String toolCallId;
    }

    @Data
    public static class ContentPart {
        private String type;
        private String text;
        @JsonProperty("image_url")
        private ImageUrl imageUrl;

        public static ContentPart text(String text) {
            ContentPart part = new ContentPart();
            part.setType("text");
            part.setText(text);
            return part;
        }

        public static ContentPart imageUrl(String url) {
            ContentPart part = new ContentPart();
            part.setType("image_url");
            ImageUrl img = new ImageUrl();
            img.setUrl(url);
            part.setImageUrl(img);
            return part;
        }

        public static ContentPart imageUrl(String url, String detail) {
            ContentPart part = new ContentPart();
            part.setType("image_url");
            ImageUrl img = new ImageUrl();
            img.setUrl(url);
            img.setDetail(detail);
            part.setImageUrl(img);
            return part;
        }
    }

    @Data
    public static class ImageUrl {
        private String url;
        private String detail;
    }

    @Data
    public static class ToolCall {
        private String id;
        private String type;
        private Function function;
    }

    @Data
    public static class Function {
        private String name;
        private String arguments;
    }

    @Data
    public static class ToolDefinition {
        private String type;
        private Map<String, Object> function;
    }
}
