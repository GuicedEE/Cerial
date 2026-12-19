// SPDX-License-Identifier: Apache-2.0
package com.guicedee.cerial;

import static com.fazecast.jSerialComm.SerialPort.LISTENING_EVENT_DATA_RECEIVED;

import com.fazecast.jSerialComm.SerialPortDataListener;
import com.fazecast.jSerialComm.SerialPortDataListenerWithExceptions;
import com.fazecast.jSerialComm.SerialPortEvent;
import com.fazecast.jSerialComm.SerialPortMessageListener;
import com.fazecast.jSerialComm.SerialPortMessageListenerWithExceptions;
import com.fazecast.jSerialComm.SerialPortPacketListener;
import com.guicedee.client.utils.LogUtils;
import java.io.ByteArrayOutputStream;
import java.util.Arrays;
import java.util.HexFormat;
import org.apache.logging.log4j.core.Logger;

/** Captures the native receive chunks and then applies the configured listener's framing. */
final class RawSerialPortListener implements SerialPortDataListenerWithExceptions {
    private static final HexFormat HEX = HexFormat.ofDelimiter(" ").withUpperCase();

    private final SerialPortDataListener delegate;
    private final Logger log;
    private final int packetSize;
    private final byte[] delimiter;
    private final boolean endDelimited;
    private final ByteArrayOutputStream pending = new ByteArrayOutputStream();
    private int delimiterIndex;
    private boolean startSeen;

    RawSerialPortListener(SerialPortDataListener delegate, int port) {
        this.delegate = delegate;
        this.log = logger(port);
        packetSize = delegate instanceof SerialPortPacketListener packets ? packets.getPacketSize() : 0;
        if (packetSize == 0 && delegate instanceof SerialPortMessageListener messages) {
            delimiter = messages.getMessageDelimiter();
            endDelimited = messages.delimiterIndicatesEndOfMessage();
        } else {
            delimiter = new byte[0];
            endDelimited = true;
        }
    }

    private static synchronized Logger logger(int port) {
        return LogUtils.getSpecificRollingLogger(
                "com_" + port + "_raw", "cerial", "[%d{yyyy-MM-dd HH:mm:ss.SSS}] [%-5level] - [%msg]%n", false);
    }

    static void logWrite(int port, byte[] bytes, int written) {
        logger(port).info("TX requested={} written={} hex={}", bytes.length, written, HEX.formatHex(bytes));
    }

    @Override
    public int getListeningEvents() {
        return delegate.getListeningEvents();
    }

    @Override
    public void serialEvent(SerialPortEvent event) {
        if (event.getEventType() != LISTENING_EVENT_DATA_RECEIVED) {
            delegate.serialEvent(event);
            return;
        }
        byte[] bytes = event.getReceivedData();
        log.info("RX bytes={} hex={}", bytes.length, HEX.formatHex(bytes));
        if (delimiter.length == 0 && packetSize == 0) {
            delegate.serialEvent(event);
            return;
        }
        for (byte value : bytes) {
            pending.write(value);
            if (delimiter.length > 0) {
                acceptDelimitedByte(event, value);
            } else if (pending.size() == packetSize) {
                dispatch(event, pending.toByteArray());
                pending.reset();
            }
        }
    }

    private void acceptDelimitedByte(SerialPortEvent event, byte value) {
        if (value == delimiter[delimiterIndex]) {
            delimiterIndex++;
        } else {
            delimiterIndex = value == delimiter[0] ? 1 : 0;
        }
        if (delimiterIndex != delimiter.length) {
            return;
        }
        if (endDelimited) {
            dispatch(event, pending.toByteArray());
        } else if (startSeen) {
            dispatch(event, Arrays.copyOf(pending.toByteArray(), pending.size() - delimiter.length));
        }
        pending.reset();
        delimiterIndex = 0;
        if (!endDelimited) {
            startSeen = true;
            pending.writeBytes(delimiter);
        }
    }

    private void dispatch(SerialPortEvent event, byte[] bytes) {
        delegate.serialEvent(new SerialPortEvent(event.getSerialPort(), LISTENING_EVENT_DATA_RECEIVED, bytes));
    }

    @Override
    public void catchException(Exception e) {
        if (delegate instanceof SerialPortDataListenerWithExceptions handler) {
            handler.catchException(e);
        } else if (delegate instanceof SerialPortMessageListenerWithExceptions handler) {
            handler.catchException(e);
        } else {
            log.error("Serial listener stopped", e);
        }
    }
}
