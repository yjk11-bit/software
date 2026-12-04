import test from 'node:test';
import assert from 'node:assert/strict';
import { createRequire } from 'node:module';
import { readFileSync } from 'node:fs';
import vm from 'node:vm';

const require = createRequire(import.meta.url);
const Review = require('../js/review.js');
const T = Review._test;

const points = [
  {id: 'kp-a1', name: '旋转', chapter: '第二章', course: '数据结构'},
  {id: 'kp-a2', name: '插入调整', chapter: '第二章', course: '数据结构'},
  {id: 'kp-b1', name: '查找', chapter: '第三章', course: '数据结构'},
  {id: 'other-course', name: '越界点', chapter: '第二章', course: '中国古代文学'}
];

function quizItem(id = 'kp-a1', overrides = {}) {
  return {
    kp_id: id, name: '旋转', course: '数据结构', chapter: '第二章',
    must_include: false, base_score: 0.4, adjusted_score: 0.6,
    base_score_breakdown: {wrong: 0.2, chapter: 0.1, heat: 0.05, forgetting: 0.03, self: 0.02},
    adjustment_reason: ['单点表现修正'],
    user_override_reason: '无用户覆盖，按权重排序',
    cold_start_flags: {heat_cold_start: true},
    ...overrides
  };
}

function quizResponse(overrides = {}) {
  return {
    items: [quizItem()], excluded: [], deferred: [], prompts: [],
    prompt_details: [{type: 'must_low_weight', kp_id: 'kp-a1', message: '提示不阻拦'}],
    scope: 'task', factor_weights: {}, count: 1, ignored_must_include: [],
    log_id: 'log-1', task_id: 'task-1', cycle_id: '',
    consumed_task_intents: 0, degraded: false,
    ...overrides
  };
}

test('导出浏览器挂载 API 与可测试纯函数', () => {
  assert.equal(typeof Review.mount, 'function');
  assert.equal(typeof Review.refresh, 'function');
  assert.deepEqual(T.REASON_FIELDS, [
    'base_score_breakdown', 'adjustment_reason', 'user_override_reason', 'cold_start_flags'
  ]);
  assert.equal(typeof T.buildQuizPayload, 'function');
});

test('UMD 在无 CommonJS 环境真实挂载 window.StudyFlowReviewPage', () => {
  const source = readFileSync(new URL('../js/review.js', import.meta.url), 'utf8');
  const sandbox = {window: {}};
  vm.runInNewContext(source, sandbox, {filename: 'review.js'});
  assert.equal(typeof sandbox.window.StudyFlowReviewPage.mount, 'function');
  assert.equal(typeof sandbox.window.StudyFlowReviewPage.refresh, 'function');
  assert.equal(typeof sandbox.window.StudyFlowReviewPage._test.buildQuizPayload, 'function');
});

test('课程使用 courseCode，避免把讲次标题当后端课程 ID', () => {
  assert.equal(T.courseFromScene({course: '数据结构 · 第3讲', courseCode: '数据结构'}), '数据结构');
  assert.equal(T.courseFromScene({course: '数据结构'}), '数据结构');
});

test('知识点规范化同时接受数组和 {items}，去重并阻断跨课程', () => {
  const fromArray = T.normalizeKnowledgePoints(points, '数据结构');
  const fromObject = T.normalizeKnowledgePoints({items: points}, '数据结构');
  assert.deepEqual(fromObject, fromArray);
  assert.deepEqual(fromArray.map(p => p.id), ['kp-a1', 'kp-a2', 'kp-b1']);
  const duplicate = T.normalizeKnowledgePoints({items: [
    {kp_id: 'x', kp_name: '名称', chapter: '', course: '数据结构'},
    {id: 'x', name: '重复', chapter: '别章', course: '数据结构'},
    {name: '无 ID', course: '数据结构'}, null
  ]}, '数据结构');
  assert.equal(duplicate.length, 1);
  assert.equal(duplicate[0].name, '名称');
  assert.equal(duplicate[0].chapter, '未分章节');
});

test('Mock 可展开 scene.chapters.points，并为现有 cs 场景提供明确 demo 样本', () => {
  const nested = T.extractScenePoints({courseCode: '数据结构', chapters: [
    {name: '一章', points: [{id: 'p1', name: '一'}]},
    {title: '二章', points: [{id: 'p2', name: '二', chapter: '覆盖章'}]}
  ]});
  assert.deepEqual(nested.map(p => [p.id, p.chapter]), [['p1', '一章'], ['p2', '覆盖章']]);
  const demo = T.extractScenePoints({key: 'cs', courseCode: '数据结构'});
  assert.ok(demo.length >= 4);
  assert.ok(demo.every(p => p.id.startsWith('demo-') && p.source === '演示样本'));
});

test('章节按数据出现顺序派生，整章与单点选择展开、去重且忽略未知 ID', () => {
  const groups = T.groupChapters(points.slice(0, 3));
  assert.deepEqual(groups.map(g => g.name), ['第二章', '第三章']);
  const expanded = T.expandSelection(points.slice(0, 3), ['第二章'], ['kp-b1', 'kp-a1', 'unknown']);
  assert.deepEqual(expanded, ['kp-a1', 'kp-a2', 'kp-b1']);
});

test('quiz payload：整章必出由前端展开，范围外仅本次排除，正常点不伪造必出', () => {
  const selectedIds = T.expandSelection(points, ['第二章'], []);
  const payload = T.buildQuizPayload({
    course: '数据结构', points: points.slice(0, 3), selectedIds,
    choices: {'kp-a1': 'must_include', 'kp-a2': 'must_include'},
    scope: 'task', contextId: ' task-1 ', applySaved: true
  });
  assert.deepEqual(payload.must_include, ['kp-a1', 'kp-a2']);
  assert.deepEqual(payload.exclude, ['kp-b1']);
  assert.equal(payload.context_id, 'task-1');
  assert.equal(payload.task_id, 'task-1');
  assert.equal(payload.cycle_id, '');
  assert.equal(payload.use_saved_intents, true);
  assert.ok(!('stem' in payload));
});

test('quiz payload：显式排除并入范围外排除，cycle 上下文不隐式变 task', () => {
  const payload = T.buildQuizPayload({
    course: '数据结构', points: points.slice(0, 3), selectedIds: ['kp-a1', 'kp-a2'],
    choices: {'kp-a2': 'exclude'}, scope: 'cycle', contextId: 'cycle-7', applySaved: false
  });
  assert.deepEqual(payload.must_include, []);
  assert.deepEqual(payload.exclude, ['kp-a2', 'kp-b1']);
  assert.equal(payload.cycle_id, 'cycle-7');
  assert.equal(payload.task_id, '');
  assert.equal(payload.use_saved_intents, false);
});

test('前置校验只提示：无选择或应用已存意愿缺上下文时拒绝构建，不自动补 ID', () => {
  assert.throws(() => T.buildQuizPayload({course: '数据结构', points, selectedIds: []}), /至少选择/);
  assert.throws(() => T.buildQuizPayload({
    course: '数据结构', points: points.slice(0, 3), selectedIds: ['kp-a1'], applySaved: true
  }), /task_id \/ cycle_id/);
  assert.throws(() => T.buildQuizPayload({points, selectedIds: ['kp-a1']}), /缺少当前课程/);
});

test('保存 payload 只含范围内非正常项，每条独立且 context_id 必填', () => {
  const payloads = T.buildIntentPayloads({
    course: '数据结构', points: points.slice(0, 3), selectedIds: ['kp-a1', 'kp-a2'],
    choices: {'kp-a1': 'must_include', 'kp-a2': 'exclude', 'kp-b1': 'must_include'},
    scope: 'cycle', contextId: 'cycle-1', reason: '用户确认'
  });
  assert.equal(payloads.length, 2);
  assert.deepEqual(payloads[0], {
    kp_id: 'kp-a1', kind: 'must_include', scope: 'cycle', context_id: 'cycle-1',
    course: '数据结构', reason: '用户确认'
  });
  assert.equal(payloads[1].kind, 'exclude');
  assert.throws(() => T.buildIntentPayloads({
    course: '数据结构', points, selectedIds: ['kp-a1'], choices: {'kp-a1': 'exclude'}
  }), /保存意愿前/);
});

test('真实预览响应必须含 items/excluded/prompt_details/deferred/log_id 与完整 reason 四字段', () => {
  assert.deepEqual(T.validateQuizResponse(quizResponse()), {valid: true, errors: []});
  for (const field of T.REASON_FIELDS) {
    const item = quizItem();
    delete item[field];
    const checked = T.validateQuizResponse(quizResponse({items: [item]}));
    assert.equal(checked.valid, false);
    assert.ok(checked.errors.some(message => message.includes(field)), field);
  }
  assert.equal(T.validateQuizResponse(quizResponse({prompt_details: undefined})).valid, false);
  assert.equal(T.validateQuizResponse(quizResponse({log_id: ''})).valid, false);
});

test('deferred 项也校验 reason，错误/降级信息不会当成正常空结果', () => {
  const badDeferred = quizItem('pre', {adjustment_reason: '不是数组'});
  const checked = T.validateQuizResponse(quizResponse({deferred: [badDeferred]}));
  assert.equal(checked.valid, false);
  assert.ok(checked.errors.some(message => message.includes('deferred[0]')));
  assert.match(T.responseError({error: 'REQUEST', message: '缺 context_id', degraded: true}), /缺 context_id/);
  assert.match(T.responseError({ok: false, reason: 'OFFLINE'}), /OFFLINE/);
});

test('意愿规范化阻断跨课程；当前生效排除 revoked_at 与 consumed_at', () => {
  const rows = [
    {id: 'i1', kp_id: 'kp-a1', kind: 'must_include', course: '数据结构', scope: 'task', context_id: 't1'},
    {id: 'i2', kp_id: 'kp-a2', kind: 'exclude', course: '数据结构', scope: 'task', context_id: 't1', revoked_at: '昨天'},
    {id: 'i3', kp_id: 'kp-b1', kind: 'exclude', course: '数据结构', scope: 'cycle', context_id: 'c1', consumed_at: '今天'},
    {id: 'i4', kp_id: 'other-course', kind: 'exclude', course: '中国古代文学', scope: 'task', context_id: 't1'},
    {id: 'bad', kp_id: 'kp-a1', kind: 'bogus', course: '数据结构'}
  ];
  const normalized = T.normalizeIntents({intents: rows}, '数据结构');
  assert.deepEqual(normalized.map(row => row.id), ['i1', 'i2', 'i3']);
  assert.deepEqual(T.activeIntents(normalized, '数据结构', '').map(row => row.id), ['i1']);
  assert.deepEqual(T.savedForContext(normalized, '数据结构', 'task', 't1').map(row => row.id), ['i1']);
  assert.deepEqual(T.savedForContext(normalized, '数据结构', 'cycle', 't1'), []);
});

test('Mock 未显式勾选就不应用已存意愿，勾选后按同课程同上下文同 scope 合并', () => {
  const intents = [
    {id: 'i1', kp_id: 'kp-a1', kind: 'must_include', course: '数据结构', scope: 'task', context_id: 't1'},
    {id: 'i2', kp_id: 'kp-a1', kind: 'must_include', course: '数据结构', scope: 'task', context_id: 'other'},
    {id: 'i3', kp_id: 'kp-a1', kind: 'must_include', course: '数据结构', scope: 'cycle', context_id: 't1'}
  ];
  const base = {course: '数据结构', must_include: [], exclude: ['kp-b1'],
    scope: 'task', context_id: 't1', task_id: 't1', cycle_id: '', use_saved_intents: false};
  const withoutSaved = T.mockQuiz(base, points.slice(0, 3), intents);
  assert.equal(withoutSaved.items.find(item => item.kp_id === 'kp-a1').must_include, false);
  const withSaved = T.mockQuiz({...base, use_saved_intents: true}, points.slice(0, 3), intents);
  assert.equal(withSaved.items.find(item => item.kp_id === 'kp-a1').must_include, true);
  assert.equal(withSaved.consumed_task_intents, 1);
  assert.equal(withSaved.demo, true);
  assert.equal(T.validateQuizResponse(withSaved).valid, true);
});

test('Mock 排除优先于持久必出；不计算权重、不伪造题干，动态名称保持文本值', () => {
  const unsafeName = '<img src=x onerror=alert(1)>';
  const sample = [{id: 'kp-a1', name: unsafeName, chapter: '第二章', course: '数据结构'}];
  const intents = [{id: 'i1', kp_id: 'kp-a1', kind: 'must_include', course: '数据结构',
    scope: 'cycle', context_id: 'c1'}];
  const result = T.mockQuiz({course: '数据结构', must_include: ['kp-a1'], exclude: ['kp-a1'],
    scope: 'cycle', context_id: 'c1', cycle_id: 'c1', use_saved_intents: true}, sample, intents);
  assert.equal(result.items.length, 0);
  assert.equal(result.excluded[0].name, unsafeName);
  const visible = T.mockQuiz({course: '数据结构', must_include: [], exclude: [],
    scope: 'task', context_id: '', use_saved_intents: false}, sample, []);
  assert.equal(visible.items[0].name, unsafeName);
  assert.equal(visible.items[0].base_score, null);
  assert.equal(visible.items[0].adjusted_score, null);
  assert.ok(!('stem' in visible.items[0]));
  assert.match(visible.items[0].base_score_breakdown.demo, /不计算也不仿造真实权重/);
});

test('导出文件名阻止路径分隔符并确保 .json 后缀', () => {
  assert.equal(T.safeFilename('../图谱.json'), '.._图谱.json');
  assert.equal(T.safeFilename('a/b\\c'), 'a_b_c.json');
  assert.equal(T.safeFilename(''), 'studyflow-graph.json');
});
