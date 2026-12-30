package com.goodcontent.transmissionlosses.network

import kotlin.math.abs
import kotlin.math.pow

/** Create chooses a source tree. Fold loaded links only, without recursive
 * traversal or world lookups. A branch uses its own generation first. */
internal object DriveLoad {
    // span is the number of intervening blocks on a non-adjacent link.
    data class Node(val parent: Int, val span: Int, val rpm: Float, val demand: Double,
                    val supply: Double = 0.0, val processing: Boolean = false)
    data class Result(val extra: Double, val limited: Boolean)

    fun solve(nodes: List<Node>): Result {
        val children = IntArray(nodes.size)
        val order = IntArray(nodes.size)
        val demand = DoubleArray(nodes.size)
        val spare = DoubleArray(nodes.size)
        var extra = 0.0
        var limited = false
        for ((i, node) in nodes.withIndex()) {
            if (node.parent in nodes.indices) children[node.parent]++
            // Processing only: ordinary speeds and conversion ratios stay unchanged.
            val overspeed = ((abs(node.rpm) - 128.0) / 128).coerceIn(0.0, 1.0)
            val surcharge = if (node.processing) node.demand * overspeed * overspeed * .25 else 0.0
            demand[i] = node.demand + surcharge - node.supply
            extra += surcharge
        }
        val through = BooleanArray(nodes.size) { children[it] != 0 }
        fun transmit(i: Int, moved: Double): Double {
            val node = nodes[i]
            // An adjacent drive has no intermediate stage. A pass-through
            // machine still counts; chain conveyors pay for the entire gap.
            val steps = node.span + if (through[i]) 1 else 0
            if (steps == 0 || moved <= 0) return moved
            val speed = abs(node.rpm).toDouble().coerceAtMost(256.0)
            val factor = 1.004 + .002 * (speed / 256).pow(2)
            val required = moved * factor.pow(steps).coerceAtMost(1e10 / moved + 1)
            if (required > 16384.0 + 256.0 * speed) limited = true
            extra += required - moved
            return required
        }
        var end = 0
        for (i in nodes.indices) if (children[i] == 0) order[end++] = i
        var head = 0
        while (head < end) {
            val i = order[head++]
            val parent = nodes[i].parent
            if (parent !in nodes.indices) continue
            val net = demand[i] - spare[i]
            if (net > 0) demand[parent] += transmit(i, net) else spare[parent] -= net
            if (--children[parent] == 0) order[end++] = parent
        }
        // Create pools SU: a secondary generator can also feed back towards
        // the root. Dispatch only the needed surplus, not its whole nameplate.
        for (k in end - 1 downTo 0) {
            val i = order[k]
            val parent = nodes[i].parent
            if (parent !in nodes.indices || spare[parent] <= 0 || demand[parent] <= 0) continue
            val surplus = spare[i] - demand[i]
            if (surplus > 0) demand[i] += transmit(i, surplus * demand[parent] / spare[parent])
        }
        // Transient cycles have no upstream direction. Retain native stress
        // and bearing drag until Create finishes propagating the new topology.
        return Result(extra, limited)
    }
}
