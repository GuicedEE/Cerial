// SPDX-License-Identifier: Apache-2.0
package com.guicedee.cerial.test;

import static com.fazecast.jSerialComm.SerialPort.LISTENING_EVENT_BREAK_INTERRUPT;
import static com.fazecast.jSerialComm.SerialPort.LISTENING_EVENT_DATA_RECEIVED;
import static com.fazecast.jSerialComm.SerialPort.LISTENING_EVENT_FIRMWARE_OVERRUN_ERROR;
import static com.fazecast.jSerialComm.SerialPort.LISTENING_EVENT_FRAMING_ERROR;
import static com.fazecast.jSerialComm.SerialPort.LISTENING_EVENT_PARITY_ERROR;
import static com.fazecast.jSerialComm.SerialPort.LISTENING_EVENT_PORT_DISCONNECTED;
import static com.fazecast.jSerialComm.SerialPort.LISTENING_EVENT_SOFTWARE_OVERRUN_ERROR;
import static com.guicedee.cerial.enumerations.ComPortStatus.GeneralException;
import static com.guicedee.cerial.enumerations.ComPortStatus.Offline;
import static java.nio.charset.StandardCharsets.US_ASCII;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fazecast.jSerialComm.SerialPort;
import com.fazecast.jSerialComm.SerialPortDataListener;
import com.fazecast.jSerialComm.SerialPortEvent;
import com.guicedee.cerial.CerialPortConnection;
import com.guicedee.cerial.SerialPortException;
import com.guicedee.cerial.enumerations.ComPortStatus;
import com.guicedee.cerial.implementations.CerialTracing;
import com.guicedee.cerial.implementations.DataSerialPortBytesListener;
import com.guicedee.cerial.implementations.DataSerialPortMessageListener;
import com.guicedee.client.IGuiceContext;
import com.guicedee.client.scopes.CallScopeProperties;
import com.guicedee.client.scopes.CallScopeSource;
import com.guicedee.client.scopes.CallScoper;
import io.vertx.core.Future;
import io.vertx.core.Vertx;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.ArgumentCaptor;
import org.mockito.ArgumentMatchers;
import org.mockito.MockedStatic;

class CerialReceiveTest {
    @Test
    void delimiterFramesSpanChunksAndIgnorePadding() {
        try (var receiver = new Receiver()) {
            var listener = receiver.bytesListener();
            receiver.receive(listener, "A\0B");
            assertEquals("AB", listener.getBuffer().toString());
            verifyNoInteractions(receiver.vertx);

            receiver.receive(listener, "\nCD\nE");

            assertEquals(List.of(new Frame("AB\n", receiver.port), new Frame("CD\n", receiver.port)),
                    receiver.frames);
            assertEquals("E", listener.getBuffer().toString());
        }
    }

    @Test
    void matchingPatternTakesPriorityOverDelimiterInAllMode() {
        try (var receiver = new Receiver()) {
            var listener = receiver.bytesListener();
            listener.setMode(DataSerialPortBytesListener.Mode.All);
            listener.setPatternMatch(Pattern.compile("[A-Z]{2}\\n"));
            receiver.receive(listener, "noiseA");
            verifyNoInteractions(receiver.vertx);

            receiver.receive(listener, "B\nCD\n");

            assertEquals(List.of(new Frame("AB\n", receiver.port), new Frame("CD\n", receiver.port)),
                    receiver.frames);
            assertTrue(listener.getBuffer().isEmpty());
        }
    }

    @Test
    void lengthModeEmitsAtTheLimitAndKeepsTheNextPartialFrame() {
        try (var receiver = new Receiver()) {
            var listener = receiver.bytesListener();
            listener.setMode(DataSerialPortBytesListener.Mode.Length);
            listener.setMaxBufferLength(3);
            receiver.receive(listener, "AB");
            verifyNoInteractions(receiver.vertx);

            receiver.receive(listener, "CDEFZ");

            assertEquals(List.of(new Frame("ABC", receiver.port), new Frame("DEF", receiver.port)),
                    receiver.frames);
            assertEquals("Z", listener.getBuffer().toString());
        }
    }

    @Test
    void framedMessagesSkipBlankInputAndDispatchWithSerialScope() {
        try (var receiver = new Receiver()) {
            var listener = new DataSerialPortMessageListener(new char[] {'\n'}, receiver.port, receiver.connection);
            listener.setComPortRead(receiver::record);
            receiver.receive(listener, " \r\n");
            verifyNoInteractions(receiver.vertx);

            receiver.receive(listener, "READ\n");

            assertEquals(List.of(new Frame("READ\n", receiver.port)), receiver.frames);
            assertEquals(CallScopeSource.SerialPort, receiver.properties.getSource());
            assertSame(receiver.port, receiver.properties.getProperties().get("ComPort"));
            assertSame(receiver.connection, receiver.properties.getProperties().get("CerialPortConnection"));
            verify(receiver.connection).setComPortStatus(ComPortStatus.Running);
            var order = inOrder(receiver.scope, receiver.connection);
            order.verify(receiver.scope).enter();
            order.verify(receiver.connection).setComPortStatus(ComPortStatus.Running);
            order.verify(receiver.scope).exit();
        }
    }

    @ParameterizedTest
    @MethodSource("serialErrors")
    void bothListenersReportSerialErrors(int eventType, ComPortStatus status, String message) {
        var port = mock(SerialPort.class);
        var event = new SerialPortEvent(port, eventType, new byte[0]);
        CerialPortConnection<?> bytesConnection = mock(CerialPortConnection.class);
        CerialPortConnection<?> messageConnection = mock(CerialPortConnection.class);
        var bytes = new DataSerialPortBytesListener(new char[] {'\n'}, port, bytesConnection);
        var messages = new DataSerialPortMessageListener(new char[] {'\n'}, port, messageConnection);

        bytes.serialEvent(event);
        messages.serialEvent(event);

        assertError(bytesConnection, status, message);
        assertError(messageConnection, status, message);
    }

    static Stream<Arguments> serialErrors() {
        return Stream.of(
                Arguments.of(LISTENING_EVENT_SOFTWARE_OVERRUN_ERROR, GeneralException, "Software Overrun Error"),
                Arguments.of(LISTENING_EVENT_PARITY_ERROR, GeneralException, "Software Parity Error"),
                Arguments.of(LISTENING_EVENT_FRAMING_ERROR, GeneralException, "Hardware Framing Error"),
                Arguments.of(LISTENING_EVENT_FIRMWARE_OVERRUN_ERROR, GeneralException, "Hardware Firmware Overrun Error"),
                Arguments.of(LISTENING_EVENT_BREAK_INTERRUPT, GeneralException, "Hardware Break Interrupt Error"),
                Arguments.of(LISTENING_EVENT_PORT_DISCONNECTED, Offline, "Port disconnected"));
    }

    private static void assertError(CerialPortConnection<?> connection, ComPortStatus status, String message) {
        var error = ArgumentCaptor.forClass(Throwable.class);
        verify(connection).onConnectError(error.capture(), eq(status));
        assertInstanceOf(SerialPortException.class, error.getValue());
        assertTrue(error.getValue().getMessage().startsWith(message + " - "));
    }

    private record Frame(String text, SerialPort port) {}

    private static final class Receiver implements AutoCloseable {
        private final SerialPort port = mock(SerialPort.class);
        private final Vertx vertx = mock(Vertx.class);
        private final CallScoper scope = mock(CallScoper.class);
        private final CallScopeProperties properties = new CallScopeProperties();
        private final CerialPortConnection<?> connection = mock(CerialPortConnection.class);
        private final List<Frame> frames = new ArrayList<>();
        private final MockedStatic<IGuiceContext> guice = mockStatic(IGuiceContext.class);
        private final MockedStatic<CerialTracing> tracing = mockStatic(CerialTracing.class);

        private Receiver() {
            when(connection.getComPortName()).thenReturn("test-receive-port");
            guice.when(() -> IGuiceContext.get(Vertx.class)).thenReturn(vertx);
            guice.when(() -> IGuiceContext.get(CallScoper.class)).thenReturn(scope);
            guice.when(() -> IGuiceContext.get(CallScopeProperties.class)).thenReturn(properties);
            tracing.when(CerialTracing::isAvailable).thenReturn(false);
            when(vertx.executeBlocking(ArgumentMatchers.<Callable<?>>any(), eq(false)))
                    .thenAnswer(call -> Future.succeededFuture(call.<Callable<?>>getArgument(0).call()));
        }

        private DataSerialPortBytesListener bytesListener() {
            var listener = new DataSerialPortBytesListener(new char[] {'\n'}, port, connection);
            listener.setComPortRead(this::record);
            return listener;
        }

        private void record(byte[] bytes, SerialPort serialPort) {
            frames.add(new Frame(new String(bytes, US_ASCII), serialPort));
        }

        private void receive(SerialPortDataListener listener, String chunk) {
            listener.serialEvent(new SerialPortEvent(port, LISTENING_EVENT_DATA_RECEIVED, chunk.getBytes(US_ASCII)));
        }

        @Override
        public void close() {
            tracing.close();
            guice.close();
        }
    }
}
