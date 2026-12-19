// SPDX-License-Identifier: Apache-2.0
package com.guicedee.cerial.test;

import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;

import com.fazecast.jSerialComm.SerialPort;
import com.guicedee.cerial.CerialConnectionRegistry;
import com.guicedee.cerial.CerialPortConnection;
import java.util.Set;
import org.junit.jupiter.api.extension.AfterEachCallback;
import org.junit.jupiter.api.extension.BeforeEachCallback;
import org.junit.jupiter.api.extension.ExtensionContext;
import org.mockito.MockedStatic;

/** Stubs native lookup and disposes of connections registered during each test. */
final class StubSerialPortLookup implements BeforeEachCallback, AfterEachCallback {
    private static final ExtensionContext.Namespace NAMESPACE =
            ExtensionContext.Namespace.create(StubSerialPortLookup.class);

    @Override
    public void beforeEach(ExtensionContext context) {
        var existingConnections = Set.copyOf(CerialConnectionRegistry.getActiveConnections());
        var lookup = mockStatic(SerialPort.class);
        context.getStore(NAMESPACE).put(SerialPort.class, new TestPorts(lookup, existingConnections));
        lookup.when(() -> SerialPort.getCommPort(anyString())).thenAnswer(call -> mock(SerialPort.class));
    }

    @Override
    public void afterEach(ExtensionContext context) {
        var ports = context.getStore(NAMESPACE).remove(SerialPort.class, TestPorts.class);
        if (ports != null) {
            try (var lookup = ports.lookup()) {
                Set.copyOf(CerialConnectionRegistry.getActiveConnections()).stream()
                        .filter(connection -> !ports.existingConnections().contains(connection))
                        .forEach(CerialPortConnection::onDestroy);
            }
        }
    }

    private record TestPorts(MockedStatic<SerialPort> lookup, Set<CerialPortConnection<?>> existingConnections) {}
}
