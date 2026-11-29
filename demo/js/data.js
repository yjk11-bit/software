/* ============================================================
   data.js · 场景与语料（Mock）
   负责人：D（中南大学 文学院）—— W1 起持续扩充真实样本
   说明：两份异质样本用于验证「理工材料 vs 人文材料」的分治能力
   对应赛题1 方向1(移动记录) / 方向2(个人资料) / 方向4(多语言)

   S4–S5 增补（不改原有场景语义）：
   - capture[] 每项加唯一 id（F1：第二张图也能采到）
   - kb[] 每项加 doc_id / course（C3：检索按 doc_id/course 隔离，不用 title 兜底）
   - photo / photoCandidates / autoMistake（拍照联想前半段、自动捕获入本）
   - PLAN_TEMPLATE（学习计划静态模板 / 评估态，形状对齐 GET /plan_template）
   ============================================================ */
var SCENES = {
  cs: {
    key: "cs",
    label: "计算机科学与技术",
    course: "数据结构 · 第3讲",
    courseCode: "数据结构",
    docId: "cs_红黑树",
    session: "课堂记录 · 红黑树",
    question: "红黑树插入后的旋转触发条件是什么？",
    capture: [
      { id:"cs-cap-1", type:"audio", source:"课堂录音 00:12", text:"今天我们讲红黑树的旋转，插入之后要靠变色和旋转来维持平衡。", confidence:0.96 },
      { id:"cs-cap-2", type:"image", source:"PPT 截图 · 代码", text:"void rotateLeft(Node x) { Node y = x.right; x.right = y.left; ... }", confidence:0.88 },
      { id:"cs-cap-3", type:"image", source:"板书照片 · 公式", text:"查找 / 插入 / 删除 时间复杂度均为 O(log n)", confidence:0.91 },
      { id:"cs-cap-4", type:"hand",  source:"手写批注", text:"左旋 / 右旋 待查，结合实验报告一起看", confidence:0.72 }
    ],
    note: {
      title: "红黑树旋转与平衡维护",
      sections: [
        { h:"核心结论", points:["插入后通过变色 + 旋转维持平衡","旋转分左旋 / 右旋，最多两次"], src:"课堂录音 00:12（置信度 0.96）" },
        { h:"代码与复杂度", points:["rotateLeft(x) 见 PPT 截图，可复用进实验一","查找 / 插入 / 删除 均为 O(log n)"], src:"PPT 截图 + 板书照片（置信度 0.88 / 0.91）" },
        { h:"我的疑问", points:["左旋与右旋的触发条件？"], src:"手写批注（置信度 0.72 · 建议人工核对）" }
      ]
    },
    kb: [
      { doc_id:"cs_红黑树", course:"数据结构", title:"第2讲 二叉搜索树", meta:"课件 · 9月28日 · 课程", hit:"BST 是红黑树的前置基础，「删除后失衡」的处理思路可直接迁移到本节。", tag:"课程" },
      { doc_id:"cs_红黑树", course:"数据结构", title:"算法实验一 报告草稿", meta:"实验 · 10月9日 · 项目", hit:"已含 rotateLeft / rotateRight 代码框架，可直接复用到本次实验。", tag:"项目" },
      { doc_id:"cs_红黑树", course:"数据结构", title:"CLRS Ch.13 Red-Black Trees", meta:"英文文献 · 10月2日 · 外文", hit:"13.2 Rotations 给出伪代码与正确性证明，回答旋转触发条件。", tag:"外文" },
      { doc_id:"cs_红黑树", course:"数据结构", title:"期末复习 · 树结构对比表", meta:"笔记 · 10月20日 · 复习", hit:"已整理 AVL / B树 / 红黑树 的旋转与复杂度对比，可并入本节笔记。", tag:"复习" }
    ],
    photo: { source:"课堂照片 · 板书", text:"红黑树 旋转 左旋 右旋 O(log n)", confidence:0.82 },
    photoCandidates: [
      { kp:"红黑树旋转", conf:0.92, reason:"OCR 命中「旋转」与板书公式，与第3讲核心结论一致", related:["二叉搜索树","平衡因子"] },
      { kp:"左旋/右旋触发条件", conf:0.74, reason:"命中手写批注「左旋 / 右旋 待查」，置信度偏低需确认", related:["红黑树旋转"] },
      { kp:"O(log n) 复杂度", conf:0.86, reason:"板书公式明确给出查找 / 插入 / 删除复杂度", related:["时间复杂度"] }
    ],
    autoMistake: {
      kp:"左旋与右旋的触发条件", type:"简答", conf:0.68, src:"手写批注 · 我的疑问",
      reason:"置信度 0.68 < 0.8 且命中「我的疑问」，低置信度 + 疑问标记双条件触发自动捕获"
    }
  },
  lit: {
    key: "lit",
    label: "文学院",
    course: "中国古代文论 · 第5讲",
    courseCode: "中国古代文学",
    docId: "zh_文心雕龙",
    session: "课堂记录 · 文心雕龙",
    question: "「神与物游」在《文心雕龙·神思》里的确切含义与出处？",
    capture: [
      { id:"lit-cap-1", type:"audio", source:"课堂录音 00:08", text:"刘勰讲神思，核心是「寂然凝虑，思接千载」，讲构思时精神可以超越时空。", confidence:0.94 },
      { id:"lit-cap-2", type:"image", source:"文献照片 · 古籍竖排", text:"《文心雕龙·神思》：陶钧文思，贵在虚静，疏瀹五藏，澡雪精神。", confidence:0.79 },
      { id:"lit-cap-3", type:"image", source:"课件截图 · 引文", text:"「神与物游」—— 精神与外物交游，是想象论的核心命题", confidence:0.90 },
      { id:"lit-cap-4", type:"hand",  source:"手写批注", text:"「神与物游」何解？查范文澜注本，对比《神思》赞语", confidence:0.68 }
    ],
    note: {
      title: "《文心雕龙·神思》构思论",
      sections: [
        { h:"核心结论", points:["神思＝艺术构思中的想象活动","「寂然凝虑，思接千载」强调精神超越时空"], src:"课堂录音 00:08（置信度 0.94）" },
        { h:"原文与引文", points:["「陶钧文思，贵在虚静」见古籍照片，需核对版本","「神与物游」为想象论核心命题，见课件引文"], src:"古籍照片（0.79）+ 课件引文（0.90）" },
        { h:"我的疑问", points:["「神与物游」何解？需查范文澜注本并对比赞语"], src:"手写批注（置信度 0.68 · 建议人工核对）" }
      ]
    },
    kb: [
      { doc_id:"zh_文心雕龙", course:"中国古代文学", title:"《文心雕龙》范文澜注 · 神思", meta:"专著 · 9月20日 · 文献", hit:"卷六《神思》注释放「神与物游」为「心与物相接」，可直接回答当前疑问。", tag:"文献" },
      { doc_id:"zh_文心雕龙", course:"中国古代文学", title:"读书笔记 · 魏晋文论", meta:"笔记 · 10月3日 · 复习", hit:"已整理「虚静」「神思」「物感」三组概念的源流关系，可并入本节。", tag:"复习" },
      { doc_id:"zh_文心雕龙", course:"中国古代文学", title:"课程论文 · 想象论初稿", meta:"写作 · 10月12日 · 项目", hit:"第二节缺「神与物游」的原始出处，本条引文可补入并保留依据。", tag:"项目" },
      { doc_id:"zh_文心雕龙", course:"中国古代文学", title:"Annotation: Wenxin Diaolong (英译)", meta:"外文文献 · 10月6日 · 外文", hit:"Shensi 章英译把「神与物游」译作 spirit wanders with things，可对照术语。", tag:"外文" }
    ],
    photo: { source:"文献照片 · 古籍竖排", text:"神与物游 虚静 陶钧文思 澡雪精神", confidence:0.76 },
    photoCandidates: [
      { kp:"神与物游", conf:0.89, reason:"课件引文与古籍照片同时命中，指向想象论核心命题", related:["神思","虚静"] },
      { kp:"虚静", conf:0.78, reason:"古籍原文「贵在虚静」命中，需核对版本", related:["神与物游"] },
      { kp:"陶钧文思", conf:0.71, reason:"古籍竖排 OCR 置信度偏低，待人工核对", related:["虚静"] }
    ],
    autoMistake: {
      kp:"「神与物游」的确切出处", type:"简答", conf:0.68, src:"手写批注 · 我的疑问",
      reason:"置信度 0.68 < 0.8 且命中「我的疑问」，低置信度 + 疑问标记双条件触发自动捕获"
    }
  }
};

/* 学习计划静态模板（形状对齐后端 GET /plan_template）。
   只展示静态模板 / 评估态；不动态调整，不启用出题权重引擎。
   每日固定顺序：到期复习 → 一个 25 分钟最小动作（5 分钟微讲解 + 3 道验证题）→ 卡住触发懂停。*/
var PLAN_TEMPLATE = {
  goal: "掌握第3讲核心知识点：红黑树旋转 / 《文心雕龙·神思》构思论",
  source: "local-static-template",
  degraded: false,
  note: "静态模板 / 评估态 · 流程结构借鉴公开学习方法（外部公开资料·待核实）；不启用出题权重引擎（待商量草案·数值勿改）、不做动态调整。",
  weeks: [
    {
      week: 1,
      title: "第1周 · 建立最小节点集",
      tasks: [{ title: "任务 A · 核心概念与前置" }],
      days: [
        { day:1, minutes:25, dueReview:["前置概念复习"],
          minAction:{ minutes:25, microLesson5:"5 分钟微讲解：核心概念 + 前置关系", verify3:["概念题 1","概念题 2","迁移题 3"] },
          stuckRule:"卡住触发懂停：暂停推进，回到该知识点重新微讲解 + 验证" },
        { day:2, minutes:25, dueReview:["Day1 错答"],
          minAction:{ minutes:25, microLesson5:"5 分钟微讲解：本节核心结论", verify3:["结论题 1","对比题 2","应用题 3"] },
          stuckRule:"卡住触发懂停：暂停推进，回到该知识点重新微讲解 + 验证" },
        { day:3, minutes:25, dueReview:[],
          minAction:{ minutes:25, microLesson5:"5 分钟微讲解：来源与出处核对", verify3:["出处题 1","依据题 2","溯源核对题 3"] },
          stuckRule:"卡住触发懂停：暂停推进，回到原文出处核对" }
      ]
    },
    {
      week: 2,
      title: "第2周 · 验证与回流",
      tasks: [{ title: "任务 B · 验证与错题回流" }],
      days: [
        { day:1, minutes:25, dueReview:["第1周错答"],
          minAction:{ minutes:25, microLesson5:"5 分钟微讲解：错答对应知识点", verify3:["错答重做 1","变式题 2","变式题 3"] },
          stuckRule:"卡住触发懂停：暂停推进，回到错题依据重新讲解" },
        { day:2, minutes:25, dueReview:["自动捕获入本错题"],
          minAction:{ minutes:25, microLesson5:"5 分钟微讲解：低置信度点", verify3:["低置信题 1","低置信题 2","确认题 3"] },
          stuckRule:"卡住触发懂停：暂停推进，人工确认后再验证" },
        { day:3, minutes:25, dueReview:["到期复习"],
          minAction:{ minutes:25, microLesson5:"5 分钟微讲解：易混点对比", verify3:["对比题 1","对比题 2","综合题 3"] },
          stuckRule:"卡住触发懂停：暂停推进，回到易混点对照表" }
      ]
    }
  ]
};
