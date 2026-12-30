package dev.mxd.engine.core

/** A container port as the engine reports it, and where the phone offers it. */
data class PublishedPort(val port: Int, val proto: String, val container: String) {
    /** Android doesn't let apps open ports below 1024, so 80 becomes 10080. */
    val phonePort: Int get() = if (port < 1024) port + 10000 else port
}

data class Forward(val proto: String, val bind: String, val phonePort: Int, val guestPort: Int) {
    val add get() = "hostfwd_add n0 $proto:$bind:$phonePort-10.0.2.15:$guestPort"
    val remove get() = "hostfwd_remove n0 $proto:$bind:$phonePort"
}

object PortPlan {
    fun wanted(ports: List<PublishedPort>, share: Boolean): Set<Forward> {
        val bind = if (share) "0.0.0.0" else "127.0.0.1"
        val taken = mutableSetOf("tcp" to QemuCommand.API_PORT)
        // Real port numbers win over moved ones, so 10080 is never taken from a container that asked for it.
        return ports.sortedBy { it.port < 1024 }
            .filter { taken.add(it.proto to it.phonePort) }
            .mapTo(linkedSetOf()) { Forward(it.proto, bind, it.phonePort, it.port) }
    }

    /** Removals come first, because a bind change reuses the same port. */
    fun changes(active: Set<Forward>, wanted: Set<Forward>) = (active - wanted) to (wanted - active)
}
