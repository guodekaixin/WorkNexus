"""OCR 边车纯函数单测：行归并、行内排序与表格行还原。"""

import os
import sys
import unittest

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))

from ocr_service import build_result, group_into_rows


def box(text, left, top, right, bottom):
    return {"text": text, "left": left, "top": top, "right": right, "bottom": bottom}


class GroupingTest(unittest.TestCase):

    def test_two_columns_same_row_grouped_and_sorted_by_left(self):
        items = [
            box("合计 128.50", 200, 20, 320, 40),
            box("报销单", 20, 22, 120, 42),
        ]
        rows = group_into_rows(items)
        self.assertEqual([["报销单", "合计 128.50"]], rows)

    def test_three_lines_single_column_have_no_tables(self):
        items = [
            box("第一行", 20, 10, 120, 30),
            box("第二行", 20, 60, 120, 80),
            box("第三行", 20, 110, 120, 130),
        ]
        result = build_result(items)
        self.assertEqual(["第一行", "第二行", "第三行"], result["lines"])
        self.assertEqual("第一行\n第二行\n第三行", result["text"])
        self.assertEqual([], result["tables"])

    def test_two_rows_two_columns_build_two_table_rows(self):
        items = [
            box("项目", 20, 10, 80, 30),
            box("金额", 200, 10, 260, 30),
            box("差旅", 20, 60, 80, 80),
            box("128.50", 200, 60, 280, 80),
        ]
        result = build_result(items)
        self.assertEqual([["项目", "金额"], ["差旅", "128.50"]], result["tables"])
        self.assertEqual(["项目 金额", "差旅 128.50"], result["lines"])

    def test_vertical_jitter_within_tolerance_stays_in_one_row(self):
        items = [
            box("左", 20, 18, 80, 38),
            box("右", 200, 22, 260, 42),
        ]
        rows = group_into_rows(items, y_tolerance=6.0)
        self.assertEqual([["左", "右"]], rows)


if __name__ == "__main__":
    unittest.main()
