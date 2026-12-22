package com.simperium.client

import org.json.JSONObject

// No remote change starts from this version.
private const val REFUSING_VERSION = -1

/**
 * Makes Simperium refuse the remote change it is about to merge into this object, for a listener of
 * [Bucket.OnBeforeUpdateObjectListener]: a listener can't cancel the change, and Simperium would store the object, its
 * ghost and the change's version. It only applies a change to a ghost of the version the change starts from, and stores
 * nothing otherwise. The ghost is replaced in this copy of the object alone. It is in Simperium's package because
 * setGhost() is protected.
 */
fun Syncable.refuseRemoteChange() {
    setGhost(Ghost(simperiumKey, REFUSING_VERSION, JSONObject()))
}
