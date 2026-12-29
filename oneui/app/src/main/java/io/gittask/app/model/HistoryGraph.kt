package io.gittask.app.model

import java.util.PriorityQueue

/** Each segment spans half a row. Two neighboring halves meet in the same
 * lane even when their titles wrap onto different numbers of lines. */
data class Segment(val center: Int, val edge: Int, val branchId: String)
data class GraphRow(
    val commit: Commit, val lane: Int, val lanes: Int,
    val above: Set<Segment>, val below: Set<Segment>,
)

private class Span(var first: Int, var last: Int, var lane: Int = 0)
private class Edge(val start: Int, val end: Int, val track: String)

/** Newest first, with parents after their children. Reserve a lane only
 * between a branch's fork and its last modification or merge. Sequential
 * short-lived branches can reuse the same space regardless of their color. */
fun historyGraph(records: List<Commit>, laneLimit: Int = 10): List<GraphRow> {
    if (records.isEmpty()) return emptyList()
    val index = HashMap<String, Int>(records.size)
    val spans = linkedMapOf<String, Span>()
    for (i in records.indices.reversed()) {
        val item = records[i]
        index[item.id] = i
        spans.getOrPut(item.branchId) { Span(i, i) }.first = i
    }
    val edges = buildList {
        records.forEachIndexed { i, item ->
            for (id in listOfNotNull(item.parent, item.merged)) {
                // Filtered results must not imply a direct edge to an unrelated row.
                val end = index[id] ?: continue
                val fork = item.action == Action.FORK && id == item.parent
                val track = if (fork) item.branchId else records[end].branchId
                val span = spans.getValue(track)
                span.first = minOf(span.first, i)
                span.last = maxOf(span.last, end)
                add(Edge(i, end, track))
            }
        }
    }
    if (records.last().action == Action.ROOT) spans.values.first().first = 0
    val active = PriorityQueue(compareByDescending<Span> { it.first })
    val available = PriorityQueue<Int>()
    var width = 0
    for (span in spans.values.sortedByDescending { it.last }) {
        while (active.isNotEmpty() && active.peek()!!.first > span.last) available.add(active.remove().lane)
        span.lane = available.poll() ?: width++
        active.add(span)
    }

    fun lane(i: Int) = spans.getValue(records[i].branchId).lane
    // A highly concurrent history can have hundreds of live branches. Bound
    // line buffers to what fits on this display; the branch filter narrows it.
    if (width > laneLimit) return records.mapIndexed { i, item ->
        GraphRow(item, lane(i), width, emptySet(), emptySet())
    }
    val above = Array(records.size) { linkedSetOf<Segment>() }
    val below = Array(records.size) { linkedSetOf<Segment>() }
    for (edge in edges) {
        val track = spans.getValue(edge.track).lane
        below[edge.start].add(Segment(lane(edge.start), track, edge.track))
        val straight = Segment(track, track, edge.track)
        for (via in (edge.start + 1) until edge.end) {
            above[via].add(straight)
            below[via].add(straight)
        }
        above[edge.end].add(Segment(lane(edge.end), track, edge.track))
    }
    return records.mapIndexed { i, item -> GraphRow(item, lane(i), width, above[i], below[i]) }
}
