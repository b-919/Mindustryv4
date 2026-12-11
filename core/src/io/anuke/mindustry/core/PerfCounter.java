package io.anuke.mindustry.core;

import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.utils.TimeUtils;

/**
 * Per-frame timing buckets. Every counter accumulates nanoseconds between begin() and end()
 * and is sampled once per frame by {@link #updateAll()}, which must run at the start of the
 * frame so the values shown by the profiler are the previous frame's complete totals.
 */
public enum PerfCounter{
    frame, update, stateUpdate, unitUpdate, buildingUpdate, powerUpdate, bulletUpdate, entityMisc,
    pathfinding, massAI, chunks,
    render, space, menuBackground, reflections, blocks, units, bullets, effects, overlays, weather, bloom, lights, post,
    ui, other;

    public static final PerfCounter[] all = values();
    /** Order the rows are shown in by the performance fragment; nested entries are indented. */
    public static final PerfCounter[] displayedCounters = {
        update, unitUpdate, buildingUpdate, powerUpdate, bulletUpdate, entityMisc, stateUpdate,
        pathfinding, massAI, chunks,
        render, space, reflections, blocks, units, bullets, effects, overlays, weather, bloom, lights, post,
        ui, menuBackground, other
    };

    /** Frames averaged for the displayed value. */
    private static final int meanWindow = 60;

    private static long lastFrame = -1;

    private final float[] samples = new float[meanWindow];
    private int sampleIndex, sampleCount;
    private float sum, lastMs, meanMs;

    private long lastTimeNS, beginTimeNS, lastUpdateFrame = -1;

    /** Starts a timed section. */
    public void begin(){
        beginTimeNS = TimeUtils.nanoTime();
    }

    /** Ends a timed section and adds it to this frame's total. */
    public void end(){
        lastTimeNS += TimeUtils.nanoTime() - beginTimeNS;
    }

    /** Adds time that was measured elsewhere. */
    public void add(long nanos){
        lastTimeNS += nanos;
    }

    /** Smoothed duration, in milliseconds. */
    public float valueMs(){
        return meanMs;
    }

    /** Duration of the most recent completed frame, in milliseconds. */
    public float latestMs(){
        return lastMs;
    }

    private void checkUpdate(){
        long frameId = Gdx.graphics.getFrameId();
        if(lastUpdateFrame == frameId) return;

        lastUpdateFrame = frameId;
        push(lastTimeNS / 1_000_000f);
        lastTimeNS = 0;
    }

    private void push(float ms){
        if(sampleCount < samples.length){
            samples[sampleIndex] = ms;
            sampleCount++;
            sum += ms;
        }else{
            sum += ms - samples[sampleIndex];
            samples[sampleIndex] = ms;
        }

        sampleIndex++;
        if(sampleIndex >= samples.length){
            sampleIndex = 0;
        }

        lastMs = ms;
        meanMs = sampleCount == 0 ? 0f : sum / sampleCount;
    }

    /** Samples every counter once per frame and derives the unmeasured remainder. */
    public static void updateAll(){
        long frameId = Gdx.graphics.getFrameId();
        if(lastFrame == frameId) return;
        lastFrame = frameId;

        for(PerfCounter counter : all){
            if(counter == other) continue;
            counter.checkUpdate();
        }

        //world, control, audio, network and module bookkeeping are not individually timed
        other.push(Math.max(0f, frame.meanMs - update.meanMs - render.meanMs - ui.meanMs));
    }
}
