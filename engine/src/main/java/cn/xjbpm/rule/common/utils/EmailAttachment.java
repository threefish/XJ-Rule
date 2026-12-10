/**
 * Copyright 2025 threefish.
 * <p>
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 * <p>
 * http://www.apache.org/licenses/LICENSE-2.0
 */
package cn.xjbpm.rule.common.utils;

/**
 * 内存中的邮件附件：附件名单独指定，避免磁盘存储名（uuid 前缀）泄露到收件箱
 *
 * @author 黄川 huchuc@vip.qq.com
 */
public record EmailAttachment(String fileName, String mimeType, byte[] content) {

    public EmailAttachment {
        if (fileName == null || fileName.isBlank()) {
            fileName = "attachment";
        }
        if (mimeType == null || mimeType.isBlank()) {
            mimeType = "application/octet-stream";
        }
    }
}
