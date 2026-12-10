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

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 外部 MCP 工具信息 DTO
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class ExternalToolInfoDTO {
    /** 完整工具名 (mcp_{serverKey}_{toolName}) */
    private String fullName;
    /** 描述 */
    private String description;
    /** 所属服务器 Key */
    private String serverKey;
    /** 原始工具名 */
    private String originalName;
}
