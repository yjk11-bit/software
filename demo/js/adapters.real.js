/* ============================================================
   adapters.real.js · 5 个真实适配器（后端代理版）
   负责人：A（后端+算法+多模态） ｜ S4–S5
   ------------------------------------------------------------
   - 覆盖 adapters.js 的同名全局：MockASR/MockOCR/MockLLM/MockRAG/MockCrossDevice
   - 5 方法入参/返回形状与 adapters.js 完全一致；调用点无需改
   - 永不 reject；失败一律返回 {degraded:true, reason} 且带兼容字段
   - ?mock=1（或无参数）→ 委托 mock；?mock=0 / ?mock=real → 走后端
   - window.ADAPTERS_REAL = true 供 loader 显示加载状态
   - 依赖：零（浏览器原生 fetch / Promise），无外部网络，除同源后端
   ============================================================ */
(function(global){
  "use strict";
  var params = new URLSearchParams(global.location && global.location.search || "");
  var m = params.get("mock");
  var REAL = (m === "0" || m === "real" || m === "false");
  var BASE = params.get("api") || "";
  global.ADAPTERS_REAL = true;

  var CONF = { default: 0.8, floor: 0.5 };
  function normalizeConf(v){
    return (typeof v === "number" && isFinite(v)) ? Math.max(0, Math.min(1, v)) : CONF.floor;
  }
  function withTimeout(promise, ms, fallback){
    return Promise.race([
      promise,
      new Promise(function(resolve){ setTimeout(function(){ resolve(fallback); }, ms); })
    ]).catch(function(err){ return fallback(err); });
  }
  function req(path, method, body, timeoutMs, fallback){
    return withTimeout(fetch(BASE + path, {
      method: method || "GET",
      headers: body ? { "Content-Type": "application/json" } : undefined,
      body: body ? JSON.stringify(body) : undefined
    }).then(function(r){ return r.json(); }), timeoutMs, fallback);
  }
  /* 数组 + 不可枚举 degraded/reason：Array.isArray 仍为 true，JSON.stringify 不受污染。 */
  function degradedArray(items, reason){
    if (!Array.isArray(items)) items = [];
    try {
      Object.defineProperty(items, "degraded", { value: true, enumerable: false });
      Object.defineProperty(items, "reason", { value: reason || "BACKEND", enumerable: false });
    } catch(e){}
    return items;
  }
  function mockGlobal(name){ return global[name]; }

  /* 1) ASR：语音后置，无真实通道 → 永远返回 fallback 并标 degraded（不联网、不伪造识别） */
  var RealASR = {
    transcribe: function(audioRef, fallbackText, fallbackConf){
      var t0 = Date.now();
      var g = mockGlobal("MockASR");
      if (!REAL && g) return g.transcribe(audioRef, fallbackText, fallbackConf);
      return Promise.resolve({
        text: fallbackText || "", confidence: normalizeConf(fallbackConf),
        source: audioRef, engine: "asr-postponed", latencyMs: Date.now()-t0,
        degraded: true, reason: "ASR_POSTPONED"
      });
    }
  };

  /* 2) OCR：云端兜底 stub（/ocr），无对应后端时降级到 mock 同形 */
  var RealOCR = {
    recognize: function(imageRef, fallbackText, fallbackConf){
      var t0 = Date.now();
      var g = mockGlobal("MockOCR");
      if (!REAL && g) return g.recognize(imageRef, fallbackText, fallbackConf);
      var ref = (typeof imageRef === "string") ? imageRef :
                (imageRef && (imageRef.ref || imageRef.url) || "");
      return req("/ocr", "POST", {
        ref: ref, text: fallbackText || "", confidence: normalizeConf(fallbackConf)
      }, 5000, function(err){
        return { text: fallbackText || "", confidence: normalizeConf(fallbackConf),
                 source: ref, engine: "ocr-degraded", latencyMs: Date.now()-t0,
                 degraded: true, reason: err ? "TIMEOUT" : "BACKEND" };
      }).then(function(res){
        if (!res || res.error) return { text: fallbackText || "", confidence: normalizeConf(fallbackConf),
          source: ref, engine: "ocr-degraded", latencyMs: Date.now()-t0, degraded: true,
          reason: (res && res.reason) || "BACKEND" };
        return { text: res.text || "", confidence: normalizeConf(res.confidence),
                 source: res.source || ref, engine: res.engine || "cloud-ocr-stub",
                 latencyMs: res.latencyMs != null ? res.latencyMs : Date.now()-t0,
                 degraded: !!res.degraded, reason: res.reason || "" };
      });
    }
  };

  /* 3) LLM structure → POST /structure（src 由后端从本地块拼，不让模型生成溯源） */
  var RealLLM = {
    structure: function(segments, noteTemplate){
      var t0 = Date.now();
      var g = mockGlobal("MockLLM");
      if (!REAL && g) return g.structure(segments, noteTemplate);
      var segs = Array.isArray(segments) ? segments : [];
      var tpl = noteTemplate || { title: "", sections: [] };
      return req("/structure", "POST", { segments: segs, note: tpl }, 20000, function(err){
        return { title: tpl.title || "", sections: JSON.parse(JSON.stringify(tpl.sections || [])),
                 segmentCount: segs.length, engine: "structure-degraded", degraded: true,
                 reason: err ? "TIMEOUT" : "BACKEND" };
      }).then(function(res){
        if (!res || res.error || !Array.isArray(res.sections)) {
          return { title: tpl.title || "", sections: JSON.parse(JSON.stringify(tpl.sections || [])),
                   segmentCount: segs.length, engine: "structure-degraded", degraded: true,
                   reason: (res && res.reason) || "PARSE" };
        }
        res.engine = res.engine || "backend-structure";
        res.degraded = !!res.degraded;
        res.reason = res.reason || "";
        res.segmentCount = res.segmentCount != null ? res.segmentCount : segs.length;
        return res;
      });
    }
  };

  /* 4) RAG search → GET /search（数组 + 不可枚举 degraded/reason） */
  var RealRAG = {
    search: function(query, corpus){
      var g = mockGlobal("MockRAG");
      if (!REAL && g) return g.search(query, corpus);
      var q = (typeof query === "string") ? query : "";
      var payload = Array.isArray(corpus) ? corpus.map(function(it){
        if (typeof it === "string") return { doc_id: it };
        return { doc_id: it && (it.doc_id || it.id || it.title) || "" };
      }) : (corpus || undefined);
      var url = "/search?q=" + encodeURIComponent(q) + "&k=5";
      if (payload && payload.length) url += "&corpus=" + encodeURIComponent(JSON.stringify(payload));
      return req(url, "GET", null, 2000, function(err){
        return degradedArray([], err ? "TIMEOUT" : "BACKEND");
      }).then(function(res){
        if (!res || res.error || !Array.isArray(res)) {
          return degradedArray([], (res && res.reason) || "BACKEND");
        }
        if (res.degraded) return degradedArray(res, res.reason);
        return res; // 正常数组，metadata 由后端字段 score/match/confidence 提供
      });
    }
  };

  /* 5) CrossDevice handoff：无 OPPO SDK → 保持 mock 形状并标降级，绝不自动同步 */
  var RealCrossDevice = {
    handoff: function(taskState){
      var g = mockGlobal("MockCrossDevice");
      if (!REAL && g) return g.handoff(taskState);
      return Promise.resolve({
        ok: false, via: "跨设备接力未接入（需用户显式确认，本环境无 OPPO SDK）",
        task: taskState, timestamp: Date.now(), degraded: true, reason: "NO_CROSS_DEVICE"
      });
    }
  };

  /* S6 B7/UC6：复习与图谱专用请求器。
     与 req() 不同：显式检查 HTTP 状态与非 JSON 响应，失败一律返回
     {error:true, degraded:true, reason, message}，绝不 reject、绝不把错误伪装成数据。 */
  function reviewReq(path, method, body, timeoutMs){
    var fallback = function(err){
      return { error:true, degraded:true, reason:"NETWORK",
               message:(err && err.message) ? String(err.message) : "请求失败或超时" };
    };
    return withTimeout(fetch(BASE + path, {
      method: method || "GET",
      headers: body ? { "Content-Type": "application/json" } : undefined,
      body: body ? JSON.stringify(body) : undefined
    }).then(function(r){
      return r.text().then(function(text){
        var data = null;
        try { data = text ? JSON.parse(text) : null; } catch(e){
          return { error:true, degraded:true, reason:"BAD_JSON",
                   message:"后端返回了非 JSON 内容（HTTP " + r.status + "）", status:r.status };
        }
        if(!r.ok){
          return { error:true, degraded:true,
                   reason:(data && data.reason) || "HTTP_" + r.status,
                   message:(data && (data.message || data.error)) || ("HTTP " + r.status),
                   status:r.status, data:data };
        }
        if(data && data.error){
          return { error:true, degraded:true, reason:data.reason || "BACKEND",
                   message:data.message || "后端返回错误", data:data };
        }
        return data;
      });
    }), timeoutMs || 6000, fallback);
  }

  /* 附加：真实静态方法（前端可选调用，不覆盖 5 个契约） */
  var RealExtras = {
    planTemplate: function(){
      if (!REAL) return Promise.resolve(null);
      return req("/plan_template", "GET", null, 3000, function(){ return null; });
    },
    photoAssociate: function(text){
      if (!REAL) return Promise.resolve(null);
      return req("/photo_associate", "POST", { text: text || "" }, 3000, function(){ return null; });
    },
    autoCapture: function(payload){
      if (!REAL) return Promise.resolve(null);
      return req("/mastery_records/auto_capture", "POST", payload || {}, 3000, function(){ return null; });
    },
    /* ---- S6 B7：期末复习（知识点优先级预览，不是题干） ---- */
    knowledgePoints: function(course){
      if (!REAL) return Promise.resolve(null);
      return reviewReq("/knowledge_points?course=" + encodeURIComponent(course || ""), "GET", null, 5000)
        .then(function(data){
          if (data && data.error) return data;
          /* 后端直接返回数组；统一规范为 {items} 供复习页消费 */
          var items = Array.isArray(data) ? data : (data && Array.isArray(data.items) ? data.items : []);
          return { items: items, degraded: false };
        });
    },
    reviewQuiz: function(payload){
      if (!REAL) return Promise.resolve(null);
      return reviewReq("/review/quiz", "POST", payload || {}, 8000);
    },
    reviewIntents: function(opts){
      if (!REAL) return Promise.resolve(null);
      opts = opts || {};
      var qs = "course=" + encodeURIComponent(opts.course || "");
      if (opts.context_id) qs += "&context_id=" + encodeURIComponent(opts.context_id);
      if (opts.include_revoked) qs += "&include_revoked=1";
      return reviewReq("/review/intents?" + qs, "GET", null, 5000);
    },
    saveReviewIntent: function(payload){
      if (!REAL) return Promise.resolve(null);
      return reviewReq("/review/intents", "POST", payload || {}, 5000);
    },
    revokeReviewIntent: function(id){
      if (!REAL) return Promise.resolve(null);
      return reviewReq("/review/intents/revoke", "POST", { id: id }, 5000);
    },
    /* ---- UC6：单课只读知识图谱 JSON 导出 ---- */
    graphExport: function(course){
      if (!REAL) return Promise.resolve(null);
      return reviewReq("/knowledge_graph/export?course=" + encodeURIComponent(course || ""), "GET", null, 6000);
    }
  };

  global.MockASR = RealASR;
  global.MockOCR = RealOCR;
  global.MockLLM = RealLLM;
  global.MockRAG = RealRAG;
  global.MockCrossDevice = RealCrossDevice;
  global.StudyFlowReal = RealExtras;
  global.__STUDYFLOW_REAL__ = { mode: REAL ? "real" : "mock", base: BASE, degradedShape: "array+nonenumerable" };
})(typeof window !== "undefined" ? window : globalThis);
