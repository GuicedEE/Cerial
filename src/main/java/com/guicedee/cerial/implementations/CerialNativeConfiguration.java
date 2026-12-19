// SPDX-License-Identifier: Apache-2.0
package com.guicedee.cerial.implementations;

import com.guicedee.nativeimage.GuiceNativeConfiguration;
import com.guicedee.nativeimage.GuiceNativeRegistration;

/** Prepare the two optional telemetry interceptor targets used during serial I/O. */
public final class CerialNativeConfiguration implements GuiceNativeConfiguration {
    @Override
    public void configure(GuiceNativeRegistration registration) {
        if (ModuleLayer.boot().findModule("com.guicedee.telemetry").isPresent()
                || getClass().getClassLoader().getResource("com/guicedee/telemetry/annotations/Trace.class") != null) {
            registration.intercept(CerialWriteTracer.class, method -> method.getName().equals("onWrite"));
            registration.intercept(CerialDataTracer.class, method -> method.getName().equals("onDataReceived"));
        }
    }
}
