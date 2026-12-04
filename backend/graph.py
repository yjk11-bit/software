"""UC6：知识点关联图谱的单课只读视图与 JSON 导出。

关系表是唯一事实源；这里只做字段投影和过滤，不写库、不展开 shared，
也不做多跳遍历或图算法。
"""

from __future__ import annotations

import json

import store


_VIEW = "knowledge_point_relation"
_EDGE_TYPES = ("prerequisite", "related")
_NODE_FIELDS = (
    "id", "name", "course", "chapter", "difficulty", "importance", "source", "version",
)
_EDGE_FIELDS = ("id", "src_kp_id", "dst_kp_id", "edge_type", "course_id", "weight", "source")


def _require_course(course: str) -> str:
    if not isinstance(course, str) or not course.strip():
        raise ValueError("course must be a non-empty string")
    return course


def build_graph(course: str) -> dict:
    """返回指定课程的可序列化只读图谱视图。

    节点仅取 ``course`` 精确匹配的知识点；边仅保留 prerequisite/related，
    且两端都必须位于本次节点集合中，以避免跨课展开和 dangling edge。
    """
    course = _require_course(course)

    # store 已按 course 过滤；这里再做一次精确校验，保证视图边界独立成立。
    nodes = [
        {field: row.get(field) for field in _NODE_FIELDS}
        for row in store.list_knowledge_points(course)
        if row.get("course") == course
    ]
    nodes.sort(key=lambda node: node["id"])
    node_ids = {node["id"] for node in nodes}

    edges = []
    for row in store.list_relations(course):
        if row.get("edge_type") not in _EDGE_TYPES:
            continue
        if row.get("src_kp_id") not in node_ids or row.get("dst_kp_id") not in node_ids:
            continue
        edges.append({field: row.get(field) for field in _EDGE_FIELDS})
    edges.sort(key=lambda edge: (
        edge["edge_type"], edge["src_kp_id"], edge["dst_kp_id"], edge["id"],
    ))

    counts_by_type = {
        edge_type: sum(edge["edge_type"] == edge_type for edge in edges)
        for edge_type in _EDGE_TYPES
    }
    return {
        "course": course,
        "view": _VIEW,
        "read_only": True,
        "nodes": nodes,
        "edges": edges,
        "node_count": len(nodes),
        "edge_count": len(edges),
        "counts_by_type": counts_by_type,
    }


def export_graph(course: str) -> str:
    """返回格式化 JSON 文本；只读内存导出，不写文件或数据库。"""
    return json.dumps(build_graph(course), ensure_ascii=False, indent=2)
