package org.axonframework.eventsourcing.eventstore;

import org.axonframework.eventsourcing.annotation.EventTag;

/**
 * Payload that the unloading probe loads through a throwaway class loader.
 */
public class Pr5387UnloadPayload {

    @EventTag
    private final String id;

    public Pr5387UnloadPayload() {
        this.id = "unload-1";
    }
}
