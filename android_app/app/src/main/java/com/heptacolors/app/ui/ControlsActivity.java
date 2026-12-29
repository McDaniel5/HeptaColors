package com.heptacolors.app.ui;

import android.os.Bundle;
import android.widget.Button;

import com.heptacolors.app.R;

public class ControlsActivity extends BaseActivity {
    private Button btnControlsTouchMode;
    private Button btnControlsDpad;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_controls);
        bindNavbar(R.id.navControls);

        btnControlsTouchMode = findViewById(R.id.btnControlsTouchMode);
        btnControlsDpad = findViewById(R.id.btnControlsDpad);

        btnControlsTouchMode.setOnClickListener(v -> {
            String next = "tilt".equals(session.getTouchMode()) ? "swipe" : "tilt";
            session.setTouchMode(next);
            syncControlButtons();
        });

        btnControlsDpad.setOnClickListener(v -> {
            boolean next = !session.isShowDpad();
            session.setShowDpad(next);
            syncControlButtons();
        });

        syncControlButtons();
    }

    @Override
    protected void onResume() {
        super.onResume();
        syncAuthUi();
        syncControlButtons();
    }

    private void syncControlButtons() {
        if (btnControlsTouchMode != null) {
            btnControlsTouchMode.setText("tilt".equals(session.getTouchMode()) ? "Tilt" : "Swipe");
        }
        if (btnControlsDpad != null) {
            btnControlsDpad.setText(session.isShowDpad() ? "D-Pad: On" : "D-Pad: Off");
        }
    }
}
