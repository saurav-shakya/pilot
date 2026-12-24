package space.plany.pilot.core

/** An action could not be carried out. The message goes back to the model so it can adapt. */
class ActionError(message: String) : Exception(message)

/** The user pressed Stop. */
class Stopped : Exception("Stopped")

/** The device. Coordinates are in the space of the last [observe]d [Screen]. */
interface Phone {
    fun observe(withImage: Boolean): Screen
    /** Waits for the UI to stop changing. */
    fun settle()
    fun tap(e: Element)
    fun longPress(e: Element)
    fun tapAt(x: Int, y: Int)
    fun type(e: Element, text: String, submit: Boolean)
    fun swipe(x1: Int, y1: Int, x2: Int, y2: Int)
    fun press(key: String)
    fun openApp(name: String)
    fun pause(seconds: Int)
}

/** The human in the loop. Both calls block until the user responds. */
interface User {
    /** What the agent is busy with right now. */
    fun status(text: String)
    /** An action it is taking, for the task's log. */
    fun acting(text: String) = status(text)
    fun confirm(action: String): Boolean
    /** Null if the user dismissed the question. With [canReply] false they can only say they're done, and the answer is empty. */
    fun ask(question: String, canReply: Boolean = true): String?
}
