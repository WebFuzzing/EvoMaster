package org.evomaster.client.java.instrumentation.staticstate;

import org.evomaster.client.java.instrumentation.BootTimeObjectiveInfo;
import org.evomaster.client.java.instrumentation.ExternalServiceInfo;
import org.evomaster.client.java.instrumentation.HostnameResolutionInfo;
import org.evomaster.client.java.utils.SimpleLogger;

import java.io.PrintWriter;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Keep track of all objective coverage so far.
 * This is different from ExecutionTrace that is reset after
 * each test execution.
 */
public class ObjectiveRecorder {

    /**
     * Specify whether the SUT is booting or not.
     * Targets during booting time are treated specially.
     *
     * Note: the default MUST be true, as might not be possible to modify this
     * setting before the SUT is already started
     */
    private static volatile boolean isBooting = true;

    /**
     * Key -> the unique id of the coverage objective
     * <br>
     * Value -> heuristic [0,1], where 1 means covered.
     * Only the highest value found so far is kept.
     */
    private static final Map<Integer, Double> maxObjectiveCoverage =
            new ConcurrentHashMap<>(65536);


    /**
     * Keep track of all target ids.
     * In contrast to the other data-structures in this class,
     * this info is when the SUT classes are loaded.
     * However, it is also important to notice that which classes
     * are loaded depends on what is executed.
     * We can force the loading of all classes, but usually that
     * is not a good idea, as static initializers might have
     * side effects.
     * However, we can do that at the end of the search once we are
     * done.
     * This can be useful to calculate how many targets we have missed.
     */
    private static final Set<String> allTargets =
            Collections.newSetFromMap(new ConcurrentHashMap<>(65536));


    /**
     * Key -> id of an objective/target
     * <br>
     * Value -> a mapped unique id in numeric format
     * <br>
     * Note: we need this mapping to reduce the id size,
     * as to reduce TCP bandwidth consumption when communicating
     * with the EvoMaster process
     */
    private static Map<String, Integer> idMapping =
            new ConcurrentHashMap<>(65536);

    private static Map<Integer, String> reversedIdMapping =
            new ConcurrentHashMap<>(65536);


    /**
     * Counter used to generate unique numeric ids for idMapping
     */
    private static final AtomicInteger idMappingCounter = new AtomicInteger(0);

    /**
     * Counter used to get unique ids, where the number ordering and continuity
     * is not important. In other words, if an entity gets "n", that does not
     * mean that its next call will get "n+1", just a value "k" with "k!=n"
     */
    private static final AtomicInteger counter = new AtomicInteger(0);

    /**
     * It will be the EvoMaster process that does ask the SUT controller
     * which objectives to report on.
     * This is needed to save bandwidth, as coverage of already covered objectives
     * would be redundant information (this is due to the use of archives).
     * However, EvoMaster process can only know of objectives that have been
     * reported so far. Therefore, we need a way to report every time a
     * new objective is found (not necessarily fully covered).
     * Here, we keep track of objective ids that have been encountered
     * for the first time and have not been reported yet to the EvoMaster
     * process.
     */
    private static final Queue<String> firstTimeEncountered = new ConcurrentLinkedQueue<>();

    /**
     * Objective info are collected during SUT startup
     */
    private static final BootTimeObjectiveInfo bootTimeObjectiveInfo = new BootTimeObjectiveInfo();

    /**
     * Reset all the static state in this class
     */
    public static void reset(boolean alsoAtLoadTime) {

        maxObjectiveCoverage.clear();
        idMapping.clear();
        reversedIdMapping.clear();
        idMappingCounter.set(0);
        firstTimeEncountered.clear();
        counter.set(0);

        if (alsoAtLoadTime) {
            /*
                Shouldn't always reset it, because
                it is only computed at SUT classloading time
             */
            allTargets.clear();

            bootTimeObjectiveInfo.reset();
            isBooting = true;
        }
    }

    /**
     * register hostname resolution info at Sut Startup Time
     * @param info to append
     */
    public static void registerHostnameResolutionInfoAtSutStartupTime(HostnameResolutionInfo info){
        bootTimeObjectiveInfo.registerHostnameResolutionInfoAtSutBootTime(info);
    }

    /**
     * register external service info at Sut Startup Time
     * @param info to append
     */
    public static void registerExternalServiceInfoAtSutStartupTime(ExternalServiceInfo info){
        bootTimeObjectiveInfo.registerExternalServiceInfoAtSutBootTime(info);
    }

    /**
     *
     * @return bootTime objective info
     */
    public static BootTimeObjectiveInfo exposeBootTimeObjectiveInfo(){
        return bootTimeObjectiveInfo;
    }

    public static boolean wasCollectedAtBootingTime(String descriptiveId){
        return bootTimeObjectiveInfo.coveredAtBootTime(descriptiveId);
    }

    /**
     * Mark the existence of a testing target.
     * This is important to do when SUT classes are loaded
     * and instrumented.
     * This cannot be done with the added probes in the
     * instrumentation, as what executed in the SUT depends
     * on test data.
     *
     * @param target a descriptive string representing the id of the target
     */
    public static void registerTarget(String target) {
        if (target == null || target.isEmpty()) {
            throw new IllegalArgumentException("Empty target name");
        }
        allTargets.add(target);
    }

    /**
     * @return a coverage value in [0,1]
     */
    public static double computeCoverage(String prefix) {

        int n = 0;
        int covered = 0;

        for(String id : allTargets){
            if(! id.startsWith(prefix)){
                continue;
            }

            n++;
            if(idMapping.containsKey(id)){
                int numericID = idMapping.get(id);
                double h = maxObjectiveCoverage.get(numericID);
                if(h == 1d){
                    covered++;
                }
            }
        }

        if(n == 0){
            return 1d;
        }

        return (double) covered / (double) n;
    }

    public static void printCoveragePerTarget(PrintWriter writer) {

        allTargets.stream()
                .sorted()
                .forEachOrdered(id -> {
                    double h = 0;
                    if (idMapping.containsKey(id)) {
                        int numericID = idMapping.get(id);
                        h = maxObjectiveCoverage.get(numericID);
                    }
                    writer.println(id + " , " + h);
                });
    }


    public static List<String> getTargetsSeenFirstTime() {

        return Collections.unmodifiableList(new ArrayList<>(firstTimeEncountered));
    }


    public static void clearFirstTimeEncountered() {
        firstTimeEncountered.clear();
    }


    /**
     * @param descriptiveId of the objective/target
     * @param value         of the coverage heuristic, in [0,1]
     */
    public static void update(String descriptiveId, double value) {

        Objects.requireNonNull(descriptiveId);
        if (value < 0d || value > 1) {
            throw new IllegalArgumentException("Invalid value " + value + " out of range [0,1]");
        }

        int id = getMappedId(descriptiveId);

        // ignore the targets covered at sut booting time
        if (!bootTimeObjectiveInfo.coveredAtBootTime(descriptiveId)){
            if (!maxObjectiveCoverage.containsKey(id)) {
                firstTimeEncountered.add(descriptiveId);
                maxObjectiveCoverage.put(id, value);

            } else {

                double old = maxObjectiveCoverage.get(id);
                if (value > old) {
                    maxObjectiveCoverage.put(id, value);
                }
            }
        }

        // also update the objective info to bootTimeObjectiveInfo
        if (isBooting){
            bootTimeObjectiveInfo.updateMaxObjectiveCoverage(descriptiveId, value);
        }
    }

    public static int getMappedId(String descriptiveId) {

        int id = idMapping.computeIfAbsent(descriptiveId, k -> {
            int x = idMappingCounter.getAndIncrement();
            reversedIdMapping.computeIfAbsent(x, t -> descriptiveId);
            return x;
        });
        //reversedIdMapping.computeIfAbsent(id, k -> descriptiveId);

        return id;
    }

    public static Map<Integer, String> getDescriptiveIds(Collection<Integer> ids) {

        Map<Integer, String> map = new HashMap<>(ids.size());
        for (Integer id : ids) {
            map.put(id, getDescriptiveId(id));
        }

        return map;
    }

    /**
     * @return whether this process gave the numeric id {@code id} to some target
     */
    public static boolean isMapped(int id) {
        return reversedIdMapping.containsKey(id);
    }

    /**
     * Loads the numeric ids a previous process of the SUT gave to its targets, so that a restarted SUT
     * keeps answering for the same ids the EvoMaster core already holds. Without it the new process
     * numbers its targets again from 0, and the ids it hands out clash with the ones of the old process.
     * It has to be called before any target gets an id in this process: if some already did, the mapping
     * is not restored, as the ids could clash.
     *
     * @param previous descriptive id of each target to the numeric id a previous process gave it
     */
    public static synchronized void restoreIdMapping(Map<String, Integer> previous) {
        if (previous == null || previous.isEmpty()) {
            return;
        }
        if (!idMapping.isEmpty()) {
            SimpleLogger.warn("Not restoring the ids of " + previous.size() + " targets, as "
                    + idMapping.size() + " targets already got an id in this process");
            return;
        }
        int next = 0;
        for (Map.Entry<String, Integer> e : previous.entrySet()) {
            idMapping.put(e.getKey(), e.getValue());
            reversedIdMapping.put(e.getValue(), e.getKey());
            next = Math.max(next, e.getValue() + 1);
        }
        idMappingCounter.set(next);
        if (SimpleLogger.isInfoEnabled()) {
            SimpleLogger.info("Restored the ids of " + previous.size() + " targets from the previous SUT process");
        }
    }

    public static String getDescriptiveId(int id) {

        String descriptiveId = reversedIdMapping.get(id);
        if (descriptiveId == null) {
            throw new IllegalArgumentException("Id '" + id + "' is not mapped");
        }

        return descriptiveId;
    }

    public static boolean isBooting() {
        return isBooting;
    }

    public static void setBooting(boolean isBooting) {
        ObjectiveRecorder.isBooting = isBooting;
    }
}
