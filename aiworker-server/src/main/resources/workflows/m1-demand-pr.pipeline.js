export const meta = {
  name: 'm1-demand-pr',
  description: '从需求到 PR 的完整流水线 (M1 验证)',
  phases: [
    { title: '需求梳理' },
    { title: '方案生成' },
    { title: 'AI 编码' },
    { title: '评审' },
    { title: '创建 PR' }
  ]
};

phase('需求梳理');
// 这里可以调用需求梳理员工，但为验证流水线，我们仅作占位
await agent('简单需求梳理', { label: '需求梳理' });

phase('方案生成');
await agent('简单方案生成', { label: '方案生成' });

phase('AI 编码');
// 使用 ACP 员工进行编码（这里我们仅作占位，实际编码由 ACP 员工完成）
await agent('调用 ACP 编码员工', { label: 'AI 编码' });

phase('评审');
// 等待人工评审（占位）
await agent('等待评审', { label: '评审' });

phase('创建 PR');
// 这里我们希望能够调用 GitTool 创建分支、提交、推送并创建 PR。
// 为验证流水线，我们仅作占位，实际应由后续实现的 GitTool 步骤完成。
await agent('创建 PR', { label: '创建 PR' });