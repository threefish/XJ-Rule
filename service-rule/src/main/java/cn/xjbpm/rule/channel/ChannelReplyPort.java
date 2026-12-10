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

package cn.xjbpm.rule.channel;

import cn.xjbpm.rule.node.enums.TriggerMode;

/**
 * 通道回复出口：把平台观察到的会话当作回复对象。
 * <p>
 * 与 {@code MessageSenderStrategy} 是两套用途不同的东西，不是重复实现：
 * 后者推送到运维在管理台配好的固定目的地（webhook 地址必填、按 owner 隔离），
 * 前者的回复地址是从入站消息观察出来的、不允许人工编辑。把回复地址塞进可编辑的推送通道，
 * 就复刻了「陈旧但看起来可用」的地址故障。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
public interface ChannelReplyPort {

    /**
     * 本出口负责的通道类型
     */
    TriggerMode channelType();

    /**
     * 单条消息的 UTF-8 字节上限，超过需要分段。
     * <p>
     * 按字节而不是字符：企微这类通道对超长消息是直接拒绝的，按字符放行等于把失败留给用户。
     */
    int maxContentBytes();

    /**
     * 流式回复同一条消息。
     *
     * @param handle 回复句柄，必须携带本轮的 reqId
     * @param text   当前累计文本
     * @param finish 是否收尾；收尾后消息不可再编辑
     * @return 是否已提交发送
     */
    boolean replyStream(ReplyHandle handle, String text, boolean finish);

    /**
     * 主动推送到会话，不依赖入站回调句柄。
     * <p>
     * 长回答在这里会被拆成多条消息：IM 没有「编辑已发消息」的能力，
     * 一次发不完只能分条，所以 title 只加在第一条上。
     *
     * @param handle 至少要有 connectionId 与会话寻址标识
     * @param title  标题，可为 null
     * @param text   文本
     * @return 是否至少有一条消息提交成功
     */
    boolean push(ReplyHandle handle, String title, String text);

    /**
     * 一次性把文本送达：有回调句柄就走流式收尾，否则退化为主动推送。
     * <p>
     * 句柄是一次性的，跨轮次、重启后、定时推送都拿不到它，所以两条出口必须都在，
     * 由调用方按当前手里有什么自动选择——否则「本轮回复」和「异步推送」会变成两套调用方式。
     */
    default boolean replyText(ReplyHandle handle, String title, String text) {
        if (handle != null && handle.canStreamReply()) {
            return replyStream(handle, text, true);
        }
        return push(handle, title, text);
    }

    /**
     * 推送一条媒体（本轮产出的图片或文件）。
     * <p>
     * 字节由 {@link MediaSource} 延迟提供：通道各自的大小、格式限制不同，
     * 不支持媒体或明显超限时应当在读盘之前就拒绝，而不是先把几十兆读进内存再丢弃。
     * 默认不支持——纯文本通道不必为这个能力实现任何东西。
     *
     * @param handle   会话句柄
     * @param fileName 展示文件名
     * @param mimeType MIME 类型
     * @param fileSize 字节数，供通道在读取前判限
     * @param source   内容读取器，仅在确定要发送时调用
     * @return 是否已提交发送
     */
    default boolean pushMedia(ReplyHandle handle, String fileName, String mimeType, long fileSize,
                              MediaSource source) {
        return false;
    }

    /**
     * 媒体内容只读一次：句柄可能被重试，但重复读盘没有必要。
     */
    @FunctionalInterface
    interface MediaSource {
        byte[] read() throws Exception;

        /**
         * 带访问码的外链地址，供只能发链接的通道使用（如钉钉 markdown）。
         * 默认没有：平台不该为了纯字节通道提前分配访问码，
         * 所以实现方应保证调用时才生成地址。
         */
        default String accessUrl() {
            return null;
        }
    }
}
