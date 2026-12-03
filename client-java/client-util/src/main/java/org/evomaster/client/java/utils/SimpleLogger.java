package org.evomaster.client.java.utils;

import java.util.*;
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.stream.Collectors;

/**
 * Client library should be the least invasive as possible.
 * Using a logger that could conflict with existing ones of the
 * client would not be a great idea... plus issue with
 * shading and version mismatch.
 * So, here we create a simple, custom one that just print
 * to {@code System.out.println}
 */
public class SimpleLogger {

    private static final Set<String> errorMsgToRecord = new CopyOnWriteArraySet<>();

    public enum Level {DEBUG, INFO, WARN, ERROR, OFF}

    /**
     * Property used to control the logging level by system property
     */
    public static final String PROP_LOGGER_LEVEL = "em.logger.level";

    /*
        WARNING: this class has mutable dynamic state.
        Unfortunately, in client library cannot really add
        a DI framework just to handle this case.
        Furthermore, this has no impact on search (just side-effect
        of logging)
     */

    private static Level threshold = Level.INFO;

    private static final Set<String> uniqueMessages = new HashSet<>(1024);


    public static Level getThreshold() {
        return threshold;
    }

    public static void setThreshold(Level threshold) {
        SimpleLogger.threshold = threshold;
    }


    public static void updateThreshold(){
        String level = System.getProperty(PROP_LOGGER_LEVEL);
        if(level != null){
            setThreshold(Level.valueOf(level));
        }
    }

    public static boolean isLevel(Level level){
        return level.compareTo(threshold) >= 0;
    }

    /**
     *  Check needed before wasting time in doing string message concatenations if it is going to be discarded
     *  anyway due to the log level
     */
    public static boolean isDebug(){
        return isLevel(Level.DEBUG);
    }

    public static boolean isInfo(){
        return isLevel(Level.INFO);
    }

    public static boolean isWarn(){
        return isLevel(Level.WARN);
    }

    public static boolean isError(){
        return isLevel(Level.ERROR);
    }

    /**
     * @return whether {@link #info(String)} prints, so that building an expensive message can be skipped
     */
    public static boolean isInfoEnabled(){
        return Level.INFO.compareTo(threshold) >= 0;
    }

    public static void debug(String message){
        printMessage(Level.DEBUG, message, null);
    }

    public static void info(String message){
        printMessage(Level.INFO, message, null);
    }

    public static void recordErrorMessage(String message){
        errorMsgToRecord.add(message);
    }

    public static void uniqueWarn(String message){
        if(uniqueMessages.contains(message)){
            return;
        }
        uniqueMessages.add(message);
        warn(message);
    }

    public static void warn(String message){
        warn(message, null);
    }

    public static void warn(String message, Throwable t){
        printMessage(Level.WARN, message, t);
    }

    public static void error(String message){
        error(message, null);
    }

    public static void error(String message, Throwable t){
        printMessage(Level.ERROR, message, t);
    }

    public static List<String> getRecordedErrorMsg(){
        return new ArrayList<>(errorMsgToRecord);
    }


    private static void printMessage(Level level, String message, Throwable t){

        if(level.compareTo(threshold) >= 0 ){
            if(level.equals(Level.WARN) || level.equals(Level.ERROR)){
                System.out.print(""+ level + " - ");
            }

            System.out.println(message);
            if(t != null){
                t.printStackTrace();
            }
        }
    }
}
