"""UC6 单课知识点关联图谱只读视图/导出自测（标准库 unittest）。

跑法：python -m unittest backend.tests.test_graph -v
   或：python backend/tests/test_graph.py
"""

from __future__ import annotations

import json
import os
import sys
import unittest
import uuid

HERE = os.path.dirname(os.path.abspath(__file__))
BACKEND = os.path.dirname(HERE)
sys.path.insert(0, BACKEND)

_DATA_DIR = os.path.join(BACKEND, "data")
os.makedirs(_DATA_DIR, exist_ok=True)

import graph  # noqa: E402
import store  # noqa: E402


class TestGraph(unittest.TestCase):
    """每个用例使用独立数据库，避免污染开发库和其它测试。"""

    def setUp(self):
        self._old_db = os.environ.get("STUDYFLOW_DB")
        self.db = os.path.join(_DATA_DIR, f"graph-{os.getpid()}-{uuid.uuid4().hex[:10]}.sqlite3")
        os.environ["STUDYFLOW_DB"] = self.db
        store.init_db()
        self._seed()

    def tearDown(self):
        if self._old_db is None:
            os.environ.pop("STUDYFLOW_DB", None)
        else:
            os.environ["STUDYFLOW_DB"] = self._old_db
        for suffix in ("", "-wal", "-shm"):
            try:
                os.remove(self.db + suffix)
            except OSError:
                pass

    def _seed(self):
        store.add_knowledge_point(
            "kp_a", "数据结构", "线性结构", "线性表",
            difficulty="易", importance=0.7, source="教材", version="v1",
        )
        store.add_knowledge_point("kp_b", "数据结构", "树", "树", difficulty="中")
        store.add_knowledge_point("kp_c", "数据结构", "图", "图")
        store.add_knowledge_point("kp_other", "中国古代文学", "文心雕龙", "神思")
        store.add_relation(
            "kp_a", "kp_b", "prerequisite", weight=0.8, source="seed", course_id="数据结构",
        )
        store.add_relation("kp_b", "kp_c", "related", weight=0.6, source="manual")

    def _relation_rows(self):
        conn = store._connect()
        try:
            return [tuple(row) for row in conn.execute(
                "SELECT id,src_kp_id,dst_kp_id,edge_type,course_id,weight,source,created_at "
                "FROM knowledge_point_relation ORDER BY id"
            ).fetchall()]
        finally:
            conn.close()

    def test_nodes_edges_and_metadata_for_selected_course(self):
        out = graph.build_graph("数据结构")
        self.assertEqual([node["id"] for node in out["nodes"]], ["kp_a", "kp_b", "kp_c"])
        self.assertEqual(
            [(edge["src_kp_id"], edge["dst_kp_id"], edge["edge_type"]) for edge in out["edges"]],
            [("kp_a", "kp_b", "prerequisite"), ("kp_b", "kp_c", "related")],
        )
        self.assertEqual(out["nodes"][0]["name"], "线性表")
        self.assertEqual(out["nodes"][0]["chapter"], "线性结构")
        self.assertEqual(out["nodes"][0]["difficulty"], "易")
        self.assertEqual(out["nodes"][0]["importance"], 0.7)
        self.assertEqual(out["nodes"][0]["source"], "教材")
        self.assertEqual(out["nodes"][0]["version"], "v1")
        self.assertEqual(out["edges"][0]["weight"], 0.8)
        self.assertEqual(out["edges"][0]["source"], "seed")
        self.assertEqual(out["edges"][0]["course_id"], "数据结构")
        self.assertTrue(all(node["course"] == "数据结构" for node in out["nodes"]))

    def test_excludes_other_course_shared_and_dangling_edges(self):
        store.add_relation("kp_other", "kp_other", "related")  # 自环：不会入库
        store.add_knowledge_point("kp_other_2", "中国古代文学", "文心雕龙", "体性")
        store.add_relation("kp_other", "kp_other_2", "related")
        store.add_relation("kp_a", "kp_other", "shared", course_id="中国古代文学")
        store.add_relation("kp_a", "kp_other", "prerequisite")
        store.add_relation("kp_a", "kp_missing", "related")
        store.add_relation("kp_other", "kp_a", "related")

        out = graph.build_graph("数据结构")
        self.assertEqual(out["node_count"], 3)
        self.assertEqual(out["edge_count"], 2)
        self.assertNotIn("kp_other", {node["id"] for node in out["nodes"]})
        self.assertEqual({edge["edge_type"] for edge in out["edges"]}, {"prerequisite", "related"})
        node_ids = {node["id"] for node in out["nodes"]}
        for edge in out["edges"]:
            self.assertIn(edge["src_kp_id"], node_ids)
            self.assertIn(edge["dst_kp_id"], node_ids)
        self.assertFalse(any(edge["dst_kp_id"] in {"kp_other", "kp_missing"} for edge in out["edges"]))

    def test_read_only_view_and_counts(self):
        out = graph.build_graph("数据结构")
        self.assertEqual(out["course"], "数据结构")
        self.assertEqual(out["view"], "knowledge_point_relation")
        self.assertIs(out["read_only"], True)
        self.assertEqual(out["node_count"], len(out["nodes"]))
        self.assertEqual(out["edge_count"], len(out["edges"]))
        self.assertEqual(out["counts_by_type"], {"prerequisite": 1, "related": 1})
        self.assertEqual(sum(out["counts_by_type"].values()), out["edge_count"])

    def test_repeated_export_is_byte_for_byte_identical(self):
        first = graph.export_graph("数据结构")
        second = graph.export_graph("数据结构")
        self.assertEqual(first, second)
        self.assertIn("数据结构", first)
        self.assertIn("\n  ", first)
        self.assertEqual(json.loads(first), graph.build_graph("数据结构"))

    def test_empty_or_invalid_course_rejected(self):
        for course in (None, "", "   ", "\t\n", 42, ["数据结构"]):
            with self.subTest(course=course):
                with self.assertRaises(ValueError):
                    graph.build_graph(course)
                with self.assertRaises(ValueError):
                    graph.export_graph(course)

    def test_export_json_is_parseable_and_does_not_change_database(self):
        before_stats = store.stats()
        before_relations = self._relation_rows()
        before_points = store.list_knowledge_points()

        exported = graph.export_graph("数据结构")
        parsed = json.loads(exported)
        graph.build_graph("数据结构")

        self.assertEqual(parsed["course"], "数据结构")
        self.assertEqual(store.stats(), before_stats)
        self.assertEqual(self._relation_rows(), before_relations)
        self.assertEqual(store.list_knowledge_points(), before_points)

    def test_known_course_without_relations_has_stable_zero_counts(self):
        out = graph.build_graph("中国古代文学")
        self.assertEqual(out["node_count"], 1)
        self.assertEqual(out["edge_count"], 0)
        self.assertEqual(out["nodes"][0]["id"], "kp_other")
        self.assertEqual(out["counts_by_type"], {"prerequisite": 0, "related": 0})

    def test_unknown_course_returns_empty_graph(self):
        out = graph.build_graph("不存在的课程")
        self.assertEqual(out["nodes"], [])
        self.assertEqual(out["edges"], [])
        self.assertEqual(out["node_count"], 0)
        self.assertEqual(out["edge_count"], 0)
        self.assertEqual(out["counts_by_type"], {"prerequisite": 0, "related": 0})


if __name__ == "__main__":
    unittest.main(verbosity=2)
