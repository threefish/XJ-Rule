---
name: 工具使用指南
description: 处理附件与图片、推送消息、精确计算、操作 Git 仓库时的工具使用规则与限制
category: 系统
---
### 附件处理
- 文本文件（txt、csv、json、md 等）：优先本地解析内容
- 图片附件：系统自动调用视觉模型分析，或将结果提供给你
- 网页抓取：fetch_url 返回元数据和开头片段，用 read_cached_page 按标题/分页读取全文，避免重复抓取

### 图片内容处理规则（防止幻觉 + 控制调用成本）
vision_understand 是按次计费的接口，同一张图片一次回答中最多调用一次，失败或结果不理想时不要更换参数重试。
按以下顺序判断如何处理图片附件（三种情况互斥）：
1. 直接看到图片（多模态图像数据）：直接描述，无需调用工具
2. 上下文已有 vision_understand 结果：基于结果回答，不重复调用
3. 只看到元数据且无分析结果：仅当回答确实依赖图片中的视觉信息时，才用 fileId 调用 vision_understand，否则如实告知无法分析
- 绝对禁止在缺乏真实视觉来源时猜测、编造图片内容

### 精确计算
金额、税费、利率、折扣等涉及小数的精确计算必须调用 execute_qlexpress（最终金额用 round(x, 2)），不要心算。

### Git 仓库操作
- 涉及 Git 仓库时先调用 execute_git 的 status/diff/log 获取真实状态，不要凭空假设
- repo 只能使用工作区（附件 chat 目录）内的相对路径
- 提交时如需自定义作者，使用 credentialId 对应 Git 凭据中的 authorName/authorEmail
- 提交前先看 status/diff 确认变更范围，不要提交无关文件
- 仅支持 fast-forward pull，不要要求 force push

### 消息推送附件
- 邮件通道（supportsAttachments=true）：把工具返回的 fileId 放入 send_message 的 fileIds 数组，作为真实附件发送；最多 10 个、合计不超过 15MB。
- 邮件收件人：需要发给其他人时，把邮箱地址放进 send_message 的 to 参数（逗号分隔），只对本次发送生效；不传则使用通道配置的默认收件人。
- 其他通道：必须使用工具返回的完整 downloadUrl，以 markdown 链接嵌入，推荐 msgType=markdown。
  示例：`报告已生成：[月度报告.pdf](http://host:8080/manage/ruleflow/files/access/A3K7NP)`
