package org.evomaster.client.java.instrumentation.coverage.methodreplacement.thirdpartyclasses;

import org.evomaster.client.java.instrumentation.coverage.methodreplacement.ThirdPartyMethodReplacementClass;
import org.evomaster.client.java.instrumentation.staticstate.AsyncMessageTracker;
import org.evomaster.client.java.instrumentation.staticstate.ExecutionTracer;
import org.evomaster.client.java.utils.SimpleLogger;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Calls Kafka consumers by reflection and records the topics they return. Only the outermost
 * poll on a thread counts, and polls by the driver during executeAsyncApiAction are excluded.
 */
final class KafkaReplacementHelper {

    static final String CONSUMER = "org.apache.kafka.clients.consumer.Consumer";

    static final String KAFKA_CONSUMER = "org.apache.kafka.clients.consumer.KafkaConsumer";

    static final String CONSUMER_RECORDS = "org.apache.kafka.clients.consumer.ConsumerRecords";

    /**
     * The id of the replacement of poll, in every consumer replacement class.
     */
    static final String POLL = "poll";

    private static final String TOPIC = "topic";

    /**
     * Class of a record -> accessor name -> the public no-input method with that name. A
     * ClassValue, so a cached class does not keep its class loader alive.
     */
    private static final ClassValue<Map<String, Method>> accessors = new ClassValue<Map<String, Method>>() {
        @Override
        protected Map<String, Method> computeValue(Class<?> type) {
            return new ConcurrentHashMap<>();
        }
    };

    /**
     * How deep the current thread is in replaced poll calls.
     */
    private static final ThreadLocal<int[]> pollDepth = ThreadLocal.withInitial(() -> new int[1]);

    private KafkaReplacementHelper() {
    }

    /**
     * @return whether a poll with this timeout waits for records to arrive
     */
    static boolean waits(Duration timeout) {
        return timeout != null && !timeout.isZero() && !timeout.isNegative();
    }

    /**
     * @return whether a poll with this timeout waits for records to arrive
     */
    static boolean waits(long timeoutMs) {
        return timeoutMs > 0;
    }

    /**
     * Call the original poll, and record what it returned as received by the current thread.
     *
     * @param waits whether the call waits for records, see {@link AsyncMessageTracker#askingForMore(boolean)}
     */
    static Object poll(ThirdPartyMethodReplacementClass singleton, Object consumer, boolean waits, Object... args) {

        Method original = ThirdPartyMethodReplacementClass.getOriginal(singleton, POLL, consumer);

        int[] depth = pollDepth.get();
        if (depth[0] > 0 || ExecutionTracer.isExecutingDriverAction()) {
            return invoke(original, consumer, args);
        }

        depth[0]++;
        try {
            //before the call, which can block for the whole timeout

            AsyncMessageTracker.askingForMore(waits);
            Object records = invoke(original, consumer, args);
            recordReceived(records);
            return records;
        } finally {
            depth[0]--;
        }
    }

    private static Object invoke(Method original, Object target, Object... args) {
        try {
            return original.invoke(target, args);
        } catch (IllegalAccessException e) {
            throw new RuntimeException(e);
        } catch (InvocationTargetException e) {
            Throwable cause = e.getCause();
            if (cause instanceof RuntimeException) {
                throw (RuntimeException) cause;
            }
            if (cause instanceof Error) {
                throw (Error) cause;
            }
            //poll does not declare a checked exception
            throw new RuntimeException(cause);
        }
    }

    private static void recordReceived(Object records) {
        if (!(records instanceof Iterable)) {
            return;
        }
        try {
            List<String> received = new ArrayList<>();
            for (Object record : (Iterable<?>) records) {
                try {
                    String topic = (String) call(record, TOPIC);
                    if (topic != null) {
                        received.add(topic);
                    }
                } catch (Exception e) {
                    SimpleLogger.uniqueWarn("Failed to read the topic of a Kafka record: " + e);
                }
            }
            AsyncMessageTracker.received(received);
        } catch (Exception e) {
            //what is recorded is extra information, never a reason to break the SUT
            SimpleLogger.uniqueWarn("Failed to read the records a Kafka consumer returned: " + e);
        }
    }

    /**
     * Call a public method with no inputs, made accessible as the class of the object might not
     * be public.
     */
    private static Object call(Object target, String methodName) throws ReflectiveOperationException {
        Map<String, Method> methods = accessors.get(target.getClass());
        Method m = methods.get(methodName);
        if (m == null) {
            m = target.getClass().getMethod(methodName);
            m.setAccessible(true);
            methods.put(methodName, m);
        }
        return m.invoke(target);
    }
}
