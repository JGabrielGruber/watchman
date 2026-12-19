package dev.watchman.protocol

object WatchmanPaths {
    const val PROTOCOL_VERSION = 1

    const val SIGNAL_MESSAGE = "/watchman/v1/signal/event"
    const val BATTERY_STATE_DATA = "/watchman/v1/state/battery"
    const val PING_MESSAGE = "/watchman/v1/ping"
    const val ACK_MESSAGE = "/watchman/v1/ack"
}
