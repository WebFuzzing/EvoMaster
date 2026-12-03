package org.evomaster.client.java.controller.internal.db.redis;

/**
 * This class will have the distance for a RedisCommand (between 0 and 1),
 * the number of evaluated keys in that distance calculation, and whether
 * the evaluation failed.
 */
public class RedisDistanceWithMetrics {
    private final double redisDistance; // A number between 0 and 1.
    private final int numberOfEvaluatedKeys;
    private final boolean evaluationFailure;

    /**
     * Creates the result of a successful evaluation.
     */
    public RedisDistanceWithMetrics(double redisDistance, int numberOfEvaluatedKeys) {
        this(redisDistance, numberOfEvaluatedKeys, false);
    }

    /**
     * @param redisDistance distance to satisfying the command, 0 meaning satisfied
     * @param numberOfEvaluatedKeys number of keys considered
     * @param evaluationFailure whether the distance could not be computed
     */
    public RedisDistanceWithMetrics(double redisDistance, int numberOfEvaluatedKeys, boolean evaluationFailure) {
        if(redisDistance < 0){
            throw new IllegalArgumentException("Distance must be non-negative but value is " + redisDistance);
        }
        if(numberOfEvaluatedKeys < 0){
            throw new IllegalArgumentException("Number of evaluated keys must be non-negative but value is "
                    + numberOfEvaluatedKeys);
        }
        this.redisDistance = redisDistance;
        this.numberOfEvaluatedKeys = numberOfEvaluatedKeys;
        this.evaluationFailure = evaluationFailure;
    }

    public boolean isEvaluationFailure() {
        return evaluationFailure;
    }

    public int getNumberOfEvaluatedKeys() {
        return numberOfEvaluatedKeys;
    }

    public double getDistance() {
        return redisDistance;
    }
}
