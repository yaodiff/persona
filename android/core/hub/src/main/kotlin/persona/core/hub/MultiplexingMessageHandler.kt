package persona.core.hub

import kotlinx.serialization.json.JsonObject

/**
 * Fans the socket's pre-decode inbound text hook out to several paired transports (phone tools and
 * the Android control channel). The first consumer that returns `true` owns the message and the
 * remaining consumers are skipped; a consumer that returns `false` declines it and the next one is
 * tried. Every consumer is invoked on the socket thread, so implementations must be cheap and
 * hand work to their own queues.
 *
 * The single `phoneMessageHandler` slot on [OkHttpHubConnection] is replaced with one instance of
 * this per pairing scope; consumers are added/removed with [add] / [remove].
 */
class MultiplexingMessageHandler(
    initial: List<(JsonObject) -> Boolean> = emptyList(),
) : (JsonObject) -> Boolean {
    private val consumers = java.util.concurrent.CopyOnWriteArrayList(initial)

    fun add(consumer: (JsonObject) -> Boolean): AutoCloseable {
        consumers.add(consumer)
        return AutoCloseable { remove(consumer) }
    }

    fun remove(consumer: (JsonObject) -> Boolean) {
        consumers.remove(consumer)
    }

    override fun invoke(message: JsonObject): Boolean {
        for (consumer in consumers) {
            val consumed = try {
                consumer(message)
            } catch (_: Throwable) {
                // One misbehaving transport must not swallow the others or kill the socket loop.
                false
            }
            if (consumed) return true
        }
        return false
    }
}
