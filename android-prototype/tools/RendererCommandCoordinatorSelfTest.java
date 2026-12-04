package org.shramko.goggleslink.probe;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/** Fake renderer commands exercise ordering; no Android runtime or goggles required. */
public final class RendererCommandCoordinatorSelfTest {
    private static final String ADDRESS = "goggles";
    private static int passed;

    private static void check(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }

    private static void await(CountDownLatch latch, String label) throws InterruptedException {
        check(latch.await(3, TimeUnit.SECONDS), "Timed out: " + label);
    }

    private static void pass(String name) {
        passed++;
        System.out.println("PASS " + name);
    }

    private static final class Worker {
        final AtomicReference<Throwable> failure = new AtomicReference<>();
        final Thread thread;

        Worker(RendererCommandCoordinator.Command command) {
            thread = new Thread(() -> {
                try { command.run(); }
                catch (Throwable error) { failure.set(error); }
            });
            thread.setDaemon(true);
            thread.start();
        }

        void finish() throws InterruptedException {
            thread.join(4000);
            check(!thread.isAlive(), "Worker did not finish");
            if (failure.get() != null) throw new AssertionError("Worker failed", failure.get());
        }
    }

    private static void lateStop() throws Exception {
        RendererCommandCoordinator coordinator = new RendererCommandCoordinator();
        Object oldOwner = new Object(), newOwner = new Object();
        List<String> commands = new ArrayList<>();
        check(coordinator.start(ADDRESS, oldOwner, () -> true, () -> commands.add("old-start")), "Old start failed");
        check(coordinator.start(ADDRESS, newOwner, () -> true, () -> commands.add("new-start")), "New start failed");
        check(!coordinator.stop(ADDRESS, oldOwner, () -> commands.add("old-stop")), "Stale stop was accepted");
        check(coordinator.stop(ADDRESS, newOwner, () -> commands.add("new-stop")), "Current stop was lost");
        check(!coordinator.stop(ADDRESS, newOwner, () -> commands.add("duplicate-stop")), "Duplicate stop was accepted");
        check(commands.equals(List.of("old-start", "new-start", "new-stop")), "Late stop affected newer session");
        pass("late cleanup cannot stop a newer owner; stop is idempotent");
    }

    private static void cancelledWaitingStart() throws Exception {
        RendererCommandCoordinator coordinator = new RendererCommandCoordinator();
        Object currentOwner = new Object(), cancelledOwner = new Object();
        CountDownLatch commandEntered = new CountDownLatch(1), release = new CountDownLatch(1);
        CountDownLatch submitted = new CountDownLatch(1);
        AtomicBoolean active = new AtomicBoolean(true), result = new AtomicBoolean(true);
        AtomicInteger cancelledCommands = new AtomicInteger();
        Worker current = new Worker(() -> coordinator.start(ADDRESS, currentOwner, () -> true, () -> {
            commandEntered.countDown();
            await(release, "current command release");
        }));
        await(commandEntered, "current command entered");
        Worker cancelled = new Worker(() -> {
            submitted.countDown();
            result.set(coordinator.start(ADDRESS, cancelledOwner, active::get,
                    cancelledCommands::incrementAndGet));
        });
        await(submitted, "cancelled start submitted");
        active.set(false);
        release.countDown();
        current.finish();
        cancelled.finish();
        check(!result.get() && cancelledCommands.get() == 0, "Cancelled waiting start executed");
        check(!coordinator.stop(ADDRESS, cancelledOwner, () -> {}), "Cancelled start took ownership");
        check(coordinator.stop(ADDRESS, currentOwner, () -> {}), "Current ownership was lost");
        pass("cancellation is rechecked after waiting for another renderer command");
    }

    private static void overlappingReplacement() throws Exception {
        RendererCommandCoordinator coordinator = new RendererCommandCoordinator();
        Object oldOwner = new Object(), newOwner = new Object();
        AtomicBoolean oldActive = new AtomicBoolean(true), oldResult = new AtomicBoolean(true);
        CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1);
        CountDownLatch replacementSubmitted = new CountDownLatch(1), stopSubmitted = new CountDownLatch(1);
        AtomicInteger executing = new AtomicInteger(), maximum = new AtomicInteger();
        List<String> commands = Collections.synchronizedList(new ArrayList<>());
        Worker old = new Worker(() -> oldResult.set(coordinator.start(ADDRESS, oldOwner, oldActive::get, () -> {
            maximum.accumulateAndGet(executing.incrementAndGet(), Math::max);
            commands.add("old-start");
            entered.countDown();
            await(release, "old start release");
            commands.add("old-finished");
            executing.decrementAndGet();
        })));
        await(entered, "old start entered");
        oldActive.set(false);
        Worker replacement = new Worker(() -> {
            replacementSubmitted.countDown();
            check(coordinator.start(ADDRESS, newOwner, () -> true, () -> {
                maximum.accumulateAndGet(executing.incrementAndGet(), Math::max);
                commands.add("new-start");
                executing.decrementAndGet();
            }), "Replacement did not start");
        });
        Worker cleanup = new Worker(() -> {
            stopSubmitted.countDown();
            coordinator.stop(ADDRESS, oldOwner, () -> {
                maximum.accumulateAndGet(executing.incrementAndGet(), Math::max);
                commands.add("old-stop");
                executing.decrementAndGet();
            });
        });
        await(replacementSubmitted, "replacement submitted");
        await(stopSubmitted, "cleanup submitted");
        release.countDown();
        old.finish();
        replacement.finish();
        cleanup.finish();
        check(!oldResult.get(), "Cancelled in-flight start reported an active session");
        check(maximum.get() == 1, "Renderer commands overlapped");
        int stop = commands.indexOf("old-stop"), start = commands.indexOf("new-start");
        check(start >= 0 && (stop < 0 || stop < start), "Old cleanup ran after replacement start");
        check(coordinator.stop(ADDRESS, newOwner, () -> {}), "Replacement lost ownership");
        pass("in-flight start, concurrent cleanup and replacement preserve the newest session");
    }

    private static void separateRenderers() throws Exception {
        RendererCommandCoordinator coordinator = new RendererCommandCoordinator();
        CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1), otherDone = new CountDownLatch(1);
        Worker held = new Worker(() -> coordinator.start("first", new Object(), () -> true, () -> {
            entered.countDown();
            await(release, "first renderer release");
        }));
        await(entered, "first renderer entered");
        Worker other = new Worker(() -> coordinator.start("second", new Object(), () -> true, otherDone::countDown));
        try { await(otherDone, "independent renderer"); }
        finally { release.countDown(); }
        held.finish();
        other.finish();
        pass("a blocked renderer does not hold a global network lock");
    }

    private static void failedCommands() throws Exception {
        RendererCommandCoordinator coordinator = new RendererCommandCoordinator();
        Object owner = new Object();
        AtomicInteger stops = new AtomicInteger();
        try {
            coordinator.start(ADDRESS, owner, () -> true, () -> { throw new IllegalStateException("partial start"); });
            throw new AssertionError("Start failure was swallowed");
        } catch (IllegalStateException expected) { }
        check(coordinator.stop(ADDRESS, owner, stops::incrementAndGet), "Failed start could not be cleaned up");
        check(stops.get() == 1, "Cleanup command missing");
        coordinator.start(ADDRESS, owner, () -> true, () -> {});
        try {
            coordinator.stop(ADDRESS, owner, () -> { throw new IllegalStateException("stop failed"); });
            throw new AssertionError("Stop failure was swallowed");
        } catch (IllegalStateException expected) { }
        check(!coordinator.stop(ADDRESS, owner, () -> {}), "Failed stop retained stale ownership");
        Object replacement = new Object();
        check(coordinator.start(ADDRESS, replacement, () -> true, () -> {}), "Failure blocked a replacement");
        pass("partial start remains cleanable and command failures release the lock");
    }

    public static void main(String[] args) throws Exception {
        lateStop();
        cancelledWaitingStart();
        overlappingReplacement();
        separateRenderers();
        failedCommands();
        System.out.println("Renderer command coordinator: " + passed + " checks passed");
    }
}
