package com.shomer.phone.helpers

/** The display and positive button use the same detached list of exact numbers. */
internal class RecentBlockTargets private constructor(val numbers: List<String>) {
    fun eligible(isEmergency: (String) -> Boolean): List<String> = numbers.filterNot(isEmergency)

    companion object {
        fun capture(numbers: Iterable<String?>): RecentBlockTargets =
            RecentBlockTargets(numbers.filterNotNull().filter(String::isNotBlank).distinct())
    }
}
