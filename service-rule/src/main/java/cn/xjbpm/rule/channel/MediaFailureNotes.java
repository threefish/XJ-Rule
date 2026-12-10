/**
 * Copyright 2025 threefish.
 * <p>
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 * <p>
 * http://www.apache.org/licenses/LICENSE-2.0
 */
package cn.xjbpm.rule.channel;

import java.util.List;
import java.util.stream.Collectors;

/**
 * 入站媒体下载失败在提示词里的呈现。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
public final class MediaFailureNotes {

    private MediaFailureNotes() {
    }

    /**
     * 失败原因里可能带处理入口（如钉钉 IP 白名单），要求助手转述出去，否则用户只能反复重发。
     */
    public static String note(List<ChannelInboundMediaService.MediaFailure> failures) {
        if (failures == null || failures.isEmpty()) {
            return "";
        }
        return "注意：有 " + failures.size() + " 个媒体下载失败，内容读不到："
                + failures.stream()
                .map(ChannelInboundMediaService.MediaFailure::describe)
                .collect(Collectors.joining("；"))
                + "\n请如实告诉用户失败原因；如果是权限或配置问题，请把原因中给出的处理办法一并告诉用户。\n";
    }
}
