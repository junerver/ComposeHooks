/*
  Description: useTable feature-interaction regression tests (expansion/grouping/sorting/selection/pagination)
  Author: Junerver
  Date: 2026/11/09
  Email: junerver@gmail.com
  Version: v1.0
*/

package xyz.junerver.compose.hooks.test

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.runComposeUiTest
import kotlin.test.Test
import kotlin.test.assertEquals
import xyz.junerver.compose.hooks.usetable.TableHolder
import xyz.junerver.compose.hooks.usetable.core.column
import xyz.junerver.compose.hooks.usetable.state.SortDescriptor
import xyz.junerver.compose.hooks.usetable.useTable

class UseTableFeatureInteractionTest {
    private data class Person(val name: String, val dept: String, val age: Int)

    private val people = listOf(
        Person("Alice", "eng", 20),
        Person("Bob", "eng", 30),
        Person("Carol", "sales", 25),
    )

    private val columns = listOf(
        column<Person, String>("name") { it.name },
        column<Person, String>("dept") { it.dept },
        column<Person, Int>("age") { it.age },
    )

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun expansion_state_changes_recompute_row_model() = runComposeUiTest {
        lateinit var table: TableHolder<Person>
        setContent {
            table = useTable(
                data = people,
                columns = columns,
                optionsOf = {
                    enableGrouping = true
                    enableExpansion = true
                },
            )
        }

        waitForIdle()
        runOnIdle { table.setGrouping(listOf("dept")) }
        waitForIdle()
        // 分组后只剩组头
        assertEquals(listOf("group-dept-eng", "group-dept-sales"), table.rowModel.value.rows.map { it.id })

        // 展开状态变化必须触发行模型重算（此前 remember key 缺失导致永不重算）
        runOnIdle { table.toggleRowExpanded("group-dept-eng") }
        waitForIdle()
        assertEquals(listOf("group-dept-eng", "0", "1", "group-dept-sales"), table.rowModel.value.rows.map { it.id })

        runOnIdle { table.collapseAll() }
        waitForIdle()
        assertEquals(2, table.rowModel.value.rows.size)

        // expandAll 展开的必须是组头 id（group-…），而不是原始数据行 id（否则永远无效）
        runOnIdle { table.expandAll() }
        waitForIdle()
        assertEquals(
            listOf("group-dept-eng", "0", "1", "group-dept-sales", "2"),
            table.rowModel.value.rows.map { it.id },
        )
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun toggle_all_rows_selection_respects_active_filter() = runComposeUiTest {
        lateinit var table: TableHolder<Person>
        setContent {
            table = useTable(
                data = people,
                columns = columns,
                optionsOf = {
                    enableFiltering = true
                    enableRowSelection = true
                },
            )
        }

        waitForIdle()
        runOnIdle { table.setGlobalFilter("Bob") }
        waitForIdle()
        assertEquals(1, table.rowModel.value.totalRows)

        // 全选只能选中过滤后可见的行，不能把过滤掉的行也选中
        runOnIdle { table.toggleAllRowsSelection(true) }
        waitForIdle()
        assertEquals(setOf("1"), table.state.value.rowSelection.selectedRowIds)
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun grouping_runs_before_sorting_for_group_headers_and_sub_rows() = runComposeUiTest {
        lateinit var table: TableHolder<Person>
        setContent {
            table = useTable(
                data = people,
                columns = columns,
                optionsOf = {
                    enableGrouping = true
                    enableSorting = true
                },
            )
        }

        waitForIdle()
        // 分两次 set：同一代码块里连续 set 会基于过期的 tableState 互相覆盖
        runOnIdle { table.setGrouping(listOf("dept")) }
        waitForIdle()
        runOnIdle { table.setSorting(listOf(SortDescriptor("age", true))) }
        waitForIdle()

        // 规范顺序：过滤 -> 分组 -> 排序。组头按组内首成员的 age 降序（sales/Carol=25 在 eng/Alice=20 前），
        // 组内叶子行递归排序（Bob=30 在 Alice=20 前）
        assertEquals(
            listOf("group-dept-sales", "group-dept-eng"),
            table.rowModel.value.rows.map { it.id },
        )
        val engSubRows = table.rowModel.value.rows.first { it.id == "group-dept-eng" }.subRows
        assertEquals(listOf("Bob", "Alice"), engSubRows.map { it.original.name })
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun page_index_clamps_when_filter_shrinks_page_count() = runComposeUiTest {
        lateinit var table: TableHolder<Person>
        setContent {
            table = useTable(
                data = people,
                columns = columns,
                optionsOf = {
                    enablePagination = true
                    enableFiltering = true
                    pageSize = 2
                },
            )
        }

        waitForIdle()
        runOnIdle { table.setPageIndex(1) }
        waitForIdle()
        assertEquals(1, table.state.value.pagination.pageIndex)

        runOnIdle { table.setGlobalFilter("Bob") }
        waitForIdle()
        // 过滤后只剩 1 行（1 页），停留在第 2 页会渲染空白页，应收敛回第 1 页
        assertEquals(0, table.state.value.pagination.pageIndex)
        assertEquals(1, table.rowModel.value.rows.size)
    }
}
