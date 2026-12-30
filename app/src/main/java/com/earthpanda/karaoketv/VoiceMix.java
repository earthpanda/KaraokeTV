package com.earthpanda.karaoketv;

/** Shared gain for independent microphones. A solo singer keeps the selected level. */
final class VoiceMix {
    static double scale(double sumSquares) {
        return 1.0 / Math.sqrt(Math.max(1.0, sumSquares));
    }

    static double step(double current, double target) {
        if (target == 0 || Math.abs(current-target)<.004) return target;
        // Reduce faster than we raise a voice when another singer joins or leaves.
        return current + (target-current)*(target<current ? .55 : .25);
    }
}
