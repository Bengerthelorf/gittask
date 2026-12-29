package io.gittask.app.model

enum class Side { TARGET, SOURCE }

data class Conflict(
    val base: Task?,
    val target: Task?,
    val source: Task?,
    // When only one field conflicts, preserve the other side's unrelated changes
    // whichever version the user picks. The UI previews these exact two outcomes.
    val keepTarget: Task? = target,
    val takeSource: Task? = source,
) {
    val id get() = (source ?: checkNotNull(target)).id
}

class MergePlan internal constructor(
    private val repository: Repository,
    val source: Branch,
    val target: Branch,
    val automatic: List<Change>,
    val conflicts: List<Conflict>,
    val upToDate: Boolean,
) {
    fun changes(choices: Map<String, Side>): List<Change> = automatic + conflicts.mapNotNull { conflict ->
        val chosen = when (choices.getValue(conflict.id)) {
            Side.TARGET -> conflict.keepTarget
            Side.SOURCE -> conflict.takeSource
        }
        if (chosen.matches(conflict.target)) null else Change(conflict.target, chosen)
    }

    fun apply(choices: Map<String, Side>, now: Long = System.currentTimeMillis()): Repository {
        require(!upToDate && conflicts.all { it.id in choices })
        val result = changes(choices).map { it.copy(after = it.after?.copy(updatedAt = now)) }
        // A deliberate "keep all" is still a merge. Record ancestry to avoid re-prompting.
        return repository.append(target, result, now, source)
    }
}

private fun Task?.matches(other: Task?) = if (this == null) other == null else sameContent(other)

fun Repository.planMerge(source: Branch, target: Branch): MergePlan {
    require(source != target && source in branches && target in branches)
    val targetHistory = reachable(target.head)
    val upToDate = source.head in targetHistory
    val common = reachable(source.head).intersect(targetHistory)
    // All ancestors of a common commit are common. Keep only the maximal common
    // commits, so criss-cross merges with inconsistent bases require a decision.
    val bases = common.toMutableSet()
    for (id in common) {
        val commit = byId.getValue(id)
        commit.parent?.let { bases.remove(it) }
        commit.merged?.let { bases.remove(it) }
    }
    val snapshots = bases.map(::snapshot)
    val ancestor = snapshots.firstOrNull().orEmpty()
    val incoming = tasks(source)
    val current = tasks(target)
    val automatic = mutableListOf<Change>()
    val conflicts = mutableListOf<Conflict>()
    for (id in incoming.keys + current.keys) {
        val base = ancestor[id]
        val from = incoming[id]
        val here = current[id]
        when {
            from.matches(here) -> continue
            snapshots.any { !it[id].matches(base) } -> conflicts += Conflict(null, here, from)
            from.matches(base) -> continue
            here.matches(base) -> automatic += Change(here, from)
            base == null || from == null || here == null -> conflicts += Conflict(base, here, from)
            else -> {
                var conflict = false
                fun <T> reconcile(old: T, left: T, right: T, side: Side): T = when {
                    left == right || old == right -> left
                    old == left -> right
                    else -> {
                        conflict = true
                        if (side == Side.TARGET) left else right
                    }
                }
                fun candidate(side: Side) = here.copy(
                    title = reconcile(base.title, here.title, from.title, side),
                    description = reconcile(base.description, here.description, from.description, side),
                    status = reconcile(base.status, here.status, from.status, side),
                )
                val resolved = candidate(Side.TARGET)
                if (conflict) conflicts += Conflict(base, here, from, resolved, candidate(Side.SOURCE))
                else if (!resolved.matches(here)) automatic += Change(here, resolved)
            }
        }
    }
    return MergePlan(this, source, target, automatic, conflicts, upToDate)
}
