// SPDX-License-Identifier: Apache-2.0
package com.guicedee.cerial.test;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.guicedee.cerial.CerialPortConnection;
import com.guicedee.cerial.enumerations.*;
import com.guicedee.modules.services.jsonrepresentation.IJsonRepresentation;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import tools.jackson.core.JacksonException;

@ExtendWith(StubSerialPortLookup.class)
public class TestComPortConnectionSerialization {
    @Test
    public void testSerialization() throws JacksonException {
        CerialPortConnection<?> cpc = new CerialPortConnection<>(6, BaudRate.$9600);
        cpc.setDataBits(DataBits.$8);
        cpc.setParity(Parity.None);
        cpc.setStopBits(StopBits.$1);
        cpc.setFlowControl(FlowControl.None);
        cpc.setComPortStatus(ComPortStatus.Offline);
        cpc.setComPortType(ComPortType.Device);

        String json = cpc.toJson();
        CerialPortConnection<?> cpcMatch =
                IJsonRepresentation.getObjectMapper().readValue(json, CerialPortConnection.class);
        assertEquals(json, cpcMatch.toJson());
    }
}
