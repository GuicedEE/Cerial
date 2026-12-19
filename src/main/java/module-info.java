// SPDX-License-Identifier: Apache-2.0
import com.guicedee.cerial.implementations.CerialPortsBindings;
import com.guicedee.cerial.implementations.CerialPreDestroy;
import com.guicedee.client.services.lifecycle.IGuiceModule;
import com.guicedee.client.services.lifecycle.IGuicePreDestroy;

/**
 * Serial port integration module that exposes core APIs, enumerations, and Guice bindings.
 */
module com.guicedee.cerial {
    requires static lombok;
    requires static com.guicedee.nativeimage;
    requires com.fasterxml.jackson.annotation;
    requires java.logging;
    requires org.apache.logging.log4j;
    requires io.vertx.core;
    requires org.apache.logging.log4j.core;
    requires org.apache.commons.io;
    requires com.guicedee.guicedinjection;
    requires static com.guicedee.health;
    requires static com.guicedee.telemetry;
    requires static com.guicedee.modules.services.opentelemetry;
    requires transitive com.fazecast.jSerialComm;
    requires transitive org.apache.commons.lang3;
    requires transitive com.guicedee.client;
    requires transitive com.guicedee.jsonrepresentation;

    exports com.guicedee.cerial;

    opens com.guicedee.cerial to
            com.google.guice,
            tools.jackson.databind,
            com.guicedee.health;
    opens com.guicedee.cerial.implementations to
            com.google.guice,
            tools.jackson.databind,
            com.guicedee.health;

    exports com.guicedee.cerial.enumerations;
    exports com.guicedee.cerial.implementations;

    provides com.guicedee.nativeimage.GuiceNativeConfiguration with
            com.guicedee.cerial.implementations.CerialNativeConfiguration;
    provides IGuiceModule with
            CerialPortsBindings;
    provides IGuicePreDestroy with
            CerialPreDestroy;
    uses IGuiceModule;
}
