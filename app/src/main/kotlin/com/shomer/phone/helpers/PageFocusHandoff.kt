package com.shomer.phone.helpers

/** A dialog may dismiss before its owning Activity window is ready to focus the selected page. */
internal class PageFocusHandoff {
    data class State(val page: Int, val navigation: Long, val searchSession: Long, val searchOpen: Boolean)
    class Request(val state: State, val focus: () -> Unit)

    var current: Request? = null
        private set

    fun schedule(state: State, focus: () -> Unit): Request = Request(state, focus).also { current = it }

    fun cancel() { current = null }

    fun take(request: Request, state: State, windowFocused: Boolean): (() -> Unit)? {
        if (current !== request) return null
        if (request.state != state) {
            cancel()
            return null
        }
        if (!windowFocused) return null
        cancel()
        return request.focus
    }
}
