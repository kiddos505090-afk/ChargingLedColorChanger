package com.panther.ledtoggle;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import java.io.BufferedInputStream;
import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Locale;

public class MainActivity extends Activity {

    private TextView statusText;
    private View statusDot;
    private View colorPreview;
    private TextView rgbReadout;
    private TextView speedLabel;
    private TextView activeLogText;
    private TextView termLogText;
    private ScrollView termScroll;
    private QuestModelView modelView;

    private final Handler uiHandler = new Handler(Looper.getMainLooper());
    private final SimpleDateFormat tsFmt = new SimpleDateFormat("HH:mm:ss", Locale.US);
    private final StringBuilder termBuffer = new StringBuilder();
    private volatile boolean activeLogEnabled = true;
    private volatile boolean rainbowActive = false;
    private volatile boolean pollRunning = false;
    private int currentDelayMs = 40;
    private long lastLogUiUpdateMs = 0L;
    private int liveLedColor = Color.parseColor("#6C757D");

    private static final String PID_FILE = "/data/local/tmp/panther_led.pid";
    private static final String BAK_FILE = "/data/local/tmp/panther_led.bak";

    private static final String INSTRUCTIONS_COPY =
        "Panther LED - Meta Quest side RGB indicator controller\n\n" +
        "Requirements:\n" +
        "- Temporary root active for the current boot (Tiramisu)\n" +
        "- Superuser granted to Panther LED (com.panther.ledtoggle) in SukiSU Nova\n" +
        "- Re-run Tiramisu after a reboot before tapping any control\n\n" +
        "Install via ADB:\n" +
        "adb install -r ledtoggle.apk\n" +
        "adb shell am start -n com.panther.ledtoggle/.MainActivity\n\n" +
        "Notes:\n" +
        "- Controls the side RGB LED on pmxr2230 (red, green, blue).\n" +
        "- The front center indicator (white:indicator) is single-color white GPIO.\n" +
        "- Nothing is flashed permanently; a reboot restores stock behavior.";

    private static final String SAVE_STOCK =
        "if [ ! -f " + BAK_FILE + " ]; then " +
        "for c in red green blue; do " +
        "d=/sys/class/leds/$c; " +
        "t=$(sed -n 's/.*\\[\\([^]]*\\)\\].*/\\1/p' $d/trigger 2>/dev/null); " +
        "b=$(cat $d/brightness 2>/dev/null || echo 0); " +
        "echo \"$c ${t:-none} $b\"; " +
        "done > " + BAK_FILE + "; fi; ";

    private static final String RESTORE_STOCK =
        "if [ -f " + BAK_FILE + " ]; then " +
        "while read c t b; do " +
        "d=/sys/class/leds/$c; " +
        "echo \"$t\" > $d/trigger 2>/dev/null; " +
        "echo \"$b\" > $d/brightness 2>/dev/null; " +
        "done < " + BAK_FILE + "; " +
        "rm -f " + BAK_FILE + "; " +
        "else " +
        "for c in red green blue; do echo 0 > /sys/class/leds/$c/brightness 2>/dev/null; done; " +
        "fi; ";

    private static final String STOP_OLD =
        "if [ -f " + PID_FILE + " ]; then kill $(cat " + PID_FILE + ") 2>/dev/null; rm -f " + PID_FILE + "; fi; ";

    private static final String READ_STATE =
        "r=$(cat /sys/class/leds/red/brightness 2>/dev/null || echo ?); " +
        "g=$(cat /sys/class/leds/green/brightness 2>/dev/null || echo ?); " +
        "b=$(cat /sys/class/leds/blue/brightness 2>/dev/null || echo ?); " +
        "mr=$(cat /sys/class/leds/red/max_brightness 2>/dev/null || echo 255); " +
        "mg=$(cat /sys/class/leds/green/max_brightness 2>/dev/null || echo 255); " +
        "mb=$(cat /sys/class/leds/blue/max_brightness 2>/dev/null || echo 255); " +
        "tr=$(sed -n 's/.*\\[\\([^]]*\\)\\].*/\\1/p' /sys/class/leds/red/trigger 2>/dev/null); " +
        "pid=$(cat " + PID_FILE + " 2>/dev/null || echo none); " +
        "echo \"RGB=$r,$g,$b MAX=$mr,$mg,$mb TRIG=${tr:-none} PID=$pid\"";

    private static final String FAST_SAMPLE =
        "read r < /sys/class/leds/red/brightness 2>/dev/null || r=?; " +
        "read g < /sys/class/leds/green/brightness 2>/dev/null || g=?; " +
        "read b < /sys/class/leds/blue/brightness 2>/dev/null || b=?; " +
        "echo \"RGB=$r,$g,$b MAX=$MR,$MG,$MB\"";

    private static final String RAINBOW_SH =
        "#!/system/bin/sh\n" +
        "echo $$ > " + PID_FILE + "\n" +
        "DELAY=\"${1:-0.04}\"\n" +
        "R=\"/sys/class/leds/red\"\n" +
        "G=\"/sys/class/leds/green\"\n" +
        "B=\"/sys/class/leds/blue\"\n" +
        "MR=$(cat \"$R/max_brightness\" 2>/dev/null || echo 255)\n" +
        "MG=$(cat \"$G/max_brightness\" 2>/dev/null || echo 255)\n" +
        "MB=$(cat \"$B/max_brightness\" 2>/dev/null || echo 255)\n" +
        "for d in \"$R\" \"$G\" \"$B\"; do echo none > \"$d/trigger\" 2>/dev/null; done\n" +
        "set_rgb() {\n" +
        "  echo $(( $1 * MR / 255 )) > \"$R/brightness\"\n" +
        "  echo $(( $2 * MG / 255 )) > \"$G/brightness\"\n" +
        "  echo $(( $3 * MB / 255 )) > \"$B/brightness\"\n" +
        "}\n" +
        "while true; do\n" +
        "  for v in 0 32 64 96 128 160 192 224 255; do set_rgb 255 \"$v\" 0; sleep \"$DELAY\"; done\n" +
        "  for v in 255 224 192 160 128 96 64 32 0; do set_rgb \"$v\" 255 0; sleep \"$DELAY\"; done\n" +
        "  for v in 0 32 64 96 128 160 192 224 255; do set_rgb 0 255 \"$v\"; sleep \"$DELAY\"; done\n" +
        "  for v in 255 224 192 160 128 96 64 32 0; do set_rgb 0 \"$v\" 255; sleep \"$DELAY\"; done\n" +
        "  for v in 0 32 64 96 128 160 192 224 255; do set_rgb \"$v\" 0 255; sleep \"$DELAY\"; done\n" +
        "  for v in 255 224 192 160 128 96 64 32 0; do set_rgb 255 0 \"$v\"; sleep \"$DELAY\"; done\n" +
        "done\n";

    private static final String HOLD_SH =
        "#!/system/bin/sh\n" +
        "echo $$ > " + PID_FILE + "\n" +
        "R=\"/sys/class/leds/red\"\n" +
        "G=\"/sys/class/leds/green\"\n" +
        "B=\"/sys/class/leds/blue\"\n" +
        "MR=$(cat \"$R/max_brightness\" 2>/dev/null || echo 255)\n" +
        "MG=$(cat \"$G/max_brightness\" 2>/dev/null || echo 255)\n" +
        "MB=$(cat \"$B/max_brightness\" 2>/dev/null || echo 255)\n" +
        "while true; do\n" +
        "  echo $(( ${1:-180} * MR / 255 )) > \"$R/brightness\"\n" +
        "  echo $(( ${2:-0} * MG / 255 )) > \"$G/brightness\"\n" +
        "  echo $(( ${3:-255} * MB / 255 )) > \"$B/brightness\"\n" +
        "  sleep 0.5\n" +
        "done\n";

    private Thread pollThread;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        File rainbowFile = writeScript("r.sh", RAINBOW_SH);
        File holdFile = writeScript("h.sh", HOLD_SH);

        String deviceCode = (Build.DEVICE != null ? Build.DEVICE : "unknown").trim();
        String headsetName = resolveHeadsetName(deviceCode);
        String incremental = (Build.VERSION.INCREMENTAL != null ? Build.VERSION.INCREMENTAL : "unknown").trim();
        final String fullInfoCopy = headsetName + " (Build " + incremental + ")\n\n" + INSTRUCTIONS_COPY;

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.parseColor("#0F1218"));
        root.setPadding(36, 32, 36, 32);

        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(4, 0, 4, 24);

        TextView title = new TextView(this);
        title.setText("Panther LED");
        title.setTextColor(Color.WHITE);
        title.setTextSize(22f);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setLayoutParams(new LinearLayout.LayoutParams(
            0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f
        ));
        header.addView(title);

        LinearLayout pill = new LinearLayout(this);
        pill.setOrientation(LinearLayout.HORIZONTAL);
        pill.setGravity(Gravity.CENTER_VERTICAL);
        pill.setPadding(20, 10, 22, 10);
        pill.setBackground(roundRect("#1A202C", "#2D3748", 2, 40));

        statusDot = new View(this);
        LinearLayout.LayoutParams dotParams = new LinearLayout.LayoutParams(20, 20);
        dotParams.setMargins(0, 0, 12, 0);
        statusDot.setLayoutParams(dotParams);
        setDotColor(liveLedColor);
        pill.addView(statusDot);

        statusText = new TextView(this);
        statusText.setText("Stock");
        statusText.setTextColor(Color.parseColor("#E2E8F0"));
        statusText.setTextSize(13f);
        pill.addView(statusText);
        header.addView(pill);
        root.addView(header);

        LinearLayout tabBar = new LinearLayout(this);
        tabBar.setOrientation(LinearLayout.HORIZONTAL);
        tabBar.setPadding(6, 6, 6, 6);
        tabBar.setBackground(roundRect("#161B24", "#252D3D", 1, 20));
        LinearLayout.LayoutParams tabBarParams = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        );
        tabBarParams.setMargins(0, 0, 0, 24);
        tabBar.setLayoutParams(tabBarParams);

        Button tabControls = makeTabButton("Controls");
        Button tabColor = makeTabButton("Color");
        Button tabLogs = makeTabButton("Logs");
        Button tabInfo = makeTabButton("Info");
        tabBar.addView(tabControls);
        tabBar.addView(tabColor);
        tabBar.addView(tabLogs);
        tabBar.addView(tabInfo);
        root.addView(tabBar);

        // Tab 1: Controls
        LinearLayout paneControls = makeCard();
        Button btnRainbow = makeActionButton("Start Rainbow Cycle", "#2563EB", "#FFFFFF");
        Button btnFreeze = makeActionButton("Freeze Color", "#1F2937", "#E5E7EB");
        Button btnStop = makeActionButton("Stop / Stock", "#3F1D24", "#FCA5A5");
        paneControls.addView(btnRainbow);

        speedLabel = new TextView(this);
        speedLabel.setText("Step delay: 0.04s (40 ms)");
        speedLabel.setTextColor(Color.parseColor("#CBD5E1"));
        speedLabel.setTextSize(13f);
        speedLabel.setPadding(4, 16, 0, 4);
        paneControls.addView(speedLabel);

        SeekBar seekSpeed = new SeekBar(this);
        seekSpeed.setMax(190);
        seekSpeed.setProgress(currentDelayMs - 10);
        LinearLayout.LayoutParams speedParams = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        );
        speedParams.bottomMargin = 12;
        seekSpeed.setLayoutParams(speedParams);
        paneControls.addView(seekSpeed);

        paneControls.addView(btnFreeze);
        paneControls.addView(btnStop);

        // Tab 2: Color
        LinearLayout paneColor = makeCard();
        paneColor.setVisibility(View.GONE);

        LinearLayout previewRow = new LinearLayout(this);
        previewRow.setOrientation(LinearLayout.HORIZONTAL);
        previewRow.setGravity(Gravity.CENTER_VERTICAL);
        previewRow.setPadding(0, 0, 0, 16);

        colorPreview = new View(this);
        LinearLayout.LayoutParams prevParams = new LinearLayout.LayoutParams(44, 44);
        prevParams.setMargins(0, 0, 16, 0);
        colorPreview.setLayoutParams(prevParams);
        colorPreview.setBackground(roundRect(Color.rgb(180, 0, 255), Color.WHITE, 2, 12));
        previewRow.addView(colorPreview);

        rgbReadout = new TextView(this);
        rgbReadout.setText("Color: 180, 0, 255");
        rgbReadout.setTextColor(Color.parseColor("#F1F5F9"));
        rgbReadout.setTextSize(16f);
        previewRow.addView(rgbReadout);
        paneColor.addView(previewRow);

        SeekBar seekR = makeSlider(180);
        SeekBar seekG = makeSlider(0);
        SeekBar seekB = makeSlider(255);
        paneColor.addView(makeSliderLabel("Red", "#F87171"));
        paneColor.addView(seekR);
        paneColor.addView(makeSliderLabel("Green", "#4ADE80"));
        paneColor.addView(seekG);
        paneColor.addView(makeSliderLabel("Blue", "#60A5FA"));
        paneColor.addView(seekB);

        Button btnSolid = makeActionButton("Hold Solid RGB", "#2563EB", "#FFFFFF");
        LinearLayout.LayoutParams holdParams = (LinearLayout.LayoutParams) btnSolid.getLayoutParams();
        holdParams.topMargin = 20;
        btnSolid.setLayoutParams(holdParams);
        paneColor.addView(btnSolid);

        TextView presetHeading = new TextView(this);
        presetHeading.setText("Presets");
        presetHeading.setTextColor(Color.parseColor("#94A3B8"));
        presetHeading.setTextSize(13f);
        presetHeading.setPadding(4, 18, 0, 8);
        paneColor.addView(presetHeading);

        LinearLayout presetRow = new LinearLayout(this);
        presetRow.setOrientation(LinearLayout.HORIZONTAL);
        presetRow.setLayoutParams(new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ));

        String[] presetNames = {"No Cmd", "Cyan", "Purple", "Pink"};
        int[][] presetRgb = {
            {55, 24, 255},
            {0, 255, 255},
            {180, 0, 255},
            {255, 20, 147}
        };

        for (int i = 0; i < presetNames.length; i++) {
            final String pName = presetNames[i];
            final int pr = presetRgb[i][0];
            final int pg = presetRgb[i][1];
            final int pb = presetRgb[i][2];
            Button chip = makeMiniButton(pName);
            LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(0, 76, 1f);
            if (i < presetNames.length - 1) {
                cp.rightMargin = 8;
            }
            chip.setLayoutParams(cp);
            chip.setOnClickListener(v -> {
                rainbowActive = false;
                seekR.setProgress(pr);
                seekG.setProgress(pg);
                seekB.setProgress(pb);
                setDotColor(Color.rgb(pr, pg, pb));
                runRoot(
                    STOP_OLD + SAVE_STOCK + "nohup /system/bin/sh " + holdFile.getAbsolutePath() + " " + pr + " " + pg + " " + pb + " >/dev/null 2>&1 </dev/null & echo holding",
                    pName,
                    "preset " + pName.toLowerCase(Locale.US)
                );
            });
            presetRow.addView(chip);
        }
        paneColor.addView(presetRow);

        // Tab 3: Logs (only actual log streams use terminal boxes)
        LinearLayout paneLogs = makeCard();
        paneLogs.setVisibility(View.GONE);

        LinearLayout activeHeader = new LinearLayout(this);
        activeHeader.setOrientation(LinearLayout.HORIZONTAL);
        activeHeader.setGravity(Gravity.CENTER_VERTICAL);

        TextView activeLabel = new TextView(this);
        activeLabel.setText("Live LED State");
        activeLabel.setTextColor(Color.parseColor("#F1F5F9"));
        activeLabel.setTextSize(14f);
        activeLabel.setTypeface(Typeface.DEFAULT_BOLD);
        activeLabel.setLayoutParams(new LinearLayout.LayoutParams(
            0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f
        ));
        activeHeader.addView(activeLabel);

        Button btnTogglePoll = makeMiniButton("Pause");
        activeHeader.addView(btnTogglePoll);
        paneLogs.addView(activeHeader);

        activeLogText = new TextView(this);
        activeLogText.setTypeface(Typeface.MONOSPACE);
        activeLogText.setTextColor(Color.parseColor("#7EE787"));
        activeLogText.setBackground(roundRect("#0A0D12", "#1F2937", 1, 12));
        activeLogText.setPadding(16, 12, 16, 12);
        activeLogText.setTextSize(12f);
        activeLogText.setText("waiting for first poll...");
        LinearLayout.LayoutParams activeParams = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        );
        activeParams.setMargins(0, 8, 0, 18);
        activeLogText.setLayoutParams(activeParams);
        paneLogs.addView(activeLogText);

        LinearLayout termHeader = new LinearLayout(this);
        termHeader.setOrientation(LinearLayout.HORIZONTAL);
        termHeader.setGravity(Gravity.CENTER_VERTICAL);

        TextView termLabel = new TextView(this);
        termLabel.setText("Command Log");
        termLabel.setTextColor(Color.parseColor("#F1F5F9"));
        termLabel.setTextSize(14f);
        termLabel.setTypeface(Typeface.DEFAULT_BOLD);
        termLabel.setLayoutParams(new LinearLayout.LayoutParams(
            0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f
        ));
        termHeader.addView(termLabel);

        Button btnCopyLog = makeMiniButton("Copy");
        LinearLayout.LayoutParams copyParams = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
        );
        copyParams.rightMargin = 10;
        btnCopyLog.setLayoutParams(copyParams);
        termHeader.addView(btnCopyLog);

        Button btnClearLog = makeMiniButton("Clear");
        termHeader.addView(btnClearLog);
        paneLogs.addView(termHeader);

        termScroll = new ScrollView(this);
        termScroll.setBackground(roundRect("#0A0D12", "#1F2937", 1, 12));
        LinearLayout.LayoutParams scrollParams = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, 240
        );
        scrollParams.topMargin = 8;
        termScroll.setLayoutParams(scrollParams);

        termLogText = new TextView(this);
        termLogText.setTypeface(Typeface.MONOSPACE);
        termLogText.setTextColor(Color.parseColor("#CBD5E1"));
        termLogText.setPadding(16, 12, 16, 12);
        termLogText.setTextSize(11f);
        termScroll.addView(termLogText);
        paneLogs.addView(termScroll);

        // Tab 4: Info (plain clean typography directly on the card, no boxes around prose)
        LinearLayout paneInfo = makeCard();
        paneInfo.setVisibility(View.GONE);

        TextView headsetTitle = new TextView(this);
        headsetTitle.setText(headsetName);
        headsetTitle.setTextColor(Color.WHITE);
        headsetTitle.setTextSize(20f);
        headsetTitle.setTypeface(Typeface.DEFAULT_BOLD);
        paneInfo.addView(headsetTitle);

        TextView buildSubtitle = new TextView(this);
        buildSubtitle.setText("Build " + incremental);
        buildSubtitle.setTextColor(Color.parseColor("#94A3B8"));
        buildSubtitle.setTextSize(14f);
        buildSubtitle.setPadding(0, 4, 0, 16);
        paneInfo.addView(buildSubtitle);

        modelView = new QuestModelView(this, deviceCode);
        modelView.setLedColor(liveLedColor);
        LinearLayout.LayoutParams modelParams = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, 310
        );
        modelParams.setMargins(0, 0, 0, 20);
        modelView.setLayoutParams(modelParams);
        paneInfo.addView(modelView);

        LinearLayout infoHeader = new LinearLayout(this);
        infoHeader.setOrientation(LinearLayout.HORIZONTAL);
        infoHeader.setGravity(Gravity.CENTER_VERTICAL);
        infoHeader.setPadding(0, 4, 0, 8);

        TextView infoLabel = new TextView(this);
        infoLabel.setText("Instructions");
        infoLabel.setTextColor(Color.WHITE);
        infoLabel.setTextSize(16f);
        infoLabel.setTypeface(Typeface.DEFAULT_BOLD);
        infoLabel.setLayoutParams(new LinearLayout.LayoutParams(
            0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f
        ));
        infoHeader.addView(infoLabel);

        Button btnCopyInfo = makeMiniButton("Copy");
        infoHeader.addView(btnCopyInfo);
        paneInfo.addView(infoHeader);

        addSectionHeading(paneInfo, "Requirements");
        addBodyText(paneInfo,
            "Temporary root needs to be active for this boot via Tiramisu, with Superuser granted to Panther LED in SukiSU Nova. After a reboot, run Tiramisu again before toggling the LED.");

        addSectionHeading(paneInfo, "Using the tabs");
        addBodyText(paneInfo,
            "Controls starts the rainbow cycle, sets the step delay from 10 ms to 200 ms, freezes the current color, or restores stock behavior. Color mixes any RGB shade and keeps it locked even when plugged into USB power. Logs shows the live sysfs values and recent root commands.");

        addSectionHeading(paneInfo, "Hardware notes");
        addBodyText(paneInfo,
            "This targets the side RGB indicator on pmxr2230 (red, green, and blue). The front center light (white:indicator) is a single-color white GPIO LED, not RGB. Nothing is flashed permanently, so restarting puts everything back to stock.");

        ScrollView bodyScroll = new ScrollView(this);
        LinearLayout bodyWrap = new LinearLayout(this);
        bodyWrap.setOrientation(LinearLayout.VERTICAL);
        bodyWrap.addView(paneControls);
        bodyWrap.addView(paneColor);
        bodyWrap.addView(paneLogs);
        bodyWrap.addView(paneInfo);
        bodyScroll.addView(bodyWrap);
        root.addView(bodyScroll);

        setContentView(root);

        Button[] tabs = {tabControls, tabColor, tabLogs, tabInfo};
        View[] panes = {paneControls, paneColor, paneLogs, paneInfo};
        selectTab(0, tabs, panes);

        tabControls.setOnClickListener(v -> selectTab(0, tabs, panes));
        tabColor.setOnClickListener(v -> selectTab(1, tabs, panes));
        tabLogs.setOnClickListener(v -> selectTab(2, tabs, panes));
        tabInfo.setOnClickListener(v -> selectTab(3, tabs, panes));

        seekSpeed.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                currentDelayMs = progress + 10;
                speedLabel.setText("Step delay: " + formatDelay(currentDelayMs) + "s (" + currentDelayMs + " ms)");
            }
            @Override public void onStartTrackingTouch(SeekBar seekBar) {}
            @Override
            public void onStopTrackingTouch(SeekBar seekBar) {
                if (rainbowActive) {
                    String delaySec = formatDelay(currentDelayMs);
                    runRoot(
                        STOP_OLD + SAVE_STOCK + "nohup /system/bin/sh " + rainbowFile.getAbsolutePath() + " " + delaySec + " >/dev/null 2>&1 </dev/null & echo speed=" + delaySec,
                        "Rainbow " + currentDelayMs + "ms",
                        "speed"
                    );
                }
            }
        });

        final long[] lastLiveWriteMs = {0L};
        final BufferedWriter[] liveSuWriter = {null};
        final Runnable ensureLiveWriter = () -> {
            if (liveSuWriter[0] != null) return;
            try {
                String suBin = new File("/system/bin/su").exists() ? "/system/bin/su" : "su";
                Process p = new ProcessBuilder(suBin).redirectErrorStream(true).start();
                BufferedWriter bw = new BufferedWriter(new OutputStreamWriter(p.getOutputStream(), StandardCharsets.UTF_8));
                bw.write("MR=$(cat /sys/class/leds/red/max_brightness 2>/dev/null || echo 255); " +
                         "MG=$(cat /sys/class/leds/green/max_brightness 2>/dev/null || echo 255); " +
                         "MB=$(cat /sys/class/leds/blue/max_brightness 2>/dev/null || echo 255); " +
                         "for c in red green blue; do echo none > /sys/class/leds/$c/trigger 2>/dev/null; done\n");
                bw.flush();
                liveSuWriter[0] = bw;
            } catch (Exception ignored) {
            }
        };

        SeekBar.OnSeekBarChangeListener sliderListener = new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                int r = seekR.getProgress();
                int g = seekG.getProgress();
                int b = seekB.getProgress();
                rgbReadout.setText("Color: " + r + ", " + g + ", " + b);
                colorPreview.setBackground(roundRect(Color.rgb(r, g, b), Color.WHITE, 2, 12));
                if (!fromUser) return;
                rainbowActive = false;
                setDotColor(Color.rgb(r, g, b));
                long now = System.currentTimeMillis();
                if (now - lastLiveWriteMs[0] >= 40L) {
                    lastLiveWriteMs[0] = now;
                    new Thread(() -> {
                        try {
                            ensureLiveWriter.run();
                            if (liveSuWriter[0] != null) {
                                liveSuWriter[0].write(
                                    "echo $(( " + r + " * MR / 255 )) > /sys/class/leds/red/brightness; " +
                                    "echo $(( " + g + " * MG / 255 )) > /sys/class/leds/green/brightness; " +
                                    "echo $(( " + b + " * MB / 255 )) > /sys/class/leds/blue/brightness\n"
                                );
                                liveSuWriter[0].flush();
                            }
                        } catch (Exception ignored) {
                            liveSuWriter[0] = null;
                        }
                    }).start();
                }
            }
            @Override
            public void onStartTrackingTouch(SeekBar seekBar) {
                rainbowActive = false;
            }
            @Override
            public void onStopTrackingTouch(SeekBar seekBar) {
                int r = seekR.getProgress();
                int g = seekG.getProgress();
                int b = seekB.getProgress();
                setDotColor(Color.rgb(r, g, b));
                runRoot(
                    STOP_OLD + SAVE_STOCK + "nohup /system/bin/sh " + holdFile.getAbsolutePath() + " " + r + " " + g + " " + b + " >/dev/null 2>&1 </dev/null & echo holding",
                    "Hold " + r + "," + g + "," + b,
                    "live " + r + "," + g + "," + b
                );
            }
        };
        seekR.setOnSeekBarChangeListener(sliderListener);
        seekG.setOnSeekBarChangeListener(sliderListener);
        seekB.setOnSeekBarChangeListener(sliderListener);

        appendLog("init: " + headsetName + " build " + incremental + " | mesh=" + modelView.meshSource);

        btnRainbow.setOnClickListener(v -> {
            rainbowActive = true;
            String delaySec = formatDelay(currentDelayMs);
            runRoot(
                STOP_OLD + SAVE_STOCK + "nohup /system/bin/sh " + rainbowFile.getAbsolutePath() + " " + delaySec + " >/dev/null 2>&1 </dev/null & echo started",
                "Rainbow " + currentDelayMs + "ms",
                "rainbow"
            );
        });

        btnFreeze.setOnClickListener(v -> {
            rainbowActive = false;
            runRoot(
                STOP_OLD + READ_STATE,
                "Frozen",
                "freeze"
            );
        });

        btnSolid.setOnClickListener(v -> {
            rainbowActive = false;
            int r = seekR.getProgress();
            int g = seekG.getProgress();
            int b = seekB.getProgress();
            setDotColor(Color.rgb(r, g, b));
            runRoot(
                STOP_OLD + SAVE_STOCK + "nohup /system/bin/sh " + holdFile.getAbsolutePath() + " " + r + " " + g + " " + b + " >/dev/null 2>&1 </dev/null & echo holding",
                "Hold " + r + "," + g + "," + b,
                "hold " + r + "," + g + "," + b
            );
        });

        btnStop.setOnClickListener(v -> {
            rainbowActive = false;
            setDotColor(Color.parseColor("#6C757D"));
            runRoot(
                STOP_OLD + RESTORE_STOCK + READ_STATE,
                "Stock",
                "stock"
            );
        });

        btnTogglePoll.setOnClickListener(v -> {
            activeLogEnabled = !activeLogEnabled;
            btnTogglePoll.setText(activeLogEnabled ? "Pause" : "Resume");
            appendLog("active-log: " + (activeLogEnabled ? "resumed" : "paused"));
        });

        btnCopyLog.setOnClickListener(v -> {
            ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null) {
                String payload = headsetName + " (Build " + incremental + ")\nACTIVE: " + activeLogText.getText() + "\n\n" + termBuffer.toString();
                cm.setPrimaryClip(ClipData.newPlainText("Panther LED Logs", payload));
                appendLog("clipboard: copied active + terminal logs");
            }
        });

        btnCopyInfo.setOnClickListener(v -> {
            ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null) {
                cm.setPrimaryClip(ClipData.newPlainText("Panther LED Instructions", fullInfoCopy));
                appendLog("clipboard: copied instructions + build info");
            }
        });

        btnClearLog.setOnClickListener(v -> {
            termBuffer.setLength(0);
            termLogText.setText("");
        });
    }

    private void addSectionHeading(LinearLayout parent, String text) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(Color.parseColor("#93C5FD"));
        tv.setTextSize(13f);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setPadding(0, 12, 0, 4);
        parent.addView(tv);
    }

    private void addBodyText(LinearLayout parent, String text) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(Color.parseColor("#CBD5E1"));
        tv.setTextSize(14f);
        tv.setLineSpacing(4f, 1.15f);
        tv.setPadding(0, 0, 0, 6);
        parent.addView(tv);
    }

    private String resolveHeadsetName(String code) {
        String lower = code.toLowerCase(Locale.US);
        if (lower.contains("panther")) return "Quest 3S (Panther)";
        if (lower.contains("eureka")) return "Quest 3 (Eureka)";
        if (lower.contains("hollywood")) return "Quest 2 (Hollywood)";
        if (lower.contains("seacliff")) return "Quest Pro (Seacliff)";
        String model = (Build.MODEL != null && !Build.MODEL.isEmpty()) ? Build.MODEL : "Quest";
        return model + " (" + code + ")";
    }

    private String formatDelay(int ms) {
        return String.format(Locale.US, "%.2f", ms / 1000.0);
    }

    private void selectTab(int index, Button[] tabs, View[] panes) {
        for (int i = 0; i < tabs.length; i++) {
            boolean active = (i == index);
            panes[i].setVisibility(active ? View.VISIBLE : View.GONE);
            tabs[i].setBackground(roundRect(
                active ? "#2563EB" : "#00000000",
                active ? "#3B82F6" : "#00000000",
                1, 14
            ));
            tabs[i].setTextColor(Color.parseColor(active ? "#FFFFFF" : "#94A3B8"));
        }
    }

    private LinearLayout makeCard() {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(24, 24, 24, 24);
        card.setBackground(roundRect("#161B24", "#252D3D", 1, 20));
        card.setLayoutParams(new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ));
        return card;
    }

    private Button makeTabButton(String label) {
        Button b = new Button(this);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextSize(13f);
        b.setLayoutParams(new LinearLayout.LayoutParams(0, 84, 1f));
        return b;
    }

    private Button makeActionButton(String label, String fillHex, String textHex) {
        Button b = new Button(this);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextSize(15f);
        b.setTextColor(Color.parseColor(textHex));
        b.setBackground(roundRect(fillHex, "#334155", 1, 16));
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, 96
        );
        p.setMargins(0, 8, 0, 8);
        b.setLayoutParams(p);
        return b;
    }

    private Button makeMiniButton(String label) {
        Button b = new Button(this);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextSize(12f);
        b.setTextColor(Color.parseColor("#E2E8F0"));
        b.setBackground(roundRect("#1F2937", "#334155", 1, 12));
        b.setPadding(22, 6, 22, 6);
        return b;
    }

    private TextView makeSliderLabel(String label, String hex) {
        TextView tv = new TextView(this);
        tv.setText(label);
        tv.setTextColor(Color.parseColor(hex));
        tv.setTextSize(13f);
        tv.setPadding(4, 10, 0, 2);
        return tv;
    }

    private GradientDrawable roundRect(String fillHex, String strokeHex, int strokePx, float radius) {
        return roundRect(Color.parseColor(fillHex), Color.parseColor(strokeHex), strokePx, radius);
    }

    private GradientDrawable roundRect(int fillColor, int strokeColor, int strokePx, float radius) {
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.RECTANGLE);
        d.setCornerRadius(radius);
        d.setColor(fillColor);
        if (strokePx > 0) {
            d.setStroke(strokePx, strokeColor);
        }
        return d;
    }

    @Override
    protected void onResume() {
        super.onResume();
        startPollLoop();
    }

    @Override
    protected void onPause() {
        super.onPause();
        pollRunning = false;
        if (pollThread != null) {
            pollThread.interrupt();
            pollThread = null;
        }
    }

    private void startPollLoop() {
        if (pollRunning) return;
        pollRunning = true;
        pollThread = new Thread(() -> {
            Process proc = null;
            BufferedWriter bw = null;
            BufferedReader br = null;
            try {
                String suBin = new File("/system/bin/su").exists() ? "/system/bin/su" : "su";
                ProcessBuilder pb = new ProcessBuilder(suBin);
                pb.redirectErrorStream(true);
                proc = pb.start();
                bw = new BufferedWriter(new OutputStreamWriter(proc.getOutputStream(), StandardCharsets.UTF_8));
                br = new BufferedReader(new InputStreamReader(proc.getInputStream(), StandardCharsets.UTF_8));
                bw.write("MR=$(cat /sys/class/leds/red/max_brightness 2>/dev/null || echo 255); " +
                         "MG=$(cat /sys/class/leds/green/max_brightness 2>/dev/null || echo 255); " +
                         "MB=$(cat /sys/class/leds/blue/max_brightness 2>/dev/null || echo 255)\n");
                bw.flush();

                while (pollRunning) {
                    boolean fast = rainbowActive;
                    long now = System.currentTimeMillis();
                    boolean updateFullLog = activeLogEnabled && (now - lastLogUiUpdateMs >= 950L);
                    bw.write((updateFullLog ? READ_STATE : FAST_SAMPLE) + "\n");
                    bw.flush();
                    String line = br.readLine();
                    if (line == null) break;
                    final String trimmed = line.trim();
                    if (updateFullLog) {
                        lastLogUiUpdateMs = now;
                    }
                    uiHandler.post(() -> {
                        updateDotFromState(trimmed);
                        if (updateFullLog) {
                            String stamp = tsFmt.format(new Date());
                            activeLogText.setText("[" + stamp + "] " + (trimmed.isEmpty() ? "no root readout" : trimmed));
                        }
                    });
                    Thread.sleep(fast ? 80L : 1000L);
                }
            } catch (Exception ignored) {
            } finally {
                try { if (bw != null) bw.close(); } catch (Exception ignored) {}
                try { if (br != null) br.close(); } catch (Exception ignored) {}
                if (proc != null) proc.destroy();
            }
        });
        pollThread.start();
    }

    private void setDotColor(int color) {
        liveLedColor = color;
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.OVAL);
        d.setColor(color);
        d.setStroke(2, Color.WHITE);
        statusDot.setBackground(d);
        if (modelView != null) {
            modelView.setLedColor(color);
        }
    }

    private int scaleChannel(String rawVal, String rawMax) {
        int val = Integer.parseInt(rawVal.trim());
        int max = Integer.parseInt(rawMax.trim());
        if (max <= 0) max = 255;
        return Math.max(0, Math.min(255, (val * 255) / max));
    }

    private void updateDotFromState(String state) {
        int idx = state.indexOf("RGB=");
        if (idx < 0) return;
        int end = state.indexOf(' ', idx);
        String rgbPart = end > idx ? state.substring(idx + 4, end) : state.substring(idx + 4);
        String[] parts = rgbPart.split(",");
        if (parts.length != 3) return;

        String[] maxParts = {"255", "255", "255"};
        int mIdx = state.indexOf("MAX=");
        if (mIdx >= 0) {
            int mEnd = state.indexOf(' ', mIdx);
            String mStr = mEnd > mIdx ? state.substring(mIdx + 4, mEnd) : state.substring(mIdx + 4);
            String[] splitMax = mStr.split(",");
            if (splitMax.length == 3) {
                maxParts = splitMax;
            }
        }
        try {
            int r = scaleChannel(parts[0], maxParts[0]);
            int g = scaleChannel(parts[1], maxParts[1]);
            int b = scaleChannel(parts[2], maxParts[2]);
            setDotColor(Color.rgb(r, g, b));
        } catch (NumberFormatException ignored) {
        }
    }

    private void appendLog(String line) {
        String stamp = tsFmt.format(new Date());
        termBuffer.append("[").append(stamp).append("] ").append(line).append('\n');
        if (termBuffer.length() > 8000) {
            termBuffer.delete(0, termBuffer.length() - 6000);
        }
        termLogText.setText(termBuffer.toString());
        termScroll.post(() -> termScroll.fullScroll(View.FOCUS_DOWN));
    }

    private File writeScript(String name, String content) {
        File f = new File(getFilesDir(), name);
        try (FileOutputStream fos = new FileOutputStream(f)) {
            fos.write(content.getBytes(StandardCharsets.UTF_8));
            f.setReadable(true, false);
            f.setExecutable(true, false);
        } catch (Exception ignored) {
        }
        return f;
    }

    private SeekBar makeSlider(int initial) {
        SeekBar bar = new SeekBar(this);
        bar.setMax(255);
        bar.setProgress(initial);
        return bar;
    }

    private void runRoot(String cmd, String okLabel, String tag) {
        uiHandler.post(() -> appendLog("$ [" + tag + "] " + cmd));
        new Thread(() -> {
            try {
                String suBin = new File("/system/bin/su").exists() ? "/system/bin/su" : "su";
                ProcessBuilder pb = new ProcessBuilder(suBin, "-c", cmd);
                pb.redirectErrorStream(true);
                Process p = pb.start();
                StringBuilder out = new StringBuilder();
                try (BufferedReader br = new BufferedReader(new InputStreamReader(p.getInputStream()))) {
                    String line;
                    while ((line = br.readLine()) != null) {
                        out.append(line).append('\n');
                    }
                }
                int code = p.waitFor();
                String trimmed = out.toString().trim();
                String msg = (code == 0)
                    ? okLabel
                    : "Exit " + code;
                uiHandler.post(() -> {
                    statusText.setText(msg);
                    appendLog("-> exit=" + code + (trimmed.isEmpty() ? "" : " | " + trimmed));
                    updateDotFromState(trimmed);
                });
            } catch (Exception e) {
                uiHandler.post(() -> {
                    statusText.setText("Error");
                    appendLog("-> exception: " + e.getMessage());
                });
            }
        }).start();
    }

    private static class QuestModelView extends View {
        private static final int MAX_TRIS = 3500;

        private static class Tri {
            final float[] a;
            final float[] b;
            final float[] c;
            final int baseColor;
            Tri(float[] a, float[] b, float[] c, int baseColor) {
                this.a = a;
                this.b = b;
                this.c = c;
                this.baseColor = baseColor;
            }
        }

        private static class DrawTri implements Comparable<DrawTri> {
            final float x0, y0, x1, y1, x2, y2, depth;
            final int fill;
            DrawTri(float x0, float y0, float x1, float y1, float x2, float y2, float depth, int fill) {
                this.x0 = x0; this.y0 = y0;
                this.x1 = x1; this.y1 = y1;
                this.x2 = x2; this.y2 = y2;
                this.depth = depth;
                this.fill = fill;
            }
            @Override
            public int compareTo(DrawTri other) {
                return Float.compare(other.depth, this.depth);
            }
        }

        private final List<Tri> tris = new ArrayList<>();
        private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint ledPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint hintPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        final String meshSource;

        private float yaw = -0.55f;
        private float pitch = 0.25f;
        private float lastX = 0f;
        private float lastY = 0f;
        private int ledColor = Color.parseColor("#6C757D");

        QuestModelView(Context ctx, String deviceCode) {
            super(ctx);
            fillPaint.setStyle(Paint.Style.FILL);
            hintPaint.setColor(Color.parseColor("#64748B"));
            hintPaint.setTextSize(22f);

            String loaded = tryLoadAssetMesh(ctx);
            if (loaded != null) {
                meshSource = loaded;
                normalizeTris();
            } else {
                meshSource = "builtin-fallback";
                buildFallbackShell(deviceCode);
            }
        }

        void setLedColor(int color) {
            ledColor = color;
            invalidate();
        }

        private String tryLoadAssetMesh(Context ctx) {
            try (InputStream is = ctx.getAssets().open("quest3s.obj")) {
                parseObj(is);
                if (!tris.isEmpty()) return "quest3s.obj";
            } catch (Exception ignored) {
                tris.clear();
            }
            try (InputStream is = ctx.getAssets().open("quest3s.stl")) {
                parseStl(is);
                if (!tris.isEmpty()) return "quest3s.stl";
            } catch (Exception ignored) {
                tris.clear();
            }
            return null;
        }

        private void parseObj(InputStream is) throws Exception {
            List<float[]> verts = new ArrayList<>();
            List<int[]> faces = new ArrayList<>();
            try (BufferedReader br = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8))) {
                String line;
                while ((line = br.readLine()) != null) {
                    line = line.trim();
                    if (line.startsWith("v ")) {
                        String[] p = line.split("\\s+");
                        if (p.length >= 4) {
                            verts.add(new float[]{
                                Float.parseFloat(p[1]),
                                Float.parseFloat(p[2]),
                                Float.parseFloat(p[3])
                            });
                        }
                    } else if (line.startsWith("f ")) {
                        String[] p = line.split("\\s+");
                        if (p.length >= 4) {
                            int[] idx = new int[p.length - 1];
                            for (int i = 1; i < p.length; i++) {
                                String tok = p[i].split("/")[0];
                                int raw = Integer.parseInt(tok);
                                idx[i - 1] = raw < 0 ? verts.size() + raw : raw - 1;
                            }
                            for (int i = 1; i + 1 < idx.length; i++) {
                                faces.add(new int[]{idx[0], idx[i], idx[i + 1]});
                            }
                        }
                    }
                }
            }
            int step = Math.max(1, faces.size() / MAX_TRIS);
            int base = Color.parseColor("#DCE1E8");
            for (int i = 0; i < faces.size(); i += step) {
                int[] f = faces.get(i);
                if (f[0] >= 0 && f[0] < verts.size() && f[1] >= 0 && f[1] < verts.size() && f[2] >= 0 && f[2] < verts.size()) {
                    tris.add(new Tri(verts.get(f[0]), verts.get(f[1]), verts.get(f[2]), base));
                }
            }
        }

        private void parseStl(InputStream is) throws Exception {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            BufferedInputStream bis = new BufferedInputStream(is);
            byte[] buf = new byte[8192];
            int n;
            while ((n = bis.read(buf)) > 0) {
                bos.write(buf, 0, n);
            }
            byte[] data = bos.toByteArray();
            int base = Color.parseColor("#DCE1E8");
            if (data.length >= 84) {
                ByteBuffer bb = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN);
                int count = bb.getInt(80);
                if (count > 0 && 84L + count * 50L <= data.length) {
                    int step = Math.max(1, count / MAX_TRIS);
                    for (int i = 0; i < count; i += step) {
                        int off = 84 + i * 50 + 12;
                        float[] a = {bb.getFloat(off), bb.getFloat(off + 4), bb.getFloat(off + 8)};
                        float[] b = {bb.getFloat(off + 12), bb.getFloat(off + 16), bb.getFloat(off + 20)};
                        float[] c = {bb.getFloat(off + 24), bb.getFloat(off + 28), bb.getFloat(off + 32)};
                        tris.add(new Tri(a, b, c, base));
                    }
                    return;
                }
            }
            String text = new String(data, StandardCharsets.UTF_8);
            List<float[]> pending = new ArrayList<>(3);
            for (String line : text.split("\\r?\\n")) {
                line = line.trim();
                if (line.startsWith("vertex ")) {
                    String[] p = line.split("\\s+");
                    if (p.length >= 4) {
                        pending.add(new float[]{
                            Float.parseFloat(p[1]),
                            Float.parseFloat(p[2]),
                            Float.parseFloat(p[3])
                        });
                        if (pending.size() == 3) {
                            tris.add(new Tri(pending.get(0), pending.get(1), pending.get(2), base));
                            pending.clear();
                        }
                    }
                }
            }
            if (tris.size() > MAX_TRIS) {
                List<Tri> sampled = new ArrayList<>(MAX_TRIS);
                int step = Math.max(1, tris.size() / MAX_TRIS);
                for (int i = 0; i < tris.size(); i += step) {
                    sampled.add(tris.get(i));
                }
                tris.clear();
                tris.addAll(sampled);
            }
        }

        private void normalizeTris() {
            float minX = Float.MAX_VALUE, minY = Float.MAX_VALUE, minZ = Float.MAX_VALUE;
            float maxX = -Float.MAX_VALUE, maxY = -Float.MAX_VALUE, maxZ = -Float.MAX_VALUE;
            for (Tri t : tris) {
                float[][] pts = {t.a, t.b, t.c};
                for (float[] p : pts) {
                    if (p[0] < minX) minX = p[0];
                    if (p[1] < minY) minY = p[1];
                    if (p[2] < minZ) minZ = p[2];
                    if (p[0] > maxX) maxX = p[0];
                    if (p[1] > maxY) maxY = p[1];
                    if (p[2] > maxZ) maxZ = p[2];
                }
            }
            float cx = (minX + maxX) * 0.5f;
            float cy = (minY + maxY) * 0.5f;
            float cz = (minZ + maxZ) * 0.5f;
            float span = Math.max(maxX - minX, Math.max(maxY - minY, maxZ - minZ));
            float inv = span > 1e-5f ? 1.85f / span : 1f;
            for (Tri t : tris) {
                float[][] pts = {t.a, t.b, t.c};
                for (float[] p : pts) {
                    p[0] = (p[0] - cx) * inv;
                    p[1] = (p[1] - cy) * inv;
                    p[2] = (p[2] - cz) * inv;
                }
            }
        }

        private void buildFallbackShell(String deviceCode) {
            boolean isEureka = deviceCode.toLowerCase(Locale.US).contains("eureka");
            addBox(0f, 0f, 0.15f, 1.35f, 0.72f, 0.52f, Color.parseColor("#DCE1E8"));
            addBox(0f, 0f, -0.24f, 1.24f, 0.64f, 0.28f, Color.parseColor("#1E242E"));
            addBox(-0.74f, 0.02f, -0.58f, 0.12f, 0.16f, 0.92f, Color.parseColor("#CBD5E1"));
            addBox(0.74f, 0.02f, -0.58f, 0.12f, 0.16f, 0.92f, Color.parseColor("#CBD5E1"));
            addBox(0f, 0.42f, -0.52f, 0.22f, 0.06f, 0.98f, Color.parseColor("#94A3B8"));
            addBox(0f, 0.05f, -1.04f, 1.38f, 0.24f, 0.10f, Color.parseColor("#CBD5E1"));
            if (isEureka) {
                addBox(-0.42f, 0f, 0.43f, 0.16f, 0.36f, 0.05f, Color.parseColor("#111827"));
                addBox(0f, 0f, 0.43f, 0.16f, 0.36f, 0.05f, Color.parseColor("#111827"));
                addBox(0.42f, 0f, 0.43f, 0.16f, 0.36f, 0.05f, Color.parseColor("#111827"));
            } else {
                addBox(-0.36f, 0.02f, 0.43f, 0.30f, 0.32f, 0.05f, Color.parseColor("#111827"));
                addBox(0.36f, 0.02f, 0.43f, 0.30f, 0.32f, 0.05f, Color.parseColor("#111827"));
            }
        }

        private void addBox(float cx, float cy, float cz, float w, float h, float d, int color) {
            float hx = w * 0.5f, hy = h * 0.5f, hz = d * 0.5f;
            float[][] v = {
                {cx - hx, cy - hy, cz - hz}, {cx + hx, cy - hy, cz - hz},
                {cx + hx, cy + hy, cz - hz}, {cx - hx, cy + hy, cz - hz},
                {cx - hx, cy - hy, cz + hz}, {cx + hx, cy - hy, cz + hz},
                {cx + hx, cy + hy, cz + hz}, {cx - hx, cy + hy, cz + hz}
            };
            int[][] q = {
                {4, 5, 6, 7}, {1, 0, 3, 2}, {5, 1, 2, 6},
                {0, 4, 7, 3}, {7, 6, 2, 3}, {0, 1, 5, 4}
            };
            for (int[] f : q) {
                tris.add(new Tri(v[f[0]], v[f[1]], v[f[2]], color));
                tris.add(new Tri(v[f[0]], v[f[2]], v[f[3]], color));
            }
        }

        private float[] transform(float[] p, float cosY, float sinY, float cosP, float sinP) {
            float x1 = p[0] * cosY + p[2] * sinY;
            float z1 = -p[0] * sinY + p[2] * cosY;
            float y2 = p[1] * cosP - z1 * sinP;
            float z2 = p[1] * sinP + z1 * cosP;
            return new float[]{x1, y2, z2};
        }

        @Override
        public boolean onTouchEvent(MotionEvent event) {
            if (event.getAction() == MotionEvent.ACTION_DOWN) {
                lastX = event.getX();
                lastY = event.getY();
                if (getParent() != null) {
                    getParent().requestDisallowInterceptTouchEvent(true);
                }
                return true;
            }
            if (event.getAction() == MotionEvent.ACTION_MOVE) {
                float dx = event.getX() - lastX;
                float dy = event.getY() - lastY;
                yaw += dx * 0.012f;
                pitch = Math.max(-1.2f, Math.min(1.2f, pitch + dy * 0.012f));
                lastX = event.getX();
                lastY = event.getY();
                invalidate();
                return true;
            }
            if (event.getAction() == MotionEvent.ACTION_UP || event.getAction() == MotionEvent.ACTION_CANCEL) {
                if (getParent() != null) {
                    getParent().requestDisallowInterceptTouchEvent(false);
                }
            }
            return super.onTouchEvent(event);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            float w = getWidth();
            float h = getHeight();
            float cx = w * 0.5f;
            float cy = h * 0.5f;
            float scale = Math.min(w, h) * 0.92f;
            float camDist = 3.4f;

            float cosY = (float) Math.cos(yaw);
            float sinY = (float) Math.sin(yaw);
            float cosP = (float) Math.cos(pitch);
            float sinP = (float) Math.sin(pitch);

            List<DrawTri> projected = new ArrayList<>(tris.size());
            for (Tri t : tris) {
                float[] a = transform(t.a, cosY, sinY, cosP, sinP);
                float[] b = transform(t.b, cosY, sinY, cosP, sinP);
                float[] c = transform(t.c, cosY, sinY, cosP, sinP);

                float ux = b[0] - a[0], uy = b[1] - a[1], uz = b[2] - a[2];
                float vx = c[0] - a[0], vy = c[1] - a[1], vz = c[2] - a[2];
                float nx = uy * vz - uz * vy;
                float ny = uz * vx - ux * vz;
                float nz = ux * vy - uy * vx;
                float len = (float) Math.sqrt(nx * nx + ny * ny + nz * nz);
                float shade = 0.45f;
                if (len > 1e-6f) {
                    float dot = (nx * 0.35f + ny * 0.55f + nz * 0.75f) / len;
                    shade = 0.38f + 0.62f * Math.max(0f, Math.abs(dot));
                }
                int shaded = Color.rgb(
                    Math.min(255, Math.round(Color.red(t.baseColor) * shade)),
                    Math.min(255, Math.round(Color.green(t.baseColor) * shade)),
                    Math.min(255, Math.round(Color.blue(t.baseColor) * shade))
                );

                float pa = scale / (camDist - a[2]);
                float pb = scale / (camDist - b[2]);
                float pc = scale / (camDist - c[2]);
                projected.add(new DrawTri(
                    cx + a[0] * pa, cy - a[1] * pa,
                    cx + b[0] * pb, cy - b[1] * pb,
                    cx + c[0] * pc, cy - c[1] * pc,
                    (a[2] + b[2] + c[2]) / 3f,
                    shaded
                ));
            }
            Collections.sort(projected);

            Path path = new Path();
            for (DrawTri dt : projected) {
                path.reset();
                path.moveTo(dt.x0, dt.y0);
                path.lineTo(dt.x1, dt.y1);
                path.lineTo(dt.x2, dt.y2);
                path.close();
                fillPaint.setColor(dt.fill);
                canvas.drawPath(path, fillPaint);
            }

            float[] ledPt = transform(new float[]{0.69f, 0.04f, 0.14f}, cosY, sinY, cosP, sinP);
            float ledPersp = scale / (camDist - ledPt[2]);
            ledPaint.setColor(ledColor);
            canvas.drawCircle(cx + ledPt[0] * ledPersp, cy - ledPt[1] * ledPersp, 8f, ledPaint);

            canvas.drawText("Drag to rotate", 16f, h - 14f, hintPaint);
        }
    }
}




