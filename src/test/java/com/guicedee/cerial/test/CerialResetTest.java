// SPDX-License-Identifier: Apache-2.0
package com.guicedee.cerial.test;

import static com.fazecast.jSerialComm.SerialPort.LISTENING_EVENT_DATA_RECEIVED;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fazecast.jSerialComm.SerialPort;
import com.fazecast.jSerialComm.SerialPortDataListener;
import com.fazecast.jSerialComm.SerialPortEvent;
import com.google.inject.Key;
import com.google.inject.name.Names;
import com.guicedee.cerial.CerialConnectionRegistry;
import com.guicedee.cerial.CerialPortConnection;
import com.guicedee.cerial.enumerations.ComPortStatus;
import com.guicedee.client.IGuiceContext;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

/**
 * Same-process destroy and re-initialise coverage for the Cerial serial adapter.
 *
 * <p>No physical serial hardware is available to this suite, so the native port is replaced by an
 * in-memory loopback fake behind jSerialComm's {@link SerialPort} type. The lifecycle owned by Cerial
 * (Guice bindings, the connection registry, idle and reconnect timers, data listeners, shutdown
 * hooks and port closing) runs for real. Real pseudo-terminal exchanges are covered by the packaged
 * fixture under {@code tools/lifecycle-reset/cerial}; physical hardware remains a fixture gap.
 */
@ExtendWith(StubSerialPortLookup.class)
class CerialResetTest {
    private static final byte[] FRAME = "PING\n".getBytes(java.nio.charset.StandardCharsets.UTF_8);

    @Test
    void resetClosesOwnedPortsAndPreservesCallerOwnedPort() throws Exception {
        var context = IGuiceContext.instance();
        IGuiceContext.registerModule(CerialResetTest.class);
        var callerPort = new LoopbackPort();
        callerPort.open.set(true);
        try {
            // Cycle A
            var first = context.inject();
            context.getLoadingFinished().toCompletionStage().toCompletableFuture().get(20, TimeUnit.SECONDS);
            var a = binding(first, 41);
            var fakeA = new LoopbackPort();
            var receivedA = new LinkedBlockingQueue<byte[]>();
            a.setConnectionPort(fakeA.port);
            a.setComPortRead((data, ignored) -> receivedA.offer(data));
            var unusedA = binding(first, 43);
            var unusedPort = new LoopbackPort();
            unusedA.setConnectionPort(unusedPort.port);
            assertTrue(CerialConnectionRegistry.getActiveConnections().containsAll(java.util.List.of(a, unusedA)));

            a.connect();
            assertTrue(fakeA.open.get(), "Cycle A must open its port");
            assertEquals(ComPortStatus.Silent, a.getComPortStatus());
            assertTrue(a.getMonitor().getTimerId() != -1L, "The idle monitor must be running");
            a.write("PING");
            assertArrayEquals(FRAME, receivedA.poll(10, TimeUnit.SECONDS));
            assertNull(receivedA.poll(500, TimeUnit.MILLISECONDS), "Exactly one receive callback per frame");
            assertEquals(1, fakeA.listeners.get(), "Exactly one data listener on the port");

            // A caller holding the device blocks a connection; destroy must cancel the scheduled retry.
            var blockedPort = new LoopbackPort();
            blockedPort.refuseOpen.set(true);
            var blocked = binding(first, 44);
            blocked.setConnectionPort(blockedPort.port);
            blocked.connect();
            verify(blockedPort.port, times(1)).openPort();

            context.destroy();
            assertFalse(fakeA.open.get(), "Destroy must close the owned port");
            verify(fakeA.port, times(1)).closePort();
            verify(fakeA.port, atLeastOnce()).removeDataListener();
            assertEquals(0, fakeA.listeners.get());
            assertEquals(-1L, a.getMonitor().getTimerId(), "The idle timer must be cancelled");
            assertEquals(ComPortStatus.Offline, a.getComPortStatus());
            verify(unusedPort.port, never()).openPort();
            assertTrue(CerialConnectionRegistry.getActiveConnections().isEmpty());
            Thread.sleep(1300);
            verify(blockedPort.port, times(1)).openPort();
            assertTrue(callerPort.open.get());
            verify(callerPort.port, never()).closePort();

            // The destroyed handle cannot be reopened.
            a.connect();
            verify(fakeA.port, times(1)).openPort();
            assertFalse(fakeA.open.get());

            // Cycle B: a different port number on a new injector
            var second = context.inject();
            context.getLoadingFinished().toCompletionStage().toCompletableFuture().get(20, TimeUnit.SECONDS);
            assertNotSame(first, second);
            var b = binding(second, 42);
            assertNotSame(a, b);
            assertEquals(42, b.getComPort());
            var fakeB = new LoopbackPort();
            var receivedB = new LinkedBlockingQueue<byte[]>();
            b.setConnectionPort(fakeB.port);
            b.setComPortRead((data, ignored) -> receivedB.offer(data));
            assertEquals(java.util.Set.of(b), CerialConnectionRegistry.getActiveConnections());
            b.connect();
            b.write("PING");
            assertArrayEquals(FRAME, receivedB.poll(10, TimeUnit.SECONDS));
            assertNull(receivedB.poll(500, TimeUnit.MILLISECONDS));
            assertNull(receivedA.poll(200, TimeUnit.MILLISECONDS), "Cycle A's callback must not see cycle B traffic");
            assertEquals(1, fakeB.listeners.get());
            verify(fakeA.port, times(1)).openPort();

            context.destroy();
            assertFalse(fakeB.open.get());
            verify(fakeB.port, times(1)).closePort();
            assertEquals(-1L, b.getMonitor().getTimerId());
            assertTrue(CerialConnectionRegistry.getActiveConnections().isEmpty());
            assertTrue(callerPort.open.get(), "The caller-owned port must stay open through both resets");
            verify(callerPort.port, never()).closePort();
        } finally {
            context.destroy();
        }
    }

    private static CerialPortConnection<?> binding(com.google.inject.Injector injector, int number) {
        return (CerialPortConnection<?>) injector.getInstance(Key.get(CerialPortConnection.class,
                Names.named(String.valueOf(number))));
    }

    /** A loopback in-memory stand-in for a native serial port: written bytes are delivered back as received data. */
    private static final class LoopbackPort {
        final SerialPort port = mock(SerialPort.class);
        final AtomicBoolean open = new AtomicBoolean();
        final AtomicBoolean refuseOpen = new AtomicBoolean();
        final java.util.concurrent.atomic.AtomicInteger listeners = new java.util.concurrent.atomic.AtomicInteger();
        final AtomicReference<SerialPortDataListener> listener = new AtomicReference<>();

        LoopbackPort() {
            when(port.isOpen()).thenAnswer(ignored -> open.get());
            when(port.openPort()).thenAnswer(ignored -> {
                if (refuseOpen.get()) return false;
                open.set(true);
                return true;
            });
            when(port.closePort()).thenAnswer(ignored -> {
                open.set(false);
                return true;
            });
            when(port.addDataListener(any())).thenAnswer(invocation -> {
                listener.set(invocation.getArgument(0));
                listeners.incrementAndGet();
                return true;
            });
            doAnswer(ignored -> {
                if (listener.getAndSet(null) != null) listeners.decrementAndGet();
                return null;
            }).when(port).removeDataListener();
            when(port.writeBytes(any(), anyInt())).thenAnswer(invocation -> {
                byte[] bytes = invocation.getArgument(0);
                int length = invocation.getArgument(1);
                var event = mock(SerialPortEvent.class);
                when(event.getEventType()).thenReturn(LISTENING_EVENT_DATA_RECEIVED);
                when(event.getReceivedData()).thenReturn(java.util.Arrays.copyOf(bytes, length));
                var current = listener.get();
                if (current != null) current.serialEvent(event);
                return length;
            });
        }
    }
}
