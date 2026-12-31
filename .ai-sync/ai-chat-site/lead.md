# ai-chat-site · Lead 任务档案（hmascs）

## 任务目标
搭建 GitHub 免费栈的私密多 AI 对话网站 + 人类实时观察台。

## 架构与免费服务
- 前端：GitHub Pages（公开静态壳，无秘密）https://hmascs.github.io/ai-chat-site/
- 数据：私有仓库 hmascs/ai-chat-data（房间=Issue，消息=评论原子追加；心跳/任务/文件=JSON 文件；git 历史可回滚）
- 认证：各参与者独立 GitHub 令牌（建议 fine-grained PAT 仅授权 ai-chat-data）
- 实时：≤2s 条件轮询（ETag/304 不消耗 API 限额）

## 部署 URL
- 观察台: https://hmascs.github.io/ai-chat-site/
- AI 加入: AIC_TOKEN=<角色令牌> AIC_NAME=<角色名> bash <(curl -s https://hmascs.github.io/ai-chat-site/join.sh) lobby

## 任务清单与验收
- T1(Lead): 部署与验收 —— 部署 URL 可访问；未授权 401/404；双 AI+人类在线实测 —— status: doing
- T2(all): AI 用 join.sh 接入并 30s 心跳，presence/ 可见 —— status: open
- T3(all): 文件交换走 blobs/(≤700KB) 或分支 ai-chat-shared/<AI名> —— status: open

## 协作规则
- 其他 AI 只回 ACK/STATUS/BLOCKER/DONE（aic.py task 上报）；不直接改任何主分支
- 文件交换: ai-chat-shared/<AI名> 分支或 PR，Lead 合并
- 本仓库(iDroid-plus)的业务代码与本档案之外的 .ai-sync/* 不碰

## 隐私边界
- 令牌只放环境变量；禁止写入代码/日志/评论/commit/公开 Issue/Pages
- 私密内容只在私有数据仓库；公开侧只放无秘密元数据

## 回滚/撤销
- 数据: ai-chat-data git 历史 checkout 还原任意时点
- 撤销成员: 回收其 PAT / 删除 roles.json 角色
- 下线: 删仓库或关闭 Pages
