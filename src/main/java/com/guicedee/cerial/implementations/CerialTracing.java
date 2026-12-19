// SPDX-License-Identifier: Apache-2.0
package com.guicedee.cerial.implementations;

import com.guicedee.client.services.lifecycle.IGuiceModule;
import com.guicedee.client.utils.Discovery;

import java.util.ServiceLoader;

/** Resolves the optional tracing module in both discovery modes. */
public final class CerialTracing {
    private CerialTracing() {}

    public static boolean isAvailable() {
        if (Discovery.isSpiOnly()) {
            return ServiceLoader.load(IGuiceModule.class).stream()
                    .map(ServiceLoader.Provider::type)
                    .anyMatch(type -> type.getSimpleName().equals("TraceModule"));
        }
        return Discovery.implementations(IGuiceModule.class).stream()
                .anyMatch(type -> type.getSimpleName().equals("TraceModule"));
    }
}
