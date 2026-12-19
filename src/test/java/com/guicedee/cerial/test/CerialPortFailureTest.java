// SPDX-License-Identifier: Apache-2.0
package com.guicedee.cerial.test;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fazecast.jSerialComm.SerialPort;
import com.guicedee.cerial.CerialConnectionRegistry;
import com.guicedee.cerial.CerialIdleMonitor;
import com.guicedee.cerial.CerialPortConnection;
import com.guicedee.cerial.enumerations.ComPortStatus;
import com.guicedee.cerial.implementations.CerialTracing;
import com.guicedee.client.IGuiceContext;
import io.vertx.core.Handler;
import io.vertx.core.Vertx;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class CerialPortFailureTest {
    @Test
    void writesUtf8WithOneTerminatorAndSkipsEmptyOrClosedWrites() {
        var port = mock(SerialPort.class);
        var connection = new CerialPortConnection<>().setComPort(50).setConnectionPort(port);
        when(port.isOpen()).thenReturn(true);
        try (var tracing = mockStatic(CerialTracing.class)) {
            tracing.when(CerialTracing::isAvailable).thenReturn(false);
            connection.write("caf\u00e9");
            connection.write("READY\n");
            connection.write("");
            connection.write(null);
            when(port.isOpen()).thenReturn(false);
            connection.write("closed");
        }

        byte[] expected = "caf\u00e9\n".getBytes(UTF_8);
        var order = inOrder(port);
        order.verify(port).writeBytes(expected, expected.length);
        order.verify(port).writeBytes("READY\n".getBytes(UTF_8), 6);
        verify(port, times(2)).writeBytes(any(byte[].class), anyInt());
    }

    @Test
    void writeFailureNotifiesCallerAndExplicitStopCancelsRetry() {
        var port = mock(SerialPort.class);
        var monitor = mock(CerialIdleMonitor.class);
        var vertx = mock(Vertx.class);
        var open = new AtomicBoolean(true);
        var failure = new IllegalStateException("port write failed");
        var errors = new ArrayList<PortError>();
        when(port.isOpen()).thenAnswer(call -> open.get());
        when(port.closePort()).thenAnswer(call -> open.getAndSet(false));
        when(port.writeBytes(any(byte[].class), anyInt())).thenThrow(failure);
        when(vertx.setTimer(eq(1_000L), any())).thenReturn(42L);
        var connection = new CerialPortConnection<>().setComPort(51).setConnectionPort(port).setMonitor(monitor);
        connection.setComPortError((error, source, status) -> errors.add(new PortError(error, source, status)));

        try (var guice = mockStatic(IGuiceContext.class); var tracing = mockStatic(CerialTracing.class)) {
            guice.when(() -> IGuiceContext.get(Vertx.class)).thenReturn(vertx);
            tracing.when(CerialTracing::isAvailable).thenReturn(false);

            connection.write("PING");

            assertEquals(List.of(new PortError(failure, connection, ComPortStatus.GeneralException)), errors);
            assertFalse(open.get());
            assertEquals(ComPortStatus.Offline, connection.getComPortStatus());
            verify(monitor).end();
            var retry = ArgumentCaptor.<Handler<Long>>captor();
            verify(vertx).setTimer(eq(1_000L), retry.capture());

            connection.disconnect();
            verify(vertx).cancelTimer(42L);
            retry.getValue().handle(42L);
            verify(port, never()).openPort();
        }
    }

    @Test
    void shutdownUnregistersAndAttemptsCloseEvenAfterCleanupFailures() {
        var port = mock(SerialPort.class);
        var monitor = mock(CerialIdleMonitor.class);
        when(port.isOpen()).thenReturn(true);
        doThrow(new IllegalStateException("timer cleanup failed")).when(monitor).end();
        doThrow(new IllegalStateException("listener cleanup failed")).when(port).removeDataListener();
        when(port.closePort()).thenThrow(new IllegalStateException("port close failed"));
        var connection = new CerialPortConnection<>().setComPort(52).setConnectionPort(port).setMonitor(monitor);
        connection.setComPortStatus(ComPortStatus.Running);
        CerialConnectionRegistry.register(connection);
        try {
            assertDoesNotThrow(connection::onDestroy);

            var order = inOrder(monitor, port);
            order.verify(monitor).end();
            order.verify(port).removeDataListener();
            order.verify(port).closePort();
            assertEquals(ComPortStatus.Offline, connection.getComPortStatus());
            assertFalse(CerialConnectionRegistry.getActiveConnections().contains(connection));
        } finally {
            CerialConnectionRegistry.unregister(connection);
        }
    }

    private record PortError(Throwable cause, CerialPortConnection<?> connection, ComPortStatus status) {}
}
