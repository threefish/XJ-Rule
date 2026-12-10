<!DOCTYPE html>
<html lang="zh">
<head>
    <meta charset="UTF-8"/>
    <link rel="icon" type="image/svg+xml" href="/icon/logo.svg"/>
    <meta name="viewport" content="width=device-width, initial-scale=1.0"/>

    <title>XJ-RULE 星极规则引擎 - 可视化规则编排与 AI 自动化平台</title>
    <meta name="description"
          content="XJ-RULE 支持在画布上编排规则流，30+ 类节点覆盖决策表、评分卡、脚本、HTTP、数据库、消息队列、文件处理等场景；内置 AI 助手，可挂知识库、Skill 与 MCP 工具并按计划执行任务；提供触发器调度、执行日志和开放 API。"/>
    <meta name="keywords" content="规则引擎, 可视化编排, 决策表, 评分卡, 自动化, AI助手, 知识库, MCP, 规则流"/>
    <meta name="author" content="星极团队"/>

    <meta property="og:title" content="XJ-RULE 星极规则引擎"/>
    <meta property="og:description" content="可视化规则编排与 AI 自动化平台"/>
    <meta property="og:type" content="website"/>
    <meta property="og:url" content="https://github.com/threefish/XJ-Rule"/>

    <meta name="renderer" content="webkit"/>
    <meta http-equiv="X-UA-Compatible" content="IE=edge,chrome=1"/>
    <style>:root {
            --brand: #2563eb;
            --brand-soft: #eff6ff;
            --ai-glow: #8b5cf6;
            --text-h: #0f172a;
            --text-p: #475569;
            --bg-gray: #f8fafc;
            --success: #22c55e;
            --border-soft: #f1f5f9;
        }

        * {
            margin: 0;
            padding: 0;
            box-sizing: border-box;
        }

        body {
            background: #fff;
            font-family: 'PingFang SC', 'Microsoft YaHei', sans-serif;
            color: var(--text-p);
            line-height: 1.6;
            overflow-x: hidden;
        }

        /* ---------------- 导航 ---------------- */
        nav {
            display: flex;
            justify-content: space-between;
            align-items: center;
            padding: 20px 8%;
            position: fixed;
            width: 100%;
            top: 0;
            z-index: 1000;
            background: rgba(255, 255, 255, 0.85);
            backdrop-filter: blur(20px);
            border-bottom: 1px solid var(--border-soft);
        }

        .logo-container {
            display: flex;
            align-items: center;
            text-decoration: none;
        }

        .logo-icon {
            width: 36px;
            height: 36px;
            margin-right: 12px;
        }

        .logo-text {
            font-size: 1.5rem;
            font-weight: 800;
            color: var(--text-h);
            letter-spacing: -1px;
            display: flex;
            align-items: center;
        }

        .logo-text span {
            color: var(--brand);
        }

        .logo-text ai {
            color: var(--ai-glow);
            font-style: normal;
            margin-left: 2px;
        }

        .logo-text em {
            font-style: normal;
            font-size: 1rem;
            color: var(--text-h);
            margin-left: 12px;
            font-weight: 600;
            border-left: 1px solid #e2e8f0;
            padding-left: 12px;
        }

        .btn-brand {
            display: inline-block;
            padding: 14px 32px;
            background: var(--brand);
            color: #fff;
            text-decoration: none;
            border-radius: 10px;
            font-weight: 700;
            transition: 0.3s;
        }

        .btn-brand:hover {
            transform: translateY(-2px);
            box-shadow: 0 10px 20px rgba(37, 99, 235, 0.2);
        }

        /* ---------------- Hero ---------------- */
        .hero {
            padding: 180px 8% 100px;
            text-align: center;
            background: radial-gradient(circle at 50% 0%, #eff6ff 0%, #f5f3ff 30%, transparent 70%);
        }

        .badge {
            display: inline-block;
            padding: 6px 16px;
            background: #ede9fe;
            color: var(--ai-glow);
            border-radius: 30px;
            font-size: 0.85rem;
            font-weight: 600;
            margin-bottom: 24px;
            border: 1px solid #ddd6fe;
        }

        .hero h1 {
            font-size: 3.8rem;
            color: var(--text-h);
            line-height: 1.2;
            margin-bottom: 24px;
        }

        .hero h1 span {
            color: var(--brand);
        }

        .hero h1 i {
            color: var(--ai-glow);
            font-style: normal;
        }

        .hero p {
            font-size: 1.25rem;
            max-width: 900px;
            margin: 0 auto 40px;
            color: var(--text-p);
        }

        /* ---------------- 业务场景 ---------------- */
        .scenario-section {
            padding: 80px 8%;
            background: #fff;
        }

        .section-header {
            text-align: center;
            margin-bottom: 50px;
        }

        .section-header h2 {
            font-size: 2.5rem;
            color: var(--text-h);
            margin-bottom: 15px;
        }

        .example-grid {
            display: grid;
            grid-template-columns: repeat(2, 1fr);
            gap: 24px;
        }

        .example-card {
            background: var(--bg-gray);
            border: 1px solid #eef2ff;
            border-radius: 24px;
            padding: 32px;
            transition: 0.3s;
        }

        .example-card:hover {
            border-color: var(--ai-glow);
            background: #fff;
            box-shadow: 0 20px 40px rgba(0, 0, 0, 0.05);
        }

        .canvas-demo {
            margin-top: 25px;
            background: #f1f5f9;
            padding: 20px;
            border-radius: 12px;
            border: 1px dashed #cbd5e1;
            min-height: 160px;
        }

        .node {
            background: #fff;
            padding: 10px 15px;
            border-radius: 6px;
            font-size: 0.85rem;
            margin-bottom: 10px;
            border-left: 4px solid var(--brand);
            display: flex;
            align-items: center;
            justify-content: space-between;
            box-shadow: 0 2px 4px rgba(0, 0, 0, 0.05);
        }

        .node:last-child {
            margin-bottom: 0;
        }

        .node.ai {
            border-left-color: var(--ai-glow);
        }

        /* ---------------- 审计区域 (核心优化点) ---------------- */
        .audit-section {
            padding: 100px 8%;
            background: #0f172a;
            color: #fff;
            display: flex;
            align-items: center;
            gap: 80px;
        }

        .audit-section h2 {
            font-size: 2.4rem;
            margin-bottom: 24px;
            letter-spacing: -1px;
            color: #fff;
            font-weight: 800;
        }

        .audit-section > div > p {
            opacity: 0.7;
            font-size: 1.1rem;
            margin-bottom: 35px;
            line-height: 1.8;
            font-weight: 300;
        }

        .feature-list {
            list-style: none;
            padding: 0;
        }

        .feature-list li {
            margin-bottom: 22px;
            display: flex;
            align-items: flex-start;
            gap: 16px;
            font-size: 1.05rem;
            color: rgba(255, 255, 255, 0.9);
        }

        .feature-list li b {
            color: #fff;
        }

        .icon-check-wrapper {
            width: 22px;
            height: 22px;
            background: rgba(34, 197, 94, 0.1);
            border-radius: 50%;
            display: flex;
            align-items: center;
            justify-content: center;
            flex-shrink: 0;
            border: 1.5px solid rgba(34, 197, 94, 0.4);
            margin-top: 2px;
        }

        .icon-check-inner {
            width: 6px;
            height: 10px;
            border: solid #22c55e;
            border-width: 0 2px 2px 0;
            transform: rotate(45deg);
            margin-bottom: 2px;
        }

        .audit-ui {
            flex: 1;
            background: rgba(255, 255, 255, 0.03);
            padding: 30px;
            border-radius: 20px;
            border: 1px solid rgba(255, 255, 255, 0.1);
        }

        .status-tag {
            font-size: 0.7rem;
            padding: 2px 8px;
            border-radius: 4px;
            font-weight: 700;
            margin-left: 8px;
        }

        .tag-deployed {
            background: rgba(34, 197, 94, 0.2);
            color: #4ade80;
            border: 1px solid rgba(34, 197, 94, 0.3);
        }

        .tag-draft {
            background: rgba(148, 163, 184, 0.1);
            color: #94a3b8;
            border: 1px solid rgba(148, 163, 184, 0.3);
        }

        /* ---------------- 其他 ---------------- */
        .values {
            padding: 80px 8%;
            display: grid;
            grid-template-columns: repeat(3, 1fr);
            gap: 30px;
        }

        .value-card {
            padding: 40px;
            border-radius: 24px;
            background: #fff;
            border: 1px solid var(--border-soft);
            transition: 0.3s;
        }

        .value-card:hover {
            box-shadow: 0 10px 30px rgba(0, 0, 0, 0.06);
            border-color: #e2e8f0;
        }

        .value-card h3 {
            font-size: 1.3rem;
            color: var(--text-h);
            margin-bottom: 16px;
            font-weight: 700;
        }

        .value-card p {
            font-size: 0.95rem;
            line-height: 1.7;
            color: var(--text-p);
        }

        .example-card h4 {
            font-size: 1.15rem;
            color: var(--text-h);
            margin-bottom: 12px;
            font-weight: 700;
        }

        .example-card p {
            font-size: 0.95rem;
            line-height: 1.7;
            color: var(--text-p);
        }

        .section-header p {
            font-size: 1.1rem;
            color: var(--text-p);
            margin-bottom: 0;
        }

        .cta-footer {
            padding: 120px 8%;
            text-align: center;
            background: linear-gradient(to bottom, #fff, #f5f3ff);
        }

        .cta-footer h2 {
            font-size: 2.5rem;
            color: var(--text-h);
            margin-bottom: 24px;
            font-weight: 800;
        }

        .cta-footer p {
            margin-bottom: 40px;
            font-size: 1.1rem;
            color: var(--text-p);
            max-width: 600px;
            margin-left: auto;
            margin-right: auto;
        }

        .cta-footer .btn-group {
            display: flex;
            gap: 20px;
            justify-content: center;
            flex-wrap: wrap;
        }

        footer {
            text-align: center;
            padding: 40px;
            color: #94a3b8;
            font-size: 0.85rem;
            border-top: 1px solid var(--border-soft);
        }

        footer a {
            color: var(--text-p);
            text-decoration: none;
        }

        footer a:hover {
            color: var(--brand);
        }

        footer p {
            margin-bottom: 6px;
        }

        @media (max-width: 1024px) {
            .hero h1 {
                font-size: 2.8rem;
            }

            .example-grid, .values {
                grid-template-columns: 1fr;
            }

            .audit-section {
                flex-direction: column;
                gap: 40px;
                text-align: center;
            }

            .audit-section .feature-list li {
                justify-content: center;
            }

            .values {
                text-align: center;
            }

            .cta-footer h2 {
                font-size: 2rem;
            }
        }</style>
</head>
<body>

<nav>
    <a href="#" class="logo-container">
        <svg class="logo-icon" viewBox="0 0 48 48" fill="none" xmlns="http://www.w3.org/2000/svg">
            <defs>
                <linearGradient id="center_glow" x1="18" y1="18" x2="30" y2="30" gradientUnits="userSpaceOnUse">
                    <stop stop-color="#2563eb"/>
                    <stop offset="1" stop-color="#8b5cf6"/>
                </linearGradient>
            </defs>
            <path d="M8 14C8 14 18 26 24 26C30 26 40 14 40 14" stroke="#2563eb" stroke-width="5" stroke-linecap="round"
                  stroke-linejoin="round"/>
            <path d="M12 38C12 38 20 26 24 26C28 26 36 38 36 38" stroke="#8b5cf6" stroke-width="5"
                  stroke-linecap="round" stroke-linejoin="round"/>
            <circle cx="24" cy="26" r="6" fill="url(#center_glow)" stroke="#fff" stroke-width="2"/>
        </svg>

        <div class="logo-text">XJ<span>-RULE</span><em>星极规则引擎</em></div>
    </a>

    <div style="display: flex; gap: 30px;">
        <a href="https://github.com/threefish/XJ-Rule" target="_blank"
           style="text-decoration:none; color:var(--ai-glow); font-weight:700;">GitHub</a>
    </div>
</nav>

<section class="hero">
    <div class="badge">画布编排 · 触发调度 · 内置 AI 助手与知识库</div>
    <h1>把<span>业务规则</span><br>画出来就能跑</h1>
    <p>XJ-RULE 做两件事：一是规则流，节点在画布上拖拽连线，决策表、评分卡、脚本、HTTP、数据库、消息队列、Excel、邮件这些能力都在节点里；
        二是 AI 助手，能挂知识库、接 Skill 和 MCP 工具，也可以按 Cron 定时干活。
        规则流定好后由触发器定时或事件拉起，每次执行在日志里都能查到。
    </p>
    <a href="/index.html" class="btn-brand">进入控制台 &rarr;</a>
</section>

<section class="scenario-section">
    <div class="section-header">
        <h2>规则流能做的事</h2>
        <p>30+ 类节点在画布上拖拽连线，配置完直接部署运行</p>
    </div>

    <div class="example-grid">
        <div class="example-card">
            <h4>决策表 + 排他网关：风控准入</h4>
            <p>多条件组合规则写在 DMN 决策表里，排他网关按优先级分流，命中走拦截分支。规则改动在画布上完成，不用发版。</p>
            <div class="canvas-demo">
                <div class="node">开始节点 (手动触发)</div>
                <div class="node">DMN 决策表：风控规则匹配 <span style="color:var(--success);">HIT</span></div>
                <div class="node">排他网关：命中拦截 / 放行</div>
                <div class="node" style="background:#fee2e2;">结束：拦截并写入日志</div>
            </div>
        </div>

        <div class="example-card">
            <h4>定时触发 + AI 节点：内容自动产出</h4>
            <p>触发器按 Cron 到点拉起规则流，AI 文本节点调大模型生成文案，图像节点出图，跑完用钉钉/飞书节点把结果发到工作群。</p>
            <div class="canvas-demo">
                <div class="node">开始节点 (Cron 定时触发)</div>
                <div class="node ai">AI 文本生成：撰写营销文案</div>
                <div class="node ai">AI 图像生成：产出活动海报</div>
                <div class="node">钉钉消息：推送到运营群</div>
            </div>
        </div>

        <div class="example-card">
            <h4>数据库 + Excel：批量数据处理</h4>
            <p>数据库节点查数，脚本/赋值节点做转换计算，结果写进 Excel 再邮件发出。多个数据源可以用并行网关同时跑。</p>
            <div class="canvas-demo">
                <div class="node">数据库：查询订单数据</div>
                <div class="node">脚本函数：数据聚合与格式转换</div>
                <div class="node">Excel 写入：生成日报表</div>
                <div class="node">邮件发送：推送给相关负责人</div>
            </div>
        </div>

        <div class="example-card">
            <h4>HTTP + 消息队列：系统之间打通</h4>
            <p>HTTP 节点调外部接口，Kafka/RabbitMQ 节点异步分发消息，SSH/Shell 节点在远端机器执行命令。账号密码这类信息放在凭据里统一管，节点直接引用。</p>
            <div class="canvas-demo">
                <div class="node">HTTP 请求：拉取第三方数据</div>
                <div class="node">赋值计算：字段映射与转换</div>
                <div class="node">Kafka：推送至消息队列</div>
                <div class="node">SSH：远程服务器执行部署</div>
            </div>
        </div>
    </div>
</section>


<section class="values">
    <div class="value-card">
        <h3>规则节点</h3>
        <p>DMN 决策表、评分卡、规则集、自定义函数，表达式支持 Aviator、QLExpress、Groovy。规则流分草稿和已部署两个状态，改完热生效，不用走发版流程。</p>
    </div>
    <div class="value-card">
        <h3>集成节点</h3>
        <p>HTTP、SSH、数据库、Redis、Kafka/RabbitMQ/RocketMQ/MQTT、Excel/CSV/Word/PDF、邮件、钉钉/飞书、FTP、加解密、OCR、微信支付、Git/Maven。凭据统一管理，节点直接引用。</p>
    </div>
    <div class="value-card">
        <h3>AI 能力</h3>
        <p>智能助手以对话方式执行任务，可挂知识库检索、Skill 和 MCP 工具，支持长期记忆；自动化页面让助手按计划定时跑，执行历史可回看。模型在 AI 提供方统一配置，画布里的 AI 文本/图像/语音节点共用同一套配置。</p>
    </div>
</section>


<section class="audit-section">
    <div style="flex: 1.2;">
        <h2>规则流之外：触发、日志、开放接口</h2>
        <p>
            流程本身只关心执行逻辑。什么时候跑、谁来调用、跑成什么样，分别交给触发器、执行日志和开放平台来管。
        </p>
        <ul class="feature-list">
            <li>
                <div class="icon-check-wrapper">
                    <div class="icon-check-inner"></div>
                </div>
                <span><b>触发器：</b>和规则流分开管理，一个触发器可以绑定多个流程。支持 Cron 定时，以及 Kafka/RabbitMQ/MQTT/钉钉/飞书的事件拉起。</span>
            </li>
            <li>
                <div class="icon-check-wrapper">
                    <div class="icon-check-inner"></div>
                </div>
                <span><b>执行日志：</b>每次运行记录各节点的输入输出、耗时和成败，点开运行历史就能看到卡在哪一步。</span>
            </li>
            <li>
                <div class="icon-check-wrapper">
                    <div class="icon-check-inner"></div>
                </div>
                <span><b>开放平台：</b>流程可绑定动态端点供外部系统 HTTP 调用，服务授权控制调用方，接口文档支持在线调试，也可以 MCP 协议对接。</span>
            </li>
        </ul>
    </div>
    <div class="audit-ui">
        <div style="font-family: 'Fira Code', monospace; font-size: 0.85rem; color: #94a3b8;">
            <div style="display:flex; justify-content:space-between; margin-bottom:20px; border-bottom:1px solid rgba(255,255,255,0.05); padding-bottom:10px;">
                <span style="color:#64748b;">FLOW_STATUS: <b>ACTIVE</b></span>
                <span>
                    <span class="status-tag tag-deployed">● 已部署</span>
                    <span class="status-tag tag-draft">○ 草稿</span>
                </span>
            </div>
            <p style="margin-bottom: 8px;"><b style="color:#e2e8f0;">[DMN决策表]</b> 命中策略：<span
                        style="color:var(--success);">FIRST_HIT</span></p>
            <p style="margin-bottom: 8px;"><b style="color:#e2e8f0;">[HTTP请求]</b> 耗时：<span
                        style="color:var(--ai-glow);">86ms</span> 状态：200</p>
            <p style="margin-bottom: 8px;"><b style="color:#e2e8f0;">[AI文本生成]</b> tokens：<span
                        style="color:#38bdf8;">1,247</span> 耗时：1.2s</p>
            <div style="margin-top:20px; padding:12px; background:rgba(0,0,0,0.2); border-radius:8px; border-left:3px solid var(--brand);">
                <span style="color:#64748b; font-size:0.75rem;">EXEC_ID: exec_20261018_0032 | TRIGGER: cron_daily_0900</span>
            </div>
        </div>
    </div>
</section>


<section class="cta-footer">
    <h2>开源，可以直接部署</h2>
    <p>
        Java + Spring Boot 后端，React + TypeScript 前端。clone 下来起个服务就能用。
    </p>
    <div class="btn-group">
        <a href="/index.html" class="btn-brand">进入控制台</a>
        <a href="https://github.com/threefish/XJ-Rule" target="_blank" class="btn-brand"
           style="background: #24292e;">GitHub 仓库</a>
    </div>
</section>

<footer>
    <p>&copy; 2026 <a href="https://github.com/threefish" style="text-decoration:none; color:inherit;">星极技术团队
            (Threefish)</a></p>
    <p style="margin-top: 10px; opacity: 0.5;">规则流 · 触发器 · AI 助手</p>
</footer>

</body>
</html>