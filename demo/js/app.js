/* ============================================================
   app.js · 状态机 / 渲染 / 事件 / 一键演示
   负责人：B（移动前端+UX），队长负责闭环串联
   依赖：data.js（SCENES / PLAN_TEMPLATE）、adapters.js（5 个 Mock*，真实模式由 adapters.real.js 覆盖）
   ------------------------------------------------------------
   S4–S5：保留 W1 全部既有修复（CONF/normConf、深拷贝、degraded、ok 守卫），
   补齐 F1/F2/F4/F3/F5/F6/F7/F8 状态机、C3 语料隔离、C1/C7+C05 可见降级、
   C01 /structure、C03 模式装载器配套、以及三块合规 UI。
   状态只存在内存里：刷新即重置（H5 原型边界；内核须运行在移动端外壳）。
   ============================================================ */
(function(){
"use strict";

var $  = function(s){ return document.querySelector(s); };
var $$ = function(s){ return Array.prototype.slice.call(document.querySelectorAll(s)); };
var esc = function(s){ return String(s==null?"":s).replace(/[&<>"']/g, function(c){
  return {"&":"&amp;","<":"&lt;",">":"&gt;","\"":"&quot;","'":"&#39;"}[c]; }); };

var CAP_LABEL = { audio:"录音", image:"拍照", hand:"手写" };
var CAP_ENGINE = { audio:"ASR", image:"OCR", hand:"OCR(手写)" };
/* 置信度阈值常量（A-W1-1b §五：W3 先别改数值，只抽常量；W4 由 A 标定）。原硬编码 0.8 已统一走这里。 */
var CONF = { threshold: 0.8, floor: 0.5 };
function normConf(v){
  return (typeof v === "number" && isFinite(v)) ? Math.max(0, Math.min(1, v)) : CONF.floor;
}

var QS = new URLSearchParams(location.search);
var DEGRADE = QS.get("degrade") || ""; /* ?degrade=structure|search|rag 演示降级开关 */
var MODE = window.STUDYFLOW_MODE || (window.ADAPTERS_REAL ? "real" : "mock");

var state = {
  scene: "cs",
  stage: "home",
  topTab: "home",
  recording: false,
  seconds: 0,
  timer: null,
  segments: [],
  note: null,
  kbResults: [],
  searchSeq: 0,
  handoffIndex: 0,
  task: null,
  busy: false,
  touring: false,
  capCursor: { audio:0, image:0, hand:0 },
  checked: {},
  /* 三块合规 UI 的数据：按场景分键，保证计科/文学互不串料 */
  wrongBooks: { cs: [], lit: [] },
  privateSets: { cs: [], lit: [] },
  autoCaptures: { cs: null, lit: null },
  photoCands: [],
  plan: null,
  /* 第一阶段：首页今日任务完成态（按场景隔离，完成后保留整行，可撤销） */
  completedTasks: { cs: {}, lit: {} },
  /* 第一阶段：外观偏好（仅这两项存 localStorage，业务状态仍只在内存） */
  theme: "system",
  reduceMotion: false
};
var degradations = [];

/* ---------- 第一阶段：一级 / 二级导航映射（与 Android StudyFlowApp 对齐） ----------
   首页=学习流；学习=采集/笔记/计划；资料=知识库/错题本/拍照；统计=真实派生；我的=接续/设置。
   旧 stage 名全部保留，一键演示 / 闭环高亮 / 深链调用点不受影响。 */
var TOP_OF = { home:"home", capture:"learn", note:"learn", plan:"learn", review:"learn",
  knowledge:"materials", wrongbook:"materials", photo:"materials",
  stats:"stats", handoff:"profile", settings:"profile" };
var SUBS = {
  learn: [["capture","采集"],["note","笔记"],["plan","计划"],["review","期末复习"]],
  materials: [["knowledge","知识库"],["wrongbook","错题本"],["photo","拍照"]],
  profile: [["handoff","接续"],["settings","设置"]]
};
var scrollMem = {}; /* 每个 stage 的滚动位置，切 Tab 不丢列表状态 */

/* ---------- 工具 ---------- */
function log(msg){
  var el = $("#log");
  if(!el) return;
  var t = new Date().toLocaleTimeString("zh-CN",{hour12:false});
  el.textContent += "\n[" + t + "] " + msg;
  el.scrollTop = el.scrollHeight;
}
function toast(msg, actLabel, actFn){
  var old = document.querySelector(".toast");
  if(old) old.remove(); /* 只保留最新一条：旧 Snackbar 不会撤销新操作 */
  var d = document.createElement("div");
  d.className = "toast";
  d.appendChild(document.createTextNode(msg));
  if(actLabel && typeof actFn === "function"){
    var b = document.createElement("button");
    b.className = "toast-act"; b.type = "button"; b.textContent = actLabel;
    b.addEventListener("click", function(){ actFn(); if(d.parentNode) d.remove(); });
    d.appendChild(b);
  }
  document.body.appendChild(d);
  setTimeout(function(){ if(d.parentNode) d.remove(); }, actLabel ? 4000 : 2300);
}
function scene(){ return SCENES[state.scene]; }
function sleep(ms){ return new Promise(function(r){ setTimeout(r, ms); }); }
function uid(){ return "wb-" + Date.now() + "-" + Math.floor(Math.random()*1000); }
function wb(){ return state.wrongBooks[state.scene]; }
function priv(){ return state.privateSets[state.scene]; }

/* 可见降级横幅（C1/C7/C05）：统一消费 degraded / reason，任何能力降级都看得见 */
function markDegraded(name, res){
  if(!res || !res.degraded) return false;
  var reason = res.reason || "未知原因";
  degradations.push(name + "：" + reason);
  renderBanner();
  log("⚠ " + name + "降级（" + reason + "）· 已展示可见提示，控制权留给人");
  return true;
}
function renderBanner(){
  var el = $("#degradeBanner");
  if(!el) return;
  if(!degradations.length){ el.hidden = true; el.innerHTML = ""; return; }
  el.hidden = false;
  el.innerHTML = "<b>⚠ 能力降级提示</b><span>" + esc(degradations.join("；"))
    + "</span><button class=\"banner-close\" id=\"bannerClose\" type=\"button\">知道了</button>";
  var b = $("#bannerClose");
  if(b) b.addEventListener("click", function(){ degradations = []; renderBanner(); });
}

/* ---------- 左侧闭环高亮 + 第一阶段导航 ---------- */
function setStage(stage){
  var ps = $(".phone-screen");
  if(ps && state.stage) scrollMem[state.stage] = ps.scrollTop; /* 记住旧页滚动位置 */
  state.stage = stage;
  var top = TOP_OF[stage] || "home";
  state.topTab = top;
  var map = { capture:"采集", note:"理解", knowledge:"积累 / 复用", handoff:"反馈 / 接续",
              wrongbook:"错题本", photo:"拍照联想", plan:"学习计划", review:"期末复习",
              home:"首页", stats:"统计", settings:"设置" };
  var liMap = { capture:"capture", note:"note", knowledge:"knowledge", handoff:"handoff" };
  $$("#loopList li").forEach(function(li){
    li.classList.toggle("on", li.getAttribute("data-step") === liMap[stage] || li.getAttribute("data-step") === stage);
  });
  $("#iStage").textContent = map[stage] || stage;
  $$(".screen").forEach(function(s){ s.classList.toggle("on", s.id === "s-" + stage); });
  $$(".tabbar .tab").forEach(function(b){ b.classList.toggle("on", b.getAttribute("data-tab") === top); });
  renderSubbar(top, stage);
  if(stage === "home") renderHome();
  if(stage === "stats") renderStats();
  if(stage === "settings") renderSettings();
  if(stage === "review") renderReview();
  if(ps) ps.scrollTop = scrollMem[stage] || 0; /* 切回时恢复滚动位置 */
}
function renderSubbar(top, stage){
  var bar = $("#subbar"); if(!bar) return;
  var subs = SUBS[top];
  if(!subs){ bar.hidden = true; bar.innerHTML = ""; return; }
  bar.hidden = false;
  bar.innerHTML = subs.map(function(s){
    return '<button class="subtab' + (s[0] === stage ? ' on' : '') + '" data-stage="' + s[0]
      + '" type="button" aria-current="' + (s[0] === stage ? "page" : "false") + '">' + s[1] + '</button>';
  }).join("");
  $$("#subbar .subtab").forEach(function(b){
    b.addEventListener("click", function(){ setStage(b.getAttribute("data-stage")); });
  });
}

/* ---------- 第一阶段：首页学习流（继续学习 + 今日任务 + 待复习 + 快捷操作） ---------- */
function todayTasks(){
  var list = [];
  var p = state.plan || PLAN_TEMPLATE;
  var d = p && p.weeks && p.weeks[0] && p.weeks[0].days && p.weeks[0].days[0];
  if(d){
    (d.dueReview || []).forEach(function(x, i){
      list.push({ id:"due-" + i, label:"复习 · " + x, src:"计划模板 · 第1天到期复习" });
    });
    var ma = d.minAction || {};
    if(ma.microLesson5) list.push({ id:"micro", label:ma.microLesson5, src:"25 分钟最小动作" });
    var v3 = (Array.isArray(ma.verify3) ? ma.verify3 : [ma.verify3]).filter(Boolean);
    if(v3.length) list.push({ id:"verify", label:"验证题 · " + v3.length + " 道", src:"微讲解后验证" });
  }
  wb().forEach(function(it){
    if(normConf(it.conf) < CONF.threshold){
      list.push({ id:"wb-" + it.id, label:"错题回顾 · " + it.kp,
                  src:"错题本 · 置信度 " + normConf(it.conf).toFixed(2) });
    }
  });
  return list;
}
function toggleTask(id){
  var done = state.completedTasks[state.scene];
  if(done[id]){
    delete done[id];
    log("撤销任务完成：" + id);
    renderHome();
    return;
  }
  done[id] = true;
  log("任务完成（保留整行，可撤销）：" + id);
  renderHome();
  toast("已标记完成，行已保留", "撤销", function(){
    delete done[id];
    renderHome();
    log("Snackbar 撤销任务完成：" + id);
  });
}
function renderHome(){
  var el = $("#homeTasks"); if(!el) return;
  var s = scene();
  $("#homeCourseChip").textContent = s.course;
  $("#hcCourse").textContent = s.course;
  $("#hcSub").textContent = state.note ? "已生成结构化笔记 · 继续整理与核对" : s.session + " · 未开始";
  $("#hcBtn").textContent = state.note ? "继续整理笔记" : "继续上次学习";
  var tasks = todayTasks();
  var done = state.completedTasks[state.scene];
  $("#homeTaskCount").textContent = tasks.length + " 项";
  if(!tasks.length){
    el.innerHTML = '<div class="empty">今天暂无任务<div style="margin-top:8px">'
      + '<button class="mini tap44" data-go="plan" type="button">去制定计划</button></div></div>';
  }else{
    el.innerHTML = tasks.map(function(t){
      var ck = !!done[t.id];
      return '<div class="task-row' + (ck ? ' done' : '') + '">'
        + '<button class="task-check" data-check="' + esc(t.id) + '" type="button" aria-label="'
        + (ck ? "撤销完成" : "标记完成") + '：' + esc(t.label) + '">' + (ck ? "✓" : "○") + '</button>'
        + '<div class="task-txt"><b>' + esc(t.label) + '</b><small>' + esc(t.src) + '</small></div>'
        + (ck ? '<span class="task-badge">已完成</span>' : '')
        + '</div>';
    }).join("");
  }
  el.querySelectorAll("[data-check]").forEach(function(b){
    b.addEventListener("click", function(){ toggleTask(b.getAttribute("data-check")); });
  });
  el.querySelectorAll("[data-go]").forEach(function(b){
    b.addEventListener("click", function(){ setStage(b.getAttribute("data-go")); });
  });
  $("#homeReviewCount").textContent = wb().length + " 条错题";
  var doneCount = tasks.filter(function(t){ return done[t.id]; }).length;
  $("#homeWeek").textContent = "本周完成 " + doneCount + " / " + tasks.length + " · 连续天数待记录";
}

/* ---------- 第一阶段：统计（全部真实派生，不编造数据） ---------- */
function renderStats(){
  var el = $("#statGrid"); if(!el) return;
  var s = scene();
  var notePoints = state.note ? state.note.sections.reduce(function(a, x){ return a + x.points.length; }, 0) : 0;
  var checked = Object.keys(state.checked).length;
  var lows = state.segments.filter(function(x){ return normConf(x.confidence) < CONF.threshold; }).length;
  var cards = [
    ["采集片段", state.segments.length, "录音 / 拍照 / 手写"],
    ["笔记要点", notePoints, state.note ? "已生成" : "未生成"],
    ["已核对", checked + " / " + notePoints, "用户确认制"],
    ["低置信片段", lows, "建议人工核对"],
    ["检索命中", state.kbResults.length, "限定 " + s.courseCode],
    ["错题本", wb().length, "增 / 改 / 删 / 合并"],
    ["私有知识点", priv().length, "拍照确认入库"],
    ["接力进度", state.handoffIndex + " / 3", "用户确认制"]
  ];
  el.innerHTML = cards.map(function(c){
    return '<div class="stat-card"><b>' + esc(String(c[1])) + '</b><span>' + esc(c[0])
      + '</span><small>' + esc(c[2]) + '</small></div>';
  }).join("");
  $("#statNote").textContent = "周完成趋势 / 连续天数：待记录（暂无数据来源，不编造）。当前场景："
    + s.label + " · doc_id=" + s.docId;
}

/* ---------- 第一阶段：外观偏好（仅主题 / 减少动画存 localStorage） ---------- */
var PREF_KEY = "studyflow-demo-prefs";
function loadPrefs(){
  try{
    var p = JSON.parse(localStorage.getItem(PREF_KEY) || "{}");
    if(p.theme === "light" || p.theme === "dark" || p.theme === "system") state.theme = p.theme;
    state.reduceMotion = !!p.reduceMotion;
  }catch(e){ /* 隐私模式等场景下 localStorage 不可用：静默回退默认 */ }
}
function savePrefs(){
  try{ localStorage.setItem(PREF_KEY, JSON.stringify({ theme:state.theme, reduceMotion:state.reduceMotion })); }catch(e){}
}
function applyPrefs(){
  var dark = state.theme === "dark" ||
    (state.theme === "system" && window.matchMedia && matchMedia("(prefers-color-scheme: dark)").matches);
  document.documentElement.setAttribute("data-theme", dark ? "dark" : "light");
  document.documentElement.classList.toggle("reduce-motion", state.reduceMotion);
  renderSettings();
}
function renderSettings(){
  $$("#themeOpts .theme-opt").forEach(function(b){
    var on = b.getAttribute("data-theme") === state.theme;
    b.classList.toggle("on", on);
    b.setAttribute("aria-pressed", String(on));
  });
  var sw = $("#motionSwitch");
  if(sw){
    sw.classList.toggle("on", state.reduceMotion);
    sw.setAttribute("aria-checked", String(state.reduceMotion));
  }
  var mi = $("#modeInfo");
  if(mi) mi.textContent = "当前模式：" + MODE + " · H5 为原型，内核运行于移动端外壳";
}

/* ---------- 第一阶段：离线提示（保留已缓存内容，不清空） ---------- */
function renderOffline(){
  var el = $("#offlineBanner"); if(!el) return;
  var off = (typeof navigator.onLine === "boolean") && !navigator.onLine;
  el.hidden = !off;
  if(off) el.innerHTML = "<b>⚠ 当前离线</b><span>已展示缓存内容；真实模式的请求会失败并可重试，不会清空现有数据。</span>";
}

/* ---------- 采集页 ---------- */
function initWave(){
  var w = $("#wave");
  w.innerHTML = "";
  for(var i=0;i<24;i++){ var s=document.createElement("i"); w.appendChild(s); }
}
function renderStream(){
  var el = $("#stream");
  if(!state.segments.length){
    el.innerHTML = '<div class="empty">暂无采集内容</div>';
    $("#structureBtn").disabled = true;
    return;
  }
  el.innerHTML = state.segments.map(function(s){
    var low = normConf(s.confidence) < CONF.threshold;
    return '<div class="seg' + (low?' low':'') + '">'
      + '<span class="seg-src">' + esc(CAP_LABEL[s.type]) + " · " + esc(s.source) + "</span>"
      + "<p>" + esc(s.text) + "</p>"
      + '<span class="seg-conf">置信度 ' + normConf(s.confidence).toFixed(2)
      + (low ? " · 建议人工核对" : "") + " · " + esc(CAP_ENGINE[s.type]) + "</span></div>";
  }).join("");
  el.scrollTop = el.scrollHeight;
  $("#structureBtn").disabled = false;
}
function startRec(){
  if(state.recording) return;
  state.recording = true;
  $("#wave").classList.add("live");
  $("#sessionTitle").textContent = scene().session;
  $("#recHint").textContent = "采集中… 点击「录音 / 拍照 / 手写」投喂样本";
  state.timer = setInterval(function(){
    state.seconds++;
    var m = String(Math.floor(state.seconds/60)).padStart(2,"0");
    var s = String(state.seconds%60).padStart(2,"0");
    $("#sessionClock").textContent = m + ":" + s;
  },1000);
  log("开始采集 · 场景=" + scene().label);
}
function stopRec(){
  if(state.timer){ clearInterval(state.timer); state.timer = null; }
  state.recording = false;
  $("#wave").classList.remove("live");
}
/* F1：同类多个样本都能采到。按 id/source 找该类型下第一个未采集样本，不再只取 find() 的第一个。 */
function addCap(type){
  var samples = scene().capture.filter(function(c){ return c.type === type; });
  var sample = null;
  for(var i=0;i<samples.length;i++){
    (function(k){
      if(!sample && !state.segments.some(function(s){ return s.source === samples[k].source; })){
        sample = samples[k]; state.capCursor[type] = k;
      }
    })(i);
  }
  if(!sample){ toast(CAP_LABEL[type] + "样本已全部采集"); return Promise.resolve(); }
  var engine = type === "audio" ? MockASR : MockOCR;
  var ref = sample.source.replace(/\s.*$/,"");
  var p = type === "audio"
    ? engine.transcribe(ref, sample.text, sample.confidence)
    : engine.recognize(ref, sample.text, sample.confidence);
  return Promise.resolve(p).then(function(res){
    state.segments.push({ id: sample.id, type: type, source: sample.source,
      text: res.text, confidence: normConf(res.confidence) });
    renderStream();
    log(CAP_ENGINE[type] + " → " + sample.source + "（" + res.engine + ", " + res.latencyMs + "ms）");
    /* 既有修复：读 degraded 字段，真实实现失败时给可见提示，不静默 */
    if(res && res.degraded){
      log("⚠ 降级结果（" + (res.reason || "未知原因") + "）· 文本已标黄待人工核对");
      markDegraded(CAP_ENGINE[type] + "识别", res);
      toast("该能力降级返回，请用兜底文本并人工核对");
    }
  }).catch(function(err){
    log("✗ " + CAP_ENGINE[type] + "采集失败：" + (err && err.message ? err.message : "未知错误"));
    toast("采集失败，请重试");
  });
}

/* ---------- 笔记页 ---------- */
function pointKey(si,pi){ return si + "." + pi; }
function renderNote(){
  var el = $("#noteWrap");
  if(!state.note){
    el.innerHTML = '<div class="empty">尚未生成笔记，请先在「采集」页生成</div>';
    $("#feedback").textContent = "生成笔记后，这里会给出「疑问整理 / 重点标记」建议。";
    renderHome();
    return;
  }
  var n = state.note;
  var html = '<div class="note-title">' + esc(n.title) + "</div>";
  n.sections.forEach(function(sec, si){
    html += '<div class="note-sec"><h4>' + esc(sec.h) + "</h4>";
    sec.points.forEach(function(pt, pi){
      var ck = !!state.checked[pointKey(si,pi)];
      html += '<div class="note-point' + (ck?' checked':'') + '">'
        + '<span class="txt" contenteditable="true" data-si="' + si + '" data-pi="' + pi + '">' + esc(pt) + "</span>"
        + '<span class="note-btns"><button class="mini" data-act="ok" data-si="' + si + '" data-pi="' + pi + '">'
        + (ck?"已核对":"核对") + '</button>'
        + '<button class="mini" data-act="src" data-si="' + si + '">溯源</button></span></div>';
    });
    html += '<div class="src-line" data-src="' + si + '">来源：' + esc(sec.src) + "</div>";
    html += "</div>";
  });
  el.innerHTML = html;

  el.querySelectorAll('[contenteditable]').forEach(function(t){
    t.addEventListener("blur", function(){
      var si = +t.getAttribute("data-si"), pi = +t.getAttribute("data-pi");
      state.note.sections[si].points[pi] = t.textContent;
      log("用户修正笔记要点 [" + si + "." + pi + "] → " + t.textContent.slice(0,24));
      toast("已修正并保留（控制权留给人）");
    });
  });
  el.querySelectorAll('[data-act="src"]').forEach(function(b){
    b.addEventListener("click", function(){
      var line = el.querySelector('[data-src="' + b.getAttribute("data-si") + '"]');
      if(line) line.classList.toggle("show");
    });
  });
  /* F8：「核对」改为真实状态，点击在 核对/已核对 之间切换 */
  el.querySelectorAll('[data-act="ok"]').forEach(function(b){
    b.addEventListener("click", function(){
      var k = pointKey(b.getAttribute("data-si"), b.getAttribute("data-pi"));
      var pt = b.closest(".note-point");
      if(state.checked[k]){
        delete state.checked[k]; b.textContent = "核对"; if(pt) pt.classList.remove("checked");
        log("撤销核对标记 [" + k + "]");
      }else{
        state.checked[k] = true; b.textContent = "已核对"; if(pt) pt.classList.add("checked");
        log("用户核对要点 [" + k + "]（控制权留给人）");
      }
    });
  });

  var lows = state.segments.filter(function(s){ return normConf(s.confidence) < CONF.threshold; }).length;
  var checkedCount = Object.keys(state.checked).length;
  $("#feedback").innerHTML = "已整理 <b>" + (n.segmentsLength || n.segmentCount || state.segments.length) + "</b> 段采集内容，生成 <b>"
    + n.sections.length + "</b> 组要点，已核对 <b>" + checkedCount + "</b> 条。其中 <b>" + lows
    + "</b> 段置信度偏低，已标黄建议人工核对。"
    + "<br>每点可直接修改，可展开「溯源」回到原始录音 / 图像位置。";
  renderHome();
}
/* F2：try/catch/finally 任何异常都复位 busy，不让 UI 卡死。
   C01：真实模式下 MockLLM.structure 已被 adapters.real.js 覆盖为 POST /structure，调用签名不变。 */
function structureNote(){
  if(!state.segments.length || state.busy) return Promise.resolve();
  state.busy = true;
  var btn = $("#structureBtn"); btn.disabled = true; btn.textContent = "AI 整理中…";
  var tpl = scene().note;
  log((MODE === "real" ? "POST /structure" : "MockLLM.structure") + " · 片段数=" + state.segments.length);
  return Promise.resolve(MockLLM.structure(state.segments, tpl)).then(function(res){
    if(!res || !Array.isArray(res.sections)) throw new Error("结构化响应缺少 sections");
    /* ?degrade=structure：强制降级演示，给出兜底结构 */
    if(DEGRADE === "structure"){
      res = { title: res.title || tpl.title, sections: JSON.parse(JSON.stringify(tpl.sections)),
              segmentCount: state.segments.length, engine: "degraded-demo",
              degraded: true, reason: "DEMO_DEGRADE·structure" };
    }
    /* 兼容 {segmentsLength} / {segmentCount} 两种返回（A-W1-1b §三） */
    res.segmentsLength = (res.segmentCount != null) ? res.segmentCount : state.segments.length;
    state.note = res;
    renderNote();
    var dg = markDegraded("结构化", res);
    log((dg ? "⚠ 结构化解级 · 展示兜底结构 · " : "") + "结构化笔记完成 · " + res.title + "（" + (res.engine||"") + "）");
    toast(dg ? "结构化解级返回，已展示兜底结构，可人工修正" : "笔记已生成，可检查 / 可修正");
  }).catch(function(err){
    log("✗ 结构化失败：" + (err && err.message ? err.message : "未知错误") + " · 未替换现有笔记");
    toast("结构化失败，请重试；已保留现有内容");
  }).finally(function(){
    state.busy = false;
    btn.disabled = false;
    btn.textContent = "生成结构化笔记";
  });
}

/* ---------- 知识库页 ---------- */
function renderKB(){
  var el = $("#kbList");
  $("#kbCount").textContent = state.kbResults.length;
  if(!state.kbResults.length){
    el.innerHTML = '<div class="empty">输入问题后点「检索」</div>';
    return;
  }
  el.innerHTML = state.kbResults.map(function(it, i){
    return '<div class="kb-item"><div class="kb-t">' + esc(it.title) + "</div>"
      + '<div class="kb-m">' + esc(it.meta) + " · #" + esc(it.tag)
      + (it.doc_id ? ' · doc=' + esc(it.doc_id) : '') + "</div>"
      + '<div class="kb-hit">' + esc(it.hit) + "</div>"
      + '<button class="kb-use" data-i="' + i + '">用于当前问题</button></div>';
  }).join("");
  el.querySelectorAll(".kb-use").forEach(function(b){
    b.addEventListener("click", function(){
      var it = state.kbResults[+b.getAttribute("data-i")];
      state.task = { title: scene().question, hit: it.title, tag: it.tag, doc_id: it.doc_id || scene().docId };
      state.handoffIndex = 0;
      renderHandoff();
      log("任务建立 · 关联资料=" + it.title + "（doc_id=" + state.task.doc_id + "）");
      toast("已关联到当前问题，去「接续」页确认");
      setStage("handoff");
    });
  });
}
/* C3：corpus 传 doc_id / course 结构，不再传 title。title 兜底会触发全库检索导致计科/文学串料。
   F7：seq 竞态序号，过期结果直接丢弃。C7：读 degraded。 */
function doSearch(q){
  var query = q || scene().question;
  $("#kbQuestion").textContent = "当前问题：" + query;
  var seq = ++state.searchSeq;
  log((MODE === "real" ? "GET /search" : "MockRAG.search") + " · q=" + query
      + " · 语料限定 doc_id=" + scene().docId + " / course=" + scene().courseCode);
  var corpus = scene().kb.map(function(it){
    return { doc_id: it.doc_id, course: it.course, title: it.title, meta: it.meta, hit: it.hit, tag: it.tag };
  });
  return Promise.resolve(MockRAG.search(query, corpus)).then(function(res){
    if(seq !== state.searchSeq) return; /* 过期结果丢弃 */
    if(DEGRADE === "search" || DEGRADE === "rag"){
      res = [];
      try{
        Object.defineProperty(res, "degraded", { value:true });
        Object.defineProperty(res, "reason", { value:"DEMO_DEGRADE·search" });
      }catch(e){}
    }
    if(!Array.isArray(res)) res = [];
    state.kbResults = res.length ? res : corpus; /* 兜底仍限定在当前 doc_id 内 */
    renderKB();
    var dg = markDegraded("检索", res);
    log((dg ? "⚠ 检索降级 · " : "") + "命中 " + state.kbResults.length
        + " 条资料（限定 " + scene().courseCode + "）");
  }).catch(function(err){
    if(seq !== state.searchSeq) return;
    log("✗ 检索失败：" + (err && err.message ? err.message : "未知错误"));
    toast("检索失败，请重试");
  });
}

/* ---------- 接续页 ---------- */
var STEP_TITLES = [
  ["手机 · 随身采集", "课堂录音 / 拍照 / 手写，任务已创建"],
  ["平板 · 手写续写", "补批注、修正识别误差"],
  ["PC · 深度创作", "导出报告 / 论文，保留依据与过程"]
];
function renderHandoff(){
  var t = state.task;
  $("#taskTitle").textContent = t ? "当前任务：" + t.title : "当前任务：未建立";
  $("#taskQuestion").textContent = t ? "已关联资料：" + t.hit + "（#" + t.tag + "）" : "先在知识库里点「用于当前问题」";
  $("#iTask").textContent = t ? "已建立" : "未建立";
  $("#iHandoff").textContent = state.handoffIndex + " / 3";
  $("#handoffSteps").innerHTML = STEP_TITLES.map(function(s, i){
    return '<div class="step ' + (i < state.handoffIndex ? "done" : "") + '">'
      + "<i>" + (i < state.handoffIndex ? "✓" : (i+1)) + "</i>"
      + "<div>" + esc(s[0]) + "<small>" + esc(s[1]) + "</small></div></div>";
  }).join("");
  $("#handoffBtn").disabled = !t || state.handoffIndex >= 3 || state.busy;
  $("#handoffBtn").textContent = state.handoffIndex >= 3 ? "已接力到下一设备" : "确认接力到下一设备";
}
/* F3：try/catch/finally 复位 busy；保留既有 if(!res||res.ok!==true) 守卫 */
function doHandoff(){
  if(!state.task || state.handoffIndex >= 3 || state.busy) return Promise.resolve();
  state.busy = true;
  renderHandoff();
  return Promise.resolve(MockCrossDevice.handoff({ task: state.task.title, step: state.handoffIndex+1 })).then(function(res){
    /* F4 定案：必须读 ok；失败时不能报「已确认接力」（A-W1-1b 约定③）——原样保留 */
    if(!res || res.ok !== true){
      log("✗ 接力失败（" + ((res && (res.reason || res.via)) || "无响应") + "）· 未推进步骤");
      toast("接力未成功，请检查设备连接后重试（控制权留给人）");
      markDegraded("跨设备接力", res);
      return;
    }
    state.handoffIndex++;
    renderHandoff();
    log("跨设备接力确认 · " + res.via + " · step " + state.handoffIndex);
    markDegraded("跨设备接力", res);
    toast("已确认接力（用户显式确认，非自动同步）");
  }).catch(function(err){
    log("✗ 接力异常：" + (err && err.message ? err.message : "未知错误") + " · 未推进步骤");
    toast("接力失败，请重试（控制权留给人）");
  }).finally(function(){
    state.busy = false;
    renderHandoff();
  });
}

/* ---------- 场景切换（F5 + C3 隔离验证） ---------- */
function switchScene(){
  if(state.busy || state.touring){ toast("操作进行中，请稍候再切换场景"); return; }
  stopRec();
  state.scene = state.scene === "cs" ? "lit" : "cs";
  $("#majorBtn").textContent = "场景：" + scene().label;
  $("#iMajor").textContent = scene().label;
  $("#courseChip").textContent = scene().course;
  $("#sessionTitle").textContent = "课堂记录 · 未开始";
  $("#sessionClock").textContent = "00:00";
  $("#recHint").textContent = "点击下方按钮模拟多模态采集";
  state.seconds = 0;
  state.busy = false;
  state.segments = []; state.note = null; state.kbResults = [];
  state.searchSeq++; /* 让上一场景的在途检索结果失效 */
  state.task = null; state.handoffIndex = 0; state.checked = {};
  state.capCursor = { audio:0, image:0, hand:0 };
  state.photoCands = [];
  var pv = $("#photoPreview"); if(pv){ pv.hidden = true; pv.innerHTML = ""; }
  var cr = $("#wbCaptureReason"); if(cr){ cr.hidden = true; cr.innerHTML = ""; }
  renderStream(); renderNote(); renderKB(); renderHandoff();
  renderWrongBook(); renderPrivate();
  renderHome(); renderStats();
  if(reviewMounted && window.StudyFlowReviewPage) window.StudyFlowReviewPage.refresh();
  $("#kbInput").value = ""; $("#kbQuestion").textContent = "";
  log("切换场景 → " + scene().label + "（异质材料样本；doc_id=" + scene().docId
      + "；错题本/私有集按场景隔离，不串料）");
  toast("已切换到「" + scene().label + "」样本（doc_id 隔离）");
}

/* ---------- 一键演示（F4：try/catch/finally） ---------- */
async function tour(){
  if(state.touring || state.busy) return;
  state.touring = true;
  var completed = false;
  log("=== 一键演示闭环 开始（" + MODE + "）===");
  try{
    stopRec();
    state.segments = []; state.note = null; state.kbResults = [];
    state.task = null; state.handoffIndex = 0; state.checked = {};
    state.capCursor = { audio:0, image:0, hand:0 };
    renderStream(); renderNote(); renderKB(); renderHandoff();
    setStage("home");
    await sleep(500);
    setStage("capture");
    startRec();
    for(var i=0;i<scene().capture.length;i++){
      await addCap(scene().capture[i].type);
      await sleep(160);
    }
    await structureNote();
    setStage("note");
    await sleep(700);
    setStage("knowledge");
    await doSearch("");
    await sleep(400);
    var first = document.querySelector(".kb-use");
    if(first) first.click();
    await sleep(500);
    for(var k=0;k<3;k++){
      if($("#handoffBtn").disabled) break;
      await doHandoff();
      await sleep(300);
    }
    completed = true;
  }catch(err){
    log("✗ 演示中断：" + (err && err.message ? err.message : "未知错误") + " · 界面已复位");
    toast("演示中断，界面已复位，可手动继续");
  }finally{
    state.touring = false;
    state.busy = false;
    stopRec();
    log(completed ? "=== 一键演示闭环 完成 ===" : "=== 一键演示闭环 异常结束 ===");
    if(completed) toast("闭环演示完成：采集→理解→积累→复用→反馈");
  }
}

/* ---------- 合规 UI ①：可编辑错题本 ---------- */
function addWrong(){
  var kp = window.prompt("知识点", "新错题知识点"); if(kp===null) return;
  var type = window.prompt("题型（简答 / 选择 / 证明）", "简答"); if(type===null) return;
  var conf = window.prompt("置信度（0–1）", "0.60"); if(conf===null) return;
  var src = window.prompt("来源", "手动录入"); if(src===null) return;
  wb().push({ id: uid(), kp: kp || "未命名", type: type || "简答",
              conf: normConf(parseFloat(conf)), src: src || "手动录入" });
  renderWrongBook();
  log("手动新增错题：" + (kp || "未命名"));
  toast("已新增错题");
}
function editWrong(i){
  var it = wb()[i]; if(!it) return;
  var kp = window.prompt("知识点", it.kp); if(kp===null) return;
  var type = window.prompt("题型", it.type); if(type===null) return;
  var conf = window.prompt("置信度（0–1）", String(it.conf)); if(conf===null) return;
  var src = window.prompt("来源", it.src); if(src===null) return;
  it.kp = kp || it.kp; it.type = type || it.type;
  it.conf = normConf(parseFloat(conf)); it.src = src || it.src;
  renderWrongBook();
  log("错题已修正：" + it.kp + "（控制权留给人）");
  toast("已修正并保留原因 / 来源");
}
function mergeWrong(i){
  var items = wb();
  if(items.length < 2){ toast("至少需要两条错题才能合并"); return; }
  var j = parseInt(window.prompt("合并到序号（0–" + (items.length-1) + "），将把第 " + i + " 条并入该条",
                  String((i+1) % items.length)), 10);
  if(isNaN(j) || j<0 || j>=items.length || j===i){ toast("合并取消或序号无效"); return; }
  var a = items[i], b = items[j];
  b.kp = b.kp + " / " + a.kp;
  b.type = b.type === a.type ? b.type : b.type + " / " + a.type;
  b.src = b.src + " + " + a.src;
  b.reason = (b.reason ? b.reason + "；" : "") + (a.reason ? "并入原因：" + a.reason : "合并修正");
  b.conf = Math.max(normConf(a.conf), normConf(b.conf));
  items.splice(i,1);
  renderWrongBook();
  log("错题合并 → " + b.kp);
  toast("已合并两条错题，保留合并来源");
}
function revokeCapture(id){
  var arr = wb();
  var idx = -1;
  for(var i=0;i<arr.length;i++){ if(arr[i].id === id){ idx = i; break; } }
  if(idx>=0){ arr.splice(idx,1); log("已撤销自动捕获：" + id); toast("已撤销，错题本恢复原状"); }
  if(state.autoCaptures[state.scene] === id) state.autoCaptures[state.scene] = null;
  var box = $("#wbCaptureReason"); if(box){ box.hidden = true; box.innerHTML = ""; }
  renderWrongBook();
}
function autoCapture(){
  var m = scene().autoMistake;
  if(!m){ toast("当前场景无自动捕获候选"); return; }
  var id = uid();
  var item = { id:id, kp:m.kp, type:m.type, conf:normConf(m.conf), src:m.src,
               reason:m.reason, auto:true };
  wb().push(item);
  state.autoCaptures[state.scene] = id;
  var box = $("#wbCaptureReason");
  if(box){
    box.hidden = false;
    box.innerHTML = "<b>自动捕获入本 · 可解释</b><div>" + esc(m.reason) + "</div>"
      + '<div class="wb-fields">知识点 ' + esc(m.kp) + " · 置信度 " + normConf(m.conf).toFixed(2)
      + " · 来源 " + esc(m.src) + '</div>'
      + '<button class="mini" id="wbUndo" type="button">一键撤销本次捕获</button>';
    var u = $("#wbUndo");
    if(u) u.addEventListener("click", function(){ revokeCapture(id); });
  }
  renderWrongBook();
  log("自动捕获入本：" + m.kp + "（原因：" + m.reason + "）");
  toast("已自动捕获入本，展示原因并支持一键撤销");
}
function renderWrongBook(){
  var el = $("#wbList"); if(!el) return;
  var items = wb();
  if(!items.length){
    el.innerHTML = '<div class="empty">暂无错题，点「自动捕获入本」或「手动新增」</div>';
    renderHome();
    return;
  }
  el.innerHTML = items.map(function(it,i){
    return '<div class="wb-item">'
      + '<div class="wb-kp">' + esc(it.kp) + (it.auto?' <span class="wb-tag">自动捕获</span>':'') + '</div>'
      + '<div class="wb-fields">题型 ' + esc(it.type) + ' · 置信度 ' + normConf(it.conf).toFixed(2)
      + ' · 来源 ' + esc(it.src) + '</div>'
      + (it.reason ? '<div class="wb-reason">可解释原因：' + esc(it.reason) + '</div>' : '')
      + '<div class="wb-acts">'
      + '<button class="mini" data-wb="edit" data-i="' + i + '">编辑</button>'
      + '<button class="mini" data-wb="merge" data-i="' + i + '">合并</button>'
      + '<button class="mini" data-wb="del" data-i="' + i + '">删除</button>'
      + (it.auto ? '<button class="mini" data-wb="revoke" data-i="' + i + '">撤销捕获</button>' : '')
      + '</div></div>';
  }).join("");
  el.querySelectorAll("[data-wb]").forEach(function(b){
    b.addEventListener("click", function(){
      var i = +b.getAttribute("data-i"), act = b.getAttribute("data-wb");
      if(act === "edit") editWrong(i);
      else if(act === "merge") mergeWrong(i);
      else if(act === "del"){ var it = wb()[i]; wb().splice(i,1); log("删除错题：" + (it&&it.kp)); renderWrongBook(); }
      else if(act === "revoke"){ var it2 = wb()[i]; if(it2) revokeCapture(it2.id); }
    });
  });
  renderHome();
}

/* ---------- 合规 UI ②：拍照入库联想（前半段 · 纯本地） ---------- */
function renderPrivate(){
  var el = $("#privateList"); if(!el) return;
  $("#privateCount").textContent = priv().length;
  el.innerHTML = priv().length ? priv().map(function(kp,i){
    return '<div class="priv-item"><span>' + esc(kp) + '</span><button class="mini" data-priv="' + i + '">移除</button></div>';
  }).join("") : '<div class="empty">暂无已确认知识点</div>';
  el.querySelectorAll("[data-priv]").forEach(function(b){
    b.addEventListener("click", function(){
      var kp = priv()[+b.getAttribute("data-priv")];
      priv().splice(+b.getAttribute("data-priv"),1);
      log("私有集移除知识点：" + kp); renderPrivate();
    });
  });
}
function photoAssociate(){
  var s = scene();
  var pv = $("#photoPreview");
  if(pv){
    pv.hidden = false;
    pv.innerHTML = '<div class="photo-shot">' + esc(s.photo.source) + '</div>'
      + '<div class="photo-ocr">OCR 文本：' + esc(s.photo.text)
      + '（置信度 ' + normConf(s.photo.confidence).toFixed(2) + '）</div>';
  }
  state.photoCands = (s.photoCandidates||[]).map(function(c,i){
    return { kp:c.kp, conf:normConf(c.conf), reason:c.reason, related:c.related||[], status:"pending", i:i };
  });
  renderPhotoCands();
  log("拍照入库联想（OCR Mock）：候选 " + state.photoCands.length + " 项 · 纯本地，无网络请求");
  toast("已生成候选知识点，请逐条确认或拒绝");
}
function renderPhotoCands(){
  var el = $("#photoCands"); if(!el) return;
  if(!state.photoCands.length){ el.innerHTML = '<div class="empty">点击上方按钮生成候选</div>'; return; }
  el.innerHTML = state.photoCands.map(function(c,i){
    var badge = c.status === "confirmed" ? '<span class="cand-badge ok">已确认</span>'
              : (c.status === "rejected" ? '<span class="cand-badge no">已拒绝</span>' : "");
    return '<div class="cand-item">'
      + '<div class="cand-kp">' + esc(c.kp) + ' ' + badge + '</div>'
      + '<div class="cand-conf">置信度 ' + c.conf.toFixed(2) + ' · 关联 ' + esc((c.related||[]).join(" / ") || "无") + '</div>'
      + '<div class="cand-reason">' + esc(c.reason) + '</div>'
      + '<div class="cand-acts"><button class="mini" data-cand="ok" data-i="' + i + '">确认入库</button>'
      + '<button class="mini" data-cand="no" data-i="' + i + '">拒绝</button></div></div>';
  }).join("");
  el.querySelectorAll("[data-cand]").forEach(function(b){
    b.addEventListener("click", function(){
      var c = state.photoCands[+b.getAttribute("data-i")];
      if(!c) return;
      if(b.getAttribute("data-cand") === "ok"){
        c.status = "confirmed";
        if(priv().indexOf(c.kp) < 0) priv().push(c.kp);
        log("确认知识点入库（私有集）：" + c.kp);
      }else{
        c.status = "rejected";
        log("拒绝候选知识点：" + c.kp);
      }
      renderPhotoCands(); renderPrivate();
    });
  });
}

/* ---------- 合规 UI ③：学习计划静态模板 ---------- */
function loadPlan(){
  if(MODE === "real" && window.StudyFlowReal && typeof window.StudyFlowReal.planTemplate === "function"){
    return Promise.resolve(window.StudyFlowReal.planTemplate())
      .then(function(t){ return (t && Array.isArray(t.weeks)) ? t : PLAN_TEMPLATE; })
      .catch(function(){ return PLAN_TEMPLATE; });
  }
  return Promise.resolve(PLAN_TEMPLATE); /* 本地 mock，形状对齐 GET /plan_template */
}
function renderPlan(){
  var p = state.plan, el = $("#planWeeks"), meta = $("#planMeta");
  if(!p || !el || !meta) return;
  meta.innerHTML = '<div class="plan-goal"><b>目标：</b>' + esc(p.goal) + '</div>'
    + '<div class="plan-src">来源：' + esc(p.source || "local-static-template") + ' · 静态模板 / 评估态'
    + (p.degraded ? ' · ⚠ 降级（' + esc(p.reason || "未知原因") + '）' : '') + '</div>'
    + (p.note ? '<div class="plan-note">' + esc(p.note) + '</div>' : '');
  el.innerHTML = (p.weeks||[]).map(function(w){
    var tasks = (w.tasks||[]).map(function(t){ return '<span class="plan-task">' + esc(t.title) + '</span>'; }).join("");
    var days = (w.days||[]).map(function(d){
      var ma = d.minAction || {};
      var due = (d.dueReview||[]).map(function(x){ return '<li>' + esc(x) + '</li>'; }).join("") || '<li>无</li>';
      var v3raw = Array.isArray(ma.verify3) ? ma.verify3 : [ma.verify3];
      var v3 = v3raw.filter(Boolean).map(function(x){ return '<li>' + esc(x) + '</li>'; }).join("");
      return '<div class="plan-day"><div class="pd-h">第 ' + esc(d.day) + ' 天 · 25 分钟最小动作</div>'
        + '<div class="pd-block"><b>① 到期复习</b><ul>' + due + '</ul></div>'
        + '<div class="pd-block"><b>② 一个 25 分钟最小动作（5 分钟微讲解 + 3 道验证题）</b>'
        + '<div class="pd-action">' + esc(ma.microLesson5 || "5 分钟微讲解") + '</div><ul>' + v3 + '</ul></div>'
        + '<div class="pd-block stuck"><b>③ ' + esc(d.stuckRule || "卡住触发懂停") + '</b></div></div>';
    }).join("");
    return '<div class="plan-week"><div class="pw-h">' + esc(w.title || ("第" + w.week + "周")) + '</div>'
      + '<div class="pw-tasks">' + tasks + '</div>' + days + '</div>';
  }).join("");
}
function initPlan(){
  loadPlan().then(function(p){
    state.plan = p; renderPlan(); renderHome();
    if(p && p.degraded) markDegraded("学习计划", p);
  }).catch(function(err){ log("学习计划加载失败：" + (err && err.message ? err.message : "未知错误")); });
}

/* ---------- S6 B7：期末复习页（独立模块 review.js，懒挂载） ----------
   真实模式走 StudyFlowReal 的 review/graph 适配器；Mock 模式用场景样本并明确标注。
   出题权重只在本页生效，不修改静态学习计划，也不改变遗忘调度。 */
var reviewMounted = false;
function renderReview(){
  var root = $("#reviewRoot");
  if(!root) return;
  if(!window.StudyFlowReviewPage){
    root.innerHTML = '<div class="empty">复习模块未加载（js/review.js 缺失）。'
      + '请刷新页面；其余功能不受影响。</div>';
    markDegraded("期末复习", { degraded:true, reason:"REVIEW_MODULE_MISSING" });
    return;
  }
  if(reviewMounted) return; /* 已挂载：切场景时由 switchScene 调 refresh() */
  try{
    window.StudyFlowReviewPage.mount(root, {
      getScene: scene,
      getMode: function(){ return MODE === "real" ? "real" : "mock"; },
      api: window.StudyFlowReal || null,
      toast: function(msg){ toast(String(msg)); },
      log: function(evt, extra){
        log("[review] " + evt + (extra ? " " + JSON.stringify(extra) : ""));
      },
      degraded: function(reason, area){
        markDegraded(area || "期末复习", { degraded:true, reason:reason });
      }
    });
    reviewMounted = true;
  }catch(err){
    root.innerHTML = '<div class="empty">复习页初始化失败：'
      + esc(err && err.message ? err.message : "未知错误") + '</div>';
    markDegraded("期末复习", { degraded:true, reason:"REVIEW_MOUNT_FAILED" });
  }
}

/* ---------- 绑定 ---------- */
function bind(){
  /* 一级 Tab：切到该 Tab 的第一个二级页（home/stats 无二级） */
  $$(".tabbar .tab").forEach(function(b){
    b.addEventListener("click", function(){
      var top = b.getAttribute("data-tab");
      var first = SUBS[top] ? SUBS[top][0][0] : top;
      setStage(first);
    });
  });
  /* 首页：继续学习 / 待复习 / 快捷操作 */
  $("#hcBtn").addEventListener("click", function(){ setStage(state.note ? "note" : "capture"); });
  $("#homeReviewBtn").addEventListener("click", function(){ setStage("wrongbook"); });
  var hfr = $("#homeFinalReviewBtn");
  if(hfr) hfr.addEventListener("click", function(){ setStage("review"); });
  $$("#s-home .hq").forEach(function(b){
    b.addEventListener("click", function(){ setStage(b.getAttribute("data-go")); });
  });
  /* 设置：主题 / 减少动画 */
  $$("#themeOpts .theme-opt").forEach(function(b){
    b.addEventListener("click", function(){
      state.theme = b.getAttribute("data-theme");
      savePrefs(); applyPrefs();
      log("主题模式 → " + state.theme + "（偏好已本地保存）");
    });
  });
  $("#motionSwitch").addEventListener("click", function(){
    state.reduceMotion = !state.reduceMotion;
    savePrefs(); applyPrefs();
    log("减少动画 → " + (state.reduceMotion ? "开" : "关"));
  });
  if(window.matchMedia){
    var mq = matchMedia("(prefers-color-scheme: dark)");
    var onSys = function(){ if(state.theme === "system") applyPrefs(); };
    if(mq.addEventListener) mq.addEventListener("change", onSys);
    else if(mq.addListener) mq.addListener(onSys);
  }
  /* 离线 / 在线：只提示，不清空已有内容 */
  window.addEventListener("online", function(){ renderOffline(); log("网络已恢复"); });
  window.addEventListener("offline", function(){ renderOffline(); log("⚠ 当前离线 · 展示缓存内容"); });
  $$(".cap").forEach(function(b){
    b.addEventListener("click", function(){
      if(!state.recording) startRec();
      addCap(b.getAttribute("data-cap"));
    });
  });
  $("#structureBtn").addEventListener("click", structureNote);
  $("#kbBtn").addEventListener("click", function(){ doSearch($("#kbInput").value.trim()); });
  $("#kbInput").addEventListener("keydown", function(e){
    if(e.key === "Enter") doSearch($("#kbInput").value.trim());
  });
  $("#handoffBtn").addEventListener("click", doHandoff);
  $("#majorBtn").addEventListener("click", switchScene);
  $("#tourBtn").addEventListener("click", tour);
  $$("#loopList li").forEach(function(li){
    li.addEventListener("click", function(){ setStage(li.getAttribute("data-step")); });
  });
  var wa = $("#wbAutoBtn"); if(wa) wa.addEventListener("click", autoCapture);
  var wadd = $("#wbAddBtn"); if(wadd) wadd.addEventListener("click", addWrong);
  var pb = $("#photoBtn"); if(pb) pb.addEventListener("click", photoAssociate);
}

/* ---------- 启动 ---------- */
function init(){
  loadPrefs();
  applyPrefs();
  initWave();
  bind();
  setStage("home");
  $("#majorBtn").textContent = "场景：" + scene().label;
  $("#iMajor").textContent = scene().label;
  $("#courseChip").textContent = scene().course;
  renderStream(); renderNote(); renderKB(); renderHandoff();
  renderWrongBook(); renderPrivate(); renderBanner();
  renderHome(); renderStats(); renderOffline();
  initPlan();
  if(DEGRADE) log("演示降级开关已启用：?degrade=" + DEGRADE + "（用于展示可见降级创新点）");
  log("[S4–S5] 原型就绪 · 模式=" + MODE + " · 第一阶段结构（首页/学习/资料/统计/我的）· H5 仅原型，内核运行于移动端外壳");
}
// 启动：app.js 由 index.html 的装载器异步注入，可能晚于 DOMContentLoaded；
// 若 DOM 已就绪则直接 init，否则等事件（F-boot：修复「点不动」——按钮未绑定的竞态）
if (document.readyState === 'loading') {
  document.addEventListener('DOMContentLoaded', init);
} else {
  init();
}
})();
