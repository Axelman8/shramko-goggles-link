package org.shramko.goggleslink.probe;

import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BooleanSupplier;

/** Serializes renderer commands across services. Call only from background workers. */
final class RendererCommandCoordinator {
    @FunctionalInterface
    interface Command {
        void run() throws Exception;
    }

    private static final class Renderer {
        Object owner;
    }

    // Keep an address's lock while a worker may still be waiting for it. No sockets
    // or target objects are stored; removing a lock could permit concurrent commands.
    private final ConcurrentHashMap<String, Renderer> renderers = new ConcurrentHashMap<>();

    boolean start(String address, Object owner, BooleanSupplier active, Command command) throws Exception {
        Objects.requireNonNull(address);
        Objects.requireNonNull(owner);
        Objects.requireNonNull(active);
        Objects.requireNonNull(command);
        Renderer renderer = renderers.computeIfAbsent(address, ignored -> new Renderer());
        synchronized (renderer) {
            // Recheck after waiting: a superseded service must not start late.
            if (!active.getAsBoolean()) return false;
            renderer.owner = owner;
            // Keep ownership on failure so cleanup can stop a partially started stream.
            command.run();
            return active.getAsBoolean();
        }
    }

    boolean stop(String address, Object owner, Command command) throws Exception {
        Objects.requireNonNull(address);
        Objects.requireNonNull(owner);
        Objects.requireNonNull(command);
        Renderer renderer = renderers.get(address);
        if (renderer == null) return false;
        synchronized (renderer) {
            if (renderer.owner != owner) return false;
            try {
                command.run();
            } finally {
                renderer.owner = null;
            }
            return true;
        }
    }
}
