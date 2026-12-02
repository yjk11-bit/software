"""最小 RAG 内核：分块 + 向量 + 检索。

设计约束（S4–S5 全开发版）：
- **纯标准库**，零第三方依赖。
- 默认使用 HashingEmbedder（字符 n-gram 哈希，256 维，零外部依赖）。
- 设置环境变量 STUDYFLOW_BAILIAN_KEY 后自动切换 BailianEmbedder
  （阿里云百炼 dashscope text-embedding-v2，1536 维，含网络超时与优雅降级）。
- 嵌入替换点只有一处：调用 `get_embedder()` 工厂函数即可。
"""

from __future__ import annotations

import hashlib
import json as _json
import math
import os
import re
import unicodedata
import urllib.request
from typing import Sequence

DIM = 256
BAILIAN_DIM = 1536

BAILIAN_URL = "https://dashscope.aliyuncs.com/api/v1/services/embeddings/text-embedding/text-embedding"
BAILIAN_MODEL = "text-embedding-v2"
BAILIAN_MAX_BATCH = 25
BAILIAN_TIMEOUT = 15  # seconds


def normalize(text: str) -> str:
    """全角转半角 + 小写，避免「ＡＢＣ」和「abc」被当成两个词。"""
    return unicodedata.normalize("NFKC", text or "").lower()


def ngrams(text: str, sizes=(1, 2, 3)) -> list[str]:
    """字符 n-gram。中文按字切、英文按字符切，不依赖分词器。"""
    t = re.sub(r"\s+", "", normalize(text))
    out: list[str] = []
    for n in sizes:
        if len(t) < n:
            continue
        out.extend(t[i : i + n] for i in range(len(t) - n + 1))
    return out


class HashingEmbedder:
    """零依赖 embedder：n-gram 哈希到固定维度，带符号桶，L2 归一化。"""

    name = "hashing-ngram-256"

    def __init__(self, dim: int = DIM) -> None:
        self.dim = dim

    def embed(self, text: str) -> list[float]:
        vec = [0.0] * self.dim
        for g in ngrams(text):
            h = int.from_bytes(hashlib.blake2b(g.encode("utf-8"), digest_size=8).digest(), "big")
            idx = h % self.dim
            sign = 1.0 if (h >> 63) & 1 else -1.0
            vec[idx] += sign
        norm = math.sqrt(sum(x * x for x in vec)) or 1.0
        return [x / norm for x in vec]


class BailianEmbedder:
    """阿里云百炼 text-embedding API adapter。

    - 读取环境变量 STUDYFLOW_BAILIAN_KEY 作为 API Key。
    - 每次 API 调用批量发送（最多 25 条），单条通过 embed_batch 走统一路径。
    - 网络错误或鉴权失败自动降级回 HashingEmbedder，打印告警但不抛死。
    - 返回 1536 维向量并做 L2 归一化，与 HashingEmbedder 的归一化约定一致。
    """

    name = "bailian-text-embedding-v2"

    def __init__(self, api_key: str | None = None, timeout: int = BAILIAN_TIMEOUT) -> None:
        self.api_key = api_key or os.environ.get("STUDYFLOW_BAILIAN_KEY", "")
        self.timeout = timeout
        self._fallback: HashingEmbedder | None = None

    @property
    def ready(self) -> bool:
        return bool(self.api_key)

    def embed(self, text: str) -> list[float]:
        results = self.embed_batch([text])
        return results[0] if results else self._fallback_embed(text)

    def embed_batch(self, texts: Sequence[str]) -> list[list[float]]:
        """批量获取向量；单条失败回落到 HashingEmbedder。"""
        if not self.api_key:
            return [self._fallback_embed(t) for t in texts]
        results: list[list[float]] = []
        for i in range(0, len(texts), BAILIAN_MAX_BATCH):
            batch = list(texts[i : i + BAILIAN_MAX_BATCH])
            try:
                body = _json.dumps({"model": BAILIAN_MODEL, "input": {"texts": batch}}).encode("utf-8")
                req = urllib.request.Request(
                    BAILIAN_URL,
                    data=body,
                    headers={
                        "Authorization": f"Bearer {self.api_key}",
                        "Content-Type": "application/json",
                    },
                    method="POST",
                )
                with urllib.request.urlopen(req, timeout=self.timeout) as resp:
                    data = _json.loads(resp.read().decode("utf-8"))
                embeddings = data.get("output", {}).get("embeddings", [])
                if not embeddings:
                    raise RuntimeError("empty embeddings in Bailian response")
                # 对每个向量做 L2 归一化
                for emb in embeddings:
                    vec = emb["embedding"]
                    norm = math.sqrt(sum(x * x for x in vec))
                    if norm:
                        vec = [x / norm for x in vec]
                    results.append(vec)
            except Exception as exc:
                print(f"[BailianEmbedder] API 调用失败：{exc}；batch {len(batch)} 条退回哈希。")
                results.extend(self._fallback_embed(t) for t in batch)
        return results

    def _fallback_embed(self, text: str) -> list[float]:
        if self._fallback is None:
            self._fallback = HashingEmbedder(dim=DIM)
        return self._fallback.embed(text)


def get_embedder() -> HashingEmbedder | BailianEmbedder:
    """工厂：根据环境变量选择嵌入器。

    - STUDYFLOW_BAILIAN_KEY 非空 → BailianEmbedder（1536 维，调百炼 API）
    - 否则 → HashingEmbedder（256 维，n-gram 哈希）
    """
    key = os.environ.get("STUDYFLOW_BAILIAN_KEY", "")
    if key:
        return BailianEmbedder(api_key=key)
    return HashingEmbedder(dim=DIM)


def cosine(a: list[float], b: list[float]) -> float:
    """两个已归一化向量的余弦相似度 = 点积（零除安全）。"""
    return sum(x * y for x, y in zip(a, b))


# ---- 分块 -------------------------------------------------------------------
# 规则：按 markdown 标题切成小节，小节超过 MAX_CHARS 再按句子切。
# 每块保留页码与序号，供「点回原始位置」用（对应 A-W1-1 的 sections[].src 约定）。

MAX_CHARS = 320


def chunk_text(text: str, max_chars: int = MAX_CHARS) -> list[dict]:
    """返回 [{ord, heading, page, text}]。page 由 form feed (\\f) 或 [第N页] 标记推算。"""
    text = text.replace("\r\n", "\n")
    blocks: list[dict] = []
    page = 1
    heading = ""
    buf: list[str] = []

    def flush() -> None:
        nonlocal buf
        if not buf:
            return
        body = "\n".join(buf).strip()
        if body:
            for piece in _split_long(body, max_chars):
                blocks.append({"ord": len(blocks), "heading": heading, "page": page, "text": piece})
        buf = []

    for line in text.split("\n"):
        m_page = re.match(r"^\s*\[第(\d+)页\]\s*$", line)
        if m_page:
            flush()
            page = int(m_page.group(1))
            continue
        if line.strip() == "\f":
            flush()
            page += 1
            continue
        if line.startswith("#"):
            flush()
            heading = line.lstrip("#").strip()
            continue
        buf.append(line)
    flush()
    return blocks


def _split_long(body: str, max_chars: int) -> list[str]:
    if len(body) <= max_chars:
        return [body]
    parts = re.split(r"(?<=[。！？；\.\!\?;])", body)
    out: list[str] = []
    cur = ""
    for p in parts:
        if len(cur) + len(p) > max_chars and cur:
            out.append(cur.strip())
            cur = p
        else:
            cur += p
    if cur.strip():
        out.append(cur.strip())
    # 极长单句再硬切
    final: list[str] = []
    for s in out:
        while len(s) > max_chars:
            final.append(s[:max_chars])
            s = s[max_chars:]
        if s.strip():
            final.append(s)
    return final
