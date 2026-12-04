package app.spotmeasure.android;

/** Reduces small depth fluctuations without making them a prerequisite for marking. */
final class StableSamples {
    static final class Sample {
        final float[] position;
        final boolean approximate;

        Sample(float[] position, boolean approximate) {
            this.position = position;
            this.approximate = approximate;
        }
    }

    private static final long MAX_AGE_NS = 100_000_000L;
    private Sample previous;
    private long previousTime;

    Sample add(long time, Sample current) {
        Sample combined = current;
        if (current != null && previous != null && time > previousTime
                && time - previousTime <= MAX_AGE_NS
                && current.approximate == previous.approximate
                && MeasurementGeometry.distance(current.position, previous.position) <= 0.008f) {
            // Keep most of the weight on the current crosshair position.
            float[] position = new float[3];
            for (int axis = 0; axis < 3; axis++) {
                position[axis] = 0.75f * current.position[axis] + 0.25f * previous.position[axis];
            }
            combined = new Sample(position, current.approximate);
        }
        previous = current;
        previousTime = time;
        return combined;
    }

    void clear() {
        previous = null;
    }
}
