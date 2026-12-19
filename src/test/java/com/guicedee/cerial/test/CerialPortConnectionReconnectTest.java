// SPDX-License-Identifier: Apache-2.0
package com.guicedee.cerial.test;

import static com.fazecast.jSerialComm.SerialPort.LISTENING_EVENT_PORT_DISCONNECTED;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.fazecast.jSerialComm.SerialPort;
import com.fazecast.jSerialComm.SerialPortEvent;
import com.guicedee.cerial.CerialIdleMonitor;
import com.guicedee.cerial.CerialPortConnection;
import com.guicedee.cerial.SerialPortException;
import com.guicedee.cerial.enumerations.BaudRate;
import com.guicedee.cerial.enumerations.ComPortStatus;
import com.guicedee.cerial.implementations.DataSerialPortBytesListener;
import com.guicedee.cerial.implementations.DataSerialPortMessageListener;
import com.guicedee.cerial.test.support.TestableCerialPortConnection;
import com.guicedee.client.IGuiceContext;
import io.vertx.core.Handler;
import io.vertx.core.Vertx;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.MockedStatic;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith({MockitoExtension.class, StubSerialPortLookup.class})
class CerialPortConnectionReconnectTest {

    @Mock
    SerialPort mockPort;
    @Mock
    Vertx vertx;
    private MockedStatic<IGuiceContext> guice;

    @BeforeEach
    void stubTimerService() {
        guice = mockStatic(IGuiceContext.class);
        guice.when(() -> IGuiceContext.get(Vertx.class)).thenReturn(vertx);
    }

    @AfterEach
    void restoreTimerService() {
        guice.close();
    }

    @Test
    void duplicateReconnectRequestsShareOneTimerAndOpenThePortOnce() {
        var open = new AtomicBoolean();
        when(mockPort.isOpen()).thenAnswer(call -> open.get());
        when(mockPort.openPort()).thenAnswer(call -> {
            open.set(true);
            return true;
        });
        when(vertx.setTimer(eq(1_000L), any())).thenReturn(42L);
        var connection = connection(99);

        connection.triggerScheduleReconnect("initial request");
        connection.triggerScheduleReconnect("duplicate request");
        verify(mockPort, never()).openPort();
        var retry = ArgumentCaptor.<Handler<Long>>captor();
        verify(vertx).setTimer(eq(1_000L), retry.capture());
        retry.getValue().handle(42L);

        verify(mockPort).openPort();
        verifyNoMoreInteractions(vertx);
        assertTrue(open.get());
        assertEquals(ComPortStatus.Silent, connection.getComPortStatus());
    }

    @Test
    @DisplayName("A failed open uses the scheduled retry instead of reopening for every sender attempt")
    void failedOpenDoesNotCauseAnImmediateOpenBurst() {
        var connection = connection(97);
        when(mockPort.isOpen()).thenReturn(false);
        when(mockPort.openPort()).thenReturn(false);
        when(vertx.setTimer(anyLong(), any())).thenReturn(42L, 43L);

        try {
            connection.connect();
            for (int i = 0; i < 12; i++) {
                connection.connect();
            }

            verify(mockPort, times(1)).openPort();
            var retry = ArgumentCaptor.<Handler<Long>>captor();
            verify(vertx).setTimer(eq(1_000L), retry.capture());
            retry.getValue().handle(42L);

            verify(mockPort, times(2)).openPort();
            verify(vertx).setTimer(eq(2_000L), any());
            assertEquals(ComPortStatus.Missing, connection.getComPortStatus());
        } finally {
            connection.disconnect();
        }
    }

    @Test
    @DisplayName("Stopping a closed port cancels its pending reconnect")
    void disconnectCancelsPendingReconnect() {
        var connection = connection(96);
        when(mockPort.isOpen()).thenReturn(false);
        when(vertx.setTimer(eq(1_000L), any())).thenReturn(42L);

        connection.triggerScheduleReconnect("unit-test");
        var retry = ArgumentCaptor.<Handler<Long>>captor();
        verify(vertx).setTimer(eq(1_000L), retry.capture());
        connection.disconnect();

        verify(vertx).cancelTimer(42L);
        retry.getValue().handle(42L);
        verify(mockPort, never()).openPort();
    }

    @Test
    @DisplayName("Listeners: PORT_DISCONNECTED is treated as error and triggers onConnectError(Offline)")
    void testListenersTriggerErrorOnDisconnect() {
        // Given
        CerialPortConnection<?> connection = mock(CerialPortConnection.class);
        SerialPort sp = mock(SerialPort.class);
        DataSerialPortMessageListener msgListener =
                new DataSerialPortMessageListener(new char[] {'\n'}, sp, connection);
        DataSerialPortBytesListener bytesListener = new DataSerialPortBytesListener(new char[] {'\n'}, sp, connection);

        SerialPortEvent event = mock(SerialPortEvent.class);
        when(event.getEventType()).thenReturn(LISTENING_EVENT_PORT_DISCONNECTED);

        // When
        msgListener.serialEvent(event);
        bytesListener.serialEvent(event);

        // Then
        verify(connection, times(2)).onConnectError(any(SerialPortException.class), eq(ComPortStatus.Offline));
    }

    private TestableCerialPortConnection connection(int port) {
        return new TestableCerialPortConnection(port, BaudRate.$9600, 1)
                .setConnectionPort(mockPort)
                .setMonitor(mock(CerialIdleMonitor.class));
    }
}
