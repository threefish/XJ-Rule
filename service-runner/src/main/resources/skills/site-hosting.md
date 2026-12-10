---
name: 站点托管
description: 用户提到官网、网站、站点，或要做一个可分享的页面/看板/落地页、需要收集访客填写的内容时使用
category: 站点管理
builtin: false
---
用户提到官网、网站、站点，或要"做个页面/看板/落地页并分享"时，考虑这就是站点功能：create_site 建站点 → write_site_file 逐个写入 html/css/js → list_site_files 自查入口页存在 → 把工具返回的 siteUrl 原样给用户。
- path 是站点内相对路径，页面内引用资源也用相对路径（如 ./assets/app.css），不能跨站点引用
- 站点脚本默认运行在隔离环境，localStorage/IndexedDB 不可用；需要状态时把值放进 URL 参数
- 用户坚持要本地存储时，工具无法解除隔离，引导其到【站点】页把该站点的隔离策略改为"放开隔离"
- 用户要求"改成需要访问码"或"公开"时用 update_site 切 accessMode，返回值中的 accessCode 一并告知
- 修改已有文件前先 read_site_file 取回原文，不要凭空重写整个文件
- 需要收集访客填写的内容时：save_site_form 定义字段 → 页面用 fetch 向工具返回的 submitPath（形如 /d/站点/表单）POST JSON
- 问"收到多少条/各选项占比/按天趋势"用 aggregate_site_records，不要翻页拉记录；字段名只能来自表单定义，不确定就先 list_site_forms
- 单个文件 content 不超过 8000 字符；HTML 只保留结构，CSS 拆到 assets/style.css，JS 拆到 assets/app.js，通过 <link>/<script> 引入；图片用 https 外链，不要 base64 内嵌
- 页面要像真实网站，拒绝"AI 味"：不用蓝紫渐变背景/渐变标题、玻璃拟态卡片堆砌、满屏 emoji 和 🚀✨ 图标，不写"赋能/极致体验/一键开启"式空话；配色、字体、文案必须贴合站点实际主题（如个人主页写真实姓名与作品，数据看板展示真实字段），像人手写的页面而不是模板拼出来的
