// SPDX-License-Identifier: Apache-2.0
package com.guicedee.cerial.test;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.guicedee.cerial.CerialIdleMonitor;
import com.guicedee.cerial.CerialPortConnection;
import com.guicedee.cerial.enumerations.ComPortStatus;
import com.guicedee.client.IGuiceContext;
import io.vertx.core.Handler;
import io.vertx.core.Vertx;
import java.time.LocalDateTime;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class CerialIdleMonitorTest {
    @Test
    void idleTimerPreservesActiveAndOfflinePortsAndMarksAnIdlePortSilent() {
        var vertx = mock(Vertx.class);
        var connection = new CerialPortConnection<>().setComPort(48);
        var monitor = new CerialIdleMonitor(connection, 2, 10, 120);
        try (var guice = mockStatic(IGuiceContext.class)) {
            guice.when(() -> IGuiceContext.get(Vertx.class)).thenReturn(vertx);
            when(vertx.setPeriodic(eq(10_000L), any())).thenReturn(42L);

            monitor.begin();
            monitor.begin();
            var callback = ArgumentCaptor.<Handler<Long>>captor();
            verify(vertx).setPeriodic(eq(10_000L), callback.capture());
            assertEquals(42L, monitor.getTimerId());

            connection.setLastMessageTime(LocalDateTime.now().minusHours(1));
            callback.getValue().handle(42L);
            assertEquals(ComPortStatus.Offline, connection.getComPortStatus());

            connection.setComPortStatus(ComPortStatus.Running);
            connection.setLastMessageTime(LocalDateTime.now());
            callback.getValue().handle(42L);
            assertEquals(ComPortStatus.Running, connection.getComPortStatus());

            connection.setLastMessageTime(LocalDateTime.now().minusHours(1));
            callback.getValue().handle(42L);
            assertEquals(ComPortStatus.Silent, connection.getComPortStatus());

            connection.setComPortStatus(ComPortStatus.Running);
            connection.setLastMessageTime(null);
            callback.getValue().handle(42L);
            assertEquals(ComPortStatus.Silent, connection.getComPortStatus());

            monitor.end();
            monitor.end();
            verify(vertx).cancelTimer(42L);
            assertEquals(-1L, monitor.getTimerId());
        }
    }

    @Test
    void cancellationFailureDoesNotPreventRestart() {
        var vertx = mock(Vertx.class);
        var monitor = new CerialIdleMonitor(new CerialPortConnection<>().setComPort(49));
        try (var guice = mockStatic(IGuiceContext.class)) {
            guice.when(() -> IGuiceContext.get(Vertx.class)).thenReturn(vertx);
            when(vertx.setPeriodic(eq(10_000L), any())).thenReturn(41L, 42L);
            when(vertx.cancelTimer(41L)).thenThrow(new IllegalStateException("timer service stopped"));
            monitor.begin();

            assertDoesNotThrow(monitor::end);
            assertEquals(-1L, monitor.getTimerId());

            monitor.begin();
            assertEquals(42L, monitor.getTimerId());
            monitor.end();
            verify(vertx).cancelTimer(42L);
        }
    }
}
