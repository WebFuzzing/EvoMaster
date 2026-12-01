package org.evomaster.client.java.controller;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** Check startup signals when an old process finishes while a replacement starts. */
class ExternalSutControllerTest {
    private static class BlockedOutput extends InputStream {
        final CountDownLatch reading = new CountDownLatch(1);
        final CountDownLatch finish = new CountDownLatch(1);

        @Override
        public int read() throws IOException {
            reading.countDown();
            try {
                if (!finish.await(5, TimeUnit.SECONDS)) {
                    throw new IOException("Test did not release the old process output");
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException(e);
            }
            return -1;
        }
    }

    private CountDownLatch newStartup(ExternalSutController controller) throws Exception {
        Field f = ExternalSutController.class.getDeclaredField("startupState");
        f.setAccessible(true);
        Constructor<?> constructor = f.getType().getDeclaredConstructor();
        constructor.setAccessible(true);
        Object startup = constructor.newInstance();
        f.set(controller, startup);
        Field finished = f.getType().getDeclaredField("finished");
        finished.setAccessible(true);
        return (CountDownLatch) finished.get(startup);
    }

    private Thread printer(ExternalSutController controller) throws Exception {
        Field f = ExternalSutController.class.getDeclaredField("outputPrinter");
        f.setAccessible(true);
        return (Thread) f.get(controller);
    }

    private Process process(InputStream output) {
        Process process = mock(Process.class);
        when(process.getInputStream()).thenReturn(output);
        when(process.isAlive()).thenReturn(true);
        return process;
    }

    @Test
    void oldOutputCannotCompleteTheNextStartup() throws Exception {
        ExternalSutController controller = mock(ExternalSutController.class, CALLS_REAL_METHODS);
        when(controller.getLogMessageOfInitializedServer()).thenReturn("READY");
        BlockedOutput output = new BlockedOutput();
        controller.process = process(output);
        newStartup(controller);
        controller.startExternalProcessPrinter(true);
        Thread oldPrinter = printer(controller);
        try {
            assertTrue(output.reading.await(2, TimeUnit.SECONDS));
            controller.process = process(new ByteArrayInputStream(new byte[0]));
            CountDownLatch nextStartup = newStartup(controller);
            output.finish.countDown();
            oldPrinter.join(2000);
            assertFalse(oldPrinter.isAlive());
            assertEquals(1, nextStartup.getCount(), "Old EOF must not release a new startup");
        } finally {
            output.finish.countDown();
            oldPrinter.join(2000);
        }
    }

    @Test
    void nextProcessGetsAPrinterWhileThePreviousOneIsStillExiting() throws Exception {
        ExternalSutController controller = mock(ExternalSutController.class, CALLS_REAL_METHODS);
        when(controller.getLogMessageOfInitializedServer()).thenReturn("READY");
        BlockedOutput output = new BlockedOutput();
        controller.process = process(output);
        newStartup(controller);
        controller.startExternalProcessPrinter(true);
        Thread oldPrinter = printer(controller);
        try {
            assertTrue(output.reading.await(2, TimeUnit.SECONDS));
            controller.process = process(new ByteArrayInputStream("READY\n".getBytes(StandardCharsets.UTF_8)));
            CountDownLatch nextStartup = newStartup(controller);
            controller.startExternalProcessPrinter(true);
            assertNotSame(oldPrinter, printer(controller));
            assertTrue(nextStartup.await(2, TimeUnit.SECONDS));
            printer(controller).join(2000);
        } finally {
            output.finish.countDown();
            oldPrinter.join(2000);
        }
    }

    @Test
    void lateReadinessProbeCannotCompleteTheNextStartup() throws Exception {
        ExternalSutController controller = mock(ExternalSutController.class, CALLS_REAL_METHODS);
        CountDownLatch probing = new CountDownLatch(1);
        CountDownLatch finish = new CountDownLatch(1);
        doAnswer(invocation -> {
            probing.countDown();
            return finish.await(5, TimeUnit.SECONDS);
        }).when(controller).isSUTInitialized();

        newStartup(controller);
        Method startChecker = ExternalSutController.class.getDeclaredMethod("startSutStartChecker", boolean.class);
        startChecker.setAccessible(true);
        startChecker.invoke(controller, false);
        Field checker = ExternalSutController.class.getDeclaredField("sutStartChecker");
        checker.setAccessible(true);
        Thread oldProbe = (Thread) checker.get(controller);
        try {
            assertTrue(probing.await(2, TimeUnit.SECONDS));
            CountDownLatch nextStartup = newStartup(controller);
            finish.countDown();
            oldProbe.join(2000);
            assertFalse(oldProbe.isAlive());
            assertEquals(1, nextStartup.getCount());
        } finally {
            finish.countDown();
            oldProbe.join(2000);
        }
    }
}
