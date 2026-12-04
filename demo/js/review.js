/* StudyFlow B7 · 独立期末复习页。无框架、无题干生成、无权重修改。 */
(function (root, factory) {
  var api = factory();
  if (typeof module === 'object' && module.exports) { module.exports = api; }
  if (root) { root.StudyFlowReviewPage = api; }
}(typeof window !== 'undefined' ? window : null, function () {
  'use strict';

  var REASON_FIELDS = ['base_score_breakdown', 'adjustment_reason',
    'user_override_reason', 'cold_start_flags'];
  var current = null;
  var demoSerial = 0;

  function own(obj, key) {
    return !!obj && Object.prototype.hasOwnProperty.call(obj, key);
  }

  function text(value) {
    return value === null || value === undefined ? '' : String(value);
  }

  function trim(value) { return text(value).replace(/^\s+|\s+$/g, ''); }

  function isObject(value) {
    return !!value && typeof value === 'object' && !Array.isArray(value);
  }

  function copyArray(value) { return Array.isArray(value) ? value.slice() : []; }

  function unique(values) {
    var seen = {}, out = [];
    copyArray(values).forEach(function (value) {
      var id = trim(value);
      if (id && !own(seen, id)) { seen[id] = true; out.push(id); }
    });
    return out;
  }

  function courseFromScene(scene) {
    scene = scene || {};
    return trim(scene.courseCode || scene.course || scene.course_id || '');
  }

  function responseError(payload) {
    if (!payload || typeof payload !== 'object') { return '接口未返回有效对象'; }
    if (payload.error) {
      return trim(payload.message || payload.error) || '接口返回错误';
    }
    if (payload.ok === false) {
      return trim(payload.message || payload.reason) || '操作未成功';
    }
    return '';
  }

  function normalizePoints(raw, course) {
    var expected = trim(course), seen = {}, out = [];
    copyArray(raw).forEach(function (point) {
      if (!point || typeof point !== 'object') { return; }
      var id = trim(point.id || point.kp_id);
      if (!id || own(seen, id)) { return; }
      var pointCourse = trim(point.course || expected);
      if (expected && pointCourse !== expected) { return; }
      seen[id] = true;
      out.push({
        id: id,
        name: trim(point.name || point.kp_name) || id,
        chapter: trim(point.chapter) || '未分章节',
        course: pointCourse,
        difficulty: trim(point.difficulty),
        prereq: trim(point.prereq),
        source: trim(point.source)
      });
    });
    return out;
  }

  function normalizeKnowledgePoints(payload, course) {
    var raw;
    if (Array.isArray(payload)) { raw = payload; }
    else if (payload && Array.isArray(payload.items)) { raw = payload.items; }
    else { raw = []; }
    return normalizePoints(raw, course);
  }

  function demoPoints(scene) {
    var key = scene.key || '', course = courseFromScene(scene);
    var isCS = key === 'cs' || course === '数据结构';
    var isLit = key === 'lit' || course === '中国古代文学';
    var chapter = isLit ? '第5讲 · 文心雕龙' : '第3讲 · 树与平衡';
    var names = isCS ? [
      ['demo-cs-rb-def', '红黑树定义'],
      ['demo-cs-rb-property', '红黑树五条性质'],
      ['demo-cs-left', '左旋操作'],
      ['demo-cs-right', '右旋操作'],
      ['demo-cs-insert', '插入后的颜色调整'],
      ['demo-cs-avl', '红黑树与 AVL 的平衡差异']
    ] : (isLit ? [
      ['demo-lit-spirit', '神思与创作想象'],
      ['demo-lit-empty', '虚静的内涵'],
      ['demo-lit-style', '风骨与文章感染力'],
      ['demo-lit-change', '通变与继承创新']
    ] : []);
    return names.map(function (pair, index) {
      return {
        id: pair[0], name: pair[1], chapter: chapter, course: course,
        difficulty: index % 3 === 0 ? '难' : '中', prereq: '', source: '演示样本'
      };
    });
  }

  function extractScenePoints(scene) {
    scene = scene || {};
    var raw = [], course = courseFromScene(scene);
    if (Array.isArray(scene.points)) {
      raw = scene.points;
    } else if (Array.isArray(scene.chapters)) {
      scene.chapters.forEach(function (chapter) {
        copyArray(chapter && (chapter.points || chapter.knowledgePoints)).forEach(function (point) {
          if (point && typeof point === 'object' && !point.chapter) {
            var copy = {};
            Object.keys(point).forEach(function (key) { copy[key] = point[key]; });
            copy.chapter = chapter.name || chapter.title || chapter.chapter || '';
            raw.push(copy);
          } else { raw.push(point); }
        });
      });
    }
    var points = normalizePoints(raw, course);
    return points.length ? points : normalizePoints(demoPoints(scene), course);
  }

  function groupChapters(points) {
    var groups = [], byName = {};
    copyArray(points).forEach(function (point) {
      var name = trim(point.chapter) || '未分章节';
      if (!own(byName, name)) {
        byName[name] = {name: name, points: []};
        groups.push(byName[name]);
      }
      byName[name].points.push(point);
    });
    return groups;
  }

  function expandSelection(points, chapterIds, pointIds) {
    var chapters = {}, wanted = {}, out = [];
    unique(chapterIds).forEach(function (id) { chapters[id] = true; });
    unique(pointIds).forEach(function (id) { wanted[id] = true; });
    copyArray(points).forEach(function (point) {
      if (own(chapters, point.chapter) || own(wanted, point.id)) { out.push(point.id); }
    });
    return unique(out);
  }

  function idsInOrder(points, predicate) {
    var out = [];
    copyArray(points).forEach(function (point) {
      if (predicate(point)) { out.push(point.id); }
    });
    return unique(out);
  }

  function selectionSet(ids) {
    var set = {};
    unique(ids).forEach(function (id) { set[id] = true; });
    return set;
  }

  function validScope(scope) { return scope === 'cycle' ? 'cycle' : 'task'; }

  function buildQuizPayload(input) {
    input = input || {};
    var course = trim(input.course);
    var points = copyArray(input.points);
    var selected = selectionSet(input.selectedIds);
    var choices = input.choices || {};
    var scope = validScope(input.scope);
    var contextId = trim(input.contextId);
    if (!course) { throw new Error('缺少当前课程'); }
    if (!unique(input.selectedIds).length) { throw new Error('请至少选择一个知识点或章节'); }
    if (input.applySaved && !contextId) {
      throw new Error('应用已存意愿前，请填写 task_id / cycle_id');
    }
    var must = idsInOrder(points, function (point) {
      return own(selected, point.id) && choices[point.id] === 'must_include';
    });
    var exclude = idsInOrder(points, function (point) {
      /* 后端没有候选集字段：范围外只作为本次排除，绝不保存为意愿。 */
      return !own(selected, point.id) ||
        (own(selected, point.id) && choices[point.id] === 'exclude');
    });
    return {
      course: course,
      must_include: must,
      exclude: exclude,
      scope: scope,
      context_id: contextId,
      task_id: scope === 'task' ? contextId : '',
      cycle_id: scope === 'cycle' ? contextId : '',
      use_saved_intents: input.applySaved === true
    };
  }

  function buildIntentPayloads(input) {
    input = input || {};
    var course = trim(input.course), contextId = trim(input.contextId);
    var selected = selectionSet(input.selectedIds), choices = input.choices || {};
    var scope = validScope(input.scope);
    if (!course) { throw new Error('缺少当前课程'); }
    if (!contextId) { throw new Error('保存意愿前，请填写 task_id / cycle_id'); }
    return idsInOrder(input.points, function (point) {
      return own(selected, point.id) &&
        (choices[point.id] === 'must_include' || choices[point.id] === 'exclude');
    }).map(function (id) {
      return {
        kp_id: id, kind: choices[id], scope: scope, context_id: contextId,
        course: course, reason: trim(input.reason) || '期末复习页中的用户显式设置'
      };
    });
  }

  function reasonErrors(item, prefix) {
    var errors = [];
    if (!isObject(item)) { return [prefix + ' 不是对象']; }
    if (!trim(item.kp_id)) { errors.push(prefix + ' 缺少 kp_id'); }
    if (!isObject(item.base_score_breakdown) ||
        !Object.keys(item.base_score_breakdown).length) {
      errors.push(prefix + ' 缺少完整 base_score_breakdown');
    }
    if (!Array.isArray(item.adjustment_reason)) {
      errors.push(prefix + ' 的 adjustment_reason 必须是数组');
    }
    if (typeof item.user_override_reason !== 'string') {
      errors.push(prefix + ' 的 user_override_reason 必须是字符串');
    }
    if (!isObject(item.cold_start_flags)) {
      errors.push(prefix + ' 的 cold_start_flags 必须是对象');
    }
    return errors;
  }

  function validateQuizResponse(payload) {
    var errors = [], apiError = responseError(payload);
    if (apiError) { errors.push(apiError); }
    if (!payload || typeof payload !== 'object') {
      return {valid: false, errors: errors};
    }
    ['items', 'excluded', 'prompt_details', 'deferred'].forEach(function (key) {
      if (!Array.isArray(payload[key])) { errors.push('缺少数组字段 ' + key); }
    });
    if (!own(payload, 'log_id') || !trim(payload.log_id)) { errors.push('缺少 log_id'); }
    copyArray(payload.items).forEach(function (item, index) {
      errors = errors.concat(reasonErrors(item, 'items[' + index + ']'));
    });
    copyArray(payload.deferred).forEach(function (item, index) {
      errors = errors.concat(reasonErrors(item, 'deferred[' + index + ']'));
    });
    return {valid: errors.length === 0, errors: errors};
  }

  function normalizeIntents(payload, course) {
    var raw = Array.isArray(payload) ? payload : copyArray(payload && payload.intents);
    var expected = trim(course), seen = {}, out = [];
    raw.forEach(function (intent) {
      if (!isObject(intent)) { return; }
      var id = trim(intent.id), kpId = trim(intent.kp_id);
      if (!id || !kpId || own(seen, id)) { return; }
      if (expected && trim(intent.course) !== expected) { return; }
      if (intent.kind !== 'must_include' && intent.kind !== 'exclude') { return; }
      seen[id] = true;
      out.push(intent);
    });
    return out;
  }

  function isActiveIntent(intent) {
    return !!intent && !intent.revoked_at && !intent.consumed_at;
  }

  function activeIntents(intents, course, contextId) {
    var context = trim(contextId);
    return normalizeIntents(intents, course).filter(function (intent) {
      return isActiveIntent(intent) && (!context || trim(intent.context_id) === context);
    });
  }

  function savedForContext(intents, course, scope, contextId) {
    return activeIntents(intents, course, contextId).filter(function (intent) {
      return intent.scope === validScope(scope);
    });
  }

  function mockQuiz(payload, points, intents) {
    var savedMust = {}, savedExclude = {}, must = {}, exclude = {};
    var saved = payload.use_saved_intents ?
      savedForContext(intents, payload.course, payload.scope, payload.context_id) : [];
    saved.forEach(function (intent) {
      if (intent.kind === 'must_include') { savedMust[intent.kp_id] = true; }
      if (intent.kind === 'exclude') { savedExclude[intent.kp_id] = true; }
    });
    unique(payload.must_include).forEach(function (id) { must[id] = true; });
    Object.keys(savedMust).forEach(function (id) { must[id] = true; });
    unique(payload.exclude).forEach(function (id) { exclude[id] = true; });
    Object.keys(savedExclude).forEach(function (id) { exclude[id] = true; });
    Object.keys(exclude).forEach(function (id) { delete must[id]; });
    var included = [], excluded = [], order = 0;
    normalizePoints(points, payload.course).forEach(function (point) {
      order += 1;
      if (own(exclude, point.id)) {
        excluded.push({kp_id: point.id, name: point.name,
          user_override_reason: '演示样本：本次范围外或显式排除，未写入真实后端'});
        return;
      }
      included.push({
        kp_id: point.id, name: point.name, course: point.course, chapter: point.chapter,
        must_include: own(must, point.id), base_score: null, adjusted_score: null,
        base_score_breakdown: {demo: '演示样本：不计算也不仿造真实权重'},
        adjustment_reason: ['演示样本：仅按必出优先、其余保持选择顺序'],
        user_override_reason: own(must, point.id) ?
          '本次或本地演示意愿指定必出' : '无用户覆盖；演示顺序不是后端权重排序',
        cold_start_flags: {demo_only: true}, _demo_order: order
      });
    });
    included.sort(function (a, b) {
      if (a.must_include !== b.must_include) { return a.must_include ? -1 : 1; }
      return a._demo_order - b._demo_order;
    });
    included.forEach(function (item) { delete item._demo_order; });
    var consumed = 0;
    if (payload.use_saved_intents && payload.scope === 'task') {
      saved.forEach(function (intent) { if (intent.scope === 'task') { consumed += 1; } });
    }
    demoSerial += 1;
    return {
      items: included, excluded: excluded, deferred: [], prompts: [], prompt_details: [],
      scope: validScope(payload.scope), factor_weights: {}, count: included.length,
      ignored_must_include: [], log_id: 'demo-local-' + String(demoSerial),
      task_id: payload.task_id || '', cycle_id: payload.cycle_id || '',
      consumed_task_intents: consumed, degraded: false, demo: true
    };
  }

  function safeFilename(filename) {
    var name = trim(filename) || 'studyflow-graph.json';
    name = name.replace(/[\\/:*?"<>|]/g, '_');
    return /\.json$/i.test(name) ? name : name + '.json';
  }

  function formatValue(value) {
    if (value === null || value === undefined || value === '') { return '—'; }
    if (typeof value === 'object') {
      try { return JSON.stringify(value); } catch (ignore) { return String(value); }
    }
    return String(value);
  }

  function errorMessage(error) {
    if (!error) { return '未知错误'; }
    return trim(error.message || error.reason || error.error || error) || '未知错误';
  }

  /* ---- DOM 与控制器：动态文本一律 textContent，不使用 innerHTML。 ---- */
  function el(tag, className, value) {
    var node = document.createElement(tag);
    if (className) { node.className = className; }
    if (value !== undefined) { node.textContent = text(value); }
    return node;
  }

  function append(parent) {
    for (var i = 1; i < arguments.length; i += 1) {
      if (arguments[i]) { parent.appendChild(arguments[i]); }
    }
    return parent;
  }

  function actionButton(label, handler, options) {
    options = options || {};
    var button = el('button', 'sfr-button ' + (options.className || ''), label);
    button.type = 'button';
    button.setAttribute('aria-label', options.ariaLabel || label);
    if (typeof options.pressed === 'boolean') {
      button.setAttribute('aria-pressed', options.pressed ? 'true' : 'false');
    }
    if (options.disabled) { button.disabled = true; }
    button.addEventListener('click', function () {
      if (button.disabled) { return; }
      try {
        var result = handler();
        if (result && typeof result.then === 'function') {
          result.catch(function (error) { controllerError(error); });
        }
      } catch (error) { controllerError(error); }
    });
    return button;
  }

  function statusBlock(kind, title, detail) {
    var box = el('div', 'sfr-state sfr-state-' + kind);
    box.setAttribute('role', kind === 'error' ? 'alert' : 'status');
    box.setAttribute('aria-live', kind === 'error' ? 'assertive' : 'polite');
    append(box, el('strong', 'sfr-state-title', title));
    if (detail) { append(box, el('p', '', detail)); }
    return box;
  }

  function safeCallback(state, name, args) {
    try {
      if (state && state.options && typeof state.options[name] === 'function') {
        state.options[name].apply(null, args || []);
      }
    } catch (ignore) { /* 宿主回调不能破坏复习页。 */ }
  }

  function controllerError(error) {
    if (!current) { return; }
    current.notice = {kind: 'error', text: '操作失败：' + errorMessage(error)};
    safeCallback(current, 'log', ['review.error', errorMessage(error)]);
    render();
  }

  function notifyDegraded(state, reason, area) {
    var message = trim(reason) || 'UNKNOWN';
    state.notice = {kind: 'warning', text: (area || '服务') + '降级：' + message +
      '；仅展示实际返回内容，未成功的操作不会伪装成成功。'};
    safeCallback(state, 'degraded', [message, area || 'review']);
    safeCallback(state, 'log', ['review.degraded', {area: area || 'review', reason: message}]);
  }

  function selectedIds(state) {
    return expandSelection(state.points, Object.keys(state.selectedChapters).filter(function (key) {
      return state.selectedChapters[key];
    }), Object.keys(state.selectedPoints).filter(function (key) {
      return state.selectedPoints[key];
    }));
  }

  function invalidatePreview(state) {
    state.preview = null;
    state.lastPayload = null;
    state.previewStatus = 'idle';
    state.previewError = '';
  }

  function apiMethod(state, name) {
    var api = state.options.api;
    if (!api || typeof api[name] !== 'function') {
      throw new Error('真实接口暂缺 StudyFlowReal.' + name + '，请稍后刷新或切换演示模式');
    }
    return api[name].bind(api);
  }

  function storageKey(state) {
    return 'studyflow.review.intents.v1:' + state.course;
  }

  function readMockIntents(state) {
    var storage;
    try {
      storage = state.win && state.win.localStorage;
      if (!storage) { throw new Error('localStorage unavailable'); }
      var raw = storage.getItem(storageKey(state));
      var rows = raw ? JSON.parse(raw) : [];
      if (!Array.isArray(rows)) { throw new Error('invalid local demo data'); }
      return {intents: normalizeIntents(rows, state.course), degraded: false};
    } catch (error) {
      return {intents: [], degraded: true, reason: 'DEMO_STORAGE_UNAVAILABLE_OR_INVALID'};
    }
  }

  function writeMockIntents(state, rows) {
    try {
      var storage = state.win && state.win.localStorage;
      if (!storage) { throw new Error('localStorage unavailable'); }
      storage.setItem(storageKey(state), JSON.stringify(rows));
      return {ok: true, degraded: false};
    } catch (error) {
      return {ok: false, degraded: true, reason: 'DEMO_STORAGE_UNAVAILABLE',
        message: '浏览器本地存储不可用，演示意愿未保存'};
    }
  }

  function loadIntents(state) {
    var epoch = state.epoch;
    state.intentStatus = 'loading';
    state.intentError = '';
    render();
    if (state.mode === 'mock') {
      var local = readMockIntents(state);
      if (local.degraded) { notifyDegraded(state, local.reason, '演示意愿存储'); }
      state.intents = local.intents;
      state.intentStatus = 'success';
      if (state.epoch === epoch) { render(); }
      return Promise.resolve(true);
    }
    var call;
    try { call = apiMethod(state, 'reviewIntents'); }
    catch (error) {
      state.intentStatus = 'error';
      state.intentError = errorMessage(error);
      render();
      return Promise.resolve(false);
    }
    var params = {course: state.course, include_revoked: true};
    if (state.contextId) { params.context_id = state.contextId; }
    return Promise.resolve().then(function () { return call(params); }).then(function (result) {
      if (state.epoch !== epoch) { return false; }
      var problem = responseError(result);
      if (problem) { throw new Error(problem); }
      if (result.degraded) { notifyDegraded(state, result.reason, '意愿读取'); }
      state.intents = normalizeIntents(result, state.course);
      state.intentStatus = 'success';
      render();
      return true;
    }).catch(function (error) {
      if (state.epoch !== epoch) { return false; }
      state.intents = [];
      state.intentStatus = 'error';
      state.intentError = errorMessage(error);
      notifyDegraded(state, errorMessage(error), '意愿读取');
      render();
      return false;
    });
  }

  function pointPayload(state) {
    return {
      course: state.course, points: state.points, selectedIds: selectedIds(state),
      choices: state.choices, scope: state.scope, contextId: state.contextId,
      applySaved: state.applySaved
    };
  }

  function saveOneIntent(state, payload) {
    if (state.mode === 'real') {
      var call = apiMethod(state, 'saveReviewIntent');
      return Promise.resolve().then(function () { return call(payload); }).then(function (result) {
        var problem = responseError(result);
        if (problem || result.degraded) {
          throw new Error(problem || result.reason || '保存接口处于降级状态');
        }
        return result;
      });
    }
    var stored = readMockIntents(state);
    if (stored.degraded) { throw new Error('演示意愿未保存：' + stored.reason); }
    /* 读取历史也应包含撤销行，因此直接读取原始本地数组。 */
    var rows = [], now = new Date().toISOString();
    try {
      var raw = state.win.localStorage.getItem(storageKey(state));
      rows = raw ? JSON.parse(raw) : [];
      if (!Array.isArray(rows)) { throw new Error('invalid'); }
    } catch (error) { throw new Error('演示意愿未保存：本地存储不可用或数据损坏'); }
    var existing = null;
    rows.forEach(function (row) {
      if (row && row.kp_id === payload.kp_id && row.kind === payload.kind &&
          row.scope === payload.scope) { existing = row; }
    });
    if (existing) {
      existing.context_id = payload.context_id;
      existing.course = payload.course;
      existing.reason = payload.reason;
      existing.revoked_at = null;
      existing.consumed_at = null;
      existing.created_at = now;
    } else {
      demoSerial += 1;
      existing = {id: 'demo-intent-' + String(demoSerial), kp_id: payload.kp_id,
        kind: payload.kind, scope: payload.scope, context_id: payload.context_id,
        course: payload.course, reason: payload.reason, revoked_at: null,
        consumed_at: null, created_at: now};
      rows.push(existing);
    }
    var written = writeMockIntents(state, rows);
    if (!written.ok) { throw new Error(written.message); }
    return Promise.resolve({ok: true, degraded: false, id: existing.id,
      kp_id: payload.kp_id, kind: payload.kind, scope: payload.scope,
      context_id: payload.context_id, demo: true});
  }

  function saveIntents() {
    var state = current;
    if (!state || state.busySave) { return Promise.resolve(false); }
    var payloads;
    try { payloads = buildIntentPayloads(pointPayload(state)); }
    catch (error) {
      state.notice = {kind: 'error', text: errorMessage(error)};
      render();
      return Promise.resolve(false);
    }
    if (!payloads.length) {
      state.notice = {kind: 'info', text: '当前没有“必出/排除”设置需要保存；正常项不会写入意愿。'};
      render();
      return Promise.resolve(false);
    }
    state.busySave = true;
    state.saveMessage = '正在逐条保存 0 / ' + payloads.length + '…';
    render();
    var succeeded = 0, failures = [], index = 0, epoch = state.epoch;
    function next() {
      if (state.epoch !== epoch) { return Promise.resolve(false); }
      if (index >= payloads.length) { return Promise.resolve(true); }
      var payload = payloads[index];
      return saveOneIntent(state, payload).then(function () {
        succeeded += 1;
      }).catch(function (error) {
        failures.push(payload.kp_id + '：' + errorMessage(error));
      }).then(function () {
        index += 1;
        if (state.epoch !== epoch) { return false; }
        state.saveMessage = '正在逐条保存 ' + index + ' / ' + payloads.length + '…';
        render();
        return next();
      });
    }
    return next().then(function () {
      if (state.epoch !== epoch) { return false; }
      state.busySave = false;
      state.saveMessage = '';
      if (!failures.length) {
        state.notice = {kind: 'success', text: (state.mode === 'mock' ? '演示意愿已仅存此浏览器：' :
          '已保存意愿：') + succeeded + ' 条。未自动撤销旧意愿，也未自动应用。'};
        safeCallback(state, 'toast', [state.notice.text]);
      } else {
        state.notice = {kind: succeeded ? 'warning' : 'error',
          text: '意愿保存完成：成功 ' + succeeded + ' 条，失败 ' + failures.length +
            ' 条。' + failures.join('；')};
      }
      safeCallback(state, 'log', ['review.intents.saved',
        {succeeded: succeeded, failed: failures.length, mode: state.mode}]);
      return loadIntents(state).then(function () { return failures.length === 0; });
    }).catch(function (error) {
      if (state.epoch === epoch) {
        state.busySave = false;
        state.saveMessage = '';
        controllerError(error);
      }
      return false;
    });
  }

  function consumeMockTasks(state, contextId) {
    var stored, rows, count = 0, now = new Date().toISOString();
    try {
      var raw = state.win.localStorage.getItem(storageKey(state));
      rows = raw ? JSON.parse(raw) : [];
      if (!Array.isArray(rows)) { throw new Error('invalid'); }
      rows.forEach(function (row) {
        if (row && row.course === state.course && row.scope === 'task' &&
            row.context_id === contextId && !row.revoked_at) {
          row.revoked_at = now;
          row.consumed_at = now;
          count += 1;
        }
      });
      stored = writeMockIntents(state, rows);
      if (!stored.ok) { throw new Error(stored.message); }
      return count;
    } catch (error) {
      notifyDegraded(state, errorMessage(error), '演示任务消费');
      return 0;
    }
  }

  function generatePreview() {
    var state = current;
    if (!state || state.busyPreview) { return Promise.resolve(false); }
    var payload;
    try { payload = buildQuizPayload(pointPayload(state)); }
    catch (error) {
      state.notice = {kind: 'error', text: errorMessage(error)};
      render();
      return Promise.resolve(false);
    }
    state.step = 3;
    state.busyPreview = true;
    state.previewStatus = 'loading';
    state.previewError = '';
    state.preview = null;
    state.lastPayload = payload;
    var epoch = state.epoch;
    render();
    var request;
    if (state.mode === 'mock') {
      request = Promise.resolve().then(function () {
        var local = readMockIntents(state);
        if (local.degraded && payload.use_saved_intents) {
          throw new Error('无法读取演示意愿：' + local.reason);
        }
        var result = mockQuiz(payload, state.points, local.intents);
        if (payload.use_saved_intents && payload.scope === 'task') {
          consumeMockTasks(state, payload.context_id);
        }
        return result;
      });
    } else {
      try {
        var call = apiMethod(state, 'reviewQuiz');
        request = Promise.resolve().then(function () { return call(payload); });
      } catch (error) { request = Promise.reject(error); }
    }
    return request.then(function (result) {
      if (state.epoch !== epoch) { return false; }
      var problem = responseError(result);
      if (problem) { throw new Error(problem); }
      if (result.degraded) { notifyDegraded(state, result.reason, '优先级预览'); }
      var validation = validateQuizResponse(result);
      if (!validation.valid) {
        throw new Error('预览响应契约不完整：' + validation.errors.join('；'));
      }
      state.preview = result;
      state.previewStatus = result.items.length ? 'success' : 'empty';
      state.busyPreview = false;
      safeCallback(state, 'log', ['review.quiz', {mode: state.mode,
        log_id: result.log_id, count: result.items.length}]);
      if (state.mode === 'mock' && payload.use_saved_intents && payload.scope === 'task') {
        loadIntents(state);
      } else if (state.mode === 'real' && payload.use_saved_intents && payload.task_id) {
        loadIntents(state);
      } else { render(); }
      return true;
    }).catch(function (error) {
      if (state.epoch !== epoch) { return false; }
      state.busyPreview = false;
      state.previewStatus = 'error';
      state.previewError = errorMessage(error);
      notifyDegraded(state, errorMessage(error), '优先级预览');
      render();
      return false;
    });
  }

  function revokeIntent(id) {
    var state = current;
    if (!state || state.revokingId) { return Promise.resolve(false); }
    state.revokingId = id;
    var epoch = state.epoch;
    render();
    var request;
    if (state.mode === 'mock') {
      request = Promise.resolve().then(function () {
        var raw, rows;
        try {
          raw = state.win.localStorage.getItem(storageKey(state));
          rows = raw ? JSON.parse(raw) : [];
          if (!Array.isArray(rows)) { throw new Error('invalid'); }
        } catch (error) { throw new Error('无法读取演示意愿，未撤销'); }
        var found = false;
        rows.forEach(function (row) {
          if (row && row.id === id && !row.revoked_at) {
            row.revoked_at = new Date().toISOString();
            found = true;
          }
        });
        if (!found) { throw new Error('该演示意愿已撤销、已消费或不存在'); }
        var written = writeMockIntents(state, rows);
        if (!written.ok) { throw new Error(written.message); }
        return {ok: true, revoked: true, id: id, degraded: false, demo: true};
      });
    } else {
      try {
        var call = apiMethod(state, 'revokeReviewIntent');
        request = Promise.resolve().then(function () { return call(id); });
      } catch (error) { request = Promise.reject(error); }
    }
    return request.then(function (result) {
      if (state.epoch !== epoch) { return false; }
      var problem = responseError(result);
      if (problem || result.degraded || result.revoked === false) {
        throw new Error(problem || result.reason || '撤销未成功');
      }
      state.revokingId = '';
      state.notice = {kind: 'success', text: state.mode === 'mock' ?
        '已撤销此浏览器中的演示意愿，未触及真实后端。' : '已撤销该意愿。'};
      invalidatePreview(state);
      safeCallback(state, 'toast', [state.notice.text]);
      return loadIntents(state).then(function () { return true; });
    }).catch(function (error) {
      if (state.epoch !== epoch) { return false; }
      state.revokingId = '';
      state.notice = {kind: 'error', text: '撤销失败：' + errorMessage(error)};
      render();
      return false;
    });
  }

  function exportGraph() {
    var state = current;
    if (!state || state.exportBusy) { return Promise.resolve(false); }
    if (!state.course) {
      state.notice = {kind: 'error', text: '缺少课程，无法导出图谱'};
      render();
      return Promise.resolve(false);
    }
    state.exportBusy = true;
    var epoch = state.epoch;
    render();
    var request;
    if (state.mode === 'mock') {
      request = Promise.resolve({
        filename: 'studyflow-demo-graph.json',
        content: JSON.stringify({demo: true,
          notice: '演示样本/仅存此浏览器，不是真实后端导出',
          course: state.course,
          nodes: state.points.map(function (point) {
            return {id: point.id, name: point.name, chapter: point.chapter};
          }), edges: []}, null, 2),
        degraded: false, demo: true
      });
    } else {
      try {
        var call = apiMethod(state, 'graphExport');
        request = Promise.resolve().then(function () { return call(state.course); });
      } catch (error) { request = Promise.reject(error); }
    }
    return request.then(function (result) {
      if (state.epoch !== epoch) { return false; }
      var problem = responseError(result);
      if (problem) { throw new Error(problem); }
      if (!result || typeof result.content !== 'string') {
        throw new Error('导出响应缺少字符串 content');
      }
      if (result.degraded) { notifyDegraded(state, result.reason, '图谱导出'); }
      var win = state.win;
      if (!win || !win.Blob || !win.URL || !win.URL.createObjectURL) {
        throw new Error('当前浏览器不支持 Blob 下载');
      }
      var blob = new win.Blob([result.content], {type: 'application/json;charset=utf-8'});
      var url = win.URL.createObjectURL(blob);
      var link = el('a');
      link.href = url;
      link.download = safeFilename(result.filename);
      link.style.display = 'none';
      win.document.body.appendChild(link);
      link.click();
      win.document.body.removeChild(link);
      win.setTimeout(function () { win.URL.revokeObjectURL(url); }, 0);
      state.exportBusy = false;
      if (!result.degraded) {
        state.notice = {kind: 'success', text: state.mode === 'mock' ?
          '已触发表明“演示样本”的 JSON 下载，未请求真实后端。' : '已触发只读知识图谱 JSON 下载。'};
      }
      safeCallback(state, 'toast', [state.notice.text]);
      safeCallback(state, 'log', ['review.graph.export', {mode: state.mode,
        filename: link.download}]);
      render();
      return true;
    }).catch(function (error) {
      if (state.epoch !== epoch) { return false; }
      state.exportBusy = false;
      state.notice = {kind: 'error', text: '导出失败：' + errorMessage(error)};
      render();
      return false;
    });
  }

  function renderHeader(state, box) {
    var header = el('header', 'sfr-hero');
    var eyebrow = el('div', 'sfr-eyebrow', 'StudyFlow · 独立复习模块');
    var titleRow = el('div', 'sfr-title-row');
    var titles = el('div', 'sfr-titles');
    append(titles, el('h1', '', '期末复习出题'),
      el('p', '', '选择范围，明确意愿，再查看知识点优先级与完整解释。'));
    var mode = el('span', 'sfr-mode ' + (state.mode === 'mock' ? 'is-mock' : 'is-real'),
      state.mode === 'mock' ? 'Mock 演示' : '真实后端');
    append(titleRow, titles, mode);
    append(header, eyebrow, titleRow);
    var course = el('div', 'sfr-course');
    append(course, el('span', 'sfr-course-label', '当前课程'),
      el('strong', '', state.scene.course || state.course || '未提供课程'));
    if (state.course && state.scene.course !== state.course) {
      append(course, el('span', 'sfr-course-code', state.course));
    }
    append(header, course);
    var toolbar = el('div', 'sfr-toolbar');
    append(toolbar,
      actionButton('刷新数据', function () { return refresh(); },
        {className: 'sfr-secondary', ariaLabel: '刷新当前课程复习数据', disabled: state.loadStatus === 'loading'}),
      actionButton(state.exportBusy ? '正在导出…' : 'UC6 · 导出图谱 JSON', exportGraph,
        {className: 'sfr-secondary', ariaLabel: '导出当前课程只读知识图谱 JSON', disabled: state.exportBusy}));
    append(header, toolbar, box);
  }

  function renderSteps(state, main) {
    var nav = el('nav', 'sfr-steps');
    nav.setAttribute('aria-label', '复习出题三步');
    ['选择范围', '设置意愿', '预览解释'].forEach(function (label, index) {
      var number = index + 1;
      var button = actionButton(number + '  ' + label, function () {
        if (number > 1 && !selectedIds(state).length) {
          state.notice = {kind: 'error', text: '请先至少选择一个章节或知识点'};
          render();
          return;
        }
        state.step = number;
        render();
      }, {className: 'sfr-step ' + (state.step === number ? 'is-active' : ''),
        ariaLabel: '第' + number + '步：' + label});
      if (state.step === number) { button.setAttribute('aria-current', 'step'); }
      nav.appendChild(button);
    });
    main.appendChild(nav);
  }

  function renderStepOne(state, main) {
    var section = el('section', 'sfr-panel');
    append(section, el('h2', '', '① 选择复习范围'),
      el('p', 'sfr-help', '课程固定为当前场景；章节与知识点可多选。选择整章会由前端展开为该章全部知识点 ID。'));
    var tools = el('div', 'sfr-inline-actions');
    append(tools,
      actionButton('选择全部章节', function () {
        groupChapters(state.points).forEach(function (group) { state.selectedChapters[group.name] = true; });
        invalidatePreview(state); render();
      }, {className: 'sfr-quiet', ariaLabel: '选择当前课程全部章节'}),
      actionButton('清空选择', function () {
        state.selectedChapters = {}; state.selectedPoints = {};
        invalidatePreview(state); render();
      }, {className: 'sfr-quiet', ariaLabel: '清空全部章节和知识点选择'}));
    section.appendChild(tools);
    groupChapters(state.points).forEach(function (group) {
      var card = el('fieldset', 'sfr-chapter');
      var legend = el('legend', 'sfr-chapter-legend');
      var check = el('input');
      check.type = 'checkbox';
      check.checked = state.selectedChapters[group.name] === true;
      var childSelected = group.points.some(function (point) { return state.selectedPoints[point.id]; });
      check.indeterminate = !check.checked && childSelected;
      check.setAttribute('aria-label', '选择整章：' + group.name);
      if (check.indeterminate) { check.setAttribute('aria-checked', 'mixed'); }
      check.addEventListener('change', function () {
        state.selectedChapters[group.name] = check.checked;
        invalidatePreview(state); render();
      });
      append(legend, check, el('span', '', group.name + '（' + group.points.length + ' 个知识点）'));
      card.appendChild(legend);
      var list = el('div', 'sfr-point-picker');
      group.points.forEach(function (point) {
        var label = el('label', 'sfr-check-row');
        var input = el('input');
        input.type = 'checkbox';
        input.checked = state.selectedPoints[point.id] === true || state.selectedChapters[group.name] === true;
        input.setAttribute('aria-label', '选择知识点：' + point.name);
        input.addEventListener('change', function () {
          if (state.selectedChapters[group.name]) {
            /* 整章仍选中时，取消单点即退出整章模式并保留其他单点。 */
            state.selectedChapters[group.name] = false;
            group.points.forEach(function (other) {
              state.selectedPoints[other.id] = other.id !== point.id;
            });
          } else { state.selectedPoints[point.id] = input.checked; }
          invalidatePreview(state); render();
        });
        append(label, input, el('span', '', point.name));
        if (point.difficulty) { append(label, el('small', '', point.difficulty)); }
        list.appendChild(label);
      });
      card.appendChild(list);
      section.appendChild(card);
    });
    var count = selectedIds(state).length;
    var footer = el('div', 'sfr-panel-footer');
    append(footer, el('span', 'sfr-selection-count', '已展开选择 ' + count + ' 个知识点'),
      actionButton('下一步：设置意愿', function () {
        if (!count) {
          state.notice = {kind: 'error', text: '请至少选择一个章节或知识点'};
          render(); return;
        }
        state.step = 2; render();
      }, {className: 'sfr-primary', ariaLabel: '进入第二步设置必出和排除'}));
    section.appendChild(footer);
    main.appendChild(section);
  }

  function choiceButtons(state, point) {
    var group = el('div', 'sfr-choice-group');
    group.setAttribute('role', 'group');
    group.setAttribute('aria-label', '设置知识点意愿：' + point.name);
    var value = state.choices[point.id] || 'normal';
    [['normal', '正常'], ['must_include', '必出'], ['exclude', '排除']].forEach(function (pair) {
      group.appendChild(actionButton(pair[1], function () {
        state.choices[point.id] = pair[0];
        invalidatePreview(state); render();
      }, {className: 'sfr-choice choice-' + pair[0] + (value === pair[0] ? ' is-selected' : ''),
        ariaLabel: point.name + '：' + pair[1], pressed: value === pair[0]}));
    });
    return group;
  }

  function renderIntentManager(state, section) {
    var manager = el('section', 'sfr-intent-manager');
    append(manager, el('h3', '', '当前意愿管理'),
      el('p', 'sfr-help', '只读列表不会自动应用。撤销需点击对应按钮；已撤销或 task 已消费记录保留在下方历史。'));
    if (state.intentStatus === 'loading') {
      manager.appendChild(statusBlock('loading', '正在读取意愿…', '不会自动应用到本次预览。'));
    } else if (state.intentStatus === 'error') {
      manager.appendChild(statusBlock('error', '意愿读取失败', state.intentError));
      manager.appendChild(actionButton('重试读取意愿', function () { return loadIntents(state); },
        {className: 'sfr-secondary', ariaLabel: '重试读取当前课程意愿'}));
    } else if (state.intentStatus === 'success') {
      var active = activeIntents(state.intents, state.course, '');
      var history = state.intents.filter(function (intent) { return !isActiveIntent(intent); });
      if (!active.length) {
        manager.appendChild(statusBlock('empty', '当前没有生效意愿',
          state.contextId ? '当前列表按填写的上下文过滤；可清空上下文后读取全部。' : '保存后会显示在这里。'));
      } else {
        var list = el('div', 'sfr-intent-list');
        active.forEach(function (intent) {
          var point = null;
          state.points.forEach(function (candidate) { if (candidate.id === intent.kp_id) { point = candidate; } });
          var row = el('article', 'sfr-intent-row');
          var body = el('div', 'sfr-intent-body');
          var kind = intent.kind === 'must_include' ? '必出' : '排除';
          append(body, el('strong', '', (point ? point.name : intent.kp_id) + ' · ' + kind),
            el('p', '', intent.scope + ' · context_id：' + (intent.context_id || '（空，不会自动应用）')),
            intent.reason ? el('small', '', intent.reason) : null);
          if (state.contextId && intent.context_id === state.contextId && intent.scope === state.scope) {
            body.appendChild(el('span', 'sfr-context-badge', '匹配当前上下文（仍需勾选才应用）'));
          }
          append(row, body, actionButton(state.revokingId === intent.id ? '撤销中…' : '撤销',
            function () { return revokeIntent(intent.id); },
            {className: 'sfr-danger-quiet', ariaLabel: '撤销 ' + (point ? point.name : intent.kp_id) + ' 的' + kind + '意愿',
              disabled: !!state.revokingId}));
          list.appendChild(row);
        });
        manager.appendChild(list);
      }
      if (history.length) {
        var details = el('details', 'sfr-history');
        append(details, el('summary', '', '已撤销 / 已消费历史（' + history.length + '）'));
        history.forEach(function (intent) {
          append(details, el('p', '', intent.kp_id + ' · ' + intent.kind + ' · ' + intent.scope +
            ' · ' + (intent.consumed_at ? '已消费 ' + intent.consumed_at : '已撤销 ' + intent.revoked_at)));
        });
        manager.appendChild(details);
      }
    }
    section.appendChild(manager);
  }

  function renderStepTwo(state, main) {
    var section = el('section', 'sfr-panel');
    var ids = selectedIds(state), selected = selectionSet(ids);
    append(section, el('h2', '', '② 设置必出 / 排除'),
      el('p', 'sfr-help', '只设置当前范围内知识点；范围外排除仅用于本次组卷，不保存为意愿。'));
    groupChapters(state.points.filter(function (point) { return own(selected, point.id); })).forEach(function (group) {
      var chapter = el('section', 'sfr-intent-chapter');
      var heading = el('div', 'sfr-chapter-heading');
      append(heading, el('h3', '', group.name));
      var bulk = el('div', 'sfr-inline-actions');
      [['normal', '全章正常'], ['must_include', '整章必出'], ['exclude', '整章排除']].forEach(function (pair) {
        bulk.appendChild(actionButton(pair[1], function () {
          group.points.forEach(function (point) { state.choices[point.id] = pair[0]; });
          invalidatePreview(state); render();
        }, {className: 'sfr-quiet', ariaLabel: group.name + '：' + pair[1] +
          '（前端展开 ' + group.points.length + ' 个知识点 ID）'}));
      });
      heading.appendChild(bulk);
      chapter.appendChild(heading);
      group.points.forEach(function (point) {
        var row = el('div', 'sfr-setting-row');
        var name = el('div', 'sfr-point-name');
        append(name, el('strong', '', point.name), el('small', '', point.id));
        append(row, name, choiceButtons(state, point));
        chapter.appendChild(row);
      });
      section.appendChild(chapter);
    });
    var config = el('div', 'sfr-context-config');
    append(config, el('h3', '', '意愿范围与上下文'));
    var scopeLabel = el('label', 'sfr-field');
    append(scopeLabel, el('span', '', 'scope'));
    var scope = el('select');
    scope.setAttribute('aria-label', '意愿范围 scope');
    [['task', 'task · 本次任务（预览消费一次）'], ['cycle', 'cycle · 指定复习周期']].forEach(function (pair) {
      var option = el('option', '', pair[1]); option.value = pair[0];
      option.selected = state.scope === pair[0]; scope.appendChild(option);
    });
    scope.addEventListener('change', function () {
      state.scope = validScope(scope.value); invalidatePreview(state); loadIntents(state);
    });
    scopeLabel.appendChild(scope);
    var contextLabel = el('label', 'sfr-field');
    append(contextLabel, el('span', '', state.scope === 'task' ? 'task_id / context_id' : 'cycle_id / context_id'));
    var context = el('input');
    context.type = 'text'; context.value = state.contextId;
    context.placeholder = state.scope === 'task' ? '例如 task-2026-final-01' : '例如 cycle-final-week-01';
    context.setAttribute('aria-label', state.scope === 'task' ? '任务 ID task_id' : '周期 ID cycle_id');
    context.setAttribute('autocomplete', 'off');
    context.addEventListener('input', function () { state.contextId = trim(context.value); invalidatePreview(state); });
    context.addEventListener('change', function () { state.contextId = trim(context.value); loadIntents(state); });
    contextLabel.appendChild(context);
    append(config, scopeLabel, contextLabel,
      el('p', 'sfr-help', '保存意愿或应用已存意愿时必填；模块不会替你编造上下文，也不会跨课程读取。'));
    var applyLabel = el('label', 'sfr-apply-saved');
    var apply = el('input'); apply.type = 'checkbox'; apply.checked = state.applySaved;
    apply.setAttribute('aria-label', '显式应用当前上下文的已存意愿');
    apply.addEventListener('change', function () {
      state.applySaved = apply.checked; invalidatePreview(state); render();
    });
    append(applyLabel, apply, el('span', '', '显式勾选：预览时应用当前上下文的已存意愿'));
    config.appendChild(applyLabel);
    section.appendChild(config);
    var saveNote = el('div', 'sfr-save-note');
    if (state.saveMessage) { saveNote.appendChild(statusBlock('loading', state.saveMessage)); }
    append(saveNote,
      actionButton(state.busySave ? '正在逐条保存…' : '保存当前必出 / 排除意愿', saveIntents,
        {className: 'sfr-secondary', ariaLabel: '逐条保存当前非正常的知识点意愿', disabled: state.busySave}),
      el('small', '', '每个知识点分别调用保存 API；正常项不提交，旧意愿需单独撤销。'));
    section.appendChild(saveNote);
    renderIntentManager(state, section);
    var footer = el('div', 'sfr-panel-footer');
    append(footer, actionButton('返回选范围', function () { state.step = 1; render(); },
      {className: 'sfr-quiet', ariaLabel: '返回第一步选择范围'}),
      actionButton('下一步：预览解释', function () { state.step = 3; render(); },
        {className: 'sfr-primary', ariaLabel: '进入第三步预览知识点优先级与解释'}));
    section.appendChild(footer);
    main.appendChild(section);
  }

  function keyValues(obj) {
    var list = el('dl', 'sfr-key-values');
    if (!isObject(obj) || !Object.keys(obj).length) {
      append(list, el('dt', '', '（空对象）'), el('dd', '', '—'));
      return list;
    }
    Object.keys(obj).forEach(function (key) {
      append(list, el('dt', '', key), el('dd', '', formatValue(obj[key])));
    });
    return list;
  }

  function reasonBlock(item) {
    var reasons = el('div', 'sfr-reasons');
    var base = el('section', 'sfr-reason');
    append(base, el('h4', '', '1. base_score_breakdown · 基础分构成'), keyValues(item.base_score_breakdown));
    var adjustment = el('section', 'sfr-reason');
    append(adjustment, el('h4', '', '2. adjustment_reason · 修正原因'));
    var adjustments = el('ul');
    copyArray(item.adjustment_reason).forEach(function (reason) {
      adjustments.appendChild(el('li', '', formatValue(reason)));
    });
    if (!item.adjustment_reason.length) { adjustments.appendChild(el('li', '', '（空数组）')); }
    adjustment.appendChild(adjustments);
    var override = el('section', 'sfr-reason');
    append(override, el('h4', '', '3. user_override_reason · 用户意愿'),
      el('p', '', item.user_override_reason));
    var cold = el('section', 'sfr-reason');
    append(cold, el('h4', '', '4. cold_start_flags · 冷启动标记'), keyValues(item.cold_start_flags));
    append(reasons, base, adjustment, override, cold);
    return reasons;
  }

  function itemCard(item, index, deferred) {
    var card = el('article', 'sfr-result-card' + (deferred ? ' is-deferred' : ''));
    var head = el('div', 'sfr-result-head');
    var title = el('div');
    append(title, el('span', 'sfr-priority', deferred ? '待确认' : '优先级 ' + (index + 1)),
      el('h3', '', item.name || item.kp_id),
      el('small', '', (item.chapter || '未分章节') + ' · ' + item.kp_id));
    var badges = el('div', 'sfr-badges');
    if (item.must_include) { badges.appendChild(el('span', 'sfr-badge is-must', '必出')); }
    if (deferred) { badges.appendChild(el('span', 'sfr-badge is-wait', '未确认，未加入')); }
    append(head, title, badges);
    var scores = el('div', 'sfr-scores');
    append(scores, el('span', '', 'base_score：' + formatValue(item.base_score)),
      el('span', '', 'adjusted_score：' + formatValue(item.adjusted_score)));
    append(card, head, scores, reasonBlock(item));
    return card;
  }

  function renderPreviewResult(state, section) {
    var result = state.preview, payload = state.lastPayload;
    if (state.previewStatus === 'loading') {
      section.appendChild(statusBlock('loading', '正在请求知识点优先级…',
        state.mode === 'mock' ? '正在生成本地演示样本，不请求后端。' : '正在调用 POST /review/quiz；不会生成题干。'));
      return;
    }
    if (state.previewStatus === 'error') {
      section.appendChild(statusBlock('error', '预览失败', state.previewError));
      section.appendChild(actionButton('重试预览', generatePreview,
        {className: 'sfr-primary', ariaLabel: '重试生成知识点优先级预览'}));
      return;
    }
    if (!result) {
      section.appendChild(statusBlock('empty', '尚未生成预览', '确认范围与意愿后，点击下方按钮调用预览。'));
      section.appendChild(actionButton('生成知识点优先级预览', generatePreview,
        {className: 'sfr-primary', ariaLabel: '调用 reviewQuiz 生成知识点优先级预览'}));
      return;
    }
    if (payload) {
      section.appendChild(el('p', 'sfr-request-summary', '本次提交：必出 ' + payload.must_include.length +
        ' · 排除 ' + payload.exclude.length + '（含范围外本次排除） · scope=' + payload.scope +
        ' · 应用已存意愿=' + (payload.use_saved_intents ? '是' : '否')));
    }
    var meta = el('div', 'sfr-log-meta');
    append(meta, el('span', '', (state.mode === 'mock' ? '演示记录 ID（未写后端）' : 'log_id') + '：' + result.log_id),
      el('span', '', '返回知识点 ' + result.items.length + ' 个'),
      own(result, 'consumed_task_intents') ? el('span', '', '消费 task 意愿 ' + result.consumed_task_intents + ' 条') : null);
    section.appendChild(meta);
    if (result.deferred.length) {
      var deferred = el('section', 'sfr-preview-section is-deferred-section');
      append(deferred, el('h3', '', 'deferred · 未确认前置（' + result.deferred.length + '）'),
        el('p', 'sfr-help', '仅提示，不自动补入。如需必出，请返回第二步由你显式设置。'));
      result.deferred.forEach(function (item, index) { deferred.appendChild(itemCard(item, index, true)); });
      section.appendChild(deferred);
    }
    var prompts = el('section', 'sfr-preview-section');
    append(prompts, el('h3', '', 'prompt_details · 提示（' + result.prompt_details.length + '）'));
    if (!result.prompt_details.length) {
      prompts.appendChild(statusBlock('empty', '本次没有提示'));
    } else {
      var promptList = el('ul', 'sfr-prompt-list');
      result.prompt_details.forEach(function (prompt) {
        append(promptList, el('li', '', '[' + formatValue(prompt.type) + '] ' + formatValue(prompt.message) +
          ' · kp_id=' + formatValue(prompt.kp_id)));
      });
      prompts.appendChild(promptList);
    }
    section.appendChild(prompts);
    if (result.ignored_must_include && result.ignored_must_include.length) {
      section.appendChild(statusBlock('error', '忽略了范围外或跨课程必出 ID',
        result.ignored_must_include.join(', ')));
    }
    if (!result.items.length) {
      section.appendChild(statusBlock('empty', '没有可预览的知识点', '当前范围可能全部被排除；不会伪造题目或知识点。'));
    } else {
      var items = el('section', 'sfr-preview-section');
      append(items, el('h3', '', 'items · 知识点优先级（不是题干）'),
        el('p', 'sfr-help', '以下顺序与数值均来自接口；每个知识点完整展示 reason 四字段。'));
      result.items.forEach(function (item, index) { items.appendChild(itemCard(item, index, false)); });
      section.appendChild(items);
    }
    var excluded = el('section', 'sfr-preview-section');
    append(excluded, el('h3', '', 'excluded · 已排除（' + result.excluded.length + '）'));
    if (!result.excluded.length) { excluded.appendChild(statusBlock('empty', '本次没有排除项')); }
    else {
      result.excluded.forEach(function (item) {
        var row = el('article', 'sfr-excluded-row');
        append(row, el('strong', '', (item.name || item.kp_id) + ' · ' + item.kp_id),
          el('p', '', item.user_override_reason || '未提供排除解释'));
        excluded.appendChild(row);
      });
    }
    section.appendChild(excluded);
  }

  function renderStepThree(state, main) {
    var section = el('section', 'sfr-panel');
    append(section, el('h2', '', '③ 预览结果与解释'),
      el('p', 'sfr-help', '仅显示知识点优先级，不伪造题干。未确认前置只提示，不自动补。'));
    renderPreviewResult(state, section);
    var footer = el('div', 'sfr-panel-footer');
    append(footer, actionButton('返回设置意愿', function () { state.step = 2; render(); },
      {className: 'sfr-quiet', ariaLabel: '返回第二步设置意愿'}),
      actionButton(state.busyPreview ? '正在生成…' : (state.preview ? '重新生成预览' : '生成优先级预览'),
        generatePreview, {className: 'sfr-primary', ariaLabel: '调用 reviewQuiz 生成或重新生成预览',
          disabled: state.busyPreview}));
    section.appendChild(footer);
    main.appendChild(section);
  }

  function render() {
    var state = current;
    if (!state || !state.root) { return; }
    var rootNode = state.root;
    rootNode.textContent = '';
    var page = el('div', 'sfr-root');
    var notice = el('div', 'sfr-notices');
    if (state.mode === 'mock') {
      var mock = statusBlock('warning', '演示样本 / 仅存此浏览器，不是真实后端',
        'Mock 不调用真实 API；意愿写入 localStorage，task 预览后消费。导出的 JSON 也明确标记 demo。');
      notice.appendChild(mock);
    }
    if (state.notice) {
      notice.appendChild(statusBlock(state.notice.kind === 'error' ? 'error' :
        (state.notice.kind === 'warning' ? 'warning' : 'success'), state.notice.text));
    }
    renderHeader(state, notice);
    page.appendChild(notice);
    var main = el('main', 'sfr-main');
    renderSteps(state, main);
    if (state.loadStatus === 'loading') {
      main.appendChild(statusBlock('loading', '正在加载课程知识点…', '请稍候，不会用样本冒充真实数据。'));
    } else if (state.loadStatus === 'error') {
      main.appendChild(statusBlock('error', '知识点加载失败', state.loadError));
      main.appendChild(actionButton('重试加载', function () { return refresh(); },
        {className: 'sfr-primary', ariaLabel: '重试加载当前课程知识点'}));
    } else if (state.loadStatus === 'empty') {
      main.appendChild(statusBlock('empty', '当前课程没有知识点', '空列表也是正常结果；不会自动补入演示数据。'));
    } else if (state.step === 1) { renderStepOne(state, main); }
    else if (state.step === 2) { renderStepTwo(state, main); }
    else { renderStepThree(state, main); }
    page.appendChild(main);
    page.appendChild(el('footer', 'sfr-footer',
      '边界：不修改权重 · 不做 FSRS · 不并入学习计划 · 不跨课程 · 不生成语音或视频'));
    rootNode.appendChild(page);
  }

  function freshState(rootNode, options) {
    var win = rootNode.ownerDocument && rootNode.ownerDocument.defaultView;
    return {
      root: rootNode, win: win || (typeof window !== 'undefined' ? window : null),
      options: options || {}, scene: {}, course: '', mode: 'mock', epoch: 0,
      step: 1, points: [], selectedChapters: {}, selectedPoints: {}, choices: {},
      scope: 'task', contextId: '', applySaved: false,
      loadStatus: 'loading', loadError: '', notice: null,
      intentStatus: 'idle', intents: [], intentError: '',
      previewStatus: 'idle', preview: null, lastPayload: null, previewError: '',
      busySave: false, saveMessage: '', busyPreview: false, revokingId: '', exportBusy: false
    };
  }

  function mount(rootNode, options) {
    if (!rootNode || typeof rootNode.appendChild !== 'function') {
      throw new Error('StudyFlowReviewPage.mount 需要有效 DOM root');
    }
    current = freshState(rootNode, options || {});
    current.options.getScene = typeof current.options.getScene === 'function' ?
      current.options.getScene : function () { return {}; };
    current.options.getMode = typeof current.options.getMode === 'function' ?
      current.options.getMode : function () { return current.options.api ? 'real' : 'mock'; };
    if (!current.options.api && current.win) { current.options.api = current.win.StudyFlowReal; }
    if (rootNode.classList) { rootNode.classList.add('sfr-mount'); }
    refresh();
    return api;
  }

  function refresh() {
    var state = current;
    if (!state) { return Promise.resolve(false); }
    state.epoch += 1;
    var epoch = state.epoch;
    state.step = 1;
    state.points = [];
    state.selectedChapters = {};
    state.selectedPoints = {};
    state.choices = {};
    state.applySaved = false;
    state.intents = [];
    state.intentStatus = 'idle';
    state.busySave = false;
    state.busyPreview = false;
    state.revokingId = '';
    state.notice = null;
    invalidatePreview(state);
    try {
      state.scene = state.options.getScene() || {};
      state.mode = state.options.getMode() === 'real' ? 'real' : 'mock';
      state.course = courseFromScene(state.scene);
      if (!state.course) { throw new Error('scene 缺少 course / courseCode'); }
      state.loadStatus = 'loading';
      state.loadError = '';
      render();
    } catch (error) {
      state.loadStatus = 'error';
      state.loadError = errorMessage(error);
      render();
      return Promise.resolve(false);
    }
    var request;
    if (state.mode === 'mock') {
      request = Promise.resolve({items: extractScenePoints(state.scene), degraded: false, demo: true});
    } else {
      try {
        var call = apiMethod(state, 'knowledgePoints');
        request = Promise.resolve().then(function () { return call(state.course); });
      } catch (error) { request = Promise.reject(error); }
    }
    return request.then(function (result) {
      if (state.epoch !== epoch) { return false; }
      var problem = responseError(result);
      if (problem) { throw new Error(problem); }
      if (result.degraded) { notifyDegraded(state, result.reason, '知识点读取'); }
      state.points = normalizeKnowledgePoints(result, state.course);
      state.loadStatus = state.points.length ? 'success' : 'empty';
      render();
      return loadIntents(state).then(function () { return true; });
    }).catch(function (error) {
      if (state.epoch !== epoch) { return false; }
      state.points = [];
      state.loadStatus = 'error';
      state.loadError = errorMessage(error);
      notifyDegraded(state, errorMessage(error), '知识点读取');
      render();
      return false;
    });
  }

  var api = {
    mount: mount,
    refresh: refresh,
    _test: {
      courseFromScene: courseFromScene,
      responseError: responseError,
      normalizeKnowledgePoints: normalizeKnowledgePoints,
      extractScenePoints: extractScenePoints,
      groupChapters: groupChapters,
      expandSelection: expandSelection,
      buildQuizPayload: buildQuizPayload,
      buildIntentPayloads: buildIntentPayloads,
      validateQuizResponse: validateQuizResponse,
      normalizeIntents: normalizeIntents,
      activeIntents: activeIntents,
      savedForContext: savedForContext,
      mockQuiz: mockQuiz,
      safeFilename: safeFilename,
      formatValue: formatValue,
      REASON_FIELDS: REASON_FIELDS.slice()
    }
  };
  return api;
}));
