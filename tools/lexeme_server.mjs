#!/usr/bin/env node
/**
 * 「联想服务」：把输入法要的联想交给大模型。
 *
 * ## 为什么要有这一层
 *
 * 输入法**只跟这个服务说话**，不直接调模型 API：
 * - API key 留在服务端，绝不进 APK（打进 APK 等于把 key 送出去）
 * - 换模型 / 换供应商只改服务端，输入法不动
 * - 用户可以自建这个服务（msime 就是这个路子：host-api + 自建后端）
 *
 * ## 协议
 *
 * 请求  POST /lexeme
 *   {
 *     "text":       "智慧",              // 已上屏的中文上文
 *     "pinyin":     "zhihui",            // 用户当前正在输入的拼音
 *     "candidates": ["智慧","只会","指挥"], // 引擎这一轮的候选池
 *     "schema": 2
 *   }
 *
 * 响应  200
 *   { "next": ["智慧", "指挥"] }
 *
 * ## 三种模式（服务端按请求里有什么来定）
 *
 * | 请求里有 | 模式 | 问的问题 |
 * |---|---|---|
 * | candidates | **消歧** | 这堆候选里，按上文哪个最可能？ |
 * | pinyin | **补全** | 这个拼音最可能是什么词？ |
 * | 都没有 | **下一词** | 接下来该打什么词？ |
 *
 * ## 后端
 *
 *   LEXEME_BACKEND=ark      默认。火山方舟 Agent Plan（Anthropic 兼容），
 *                             key 取自 ARK_API_KEY 或工作区的 "火山方舟 key.txt"
 *   LEXEME_BACKEND=minimax  MiniMax（Anthropic 兼容协议），
 *                             key 取自 MINIMAX_API_KEY 或工作区的 "MiniMax key.txt"
 *   LEXEME_BACKEND=stepfun   阶跃星辰（OpenAI 兼容），key 取自 STEPFUN_API_KEY
 *   LEXEME_BACKEND=openai    任意 OpenAI 兼容端点：
 *                             OPENAI_BASE_URL / OPENAI_API_KEY / OPENAI_MODEL
 *   LEXEME_BACKEND=mock      不联网，用内置的小表（离线开发 / 没有 key 时）
 *
 * ## 跑起来
 *
 *   node tools/lexeme_server.mjs [--port 8787]
 */

import { createServer } from 'node:http';
import { readFileSync, existsSync } from 'node:fs';
import { join, dirname } from 'node:path';
import { fileURLToPath } from 'node:url';

const HERE = dirname(fileURLToPath(import.meta.url));
const WORKSPACE = dirname(HERE);

const args = process.argv.slice(2);
const portArg = args.indexOf('--port');
const PORT = portArg >= 0 ? Number(args[portArg + 1]) : 8787;
const BACKEND = process.env.LEXEME_BACKEND || 'ark';

// ---------------------------------------------------------------- 提示词

/** 消歧模式：给了候选池，让模型按上文重新排序。 */
const SYSTEM_DISAMBIGUATE = [
  '你是一个中文输入法的候选消歧引擎。',
  '用户已经输入了一段上文，现在正在输入一个拼音串，候选栏给出了若干个候选。',
  '请根据**上文**判断用户最可能想输入的是哪个候选。',
  '规则：',
  '1. **只能从给定的候选里挑**，绝对不要发明新词、不要改字；',
  '2. 给出最多 3 个候选，按可能性从高到低；',
  '3. 看不出哪个更可能就返回空数组 []；',
  '4. 只输出 JSON，形如 {"next":["词1","词2"]}，不要任何多余文字。',
].join('\n');

/** 补全模式：给了拼音，让模型猜这个词。 */
const SYSTEM_COMPLETE = [
  '你是一个中文输入法的词预测引擎。',
  '用户已经输入了一段上文，现在正在输入一个拼音串。',
  '请根据上文和这个拼音串，预测他最可能想输入的词。',
  '规则：',
  '1. 给最多 3 个候选，按可能性从高到低；',
  '2. 每个候选必须是 1~4 个汉字组成的**词**，不要标点、不要单字、不要解释；',
  '3. 候选必须和这个拼音对得上（zhihui → 智慧/指挥/知会 这种）；',
  '4. 结合上文判断哪个更可能；',
  '5. **只输出这个拼音对应的词，不要把上文重复出来**（上文「火焰」+ 拼音 shan → 候选「山峰」，不是「火焰山峰」）；',
  '6. 只输出 JSON，形如 {"next":["词1","词2"]}，不要任何多余文字。',
].join('\n');

/** 下一词模式：只给了上文，预测接下来该打什么。 */
const SYSTEM_NEXT = [
  '你是一个中文输入法的「下一词预测」引擎。',
  '用户刚打完一段中文上文，你要预测他**接下来会接着打的那一段**。',
  '规则：',
  '1. 给 1~3 个候选，按可能性从高到低；',
  '2. 每个候选是 2~16 个汉字的**词、短句或整句**，不要单字、不要解释；',
  '   上文是一句话的开头时，可以直接给**完整的下半句**——',
  '   十几字的长句比三个词有用得多，用户挑一条就上屏了；',
  '3. **如果上文明显是一句话的结尾**（语气已经问完 / 感叹完 / 说完了），',
  '   允许直接给**一个标点**作为候选（「？」「！」「，」「。」中最合适的那个）——',
  '   用户打完一句话最常做的一件事就是打标点；',
  '4. **如果上文是古诗名句、成语、俗语的后半句，必须给出它的下半句**——',
  '   这一条优先级最高：宁可只给一句对的，也不要给三句不相干的。',
  '   例如上文「仙人抚我顶」（李白），下半句是「结发受长生」；',
  '5. 否则给最自然的接续短语（例如上文「今天天气」→「真不错」）；',
  '6. 只输出**要接着打的那部分**，不要把上文重复出来',
  '   （上文「火焰」→ 候选是「山」，不是「火焰山」）；',
  '7. 只输出 JSON，形如 {"next":["词1","词2"]}，不要任何多余文字。',
].join('\n');

/** 纠错模式：把刚上屏的文本里的错别字改对。 */
const SYSTEM_CORRECT = [
  '你是一个中文输入法的错别字校对器。',
  '用户刚输入了一段中文，里面可能有选错的字（同音字、形近字）。',
  '请找出**明显的错别字**并改正。',
  '规则：',
  '1. 只改**确实是错别字**的地方，比如同音字选错（"我系广东人"→"我是广东人"）；',
  '2. 专有名词、缩写、拼音串、英文、数字**一律不要动**；',
  '3. 不要改写用户的表达方式，不要加词删词，只换字；',
  '4. 拿不准就原样返回；',
  '5. 只输出 JSON，形如 {"next":["改正后的整段文字"]}；没有错别字就输出 {"next":[]}。',
].join('\n');

/** 整句随打随纠：一次请求同时做候选调序 + 整句修正。 */
const SYSTEM_SENTENCE = [
  '你是一个中文输入法的「随打随纠」引擎。',
  '用户正在用双拼输入一行中文，`当前整句`是本地引擎根据这串拼音拼出来的一句话，',
  '`候选`是本地引擎按拼音、词库、常见搭配给出的候选池。',
  '请同时做两件事：',
  'A. 结合上文，把候选池里的候选按可能性重排（**只能从候选里挑，不要发明新词**）；',
  'B. 检查当前整句里有没有**同音字 / 近音词选错**；有就给出改正后的整句。',
  '规则：',
  '1. 重排最多 3 个，优先选与整句语境搭配的那个（比如「……节气」应配「大雪」而不是「大学」）；看不出就空数组；',
  '2. 改正只在**确实是错字**时给（例如「保南」→「保暖」、「我系」→「我是」）；',
  '3. 改正只能**逐字换同音/近音字**，必须保持语义、长度基本一致，',
  '   不要增删词、不要改写表达方式、不要补标点；',
  '4. **整句语境优先**：某个词的选字在整句里明显说不通时，要改成语境正确的同音词。',
  '   例如「大学是什么节气」→「大雪是什么节气」（节气里只有「大雪」）、',
  '   「注意保南」→「注意保暖」、「我系广东人」→「我是广东人」；',
  '5. 拿不准就不给改正（空数组）——宁可漏纠，不能改错；',
  '6. 只输出 JSON：{"next":["候选1"],"corrections":["改正后的整句"]}，不要任何多余文字。',
].join('\n');

/** 超级联想：疑问句 → 简短答案。 */
const SYSTEM_ANSWER = [
  '你是一个中文输入法的「超级联想」引擎。',
  '用户刚输入了一个问题、或一句明显没说完的话。',
  '请给 1~2 条**简短答案或解释**，每条不超过 24 个字，能直接上屏。',
  '规则：',
  '1. 事实要稳；不确定就返回空数组，不要编；',
  '2. 不要复述问题，不要解释你在做什么，不要分点、不要换行；',
  '3. 用书面中文，一句话把意思说清；',
  '4. 只输出 JSON：{"answers":["答案1","答案2"]}，不要任何多余文字。',
].join('\n');

/** 语音整理：转写文本 → 书面文字。 */
const SYSTEM_POLISH = [
  '你是一个中文语音输入的「文字整理」引擎。',
  '输入是语音识别出来的口语原文，可能有口水词、重复和改口。',
  '请整理成通顺的书面文字。规则：',
  '1. 删掉口水词（嗯、呃、啊、那个、就是说、然后呢）和无意义的语气词；',
  '2. 合并重复的词句（「我想想我想想」→「我想想」）；',
  '3. 处理改口：用户说「我明天去，不对，我后天去」时只保留**最后那个意思**；',
  '4. 补上合理的标点和断句；',
  '5. **不要改变事实、不要增删信息、不要扩写、不要总结**；',
  '6. 明显的同音错字要改正（「在见」→「再见」），但**人名、专有名词不猜不改**；',
  '7. 英文单词、数字、专有名词保持原样；',
  '8. 没什么可整理的就原样返回。',
  '只输出 JSON：{"next":["整理后的整段文字"]}；原文不需要整理就输出 {"next":[]}。',
].join('\n');

/** mock 后端：离线也能把流程跑通。 */
const MOCK_TABLE = {
  你好: ['世界', '啊', '吗'],
  我: ['是', '想', '要'],
  你: ['们', '好', '的'],
  在: ['家', '学校', '公司'],
  吃: ['饭', '面', '菜'],
  想: ['吃', '去', '要'],
  今天: ['天气', '晚上', '很'],
  明天: ['见', '去', '要'],
  智慧: ['城市', '课堂', '医疗'],
};

function mockPredict(text) {
  const tail = text.slice(-3);
  if (MOCK_TABLE[tail]) return MOCK_TABLE[tail].slice();
  if (MOCK_TABLE[text.slice(-2)]) return MOCK_TABLE[text.slice(-2)].slice();
  const hit = Object.keys(MOCK_TABLE).find((k) => text.endsWith(k));
  if (hit) return MOCK_TABLE[hit].slice();
  return ['的', '了', '是'];
}

/** mock 的消歧：在候选里挑，挑不出来就按原样回前几个。 */
function mockDisambiguate(text, candidates) {
  if (!candidates.length) return [];
  const hint = mockPredict(text);
  const preferred = candidates.filter((c) => hint.includes(c));
  const rest = candidates.filter((c) => !hint.includes(c));
  return [...preferred, ...rest].slice(0, 3);
}

/** mock 的纠错：只认一个常见的同音错字。 */
const MOCK_TYPOS = {
  '我系': '我是',
  '的話': '的话',
  '一在': '一直在',
};

function mockCorrect(input) {
  for (const [wrong, right] of Object.entries(MOCK_TYPOS)) {
    if (input.includes(wrong)) return [input.split(wrong).join(right)];
  }
  return [];
}

/** mock 的超级联想：几条常见问句的答案。 */
function mockAnswer(text) {
  if (/大整数分解/.test(text)) return ['把整数写成质因数相乘'];
  if (/天气/.test(text)) return ['今天多云，记得带伞'];
  if (/是什么|什么意思/.test(text)) return ['这是这个词的简短解释'];
  return [];
}

/** mock 的语音整理：去口水词、合并重复、补句号。 */
function mockPolish(input) {
  const src = String(input || '').trim();
  if (!src) return [];
  let s = src.replace(/(嗯|呃|啊|那个|就是说|然后呢)[，,、\s]*/g, '');
  // 叠词 / 整句重复先合并一次（够 mock 用了，真模型不靠这个）
  s = s.replace(/(.{2,8})[，,]?(.{2,8})/g, (m, a, b) => (a === b ? a : m));
  s = s.replace(/\s+/g, '');
  if (s && !/[。！？!?]$/.test(s)) s += '。';
  return s && s !== src ? [s] : [];
}

// ---------------------------------------------------------------- 模型后端

/** 火山方舟 Agent Plan 的凭据：环境变量优先，其次工作区的 "火山方舟 key.txt"。 */
function loadArk() {
  let apiKey = process.env.ARK_API_KEY || '';
  // Agent Plan 的 base：**不能带 /v1 或 /v3**，请求时按协议再追加
  let baseURL = process.env.ARK_BASE_URL || 'https://ark.cn-beijing.volces.com/api/plan';

  const keyFile = process.env.ARK_KEY_FILE || join(WORKSPACE, '火山方舟 key.txt');
  if (!apiKey && existsSync(keyFile)) {
    for (const line of readFileSync(keyFile, 'utf8').split(/\r?\n/)) {
      const t = line.trim();
      if (!t) continue;
      if (t.startsWith('ark-')) apiKey = t;
      else if (t.includes('BASE_URL=')) baseURL = t.split('=').slice(1).join('=').trim();
    }
  }
  if (!apiKey) throw new Error('没有火山方舟 key（ARK_API_KEY 或 火山方舟 key.txt）');
  return { apiKey, baseURL: baseURL.replace(/\/+$/, '') };
}

/** MiniMax 的凭据：环境变量优先，其次工作区的 "MiniMax key.txt"。 */
function loadMiniMax() {
  let apiKey = process.env.MINIMAX_API_KEY || '';
  let baseURL = process.env.MINIMAX_BASE_URL || 'https://api.minimax.cn/anthropic';

  const keyFile = process.env.MINIMAX_KEY_FILE || join(WORKSPACE, 'MiniMax key.txt');
  if (!apiKey && existsSync(keyFile)) {
    for (const line of readFileSync(keyFile, 'utf8').split(/\r?\n/)) {
      const t = line.trim();
      if (!t) continue;
      if (t.startsWith('sk-')) apiKey = t;
      else if (t.includes('BASE_URL=')) baseURL = t.split('=').slice(1).join('=').trim();
    }
  }
  if (!apiKey) throw new Error('没有 MiniMax key（MINIMAX_API_KEY 或 MiniMax key.txt）');
  return { apiKey, baseURL: baseURL.replace(/\/+$/, '') };
}

/**
 * 把请求拼成给模型看的一段话。
 *
 * 四个字段各管一件事：**上文**给语境，**拼音**给读音，**候选池**给边界，
 * **待纠错文本**给要改的那段话。
 */
function buildUserMessage(req) {
  const lines = [];
  if (req.text) lines.push(`上文：${req.text}`);
  if (req.pinyin) lines.push(`正在输入：${req.pinyin}`);
  if (req.candidates.length) lines.push(`候选：${req.candidates.join('、')}`);
  if (req.input) lines.push(`${req.task === 'sentence' ? '当前整句' : req.task === 'polish' ? '转写原文' : '待纠错'}：${req.input}`);
  return lines.join('\n');
}

/**
 * 模型名：请求里指定的优先，否则用服务端配的。
 *
 * 这样用户在设置页里填的模型名能生效，
 * 而自建服务的默认模型还是由服务端的环境变量控制。
 */
function modelOf(req, fallback) {
  return req.model || process.env.LEXEME_MODEL || fallback;
}

/** 采样温度：请求里指定的优先。 */
function temperatureOf(req, fallback) {
  return Number.isFinite(req.temperature) ? req.temperature : fallback;
}

async function arkPredict(req, system) {
  const { apiKey, baseURL } = loadArk();
  // 模型名：请求里指定的优先（用户可在设置页换），否则用 Agent Plan 的路由名
  const model = modelOf(req, 'ark-code-latest');
  const res = await fetch(`${baseURL}/v1/messages`, {
    method: 'POST',
    headers: {
      'content-type': 'application/json',
      'x-api-key': apiKey,
      'anthropic-version': '2023-06-01',
    },
    body: JSON.stringify({
      model,
      // 推理模型的 thinking 也算在 max_tokens 里：给小了会把正文挤没
      max_tokens: Number(process.env.LEXEME_MAX_TOKENS || 1024),
      temperature: temperatureOf(req, 0.3),
      // **火山的推理模型必须关 thinking**：thinking 也吃 max_tokens，
      // 1024 会被一整段思考吃光，正文块为空（客户端收到空回复）。
      // 实测同一请求：不关 16.9 s 且空正文；关掉 1.1 s 返回正确 JSON。
      thinking: { type: 'disabled' },
      system,
      messages: [{ role: 'user', content: buildUserMessage(req) }],
    }),
  });
  if (!res.ok) throw upstreamError(res.status, await res.text());
  const data = await res.json();
  // Anthropic 的 content 是一串块：thinking 块没有 text，text 块才是正文
  const raw = (data.content || [])
    .map((c) => (c.type === 'text' ? c.text : ''))
    .join('');
  return parseReply(raw, pickMode(req), req);
}

async function minimaxPredict(req, system) {
  const { apiKey, baseURL } = loadMiniMax();
  const model = modelOf(req, 'MiniMax-M2.5-highspeed');
  const res = await fetch(`${baseURL}/v1/messages`, {
    method: 'POST',
    headers: {
      'content-type': 'application/json',
      'x-api-key': apiKey,
      'anthropic-version': '2023-06-01',
    },
    body: JSON.stringify({
      model,
      max_tokens: Number(process.env.LEXEME_MAX_TOKENS || 1024),
      temperature: temperatureOf(req, 0.3),
      system,
      messages: [{ role: 'user', content: buildUserMessage(req) }],
    }),
  });
  if (!res.ok) throw upstreamError(res.status, await res.text());
  const data = await res.json();
  const raw = (data.content || [])
    .map((c) => (c.type === 'text' ? c.text : ''))
    .join('');
  return parseReply(raw, pickMode(req), req);
}

/**
 * 上游报错：把状态码挂在错误对象上。
 *
 * 为什么要单独记：**限流（429）和真故障（500/401）要分开**。
 * 之前一律转成 502，客户端只看到「服务坏了」，
 * 手机上表现为「云端功能时好时坏」，实际只是额度用完了；
 * 测试也只能把限流当成失败来报。
 */
function upstreamError(status, text) {
  const e = new Error(`模型返回 ${status}: ${String(text || '').slice(0, 200)}`);
  e.upstreamStatus = status;
  return e;
}

async function stepfunPredict(req, system) {
  const key = process.env.STEPFUN_API_KEY;
  if (!key) throw new Error('没有 STEPFUN_API_KEY');
  const base = process.env.STEPFUN_BASE_URL || 'https://api.stepfun.com/v1';
  const model = modelOf(req, 'step-1o-turbo-vision');
  const res = await fetch(`${base}/chat/completions`, {
    method: 'POST',
    headers: { 'content-type': 'application/json', authorization: `Bearer ${key}` },
    body: JSON.stringify({
      model,
      max_tokens: Number(process.env.LEXEME_MAX_TOKENS || 1024),
      // 阶跃的推理模型会把 token 全烧在 reasoning 上，这里直接关掉
      enable_reason: false,
      temperature: temperatureOf(req, 0.3),
      messages: [
        { role: 'system', content: system },
        { role: 'user', content: buildUserMessage(req) },
      ],
    }),
  });
  if (!res.ok) throw upstreamError(res.status, await res.text());
  const data = await res.json();
  const raw = data?.choices?.[0]?.message?.content || '';
  return parseReply(raw, pickMode(req), req);
}

async function openaiPredict(req, system) {
  const key = process.env.OPENAI_API_KEY;
  const base = process.env.OPENAI_BASE_URL;
  // 模型名：请求里指定的优先（用户可以在设置页里换），否则用环境变量
  const model = req.model || process.env.OPENAI_MODEL;
  if (!key || !base || !model) throw new Error('OPENAI_BASE_URL / OPENAI_API_KEY / OPENAI_MODEL 缺一不可');
  const res = await fetch(`${base.replace(/\/+$/, '')}/chat/completions`, {
    method: 'POST',
    headers: { 'content-type': 'application/json', authorization: `Bearer ${key}` },
    body: JSON.stringify({
      model,
      max_tokens: Number(process.env.LEXEME_MAX_TOKENS || 1024),
      temperature: temperatureOf(req, 0.3),
      messages: [
        { role: 'system', content: system },
        { role: 'user', content: buildUserMessage(req) },
      ],
    }),
  });
  if (!res.ok) throw upstreamError(res.status, await res.text());
  const data = await res.json();
  const raw = data?.choices?.[0]?.message?.content || '';
  return parseReply(raw, pickMode(req), req);
}

/**
 * 从模型回复里抠出完整回复（next / corrections / answers）。
 *
 * 新协议里一个回复可以同时包含两种结果（见 SYSTEM_SENTENCE），
 * 所以不能再只取 `next` 数组。每条通道都要按**自己的语义**清洗：
 *
 * | 通道 | 约束 | 理由 |
 * |---|---|---|
 * | next（下一词） | 1~16 字，含汉字，允许纯标点 | 长句补全可能给一整句 |
 * | next（消歧/整句） | 必须是候选池里已有的 | 用户按不出来的词不能进候选栏 |
 * | next（纠错/整理） | 只取 1 条，长度跟原文相当 | 防模型扩写 / 改写 |
 * | corrections | 只收长度接近原文、且真的换了字的整句 | 会被直接替换，不能乱改 |
 * | answers | 1~2 条，≤ 40 字 | 候选栏放得下 |
 */
function parseReply(raw, mode, req) {
  let s = String(raw).trim();
  const fence = s.match(/```(?:json)?\s*([\s\S]*?)```/);
  if (fence) s = fence[1].trim();
  const start = s.indexOf('{');
  if (start < 0) throw new Error(`回复里没有 JSON：${s.slice(0, 120)}`);
  const end = s.lastIndexOf('}');
  const obj = JSON.parse(s.slice(start, end + 1));

  return {
    next: cleanNext(obj.next, mode, req),
    corrections: mode === 'sentence' ? cleanCorrections(obj.corrections, req.input) : [],
    answers: mode === 'answer' ? cleanAnswers(obj.answers) : [],
  };
}

/** 文本里有没有汉字（纯英文/数字的“答案”另算）。 */
const CJK = /[\u4e00-\u9fff]/;

/** next 通道：按模式各自的约束过滤。 */
function cleanNext(value, mode, req) {
  const list = (Array.isArray(value) ? value : [])
    .filter((x) => typeof x === 'string')
    .map((x) => x.trim())
    .filter(Boolean);

  let out;
  if (mode === 'disambiguate' || mode === 'sentence') {
    // 只能从候选池里挑，不允许发明
    const pool = new Set(req.candidates);
    out = list.filter((x) => pool.has(x));
  } else if (mode === 'correct' || mode === 'polish') {
    // 只收一条，且长度必须跟原文相当：模型很爱“顺手润色”一整段
    const input = req.input || '';
    const min = Math.max(1, Math.floor(input.length * 0.4) - 1);
    const max = Math.ceil(input.length * 1.6) + 2;
    out = list.filter((x) => x !== input && CJK.test(x) && x.length >= min && x.length <= max);
    out = out.slice(0, 1);
  } else if (mode === 'answer') {
    out = [];
  } else if (mode === 'complete') {
    out = list.filter((x) => x.length <= 16 && CJK.test(x));
  } else {
    // next：长句补全允许到 16 字；纯标点也算一条（句尾收尾）
    out = list.filter((x) => x.length <= 16 && (CJK.test(x) || /^[，。！？、；：]$/.test(x)));
  }
  return out.filter((x, i, a) => a.indexOf(x) === i).slice(0, 3);
}

/** corrections 通道：只收“同长度附近、真的改了字”的整句。 */
function cleanCorrections(value, input) {
  const src = String(input || '').trim();
  if (!src) return [];
  const list = (Array.isArray(value) ? value : [])
    .filter((x) => typeof x === 'string')
    .map((x) => x.trim())
    .filter(Boolean);
  return list
    .filter((x) => x !== src)
    .filter((x) => CJK.test(x))
    // 逐字换同音字：长度最多差 2（标点可能被补上/去掉）
    .filter((x) => Math.abs(x.length - src.length) <= 2)
    .filter((x, i, a) => a.indexOf(x) === i)
    .slice(0, 2);
}

/** answers 通道：短答案，一条一行。 */
function cleanAnswers(value) {
  const list = (Array.isArray(value) ? value : [])
    .filter((x) => typeof x === 'string')
    .map((x) => x.trim().replace(/\s+/g, ' '))
    .filter((x) => x.length >= 1 && x.length <= 40)
  return list.filter((x, i, a) => a.indexOf(x) === i).slice(0, 2);
}

/**
 * 按请求内容决定模式。
 *
 * **显式 task 优先**：整句随打随纠同时带 text/pinyin/candidates/input，
 * 光看“哪个字段非空”会把它误判成纠错模式。
 */
const TASK_MODES = new Set(['next', 'disambiguate', 'correct', 'complete', 'sentence', 'answer', 'polish']);

function pickMode(req) {
  if (req.task && TASK_MODES.has(req.task)) return req.task;
  if (req.input) return 'correct';
  if (req.candidates.length) return 'disambiguate';
  if (req.pinyin) return 'complete';
  return 'next';
}

// ---------------------------------------------------------------- 短时缓存
//
// 同一个问题短时间内被重复问（客户端重发、用户来回退格又敲同样的拼音），
// 不该再花一次模型调用——模型又慢又贵。
const CACHE_TTL_MS = Number(process.env.LEXEME_CACHE_TTL_MS || 60_000);
const cache = new Map();

function cacheKey(req) {
  return `${req.task}\u0000${req.text}\u0000${req.pinyin}\u0000${req.input}\u0000${req.model}\u0000${req.candidates.join('\u0001')}`;
}

function cacheGet(key) {
  const hit = cache.get(key);
  if (!hit) return null;
  if (Date.now() - hit.at > CACHE_TTL_MS) {
    cache.delete(key);
    return null;
  }
  return hit.value;
}

function cachePut(key, value) {
  cache.set(key, { at: Date.now(), value });
  if (cache.size > 200) {
    // 简单粗暴地扔掉最老的一半
    for (const k of [...cache.keys()].slice(0, 100)) cache.delete(k);
  }
}

async function predict(req) {
  const mode = pickMode(req);
  if (BACKEND === 'mock') {
    const empty = { next: [], corrections: [], answers: [] };
    if (mode === 'disambiguate') return { ...empty, next: mockDisambiguate(req.text, req.candidates) };
    if (mode === 'correct') return { ...empty, next: mockCorrect(req.input) };
    if (mode === 'complete') return { ...empty, next: mockPredict(req.pinyin) };
    if (mode === 'sentence') {
      return {
        ...empty,
        next: mockDisambiguate(req.text, req.candidates),
        corrections: mockCorrect(req.input),
      };
    }
    if (mode === 'answer') return { ...empty, answers: mockAnswer(req.text) };
    if (mode === 'polish') return { ...empty, next: mockPolish(req.input) };
    return { ...empty, next: mockPredict(req.text) };
  }
  const system =
    mode === 'disambiguate' ? SYSTEM_DISAMBIGUATE
    : mode === 'complete' ? SYSTEM_COMPLETE
    : mode === 'correct' ? SYSTEM_CORRECT
    : mode === 'sentence' ? SYSTEM_SENTENCE
    : mode === 'answer' ? SYSTEM_ANSWER
    : mode === 'polish' ? SYSTEM_POLISH
    : SYSTEM_NEXT;
  let reply;
  if (BACKEND === 'ark') reply = await arkPredict(req, system);
  else if (BACKEND === 'openai') reply = await openaiPredict(req, system);
  else if (BACKEND === 'stepfun') reply = await stepfunPredict(req, system);
  else reply = await minimaxPredict(req, system);
  if (mode === 'disambiguate' || mode === 'sentence') {
    // 模型偶尔会发明新词——那不是用户能按出来的，丢掉
    const pool = new Set(req.candidates);
    reply.next = reply.next.filter((x) => pool.has(x));
  }
  if (mode === 'correct' || mode === 'polish') {
    // 纠错 / 整理只认一个结果：整段改正版
    reply.next = reply.next.slice(0, 1);
  }
  return reply;
}

// ---------------------------------------------------------------- 服务

const server = createServer((req, res) => {
  if (req.method === 'GET' && req.url === '/health') {
    res.writeHead(200, { 'content-type': 'application/json' });
    res.end(JSON.stringify({ ok: true, backend: BACKEND }));
    return;
  }
  if (req.method !== 'POST' || !req.url.startsWith('/lexeme')) {
    res.writeHead(404).end('not found');
    return;
  }
  let body = '';
  req.on('data', (c) => {
    body += c;
    if (body.length > 1e6) req.destroy();
  });
  req.on('end', async () => {
    const started = Date.now();
    try {
      const payload = JSON.parse(body || '{}');
      const request = {
        text: String(payload.text || '').slice(0, 200),
        pinyin: String(payload.pinyin || '').slice(0, 60),
        // 待纠错的整段文字（纠错模式）
        input: String(payload.input || '').slice(0, 200),
        candidates: Array.isArray(payload.candidates)
          ? payload.candidates.filter((x) => typeof x === 'string').slice(0, 60)
          : [],
        // 用户在设置里指定的模型名；空 = 用服务端自己配的那个
        model: String(payload.model || '').slice(0, 80),
        temperature: Number.isFinite(payload.temperature) ? payload.temperature : undefined,
        // 显式任务类型（sentence / answer / polish 等）；空 = 按字段推断
        task: TASK_MODES.has(String(payload.task || '')) ? String(payload.task) : '',
      };
      if (!request.text && !request.pinyin && !request.candidates.length && !request.input) {
        res.writeHead(400, { 'content-type': 'application/json' });
        res.end(JSON.stringify({ error: 'text / pinyin / input / candidates 至少要有一个' }));
        return;
      }
      const mode = pickMode(request);
      const key = cacheKey(request);
      const cached = cacheGet(key);
      if (cached) {
        console.log(
          `[${new Date().toISOString()}] ${mode} ctx="${request.text}" pin="${request.pinyin}" ` +
            `-> ${JSON.stringify(cached)} (命中缓存, ${BACKEND})`,
        );
        res.writeHead(200, { 'content-type': 'application/json' });
        res.end(JSON.stringify(cached));
        return;
      }
      const reply = await predict(request);
      cachePut(key, reply);
      console.log(
        `[${new Date().toISOString()}] ${mode} ctx="${request.text}" pin="${request.pinyin}" ` +
          `in="${request.input}" 候选=${request.candidates.length} -> ${JSON.stringify(reply)} ` +
          `(${Date.now() - started} ms, ${BACKEND}${request.model ? ', model=' + request.model : ''})`,
      );
      res.writeHead(200, { 'content-type': 'application/json' });
      res.end(JSON.stringify(reply));
    } catch (e) {
      console.error('联想失败：', e.message);
      // 上游被限流（429）就把 429 传下去：
      // 客户端看到 429 知道「等一会儿再来」，看到 502 知道「服务真出问题了」。
      const code = e && e.upstreamStatus === 429 ? 429 : 502;
      res.writeHead(code, { 'content-type': 'application/json' });
      res.end(JSON.stringify({ error: String(e.message || e) }));
    }
  });
});

server.listen(PORT, '0.0.0.0', () => {
  console.log(`联想服务已启动：http://0.0.0.0:${PORT}  后端=${BACKEND}`);
  console.log(`  健康检查 GET /health`);
  console.log(`  联想接口 POST /lexeme  {"text":"智慧","pinyin":"zhihui","candidates":["智慧","指挥"]}`);
});
