package io.anuke.mindustry.ui.fragments;

import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.Input.Buttons;
import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.graphics.g2d.Batch;
import com.badlogic.gdx.graphics.g2d.BitmapFont;
import com.badlogic.gdx.graphics.g2d.GlyphLayout;
import com.badlogic.gdx.math.MathUtils;
import com.badlogic.gdx.utils.ObjectMap;
import io.anuke.mindustry.core.GameState.State;
import io.anuke.mindustry.core.PerfCounter;
import io.anuke.mindustry.graphics.Palette;
import io.anuke.mindustry.maps.generation.ChunkManager;
import io.anuke.ucore.core.Core;
import io.anuke.ucore.core.Settings;
import io.anuke.ucore.graphics.Draw;
import io.anuke.ucore.graphics.Fill;
import io.anuke.ucore.scene.Element;
import io.anuke.ucore.scene.Group;
import io.anuke.ucore.scene.event.InputEvent;
import io.anuke.ucore.scene.event.InputListener;
import io.anuke.ucore.scene.event.Touchable;
import io.anuke.ucore.scene.ui.layout.Table;
import io.anuke.ucore.util.Strings;

import java.lang.management.ManagementFactory;
import java.lang.management.MemoryMXBean;

import static io.anuke.mindustry.Vars.*;

public class PerformanceFragment extends Fragment{
    private static final long tileBytesEstimate = 192L;
    /** The skin font is generated at 2x, so the debug rows need a smaller scale to stay compact. */
    private static final float fontScale = 0.75f;
    private static final float budgetMs = 16.67f;

    private final ObjectMap<PerfCounter, Color> counterToColor = new ObjectMap<>();
    private Table panel;
    private PerfText topText, bottomText;
    private float infoTimer, systemTimer;

    //sampled off the render thread because some OS/JVM memory queries can block
    private volatile long asyncHeapUsed, asyncHeapMax, asyncJvm = -1, asyncProcess = -1;
    private volatile int asyncThreads;
    private volatile float asyncCpu = -1f;

    public PerformanceFragment(){
        counterToColor.put(PerfCounter.frame, Color.WHITE);
        counterToColor.put(PerfCounter.update, Color.ORANGE);
        counterToColor.put(PerfCounter.unitUpdate, Color.ROYAL);
        counterToColor.put(PerfCounter.buildingUpdate, Palette.surge);
        counterToColor.put(PerfCounter.powerUpdate, Palette.powerLight);
        counterToColor.put(PerfCounter.bulletUpdate, Palette.redDust);
        counterToColor.put(PerfCounter.entityMisc, Color.SKY);
        counterToColor.put(PerfCounter.stateUpdate, Color.CYAN);
        counterToColor.put(PerfCounter.pathfinding, Color.GOLD);
        counterToColor.put(PerfCounter.massAI, Color.CORAL);
        counterToColor.put(PerfCounter.chunks, Color.TAN);
        counterToColor.put(PerfCounter.render, Palette.portal);
        counterToColor.put(PerfCounter.space, Color.VIOLET);
        counterToColor.put(PerfCounter.reflections, Palette.lancerLaser);
        counterToColor.put(PerfCounter.blocks, Palette.accent);
        counterToColor.put(PerfCounter.units, Color.ROYAL);
        counterToColor.put(PerfCounter.bullets, Palette.redDust);
        counterToColor.put(PerfCounter.effects, Color.SCARLET);
        counterToColor.put(PerfCounter.overlays, Color.LIGHT_GRAY);
        counterToColor.put(PerfCounter.weather, Palette.lightishGray);
        counterToColor.put(PerfCounter.bloom, Palette.lightTrail);
        counterToColor.put(PerfCounter.lights, Palette.powerLight);
        counterToColor.put(PerfCounter.post, Color.MAGENTA);
        counterToColor.put(PerfCounter.ui, Palette.remove);
        counterToColor.put(PerfCounter.menuBackground, Color.PURPLE);
        counterToColor.put(PerfCounter.other, Color.PINK);
    }

    @Override
    public void build(Group parent){
        parent.fill(container -> {
            container.visible(() -> Settings.getBool("showperformance", false));
            container.top().left();
            container.marginLeft(12f).marginTop(8f);
            //only the panel itself should capture input; clicks elsewhere must reach the game
            container.setTouchable(Touchable.childrenOnly);

            panel = new Table("flat");
            panel.top().left();
            panel.margin(8f);
            panel.setTouchable(Touchable.enabled);
            panel.setTranslation(Settings.getInt("perfpanelx", 0), Settings.getInt("perfpanely", 0));
            panel.update(this::updatePanel);
            addDrag();

            container.add(panel).left().top();

            buildContent();
            startMetricsThread();
        });
    }

    /** Keeps expensive OS/JVM memory queries off the render thread. */
    private void startMetricsThread(){
        Thread thread = new Thread(() -> {
            int ticks = 0;

            while(true){
                try{
                    Runtime rt = Runtime.getRuntime();
                    asyncHeapUsed = rt.totalMemory() - rt.freeMemory();
                    asyncHeapMax = rt.maxMemory();
                    asyncJvm = jvmMemoryBytes();
                    asyncProcess = processMemoryBytes();
                    asyncThreads = threadCount();

                    //getProcessCpuLoad() can take tens of milliseconds on Windows, so query it less often
                    if(ticks % 2 == 0){
                        asyncCpu = cpuLoad();
                    }
                }catch(Throwable ignored){
                }

                ticks++;

                try{
                    Thread.sleep(1000L);
                }catch(InterruptedException e){
                    return;
                }
            }
        }, "mindustry-perf-metrics");

        thread.setDaemon(true);
        thread.start();
    }

    private void buildContent(){
        BitmapFont font = Core.skin.getFont("default-font");
        GlyphLayout measure = new GlyphLayout();

        float[] metrics = fontMetrics(font);
        float lineHeight = metrics[0], capHeight = metrics[1], descent = metrics[2];
        float panelWidth = measurePanelWidth(font, measure);

        topText = new PerfText(PerfCounter.displayedCounters.length, lineHeight, capHeight, descent);
        bottomText = new PerfText(3, lineHeight, capHeight, descent);

        float topHeight = (1 + topText.lines.length) * lineHeight;
        float bottomHeight = bottomText.lines.length * lineHeight;

        panel.add(topText).width(panelWidth).height(topHeight);
        panel.row();
        panel.add(new PerfGraph()).width(panelWidth).height(34f).padTop(5f);
        panel.row();
        panel.add(bottomText).width(panelWidth).height(bottomHeight).padTop(4f);

        updateTimings();
        updateSystemInfo();
        topText.updateLayouts(font);
        bottomText.updateLayouts(font);
    }

    /** Updates the profiler text without invalidating the scene layout every frame. */
    private void updatePanel(){
        clampPanel();

        float delta = Gdx.graphics.getDeltaTime();
        infoTimer -= delta;
        if(infoTimer <= 0f){
            infoTimer = 0.2f;
            updateTimings();
            topText.updateLayouts(Core.skin.getFont("default-font"));
        }

        systemTimer -= delta;
        if(systemTimer <= 0f){
            systemTimer = 1f;
            updateSystemInfo();
            bottomText.updateLayouts(Core.skin.getFont("default-font"));
        }
    }

    private void updateTimings(){
        float ms = PerfCounter.frame.valueMs();
        topText.title = "FPS " + Gdx.graphics.getFramesPerSecond() + "   frame " + format(ms) + "ms";
        topText.titleColor = frameColor(ms);

        for(int i = 0; i < PerfCounter.displayedCounters.length; i++){
            PerfCounter counter = PerfCounter.displayedCounters[i];
            topText.lines[i] = rowName(counter) + ": " + format(counter.valueMs()) + "ms";
            topText.colors[i] = counterToColor.get(counter, Color.WHITE);
        }
    }

    private void updateSystemInfo(){
        long used = asyncHeapUsed;
        long max = asyncHeapMax;
        bottomText.lines[0] = "Heap: " + Strings.toFixed(used / 1024f / 1024f, 1) + " / " +
            Strings.toFixed(max / 1024f / 1024f, 1) + " MB (" + Strings.toFixed(used * 100f / Math.max(1L, max), 1) + "%)";

        float cpu = asyncCpu;
        long jvm = asyncJvm;
        long process = asyncProcess;
        bottomText.lines[1] = "JVM: " + Strings.toFixed(jvm / 1024f / 1024f, 1) + " MB" +
            (process < 0 ? "" : "   Process: " + Strings.toFixed(process / 1024f / 1024f, 1) + " MB") +
            "   Threads: " + asyncThreads + (cpu < 0f ? "" : "   CPU: " + Strings.toFixed(cpu, 1) + "%");

        if(!world.isOpenWorld() || !(state.is(State.playing) || state.is(State.paused))){
            bottomText.lines[2] = "";
            return;
        }

        ChunkManager cm = world.chunks();
        int count = cm.getLoadedChunkCount();
        float avg = cm.chunksGenerated > 0 ? cm.totalChunkGenMs / cm.chunksGenerated : 0f;
        float mb = count * (ChunkManager.CHUNK_SIZE * ChunkManager.CHUNK_SIZE) * tileBytesEstimate / 1024f / 1024f;
        bottomText.lines[2] = "Chunks: " + count + " (~" + Strings.toFixed(mb, 1) + "MB est)  last: " +
            Strings.toFixed(cm.lastChunkGenMs, 1) + "ms  avg: " + Strings.toFixed(avg, 1) +
            "ms  total: " + cm.chunksGenerated;
    }

    private void addDrag(){
        panel.addListener(new InputListener(){
            private float startX, startY, startTranslationX, startTranslationY;
            private boolean dragging;

            @Override
            public boolean touchDown(InputEvent event, float x, float y, int pointer, int button){
                if(button != Buttons.LEFT && button != -1) return false;

                dragging = true;
                startX = event.getStageX();
                startY = event.getStageY();
                startTranslationX = panel.getTranslation().x;
                startTranslationY = panel.getTranslation().y;
                return true;
            }

            @Override
            public void touchDragged(InputEvent event, float x, float y, int pointer){
                if(!dragging) return;

                panel.setTranslation(startTranslationX + event.getStageX() - startX,
                    startTranslationY + event.getStageY() - startY);
                clampPanel();
            }

            @Override
            public void touchUp(InputEvent event, float x, float y, int pointer, int button){
                if(!dragging) return;

                dragging = false;
                Settings.putInt("perfpanelx", (int)panel.getTranslation().x);
                Settings.putInt("perfpanely", (int)panel.getTranslation().y);
                Settings.save();
            }
        });
    }

    /** Keeps the panel on screen after a drag or a window resize. */
    private void clampPanel(){
        if(panel.getWidth() <= 0f || panel.getHeight() <= 0f) return;

        float tx = panel.getTranslation().x, ty = panel.getTranslation().y;
        float minX = -panel.getX(), maxX = Core.scene.getWidth() - panel.getX() - panel.getWidth();
        float minY = -panel.getY(), maxY = Core.scene.getHeight() - panel.getY() - panel.getHeight();

        panel.setTranslation(MathUtils.clamp(tx, minX, Math.max(minX, maxX)),
            MathUtils.clamp(ty, minY, Math.max(minY, maxY)));
    }

    private static float[] fontMetrics(BitmapFont font){
        float oldScaleX = font.getData().scaleX, oldScaleY = font.getData().scaleY;
        font.getData().setScale(fontScale);
        float[] out = {font.getLineHeight(), font.getCapHeight(), font.getDescent()};
        font.getData().setScale(oldScaleX, oldScaleY);
        return out;
    }

    private static float measurePanelWidth(BitmapFont font, GlyphLayout layout){
        String[] samples = {
            "menuBackground: 8888.8ms",
            "Heap: 8888.8 / 8888.8 MB (100.0%)",
            "JVM: 8888.8 MB   Process: 8888.8 MB   Threads: 888   CPU: 100.0%",
            "Chunks: 8888 (~8888.8MB est)  last: 888.8ms  avg: 888.8ms  total: 888888"
        };

        float oldScaleX = font.getData().scaleX, oldScaleY = font.getData().scaleY;
        font.getData().setScale(fontScale);
        float max = 0f;
        for(String sample : samples){
            layout.setText(font, sample);
            max = Math.max(max, layout.width);
        }
        font.getData().setScale(oldScaleX, oldScaleY);
        return max + 8f;
    }

    private static String rowName(PerfCounter counter){
        return topLevel(counter) ? counter.name() : "  " + counter.name();
    }

    private static boolean topLevel(PerfCounter counter){
        return counter == PerfCounter.update || counter == PerfCounter.render ||
            counter == PerfCounter.ui || counter == PerfCounter.other;
    }

    private static Color frameColor(float ms){
        if(ms > budgetMs * 2f) return Color.SCARLET;
        if(ms > budgetMs) return Color.ORANGE;
        return Color.LIME;
    }

    private static String format(float ms){
        if(ms >= 100f) return Strings.toFixed(ms, 0);
        if(ms >= 10f) return Strings.toFixed(ms, 1);
        return Strings.toFixed(ms, 2);
    }

    private static int threadCount(){
        try{
            return ManagementFactory.getThreadMXBean().getThreadCount();
        }catch(Throwable ignore){
            return Thread.activeCount();
        }
    }

    private static float cpuLoad(){
        try{
            java.lang.management.OperatingSystemMXBean bean = ManagementFactory.getOperatingSystemMXBean();
            if(bean instanceof com.sun.management.OperatingSystemMXBean){
                double load = ((com.sun.management.OperatingSystemMXBean)bean).getProcessCpuLoad();
                return load < 0 ? -1f : (float)(load * 100f);
            }
        }catch(Throwable ignore){
        }
        return -1f;
    }

    /** Memory committed by the JVM: heap plus non-heap (metaspace, code cache, etc.). */
    private static long jvmMemoryBytes(){
        try{
            MemoryMXBean bean = ManagementFactory.getMemoryMXBean();
            return bean.getHeapMemoryUsage().getCommitted() + bean.getNonHeapMemoryUsage().getCommitted();
        }catch(Throwable ignore){
            return Runtime.getRuntime().totalMemory();
        }
    }

    /** OS process committed memory; matches the commit size shown by the OS. */
    private static long processMemoryBytes(){
        try{
            java.lang.management.OperatingSystemMXBean bean = ManagementFactory.getOperatingSystemMXBean();
            if(bean instanceof com.sun.management.OperatingSystemMXBean){
                return ((com.sun.management.OperatingSystemMXBean)bean).getCommittedVirtualMemorySize();
            }
        }catch(Throwable ignore){
        }
        return -1;
    }

    /**
     * Draws text directly and keeps pre-built glyph layouts, so changing values never invalidates
     * the Table hierarchy. Labels would force a full-scene relayout every time a number changed.
     */
    private static class PerfText extends Element{
        String title;
        Color titleColor = Color.WHITE;
        final String[] lines;
        final Color[] colors;
        final GlyphLayout[] layouts;
        final GlyphLayout titleLayout = new GlyphLayout();
        final float lineHeight, capHeight, descent;

        PerfText(int lineCount, float lineHeight, float capHeight, float descent){
            lines = new String[lineCount];
            colors = new Color[lineCount];
            layouts = new GlyphLayout[lineCount];
            this.lineHeight = lineHeight;
            this.capHeight = capHeight;
            this.descent = descent;

            for(int i = 0; i < lineCount; i++){
                lines[i] = "";
                colors[i] = Color.LIGHT_GRAY;
                layouts[i] = new GlyphLayout();
            }
        }

        void updateLayouts(BitmapFont font){
            float oldScaleX = font.getData().scaleX, oldScaleY = font.getData().scaleY;
            Color oldColor = font.getColor();
            float oldR = oldColor.r, oldG = oldColor.g, oldB = oldColor.b, oldA = oldColor.a;

            font.getData().setScale(fontScale);
            if(title != null){
                font.setColor(titleColor);
                titleLayout.setText(font, title);
            }
            for(int i = 0; i < lines.length; i++){
                font.setColor(colors[i]);
                layouts[i].setText(font, lines[i]);
            }

            font.getData().setScale(oldScaleX, oldScaleY);
            font.setColor(oldR, oldG, oldB, oldA);
        }

        @Override
        public void draw(Batch batch, float parentAlpha){
            BitmapFont font = Core.skin.getFont("default-font");
            float oldScaleX = font.getData().scaleX, oldScaleY = font.getData().scaleY;
            font.getData().setScale(fontScale);

            float x = getX();
            float slotBottom = getY() + getHeight();

            if(title != null){
                slotBottom -= lineHeight;
                drawLayout(batch, font, titleLayout, x, slotBottom);
            }

            for(int i = 0; i < layouts.length; i++){
                slotBottom -= lineHeight;
                drawLayout(batch, font, layouts[i], x, slotBottom);
            }

            font.getData().setScale(oldScaleX, oldScaleY);
        }

        private void drawLayout(Batch batch, BitmapFont font, GlyphLayout layout, float x, float slotBottom){
            if(layout.width <= 0f && layout.height <= 0f) return;
            font.draw(batch, layout, x, slotBottom + lineHeight - capHeight + descent);
        }
    }

    /** Scrolling history of frame times with a 60fps budget line. */
    private static class PerfGraph extends Element{
        private final float[] samples = new float[120];
        private int index, count;

        @Override
        public void act(float delta){
            super.act(delta);

            samples[index++] = PerfCounter.frame.latestMs();
            if(index >= samples.length){
                index = 0;
            }
            if(count < samples.length){
                count++;
            }
        }

        @Override
        public void draw(Batch batch, float parentAlpha){
            float x = getX(), y = getY(), w = getWidth(), h = getHeight();

            Draw.color(0f, 0f, 0f, 0.55f);
            Fill.crect(x, y, w, h);

            float scale = budgetMs;
            for(int i = 0; i < count; i++){
                scale = Math.max(scale, samples[i]);
            }

            float budgetY = Math.min(h - 1f, h * budgetMs / scale);
            Draw.color(Color.LIME.r, Color.LIME.g, Color.LIME.b, 0.4f);
            Fill.crect(x, y + budgetY, w, 1f);

            float barWidth = w / samples.length;
            for(int i = 0; i < count; i++){
                float value = samples[(index - count + i + samples.length) % samples.length];
                float barHeight = Math.min(h, h * value / scale);
                Color color = value > budgetMs * 2f ? Color.SCARLET : value > budgetMs ? Color.ORANGE : Color.LIME;

                Draw.color(color.r, color.g, color.b, 0.85f);
                Fill.crect(x + i * barWidth, y, Math.max(1f, barWidth - 1f), barHeight);
            }

            Draw.reset();
        }
    }
}
