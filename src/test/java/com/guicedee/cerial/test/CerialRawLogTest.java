// SPDX-License-Identifier: Apache-2.0
package com.guicedee.cerial.test;

import static com.fazecast.jSerialComm.SerialPort.LISTENING_EVENT_DATA_RECEIVED;
import static com.fazecast.jSerialComm.SerialPort.LISTENING_EVENT_PORT_DISCONNECTED;
import static java.nio.charset.StandardCharsets.US_ASCII;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fazecast.jSerialComm.SerialPort;
import com.fazecast.jSerialComm.SerialPortDataListener;
import com.fazecast.jSerialComm.SerialPortDataListenerWithExceptions;
import com.fazecast.jSerialComm.SerialPortEvent;
import com.fazecast.jSerialComm.SerialPortMessageListenerWithExceptions;
import com.fazecast.jSerialComm.SerialPortPacketListener;
import com.guicedee.cerial.CerialIdleMonitor;
import com.guicedee.cerial.CerialPortConnection;
import com.guicedee.cerial.enumerations.BaudRate;
import com.guicedee.cerial.implementations.CerialTracing;
import com.guicedee.cerial.implementations.DataSerialPortBytesListener;
import com.guicedee.cerial.implementations.DataSerialPortMessageListener;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HexFormat;
import java.util.List;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;

class CerialRawLogTest {
    private static final String RAW_LOGGING = "CERIAL_RAW_LOGGING_ENABLED";
    private String previousRawLogging;

    @BeforeEach
    void enableRawLogging() {
        previousRawLogging = System.setProperty(RAW_LOGGING, "true");
    }

    @AfterEach
    void restoreRawLogging() {
        if (previousRawLogging == null) {
            System.clearProperty(RAW_LOGGING);
        } else {
            System.setProperty(RAW_LOGGING, previousRawLogging);
        }
    }

    @Test
    @ExtendWith(StubSerialPortLookup.class)
    void disablingRawLoggingRegistersTheOriginalListener() {
        System.setProperty(RAW_LOGGING, "false");
        var connection = new CerialPortConnection<>(29, BaudRate.$9600);
        var port = mock(SerialPort.class);
        connection.setConnectionPort(port);
        connection.setMonitor(mock(CerialIdleMonitor.class));
        when(port.addDataListener(any())).thenReturn(true);

        connection.afterConnect();
        var registration = ArgumentCaptor.forClass(SerialPortDataListener.class);
        verify(port).addDataListener(registration.capture());
        assertSame(connection.getSerialPortMessageListener(), registration.getValue());
    }

    @Test
    @ExtendWith(StubSerialPortLookup.class)
    void logsUnterminatedBytesBeforeDeliveringTheCompletedMessage() throws Exception {
        var connection = new CerialPortConnection<>(29, BaudRate.$9600);
        var port = mock(SerialPort.class);
        connection.setConnectionPort(port);
        connection.setMonitor(mock(CerialIdleMonitor.class));
        @SuppressWarnings("unchecked")
        Consumer<byte[]> receive = mock(Consumer.class);
        connection.setSerialPortMessageListener(
                new DataSerialPortMessageListener(new char[] {'\n'}, port, connection) {
                    @Override
                    public void processReceivedBytes(byte[] bytes) {
                        receive.accept(bytes);
                    }
                });
        when(port.addDataListener(any())).thenReturn(true);

        connection.afterConnect();
        var registration = ArgumentCaptor.forClass(SerialPortDataListener.class);
        verify(port).addDataListener(registration.capture());
        var listener = registration.getValue();
        var rawLog = Path.of("cerial", "com_29_raw.log");
        int offset = Files.readString(rawLog).length();
        listener.serialEvent(new SerialPortEvent(port, LISTENING_EVENT_DATA_RECEIVED, "*UOL014#".getBytes(US_ASCII)));

        assertTrue(Files.readString(rawLog).substring(offset).contains("RX bytes=8 hex=2A 55 4F 4C 30 31 34 23"));
        verifyNoInteractions(receive);

        listener.serialEvent(new SerialPortEvent(port, LISTENING_EVENT_DATA_RECEIVED, new byte[] {'\r', '\n'}));
        assertTrue(Files.readString(rawLog).substring(offset).contains("RX bytes=2 hex=0D 0A"));
        verify(receive).accept("*UOL014#\r\n".getBytes(US_ASCII));
    }

    @Test
    @ExtendWith(StubSerialPortLookup.class)
    void reportsOverflowOnceAcrossChunksAndAgainAfterReset() throws Exception {
        var connection = new CerialPortConnection<>(45, BaudRate.$9600);
        var listener = new DataSerialPortBytesListener(new char[] {'\n'}, mock(SerialPort.class), connection);
        listener.setMaxBufferLength(3);
        listener.setAllowedChars(java.util.Set.of('A', 'B', 'C', 'D'));
        var file = Path.of("cerial", "COM45.log");
        int offset = Files.readString(file).length();
        listener.processReceivedBytes("ABCD".getBytes(US_ASCII));
        listener.processReceivedBytes("ABCD".getBytes(US_ASCII));
        assertEquals("BCD", listener.getBuffer().toString());
        // An invalid character resets the current frame.
        listener.processReceivedBytes("!DCBA".getBytes(US_ASCII));
        var warnings = Files.readString(file).substring(offset).lines()
                .filter(line -> line.contains("Buffer limit reached")).toList();
        assertEquals(2, warnings.size());
        assertTrue(warnings.getFirst().contains("buffer tail hex=[41 42 43], next byte hex=[44]"));
        assertTrue(warnings.getLast().contains("buffer tail hex=[44 43 42], next byte hex=[41]"));
    }

    @Test
    void rawPacketListenerEmitsCompletePacketsAndForwardsDisconnects() {
        var port = mock(SerialPort.class);
        var delegate = mock(SerialPortPacketListener.class);
        when(delegate.getPacketSize()).thenReturn(3);
        var listener = registerRawListener(46, port, delegate);
        listener.serialEvent(new SerialPortEvent(port, LISTENING_EVENT_DATA_RECEIVED, "AB".getBytes(US_ASCII)));
        verify(delegate, never()).serialEvent(any());

        listener.serialEvent(new SerialPortEvent(port, LISTENING_EVENT_DATA_RECEIVED, "CDEFZ".getBytes(US_ASCII)));
        listener.serialEvent(new SerialPortEvent(port, LISTENING_EVENT_DATA_RECEIVED, "12".getBytes(US_ASCII)));

        var packets = ArgumentCaptor.forClass(SerialPortEvent.class);
        verify(delegate, times(3)).serialEvent(packets.capture());
        assertEquals(List.of("ABC", "DEF", "Z12"), packets.getAllValues().stream()
                .map(event -> new String(event.getReceivedData(), US_ASCII)).toList());
        var disconnect = new SerialPortEvent(port, LISTENING_EVENT_PORT_DISCONNECTED, new byte[0]);
        listener.serialEvent(disconnect);
        verify(delegate).serialEvent(disconnect);
    }

    @Test
    void rawStartDelimiterSpansChunksAndForwardsListenerExceptions() {
        var port = mock(SerialPort.class);
        var delegate = mock(SerialPortMessageListenerWithExceptions.class);
        when(delegate.getMessageDelimiter()).thenReturn("<<".getBytes(US_ASCII));
        var listener = registerRawListener(47, port, delegate);
        listener.serialEvent(new SerialPortEvent(port, LISTENING_EVENT_DATA_RECEIVED, "discard<".getBytes(US_ASCII)));
        listener.serialEvent(new SerialPortEvent(port, LISTENING_EVENT_DATA_RECEIVED, "<ONE<".getBytes(US_ASCII)));
        verify(delegate, never()).serialEvent(any());

        listener.serialEvent(new SerialPortEvent(port, LISTENING_EVENT_DATA_RECEIVED, "<TWO<<".getBytes(US_ASCII)));

        var messages = ArgumentCaptor.forClass(SerialPortEvent.class);
        verify(delegate, times(2)).serialEvent(messages.capture());
        assertEquals(List.of("<<ONE", "<<TWO"), messages.getAllValues().stream()
                .map(event -> new String(event.getReceivedData(), US_ASCII)).toList());
        var failure = new IllegalStateException("listener failed");
        listener.catchException(failure);
        verify(delegate).catchException(failure);
    }

    @Test
    void rawListenerKeepsUnframedEventsAndLogsPartialWrites() throws Exception {
        var port = mock(SerialPort.class);
        var delegate = mock(SerialPortDataListenerWithExceptions.class);
        when(delegate.getListeningEvents()).thenReturn(LISTENING_EVENT_DATA_RECEIVED);
        when(port.isOpen()).thenReturn(true);
        byte[] command = "PING\n".getBytes(US_ASCII);
        when(port.writeBytes(command, command.length)).thenReturn(2);
        var connection = new CerialPortConnection<>().setComPort(53).setConnectionPort(port);
        var listener = registerRawListener(connection, port, delegate);
        assertEquals(LISTENING_EVENT_DATA_RECEIVED, listener.getListeningEvents());
        var event = new SerialPortEvent(port, LISTENING_EVENT_DATA_RECEIVED, command);
        var failure = new IllegalStateException("read failed");
        var rawLog = Path.of("cerial", "com_53_raw.log");
        int offset = Files.readString(rawLog).length();

        listener.serialEvent(event);
        listener.catchException(failure);
        try (var tracing = mockStatic(CerialTracing.class)) {
            tracing.when(CerialTracing::isAvailable).thenReturn(false);
            connection.write("PING");
        }

        verify(delegate).serialEvent(event);
        verify(delegate).catchException(failure);
        verify(port).writeBytes(command, command.length);
        String logEntries = Files.readString(rawLog).substring(offset);
        assertTrue(logEntries.contains("RX bytes=5 hex=50 49 4E 47 0A"));
        assertTrue(logEntries.contains("TX requested=5 written=2 hex=50 49 4E 47 0A"));
    }

    @Test
    @EnabledIfSystemProperty(named = "cerial.test.port", matches = "\\d+")
    @EnabledIfSystemProperty(named = "cerial.test.peer", matches = ".+")
    void logsNativeLoopbackBytesBeforeFraming() throws Exception {
        int portNumber = Integer.getInteger("cerial.test.port");
        var peer = SerialPort.getCommPort(System.getProperty("cerial.test.peer"));
        peer.setBaudRate(9600);
        peer.setComPortTimeouts(SerialPort.TIMEOUT_READ_BLOCKING, 2000, 0);
        assertTrue(peer.openPort(), "Open the peer of a paired serial port");
        var connection = new CerialPortConnection<>(portNumber, BaudRate.$9600);
        var messages = new LinkedBlockingQueue<byte[]>();
        try {
            connection.setComPortRead((bytes, ignored) -> messages.add(bytes));
            connection.connect();
            assertTrue(connection.getConnectionPort().isOpen());
            var rawLog = Path.of("cerial", "com_" + portNumber + "_raw.log");
            int offset = Files.readString(rawLog).length();

            byte[] command = "*ONL014#\n".getBytes(US_ASCII);
            connection.write("*ONL014#");
            assertArrayEquals(command, peer.getInputStream().readNBytes(command.length));
            assertTrue(Files.readString(rawLog).substring(offset)
                    .contains("TX requested=9 written=9 hex=2A 4F 4E 4C 30 31 34 23 0A"));

            byte[] reply = "*UOL014#".getBytes(US_ASCII);
            assertEquals(reply.length, peer.writeBytes(reply, reply.length));
            assertArrayEquals(reply, readRawRx(rawLog, offset, reply.length));
            assertNull(messages.poll(100, TimeUnit.MILLISECONDS));

            assertEquals(2, peer.writeBytes(new byte[] {'\r', '\n'}, 2));
            byte[] completeReply = "*UOL014#\r\n".getBytes(US_ASCII);
            assertArrayEquals(completeReply, messages.poll(2, TimeUnit.SECONDS));
            assertArrayEquals(completeReply, readRawRx(rawLog, offset, completeReply.length));
        } finally {
            connection.disconnect();
            peer.closePort();
        }
    }

    private static byte[] readRawRx(Path log, int offset, int expectedLength) throws Exception {
        var hex = HexFormat.ofDelimiter(" ");
        byte[] received;
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
        do {
            var chunks = Files.readString(log).substring(offset).lines()
                    .filter(line -> line.contains("RX bytes=") && line.endsWith("]"))
                    .map(line -> line.substring(line.indexOf("hex=") + 4, line.length() - 1))
                    .toList();
            received = hex.parseHex(String.join(" ", chunks));
            if (received.length >= expectedLength) {
                break;
            }
            Thread.sleep(10);
        } while (System.nanoTime() < deadline);
        return received;
    }

    private static SerialPortDataListenerWithExceptions registerRawListener(
            int portNumber, SerialPort port, SerialPortDataListener delegate) {
        return registerRawListener(new CerialPortConnection<>().setComPort(portNumber).setConnectionPort(port), port, delegate);
    }

    private static SerialPortDataListenerWithExceptions registerRawListener(
            CerialPortConnection<?> connection, SerialPort port, SerialPortDataListener delegate) {
        connection.setMonitor(mock(CerialIdleMonitor.class));
        connection.setSerialPortMessageListener(delegate);
        when(port.addDataListener(any())).thenReturn(true);
        connection.afterConnect();

        var registration = ArgumentCaptor.forClass(SerialPortDataListener.class);
        verify(port).addDataListener(registration.capture());
        return assertInstanceOf(SerialPortDataListenerWithExceptions.class, registration.getValue());
    }
}
