const http = require('http');
const TOKEN = process.argv[2];

function post(path, payload, workspaceId) {
  return new Promise((resolve) => {
    const body = JSON.stringify(payload);
    const opts = {
      hostname: 'localhost', port: 18088, path, method: 'POST',
      headers: { 'Authorization': 'Bearer ' + TOKEN, 'X-Workspace-Id': workspaceId,
        'Content-Type': 'application/json', 'Content-Length': Buffer.byteLength(body) }
    };
    const req = http.request(opts, res => {
      let d = ''; res.on('data', c => d += c);
      res.on('end', () => resolve({ status: res.statusCode, body: d }));
    });
    req.on('error', e => resolve({ error: e.message }));
    req.write(body); req.end();
  });
}

function get(path, workspaceId) {
  return new Promise((resolve) => {
    const opts = { hostname: 'localhost', port: 18088, path, headers: { 'Authorization': 'Bearer ' + TOKEN, 'X-Workspace-Id': workspaceId } };
    http.get(opts, res => {
      let d = ''; res.on('data', c => d += c);
      res.on('end', () => resolve({ status: res.statusCode, body: d }));
    }).on('error', e => resolve({ error: e.message }));
  });
}

(async () => {
  const WS = '2090428455830691841';
  const AGENT = '2090428456652775426';

  // Step 1: verify branch state
  console.log('=== STEP 1: git status ===');
  const r1 = await post('/api/v1/agents/' + AGENT + '/chat', {
    agentId: AGENT, message: '执行 git_ops action=status，查看当前分支和工作区状态', conversationId: 'm1-step1'
  }, WS);
  console.log(r1.body.slice(0, 500));

  // Step 2: create requirement branch
  console.log('\n=== STEP 2: create branch req-20260331-ytbz ===');
  const r2 = await post('/api/v1/agents/' + AGENT + '/chat', {
    agentId: AGENT, message: '执行 git_ops action=createBranch branch=req-20260331-ytbz，基础分支 dev', conversationId: 'm1-step2'
  }, WS);
  console.log(r2.body.slice(0, 500));

  // Step 3: ACP delegation — ask claude-code to read requirement and write code
  console.log('\n=== STEP 3: ACP delegate to claude-code ===');
  const reqDoc = await post('/api/v1/agents/' + AGENT + '/chat', {
    agentId: AGENT, message: '读取 D:/repos/srm/sdk-project-impl-extend/req/20260331_月台新增字段.md，然后把内容发给 ACP claude-code 执行编码，工作目录 D:/repos/srm/sdk-project-impl-extend', conversationId: 'm1-step3'
  }, WS);
  console.log(reqDoc.body.slice(0, 400));

  // Step 4: verify changes
  console.log('\n=== STEP 4: git status after ACP ===');
  const r4 = await post('/api/v1/agents/' + AGENT + '/chat', {
    agentId: AGENT, message: '执行 git_ops action=status，确认 ACP 编码是否成功落地', conversationId: 'm1-step4'
  }, WS);
  console.log(r4.body.slice(0, 500));

  // Step 5: build compile check
  console.log('\n=== STEP 5: build_check ===');
  const r5 = await post('/api/v1/agents/' + AGENT + '/chat', {
    agentId: AGENT, message: '执行 build_check action=compile，验证编码是否编译通过', conversationId: 'm1-step5'
  }, WS);
  console.log(r5.body.slice(0, 400));

  console.log('\n=== DONE ===');
})().catch(console.error);
