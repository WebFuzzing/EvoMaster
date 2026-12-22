package org.evomaster.client.java.instrumentation.example.kafka;

import com.foo.somedifferentpackage.examples.kafka.KafkaClientsImpl;
import org.evomaster.client.java.instrumentation.InputProperties;
import org.evomaster.client.java.instrumentation.InstrumentingClassLoader;
import org.evomaster.client.java.instrumentation.staticstate.AsyncMessageTracker;
import org.evomaster.client.java.instrumentation.staticstate.ExecutionTracer;
import org.evomaster.client.java.instrumentation.staticstate.ObjectiveRecorder;
import org.evomaster.client.java.instrumentation.staticstate.UnitsInfoRecorder;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Collections;

import static org.junit.jupiter.api.Assertions.*;

public class KafkaClientsTest {

    private static final String TOPIC = "replies";

    private static String defaultReplacement;

    @BeforeAll
    public static void initClass() {
        defaultReplacement = System.getProperty(InputProperties.REPLACEMENT_CATEGORIES);
        System.setProperty(InputProperties.REPLACEMENT_CATEGORIES, "BASE,SQL,EXT_0,KAFKA");
    }

    @AfterAll
    public static void tearDown() {
        if (defaultReplacement == null) {
            System.clearProperty(InputProperties.REPLACEMENT_CATEGORIES);
        } else {
            System.setProperty(InputProperties.REPLACEMENT_CATEGORIES, defaultReplacement);
        }
    }

    @BeforeEach
    public void initTest() {
        UnitsInfoRecorder.reset();
        ObjectiveRecorder.reset(true);
        ExecutionTracer.reset();
    }

    private static KafkaClients getInstance() throws Exception {
        InstrumentingClassLoader cl = new InstrumentingClassLoader("com.foo");
        return (KafkaClients) cl.loadClass(KafkaClientsImpl.class.getName()).newInstance();
    }

    private static void handlingARecord() {
        AsyncMessageTracker.received(Collections.singletonList(TOPIC));
        assertEquals(1, AsyncMessageTracker.getHandlingState(TOPIC).getUnhandled());
    }

    private static void assertBackInPoll() {
        assertTrue(AsyncMessageTracker.getHandlingState(TOPIC).isHandled(),
                "the poll was not replaced, as the thread's previous batch is still unhandled");
    }

    @Test
    public void testAPollThroughTheConsumerInterfaceIsTracked() throws Exception {

        int polled = getInstance().pollAConsumer(TOPIC, 2);

        assertEquals(2, polled);
        assertEquals(2, AsyncMessageTracker.getHandlingState(TOPIC).getUnhandled());
    }

    @Test
    public void testAPollOnAKafkaConsumerIsTracked() throws Exception {

        KafkaClients sut = getInstance();
        handlingARecord();

        assertThrows(IllegalStateException.class, sut::pollAnUnsubscribedKafkaConsumer);

        assertBackInPoll();
    }

    @Test
    public void testALegacyPollOnAKafkaConsumerIsTracked() throws Exception {

        KafkaClients sut = getInstance();
        handlingARecord();

        assertThrows(IllegalStateException.class, sut::pollAnUnsubscribedKafkaConsumerTheLegacyWay);

        assertBackInPoll();
    }

    @Test
    public void testWithoutTheKafkaCategoryNothingIsTracked() throws Exception {

        System.setProperty(InputProperties.REPLACEMENT_CATEGORIES, "BASE,SQL,EXT_0");
        try {
            getInstance().pollAConsumer(TOPIC, 1);
        } finally {
            System.setProperty(InputProperties.REPLACEMENT_CATEGORIES, "BASE,SQL,EXT_0,KAFKA");
        }

        assertEquals(0, AsyncMessageTracker.getHandlingState(TOPIC).getReceived());
    }
}
